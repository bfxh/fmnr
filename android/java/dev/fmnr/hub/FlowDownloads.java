package dev.fmnr.hub;

import android.content.Context;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLDecoder;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 意图条里的多线程下载：粘贴 http(s) 链接即可下载。
 * 先用 Range 探测文件大小；服务器支持时拆 4 条连接并行拉取并写入同一预分配文件，
 * 不支持/分段失败自动回退单线程。进度/速度经主线程回调给流转条与控制台。
 * 每个任务有独立取消上下文：取消会断开连接、清掉 .part，不会影响下一次下载。
 */
public final class FlowDownloads {
    public static final int RUNNING = 0;
    public static final int DONE = 1;
    public static final int FAILED = 2;
    public static final int CANCELED = 3;
    private static final int THREADS = 4;
    private static final int BUF = 128 * 1024;

    public interface Listener {
        void onDownload(State s);
    }

    public static final class State {
        public final String url;
        public final String name;
        public final String host;
        public final String dest;
        public final long total;
        public final long done;
        public final long speed;
        public final int status;
        public final String error;
        public final int threads;

        State(String url, String name, String host, String dest, long total, long done,
              long speed, int status, String error, int threads) {
            this.url = url;
            this.name = name;
            this.host = host;
            this.dest = dest;
            this.total = total;
            this.done = done;
            this.speed = speed;
            this.status = status;
            this.error = error;
            this.threads = threads;
        }

        public int percent() {
            if (total <= 0) return -1;
            long p = done * 100L / total;
            if (p < 0) p = 0;
            if (p > 100) p = 100;
            return (int) p;
        }

        public boolean running() {
            return status == RUNNING;
        }
    }

    private static final class Ctx {
        volatile boolean canceled;
        final List<HttpURLConnection> conns = new ArrayList<>();

        void add(HttpURLConnection c) {
            synchronized (conns) {
                conns.add(c);
            }
        }

        void remove(HttpURLConnection c) {
            synchronized (conns) {
                conns.remove(c);
            }
        }

        void cancel() {
            canceled = true;
            List<HttpURLConnection> copy;
            synchronized (conns) {
                copy = new ArrayList<>(conns);
            }
            for (HttpURLConnection c : copy) {
                try {
                    c.disconnect();
                } catch (Exception ignored) {
                }
            }
        }
    }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static volatile Listener listener;
    private static volatile State current;
    private static volatile Ctx activeCtx;

    private FlowDownloads() {
    }

    public static void setListener(Listener l) {
        listener = l;
        State s = current;
        if (s != null && l != null) {
            MAIN.post(() -> {
                Listener cur = listener;
                if (cur != null) cur.onDownload(s);
            });
        }
    }

    public static State current() {
        return current;
    }

    public static boolean isRunning() {
        State s = current;
        return s != null && s.status == RUNNING;
    }

    /** 取消当前下载；断开当前任务连接，下一次读取立即退出并删除 .part。 */
    public static void cancel() {
        Ctx c = activeCtx;
        if (c != null) c.cancel();
    }

    private static void publish(Ctx ctx, State s) {
        if (ctx != null && activeCtx != ctx) return;
        current = s;
        MAIN.post(() -> {
            Listener l = listener;
            if (l != null) l.onDownload(s);
        });
    }

    private static HttpURLConnection open(String url, Ctx ctx) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setInstanceFollowRedirects(true);
        c.setConnectTimeout(15000);
        c.setReadTimeout(20000);
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android) fmnr-flow/0.4");
        c.setRequestProperty("Accept", "*/*");
        c.setRequestProperty("Accept-Encoding", "identity");
        ctx.add(c);
        return c;
    }

    private static void close(HttpURLConnection c, Ctx ctx) {
        if (c != null) {
            ctx.remove(c);
            try {
                c.disconnect();
            } catch (Exception ignored) {
            }
        }
    }

    /** 开始下载；已有任务在跑时返回 false（不打断当前任务）。 */
    public static boolean start(Context ctx, String rawUrl, Listener l) {
        final String url = rawUrl == null ? "" : rawUrl.trim();
        if (!(url.startsWith("http://") || url.startsWith("https://"))) return false;
        final Ctx runCtx = new Ctx();
        synchronized (FlowDownloads.class) {
            if (isRunning()) return false;
            if (l != null) listener = l;
            activeCtx = runCtx;
        }
        final Context app = ctx.getApplicationContext();
        final String host;
        try {
            Uri u = Uri.parse(url);
            host = u.getHost() == null ? "" : u.getHost();
        } catch (Exception e) {
            return false;
        }
        final String guess = guessName(url);
        publish(runCtx, new State(url, guess, host, "", -1, 0, 0, RUNNING, null, 0));
        Thread t = new Thread(() -> run(app, runCtx, url, guess, host), "flow-download");
        t.setPriority(Thread.NORM_PRIORITY);
        t.start();
        return true;
    }

    private static String guessName(String url) {
        try {
            String path = Uri.parse(url).getLastPathSegment();
            if (path != null && !path.isEmpty()) return path;
        } catch (Exception ignored) {
        }
        return "download-" + System.currentTimeMillis() + ".bin";
    }

    private static String cleanFileName(String name) {
        try {
            // 文件名里的字面 + 要保留；URLDecoder 默认会把 + 变空格，先转义掉
            name = URLDecoder.decode(name.replace("+", "%2B"), "UTF-8");
        } catch (Exception ignored) {
        }
        try {
            String c = HubFiles.cleanName(name);
            if (c != null && !c.trim().isEmpty()) return c.trim();
        } catch (Exception ignored) {
        }
        String c = name.replace('/', '_').replace('\\', '_').replace(':', '_').trim();
        return c.isEmpty() ? "download.bin" : c;
    }

    private static String dispositionName(String cd) {
        if (cd == null) return null;
        try {
            int star = cd.toLowerCase(Locale.ROOT).indexOf("filename*=");
            if (star >= 0) {
                String rest = cd.substring(star + 10);
                int semi = rest.indexOf(';');
                if (semi >= 0) rest = rest.substring(0, semi);
                rest = rest.trim();
                int q = rest.indexOf("''");
                if (q >= 0) rest = rest.substring(q + 2);
                return rest;
            }
            int i = cd.toLowerCase(Locale.ROOT).indexOf("filename=");
            if (i >= 0) {
                String rest = cd.substring(i + 9).trim();
                int semi = rest.indexOf(';');
                if (semi >= 0) rest = rest.substring(0, semi);
                if (rest.startsWith("\"") && rest.endsWith("\"") && rest.length() > 1) {
                    rest = rest.substring(1, rest.length() - 1);
                }
                return rest;
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private static long parseTotalFromContentRange(String cr) {
        if (cr == null) return -1;
        int slash = cr.lastIndexOf('/');
        if (slash < 0) return -1;
        try {
            return Long.parseLong(cr.substring(slash + 1).trim());
        } catch (Exception e) {
            return -1;
        }
    }

    private static void run(Context app, Ctx ctx, String url, String guess, String host) {
        File temp = null;
        long total = -1;
        int threads = 1;
        AtomicLong done = new AtomicLong();
        try {
            if (ctx.canceled) {
                publish(ctx, new State(url, guess, host, "", -1, 0, 0, CANCELED, "已取消", 0));
                return;
            }
            // 1) Range 探测
            boolean rangeOk = false;
            String name = guess;
            HttpURLConnection probe = open(url, ctx);
            try {
                probe.setRequestProperty("Range", "bytes=0-0");
                int code = probe.getResponseCode();
                String cd = probe.getHeaderField("Content-Disposition");
                String dispName = dispositionName(cd);
                if (dispName != null && !dispName.isEmpty()) name = dispName;
                if (code == 206) {
                    rangeOk = true;
                    total = parseTotalFromContentRange(probe.getHeaderField("Content-Range"));
                } else if (code == 200) {
                    rangeOk = false;
                    total = probe.getContentLengthLong();
                } else if (code == 416) {
                    // 空文件或服务器不支持 0-0 探测：交给单线程 GET 定论
                    rangeOk = false;
                } else if (code >= 400) {
                    throw new IOException("服务器返回 HTTP " + code);
                } else {
                    rangeOk = false;
                }
            } finally {
                close(probe, ctx);
            }
            if (ctx.canceled) {
                publish(ctx, new State(url, name, host, "", total, 0, 0, CANCELED, "已取消", 0));
                return;
            }

            // 2) 目标位置
            File dir = new File(Environment.getExternalStorageDirectory(),
                    Environment.DIRECTORY_DOWNLOADS + "/终下载");
            if (!dir.exists() && !dir.mkdirs()) {
                File ext = app.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
                if (ext == null) ext = new File(app.getFilesDir(), "downloads");
                dir = new File(ext, "终下载");
                if (!dir.exists() && !dir.mkdirs()) {
                    throw new IOException("建不了下载目录（请先允许访问手机文件）");
                }
            }
            if (!dir.canWrite()) {
                throw new IOException("下载目录不可写（请先允许访问手机文件）");
            }
            name = cleanFileName(name);
            final File dest = Storage.uniqueName(dir, name);
            temp = new File(dest.getAbsolutePath() + ".part");
            final File tempFile = temp;
            final String finalName = dest.getName();
            threads = (rangeOk && total >= 512 * 1024) ? THREADS : 1;
            final long totalFinal = total;
            final int threadsFinal = threads;
            final boolean useRange = rangeOk && total > 0 && threads > 1;

            publish(ctx, new State(url, finalName, host, dest.getAbsolutePath(), totalFinal, 0, 0,
                    RUNNING, null, threadsFinal));

            // 3) 传输线程；当前线程只负责报进度/速度
            final AtomicReference<Throwable> error = new AtomicReference<>();
            Thread transfer = new Thread(() -> {
                try {
                    if (useRange) {
                        try {
                            downloadRanges(ctx, url, tempFile, totalFinal, threadsFinal, done);
                        } catch (Throwable ranged) {
                            if (ctx.canceled) throw ranged;
                            // 有的服务器探测支持 Range、真正分段时却反悔：清掉残片退回单线程
                            //noinspection ResultOfMethodCallIgnored
                            tempFile.delete();
                            done.set(0);
                            downloadSingle(ctx, url, tempFile, totalFinal, done);
                        }
                    } else {
                        downloadSingle(ctx, url, tempFile, totalFinal, done);
                    }
                } catch (Throwable e) {
                    error.set(e);
                }
            }, "flow-dl-worker");
            transfer.start();

            long lastDone = 0;
            long lastTime = System.currentTimeMillis();
            while (transfer.isAlive()) {
                try {
                    transfer.join(260);
                } catch (InterruptedException ignored) {
                }
                if (ctx.canceled) break;
                long now = System.currentTimeMillis();
                long cur = done.get();
                long dt = Math.max(1, now - lastTime);
                long speed = Math.max(0, (cur - lastDone) * 1000L / dt);
                publish(ctx, new State(url, finalName, host, dest.getAbsolutePath(), totalFinal,
                        cur, speed, RUNNING, null, threadsFinal));
                lastDone = cur;
                lastTime = now;
            }
            if (ctx.canceled) {
                ctx.cancel();
                try {
                    transfer.join(1500);
                } catch (InterruptedException ignored) {
                }
                //noinspection ResultOfMethodCallIgnored
                tempFile.delete();
                publish(ctx, new State(url, finalName, host, "", totalFinal, done.get(), 0,
                        CANCELED, "已取消", threadsFinal));
                return;
            }
            transfer.join();
            Throwable err = error.get();
            if (err != null) {
                String msg = err.getMessage();
                if (msg == null || msg.isEmpty()) msg = err.getClass().getSimpleName();
                throw new IOException(msg);
            }
            long got = done.get();
            if (totalFinal > 0 && got < totalFinal) {
                throw new IOException("只下载到 " + got + " / " + totalFinal + " 字节");
            }
            if (!tempFile.exists() || !tempFile.renameTo(dest)) {
                throw new IOException("写不了目标文件");
            }
            try {
                MediaScannerConnection.scanFile(app, new String[]{dest.getAbsolutePath()}, null, null);
            } catch (Exception ignored) {
            }
            long finalTotal = totalFinal > 0 ? totalFinal : got;
            publish(ctx, new State(url, finalName, host, dest.getAbsolutePath(), finalTotal,
                    got, 0, DONE, null, threadsFinal));
        } catch (Throwable e) {
            if (temp != null) {
                //noinspection ResultOfMethodCallIgnored
                temp.delete();
            }
            if (ctx.canceled) {
                publish(ctx, new State(url, guess, host, "", total, done.get(), 0, CANCELED, "已取消", threads));
                return;
            }
            String msg = e.getMessage();
            if (msg == null || msg.isEmpty()) msg = e.getClass().getSimpleName();
            publish(ctx, new State(url, guess, host, "", total, done.get(), 0, FAILED, msg, threads));
        }
    }

    private static void downloadSingle(Ctx ctx, String url, File temp, long total,
                                       AtomicLong done) throws Exception {
        HttpURLConnection c = open(url, ctx);
        try {
            int code = c.getResponseCode();
            if (code >= 400) throw new IOException("HTTP " + code);
            byte[] buf = new byte[BUF];
            try (InputStream in = c.getInputStream(); FileOutputStream out = new FileOutputStream(temp)) {
                int r;
                while ((r = in.read(buf)) >= 0) {
                    if (ctx.canceled) throw new IOException("已取消");
                    out.write(buf, 0, r);
                    done.addAndGet(r);
                }
                out.flush();
            }
        } finally {
            close(c, ctx);
        }
    }

    private static void downloadRanges(Ctx ctx, String url, File temp, long total, int threads,
                                       AtomicLong done) throws Exception {
        RandomAccessFile raf = new RandomAccessFile(temp, "rw");
        raf.setLength(total);
        raf.close();
        long chunk = (total + threads - 1) / threads;
        final AtomicReference<Throwable> fail = new AtomicReference<>();
        List<Thread> workers = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            final long start = i * chunk;
            final long end = Math.min(total - 1, start + chunk - 1);
            if (start > end) continue;
            Thread w = new Thread(() -> {
                HttpURLConnection c = null;
                try {
                    c = open(url, ctx);
                    c.setRequestProperty("Range", "bytes=" + start + "-" + end);
                    int code = c.getResponseCode();
                    if (code != 206) throw new IOException("分段下载不支持 Range（HTTP " + code + "）");
                    byte[] buf = new byte[BUF];
                    long pos = start;
                    try (InputStream in = c.getInputStream();
                         RandomAccessFile out = new RandomAccessFile(temp, "rw")) {
                        out.seek(start);
                        int r;
                        while ((r = in.read(buf)) >= 0) {
                            if (ctx.canceled || fail.get() != null) throw new IOException("中止");
                            out.write(buf, 0, r);
                            pos += r;
                            done.addAndGet(r);
                        }
                    }
                    if (pos != end + 1) {
                        throw new IOException("分段不完整：期望 " + (end - start + 1) + "，拿到 " + (pos - start));
                    }
                } catch (Throwable e) {
                    if (!ctx.canceled) fail.compareAndSet(null, e);
                } finally {
                    close(c, ctx);
                }
            }, "flow-dl-" + i);
            workers.add(w);
            w.start();
        }
        for (Thread w : workers) {
            try {
                w.join();
            } catch (InterruptedException ignored) {
            }
        }
        if (ctx.canceled) throw new IOException("已取消");
        Throwable t = fail.get();
        if (t != null) {
            throw new IOException(t.getMessage() == null ? "分段下载失败" : t.getMessage());
        }
    }
}