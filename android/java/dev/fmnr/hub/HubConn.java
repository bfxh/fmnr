package dev.fmnr.hub;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * 一条到电脑端中转站的 FMH1 加密连接。纯 Java（不依赖 Android），可在 JVM 上做互通测试。
 * 写操作线程安全；读（next）只能由一个线程调用。
 */
public final class HubConn {
    public static final int MSG_CTRL = 1;
    public static final int MSG_CHUNK = 2;
    public static final int CHUNK_MAX = 128 * 1024;
    private static final int MAX_ENC_FRAME = 8 * 1024 * 1024;
    private static final int MAX_HS_FRAME = 8192;

    public interface PeerStore {
        boolean isPaired(String id, String pubHex);

        void savePeer(String id, String pubHex, String name);
    }

    public interface PairPrompt {
        /** 首次配对时问用户：电脑名、6 位确认码、电脑 ID；返回 true 表示同意。 */
        boolean ask(String serverName, String sas, String serverId);
    }

    public static final class Incoming {
        public boolean isChunk;
        public JSONObject ctrl;
        public long id;
        public int seq;
        public boolean fin;
        public byte[] data;
    }

    private final Socket socket;
    private final InputStream in;
    private final OutputStream out;
    private final Crypto.FrameCipher cipher;
    private final Object sendLock = new Object();
    private long idCounter;

    public final String serverId;
    public final String serverPubHex;
    public final String serverName;
    public final String sas;
    public final boolean pairedNow;

    private HubConn(Socket socket, InputStream in, OutputStream out, Crypto.FrameCipher cipher,
                   Crypto.Session session, boolean pairedNow) {
        this.socket = socket;
        this.in = in;
        this.out = out;
        this.cipher = cipher;
        this.serverId = Crypto.deviceIdOf(session.serverPub);
        this.serverPubHex = Crypto.hex(session.serverPub);
        this.serverName = session.serverName;
        this.sas = session.sas;
        this.pairedNow = pairedNow;
        long seed = ((System.currentTimeMillis() & 0x0000FFFFFFFFFFFFL) << 40)
                ^ ((long) (Crypto.random(4)[0] & 0x7f) << 32)
                ^ (Crypto.random(4)[0] & 0xffL);
        this.idCounter = Math.max(1000, seed & 0x000FFFFFFFFFFFFFL);
    }

    public boolean isOpen() {
        return !socket.isClosed() && socket.isConnected();
    }

    public void close() {
        try {
            socket.close();
        } catch (IOException ignored) {
        }
    }

    private static void writeAll(OutputStream out, byte[] b) throws IOException {
        out.write(b);
        out.flush();
    }

    private static void readFully(InputStream in, byte[] b, int off, int len) throws IOException {
        int got = 0;
        while (got < len) {
            int n = in.read(b, off + got, len - got);
            if (n < 0) throw new EOFException("连接已断开");
            got += n;
        }
    }

    private static int readU32(InputStream in) throws IOException {
        byte[] b = new byte[4];
        readFully(in, b, 0, 4);
        return ((b[0] & 0xff) << 24) | ((b[1] & 0xff) << 16) | ((b[2] & 0xff) << 8) | (b[3] & 0xff);
    }

    private static void hsWrite(OutputStream out, int kind, byte[] body) throws IOException {
        int len = body.length + 1;
        ByteArrayOutputStream o = new ByteArrayOutputStream(4 + len);
        o.write((len >>> 24) & 0xff);
        o.write((len >>> 16) & 0xff);
        o.write((len >>> 8) & 0xff);
        o.write(len & 0xff);
        o.write(kind);
        o.write(body, 0, body.length);
        writeAll(out, o.toByteArray());
    }

    private static byte[] hsRead(InputStream in, int expectKind) throws IOException {
        int len = readU32(in);
        if (len <= 0 || len > MAX_HS_FRAME) throw new IOException("握手帧长度不合法");
        byte[] buf = new byte[len];
        readFully(in, buf, 0, len);
        int kind = buf[0] & 0xff;
        if (kind != expectKind) throw new IOException("握手步骤不对（收到 " + kind + "）");
        byte[] body = new byte[len - 1];
        System.arraycopy(buf, 1, body, 0, body.length);
        return body;
    }

    /** 连接并完成握手（首次配对由 prompt 确认）。 */
    public static HubConn connect(String host, int port, Crypto.Identity identity, String deviceName,
                                  PeerStore store, PairPrompt prompt) throws Exception {
        Socket socket = new Socket();
        try {
            socket.connect(new InetSocketAddress(host, port), 4000);
            socket.setTcpNoDelay(true);
            socket.setSoTimeout(15000);
            InputStream in = socket.getInputStream();
            OutputStream out = socket.getOutputStream();

            Crypto.ClientHandshake hs = new Crypto.ClientHandshake(identity, deviceName);
            int len = hs.hello.length + 1;
            ByteArrayOutputStream o = new ByteArrayOutputStream(4 + len);
            o.write((len >>> 24) & 0xff);
            o.write((len >>> 16) & 0xff);
            o.write((len >>> 8) & 0xff);
            o.write(len & 0xff);
            o.write(Crypto.HS_HELLO);
            o.write(hs.hello, 0, hs.hello.length);
            writeAll(out, o.toByteArray());

            byte[] ack = hsRead(in, Crypto.HS_HELLO_ACK);
            Crypto.Session session = hs.finish(ack);

            o.reset();
            o.write(0);
            o.write(0);
            o.write(0);
            o.write(65); // 1 + 64
            o.write(Crypto.HS_CLIENT_AUTH);
            o.write(Crypto.clientAuthSignature(identity, session.transcript), 0, 64);
            writeAll(out, o.toByteArray());

            byte[] state = hsRead(in, Crypto.HS_PAIR_STATE);
            boolean serverKnown = state.length > 0 && state[0] != 0;
            String serverId = Crypto.deviceIdOf(session.serverPub);
            String pubHex = Crypto.hex(session.serverPub);
            boolean clientKnown = store != null && store.isPaired(serverId, pubHex);
            boolean pairedNow = false;

            if (serverKnown && clientKnown) {
                hsWrite(out, Crypto.HS_CLIENT_READY, new byte[0]);
                byte[] r = hsRead(in, Crypto.HS_PAIR_RESULT);
                if (r.length == 0 || r[0] != 1) throw new IOException("电脑未就绪");
            } else {
                boolean accept = prompt != null && prompt.ask(session.serverName, session.sas, serverId);
                if (!accept) {
                    hsWrite(out, Crypto.HS_PAIR_DECLINE, new byte[0]);
                    throw new IOException("已取消配对");
                }
                hsWrite(out, Crypto.HS_PAIR_ACCEPT, new byte[0]);
                byte[] r = hsRead(in, Crypto.HS_PAIR_RESULT);
                if (r.length == 0 || r[0] != 1) throw new IOException("电脑拒绝了配对（确认码不一致或超时）");
                if (store != null) store.savePeer(serverId, pubHex, session.serverName);
                pairedNow = true;
            }
            socket.setSoTimeout(0);
            Crypto.FrameCipher cipher = Crypto.FrameCipher.forClient(session);
            return new HubConn(socket, in, out, cipher, session, pairedNow);
        } catch (Exception e) {
            try {
                socket.close();
            } catch (IOException ignored) {
            }
            throw e;
        }
    }

    public long nextId() {
        synchronized (sendLock) {
            long id = idCounter;
            idCounter = (id + 1) < 1000 ? 1000 : id + 1;
            return id;
        }
    }

    private void sendPlain(byte[] plaintext) throws IOException {
        synchronized (sendLock) {
            try {
                byte[] ct = cipher.seal(plaintext);
                if (ct.length > MAX_ENC_FRAME) throw new IOException("帧太大");
                byte[] hdr = new byte[4];
                hdr[0] = (byte) (ct.length >>> 24);
                hdr[1] = (byte) (ct.length >>> 16);
                hdr[2] = (byte) (ct.length >>> 8);
                hdr[3] = (byte) ct.length;
                out.write(hdr);
                out.write(ct);
                out.flush();
            } catch (IOException e) {
                throw e;
            } catch (Exception e) {
                throw new IOException("加密发送失败：" + e.getMessage(), e);
            }
        }
    }

    public void sendCtrl(JSONObject v) throws IOException {
        byte[] body = v.toString().getBytes(StandardCharsets.UTF_8);
        byte[] pt = new byte[1 + body.length];
        pt[0] = MSG_CTRL;
        System.arraycopy(body, 0, pt, 1, body.length);
        sendPlain(pt);
    }

    public long sendText(String text) throws IOException {
        long id = nextId();
        try {
            JSONObject v = new JSONObject();
            v.put("t", "text");
            v.put("id", id);
            v.put("text", text);
            sendCtrl(v);
            return id;
        } catch (org.json.JSONException e) {
            throw new IOException(e);
        }
    }

    public void sendAck(long id, boolean ok, String saved, String err) throws IOException {
        try {
            JSONObject v = new JSONObject();
            v.put("t", "ack");
            v.put("id", id);
            v.put("ok", ok);
            if (saved != null) v.put("saved", saved);
            if (err != null) v.put("err", err);
            sendCtrl(v);
        } catch (org.json.JSONException e) {
            throw new IOException(e);
        }
    }

    /** 发一个文件（file_begin → 128KiB 分块 → file_done，附 SHA-256 供对方校验）。 */
    public long sendStream(InputStream data, String name, long size) throws IOException {
        long id = nextId();
        try {
            JSONObject begin = new JSONObject();
            begin.put("t", "file_begin");
            begin.put("id", id);
            begin.put("name", name);
            begin.put("size", size);
            begin.put("mime", guessMime(name));
            sendCtrl(begin);
        } catch (org.json.JSONException e) {
            throw new IOException(e);
        }
        MessageDigest md;
        try {
            md = MessageDigest.getInstance("SHA-256");
        } catch (Exception e) {
            throw new IOException(e);
        }
        byte[] a = new byte[CHUNK_MAX];
        byte[] b = new byte[CHUNK_MAX];
        int seq = 0;
        try {
            int cur = readUpTo(data, a);
            while (true) {
                int next = 0;
                if (cur == CHUNK_MAX) {
                    next = readUpTo(data, b);
                }
                boolean fin = next == 0;
                md.update(a, 0, cur);
                sendChunk(id, seq, fin, a, cur);
                seq++;
                if (fin) break;
                byte[] tmp = a;
                a = b;
                b = tmp;
                cur = next;
            }
        } finally {
            try {
                data.close();
            } catch (IOException ignored) {
            }
        }
        try {
            JSONObject done = new JSONObject();
            done.put("t", "file_done");
            done.put("id", id);
            done.put("sha256", Crypto.hex(md.digest()));
            sendCtrl(done);
        } catch (org.json.JSONException e) {
            throw new IOException(e);
        }
        return id;
    }

    private static int readUpTo(InputStream in, byte[] buf) throws IOException {
        int n = 0;
        while (n < buf.length) {
            int r = in.read(buf, n, buf.length - n);
            if (r < 0) break;
            n += r;
        }
        return n;
    }

    private void sendChunk(long id, int seq, boolean fin, byte[] data, int len) throws IOException {
        byte[] pt = new byte[1 + 8 + 4 + 1 + len];
        pt[0] = MSG_CHUNK;
        for (int i = 0; i < 8; i++) pt[1 + i] = (byte) (id >>> (8 * (7 - i)));
        pt[9] = (byte) (seq >>> 24);
        pt[10] = (byte) (seq >>> 16);
        pt[11] = (byte) (seq >>> 8);
        pt[12] = (byte) seq;
        pt[13] = (byte) (fin ? 1 : 0);
        System.arraycopy(data, 0, pt, 14, len);
        sendPlain(pt);
    }

    public long sendFile(File file) throws IOException {
        return sendFile(file, file.getName());
    }

    public long sendFile(File file, String displayName) throws IOException {
        FileInputStream fin = new FileInputStream(file);
        return sendStream(fin, displayName, file.length());
    }

    /** 读取下一条加密帧（阻塞）。 */
    public Incoming next() throws IOException {
        int n = readU32(in);
        if (n < 17 || n > MAX_ENC_FRAME) throw new IOException("加密帧长度不合法");
        byte[] ct = new byte[n];
        readFully(in, ct, 0, n);
        byte[] pt;
        try {
            pt = cipher.open(ct);
        } catch (Exception e) {
            throw new IOException("解密失败：流量被改或密钥不对", e);
        }
        if (pt.length == 0) throw new IOException("空帧");
        Incoming inc = new Incoming();
        int type = pt[0] & 0xff;
        if (type == MSG_CTRL) {
            inc.isChunk = false;
            try {
                inc.ctrl = new JSONObject(new String(pt, 1, pt.length - 1, StandardCharsets.UTF_8));
            } catch (org.json.JSONException e) {
                throw new IOException("消息解析失败：" + e.getMessage(), e);
            }
            return inc;
        }
        if (type == MSG_CHUNK) {
            if (pt.length < 14) throw new IOException("文件块太短");
            inc.isChunk = true;
            long id = 0;
            for (int i = 0; i < 8; i++) id = (id << 8) | (pt[1 + i] & 0xffL);
            inc.id = id;
            inc.seq = ((pt[9] & 0xff) << 24) | ((pt[10] & 0xff) << 16) | ((pt[11] & 0xff) << 8) | (pt[12] & 0xff);
            inc.fin = pt[13] != 0;
            inc.data = new byte[pt.length - 14];
            System.arraycopy(pt, 14, inc.data, 0, inc.data.length);
            return inc;
        }
        throw new IOException("未知帧类型 " + type);
    }

    public static String guessMime(String name) {
        if (name == null) return "application/octet-stream";
        int slash = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
        int dot = name.lastIndexOf('.');
        if (dot < 0 || dot < slash) return "application/octet-stream";
        String ext = name.substring(dot + 1).toLowerCase(java.util.Locale.ROOT);
        switch (ext) {
            case "jpg":
            case "jpeg":
                return "image/jpeg";
            case "png":
                return "image/png";
            case "gif":
                return "image/gif";
            case "webp":
                return "image/webp";
            case "bmp":
                return "image/bmp";
            case "heic":
            case "heif":
                return "image/heic";
            case "avif":
                return "image/avif";
            case "svg":
                return "image/svg+xml";
            case "tif":
            case "tiff":
                return "image/tiff";
            case "ico":
                return "image/x-icon";
            case "mp4":
            case "m4v":
                return "video/mp4";
            case "mkv":
                return "video/x-matroska";
            case "mov":
                return "video/quicktime";
            case "avi":
                return "video/x-msvideo";
            case "webm":
                return "video/webm";
            case "flv":
                return "video/x-flv";
            case "3gp":
                return "video/3gpp";
            case "ts":
                return "video/mp2t";
            case "mpg":
            case "mpeg":
                return "video/mpeg";
            case "wmv":
                return "video/x-ms-wmv";
            case "mp3":
                return "audio/mpeg";
            case "m4a":
                return "audio/mp4";
            case "aac":
                return "audio/aac";
            case "wav":
                return "audio/wav";
            case "flac":
                return "audio/flac";
            case "ogg":
            case "oga":
                return "audio/ogg";
            case "opus":
                return "audio/opus";
            case "amr":
                return "audio/amr";
            case "mka":
                return "audio/x-matroska";
            case "txt":
            case "log":
                return "text/plain";
            case "md":
            case "markdown":
            case "csv":
                return "text/plain";
            case "json":
                return "application/json";
            case "xml":
                return "application/xml";
            case "html":
            case "htm":
                return "text/html";
            case "css":
                return "text/css";
            case "js":
                return "application/javascript";
            case "yaml":
            case "yml":
                return "text/yaml";
            case "ini":
            case "conf":
            case "properties":
                return "text/plain";
            case "pdf":
                return "application/pdf";
            case "doc":
                return "application/msword";
            case "docx":
                return "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
            case "xls":
                return "application/vnd.ms-excel";
            case "xlsx":
                return "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
            case "ppt":
                return "application/vnd.ms-powerpoint";
            case "pptx":
                return "application/vnd.openxmlformats-officedocument.presentationml.presentation";
            case "wps":
            case "wpt":
            case "et":
            case "ett":
            case "dps":
            case "dpt":
                return "application/octet-stream";
            case "epub":
                return "application/epub+zip";
            case "zip":
                return "application/zip";
            case "rar":
                return "application/vnd.rar";
            case "7z":
                return "application/x-7z-compressed";
            case "tar":
                return "application/x-tar";
            case "gz":
                return "application/gzip";
            case "bz2":
                return "application/x-bzip2";
            case "apk":
                return "application/vnd.android.package-archive";
            case "apks":
            case "xapk":
                return "application/octet-stream";
            case "ttf":
                return "font/ttf";
            case "otf":
                return "font/otf";
            case "woff":
                return "font/woff";
            case "woff2":
                return "font/woff2";
            case "srt":
                return "application/x-subrip";
            case "vtt":
                return "text/vtt";
            case "lrc":
                return "text/plain";
            default:
                return "application/octet-stream";
        }
    }
}