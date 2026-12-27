import dev.fmnr.hub.Crypto;
import dev.fmnr.hub.HubConn;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.Map;

/** JVM 侧互通自测：Java 客户端 ↔ Rust zhong-hub 服务端。 */
public class InteropTest {
    static final Map<String, String[]> BOOK = new HashMap<>();

    static class Book implements HubConn.PeerStore {
        public boolean isPaired(String id, String pubHex) {
            String[] v = BOOK.get(id);
            return v != null && v[0].equalsIgnoreCase(pubHex);
        }

        public void savePeer(String id, String pubHex, String name) {
            BOOK.put(id, new String[]{pubHex, name});
        }
    }

    public static void main(String[] args) throws Exception {
        String host = args[0];
        int port = Integer.parseInt(args[1]);
        File work = new File(args[2]);
        work.mkdirs();
        Crypto.Identity id = Crypto.Identity.generate();
        Book book = new Book();

        // 1) 首次配对
        HubConn c = HubConn.connect(host, port, id, "华为 Mate 60（测试）", book, (name, sas, sid) -> {
            System.out.println("PROMPT name=" + name + " sas=" + sas + " id=" + sid);
            if (sas.length() != 6) throw new IllegalStateException("bad sas");
            return true;
        });
        if (!c.pairedNow) throw new IllegalStateException("首次连接应完成配对");
        System.out.println("PAIRED ok sas=" + c.sas + " server=" + c.serverName + " id=" + c.serverId);

        // 2) 文字
        long tid = c.sendText("来自安卓的你好 🌷");
        JSONObject ack = waitAck(c, tid);
        if (!ack.optBoolean("ok")) throw new IllegalStateException("文字 ack 失败");

        // 3) 文件（多块 + 中文名）
        byte[] payload = new byte[HubConn.CHUNK_MAX * 2 + 777];
        for (int i = 0; i < payload.length; i++) payload[i] = (byte) (i * 31 + 17);
        File src = new File(work, "手机照片 测试.bin");
        Files.write(src.toPath(), payload);
        long fid = c.sendFile(src);
        ack = waitAck(c, fid);
        if (!ack.optBoolean("ok")) throw new IllegalStateException("文件 ack 失败：" + ack);
        System.out.println("SENT file saved_as=" + ack.optString("saved"));

        // 4) 远端列目录
        JSONObject res = fsList(c, "/");
        JSONArray entries = res.getJSONArray("entries");
        StringBuilder names = new StringBuilder();
        for (int i = 0; i < entries.length(); i++) {
            names.append(entries.getJSONObject(i).getString("name")).append(",");
        }
        System.out.println("FS_LIST path=" + res.optString("path") + " entries=" + names);

        // 5) 远端取文件
        byte[] got = fsGet(c, "/hello.txt");
        if (!"from pc".equals(new String(got, StandardCharsets.UTF_8))) {
            throw new IllegalStateException("fs_get 内容不对");
        }
        System.out.println("FS_GET ok bytes=" + got.length);

        // 6) 断开重连：不再弹确认
        c.close();
        Thread.sleep(150);
        HubConn c2 = HubConn.connect(host, port, id, "华为 Mate 60（测试）", book, (n, s, sid) -> {
            throw new IllegalStateException("已配对不应再询问");
        });
        if (c2.pairedNow) throw new IllegalStateException("重连不应重新配对");
        long t2 = c2.sendText("免确认重连");
        if (!waitAck(c2, t2).optBoolean("ok")) throw new IllegalStateException("重连发文字失败");
        c2.close();
        System.out.println("RECONNECT ok");
        System.out.println("ALL_OK");
    }

    static JSONObject waitAck(HubConn c, long id) throws Exception {
        while (true) {
            HubConn.Incoming inc = c.next();
            if (!inc.isChunk && "ack".equals(inc.ctrl.optString("t")) && inc.ctrl.optLong("id") == id) {
                return inc.ctrl;
            }
        }
    }

    static JSONObject fsList(HubConn c, String path) throws Exception {
        long req = c.nextId();
        JSONObject v = new JSONObject();
        v.put("t", "fs_list");
        v.put("req", req);
        v.put("path", path);
        c.sendCtrl(v);
        while (true) {
            HubConn.Incoming inc = c.next();
            if (!inc.isChunk && inc.ctrl.optLong("req") == req) {
                if ("err".equals(inc.ctrl.optString("t"))) throw new IllegalStateException("远端错误：" + inc.ctrl);
                if ("fs_list_res".equals(inc.ctrl.optString("t"))) return inc.ctrl;
            }
        }
    }

    static byte[] fsGet(HubConn c, String path) throws Exception {
        long req = c.nextId();
        JSONObject v = new JSONObject();
        v.put("t", "fs_get");
        v.put("req", req);
        v.put("path", path);
        c.sendCtrl(v);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        while (true) {
            HubConn.Incoming inc = c.next();
            if (inc.isChunk) {
                if (inc.id != req) continue;
                out.write(inc.data);
                md.update(inc.data);
            } else if ("err".equals(inc.ctrl.optString("t")) && inc.ctrl.optLong("req") == req) {
                throw new IllegalStateException("远端错误：" + inc.ctrl);
            } else if ("file_begin".equals(inc.ctrl.optString("t")) && inc.ctrl.optLong("id") == req) {
                // begin
            } else if ("file_done".equals(inc.ctrl.optString("t")) && inc.ctrl.optLong("id") == req) {
                String sha = Crypto.hex(md.digest());
                if (!sha.equalsIgnoreCase(inc.ctrl.optString("sha256"))) {
                    throw new IllegalStateException("fs_get 校验不一致");
                }
                c.sendAck(req, true, null, null);
                return out.toByteArray();
            }
        }
    }
}