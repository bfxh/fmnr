package dev.fmnr.hub;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.Settings;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * 中转站前台服务：维持一条到已配对电脑的后量子加密连接；负责
 *  · 分享/拖入 → 进中转站 → 实时发到电脑
 *  · 收电脑发来的文字/文件（文件落到「下载/fmnr」）
 *  · 手机浏览电脑共享目录（给 RemoteActivity 用）
 *  · 悬浮中转窗（华为中转站式小窗）
 */
public class HubService extends Service {
    public static final String ACTION_START = "dev.fmnr.hub.START";
    public static final String ACTION_SHARE = "dev.fmnr.hub.SHARE";
    public static final String ACTION_RECONNECT = "dev.fmnr.hub.RECONNECT";
    public static final String ACTION_STATE = "dev.fmnr.hub.STATE";
    public static final String ACTION_STAGE = "dev.fmnr.hub.STAGE";
    public static final String EXTRA_STATE = "state";
    public static final String EXTRA_ONLINE = "online";

    private static final String CHANNEL = "hub";
    private static final int NOTIF_ID = 42;
    private static final int MAX_STAGE = 40;

    public static volatile HubService shared;

    private Prefs prefs;
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile HubConn conn;
    private volatile boolean online;
    private volatile String stateText = "未配对";
    private volatile boolean running;
    private Thread connThread;
    private Thread outThread;
    private HubOverlay overlay;

    private final LinkedBlockingQueue<StageItem> outQueue = new LinkedBlockingQueue<>();
    private final CopyOnWriteArrayList<StageItem> stages = new CopyOnWriteArrayList<>();
    private final ConcurrentHashMap<Long, Pending> pending = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, Rx> rxFiles = new ConcurrentHashMap<>();

    public static final class Pending {
        final CountDownLatch done = new CountDownLatch(1);
        volatile JSONObject ctrl;
        volatile String error;
        volatile File file;
        volatile String fileName;
        Rx rx;

        public JSONObject awaitJson(long ms) throws IOException {
            try {
                if (!done.await(ms, TimeUnit.MILLISECONDS)) throw new IOException("等电脑回应超时");
            } catch (InterruptedException e) {
                throw new IOException("已取消");
            }
            if (error != null) throw new IOException(error);
            return ctrl;
        }

        public File awaitFile(long ms) throws IOException {
            try {
                if (!done.await(ms, TimeUnit.MILLISECONDS)) throw new IOException("等电脑发文件超时");
            } catch (InterruptedException e) {
                throw new IOException("已取消");
            }
            if (error != null) throw new IOException(error);
            return file;
        }
    }

    private static final class Rx {
        String name;
        long size;
        long received;
        int nextSeq;
        boolean finished;
        File tmp;
        FileOutputStream out;
        MessageDigest md;

        void close() {
            try {
                if (out != null) out.close();
            } catch (IOException ignored) {
            }
            out = null;
        }

        void abort() {
            close();
            if (tmp != null) tmp.delete();
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        shared = this;
        prefs = Prefs.get(this);
        DeviceReg.get(this);
        loadStage();
        createChannel();
        startForegroundCompat();
        running = true;
        connThread = new Thread(this::connLoop, "hub-conn");
        connThread.start();
        outThread = new Thread(this::outLoop, "hub-out");
        outThread.start();
        if (prefs.overlayEnabled()) applyOverlay();
    }

    private void createChannel() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm == null) return;
        NotificationChannel ch = new NotificationChannel(CHANNEL, "手机中转站", NotificationManager.IMPORTANCE_LOW);
        ch.setDescription("与电脑保持加密连接，接收/发送文件");
        ch.setShowBadge(false);
        nm.createNotificationChannel(ch);
    }

    private Notification buildNotification() {
        Notification.Builder b = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle("终 · 中转站")
                .setContentText(stateText)
                .setOngoing(true)
                .setOnlyAlertOnce(true);
        Intent open = new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        b.setContentIntent(android.app.PendingIntent.getActivity(this, 0, open,
                android.app.PendingIntent.FLAG_UPDATE_CURRENT | android.app.PendingIntent.FLAG_IMMUTABLE));
        return b.build();
    }

    private void startForegroundCompat() {
        Notification n = buildNotification();
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        } else {
            startForeground(NOTIF_ID, n);
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null) {
            String action = intent.getAction();
            if (ACTION_SHARE.equals(action)) {
                final Intent copy = new Intent(intent);
                new Thread(() -> handleShareIntent(copy), "hub-share").start();
            } else if (ACTION_RECONNECT.equals(action)) {
                new Thread(() -> {
                    HubConn c = conn;
                    if (c != null) c.close();
                }, "hub-reconnect").start();
            } else if (ACTION_START.equals(action)) {
                // 已在运行，仅刷新通知
                updateNotification();
            }
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        running = false;
        online = false;
        HubConn c = conn;
        conn = null;
        if (c != null) c.close();
        if (connThread != null) connThread.interrupt();
        if (outThread != null) outThread.interrupt();
        hideOverlay();
        if (shared == this) shared = null;
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    // ---------- 状态与中转站列表 ----------

    public boolean isOnline() {
        return online;
    }

    public String stateText() {
        return stateText;
    }

    public String peerName() {
        return prefs.peerName();
    }

    public boolean hasPeer() {
        return prefs.hasPeer();
    }

    private void setState(boolean isOnline, String text) {
        online = isOnline;
        stateText = text;
        updateNotification();
        Intent i = new Intent(ACTION_STATE).setPackage(getPackageName());
        i.putExtra(EXTRA_STATE, text);
        i.putExtra(EXTRA_ONLINE, isOnline);
        sendBroadcast(i);
        if (overlay != null) overlay.refresh();
    }

    private void updateNotification() {
        try {
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm != null) nm.notify(NOTIF_ID, buildNotification());
        } catch (Exception ignored) {
        }
    }

    private void loadStage() {
        try {
            JSONArray arr = new JSONArray(prefs.stageJson());
            for (int i = 0; i < arr.length() && i < MAX_STAGE; i++) {
                StageItem s = StageItem.fromJson(arr.getJSONObject(i));
                if (!s.isIncoming() && (s.status == null || s.status.isEmpty())) s.status = "待发";
                stages.add(s);
            }
        } catch (Exception ignored) {
        }
        // 重启后把仍是「待发」的条目自动放回队列：离线也能先放在中转站，等连上电脑再发。
        for (int i = stages.size() - 1; i >= 0; i--) {
            StageItem s = stages.get(i);
            if (!s.isIncoming() && "待发".equals(s.status)) outQueue.offer(s);
        }
    }

    private void persistStage() {
        JSONArray arr = new JSONArray();
        for (StageItem s : stages) arr.put(s.toJson());
        prefs.saveStageJson(arr.toString());
    }

    public List<StageItem> stages() {
        return new ArrayList<>(stages);
    }

    private void addStage(StageItem s) {
        stages.add(0, s);
        while (stages.size() > MAX_STAGE) {
            StageItem old = stages.remove(stages.size() - 1);
            if (StageItem.KIND_FILE_OUT.equals(old.kind) && !old.keep && !"已发".equals(old.status)) {
                new File(old.path).delete();
            }
        }
        persistStage();
        broadcastStage();
    }

    private void broadcastStage() {
        persistStage();
        sendBroadcast(new Intent(ACTION_STAGE).setPackage(getPackageName()));
        if (overlay != null) overlay.refresh();
    }

    private void toast(String msg) {
        main.post(() -> Toast.makeText(this, msg, Toast.LENGTH_SHORT).show());
    }

    public void clearStage() {
        for (StageItem s : stages) {
            if (StageItem.KIND_FILE_OUT.equals(s.kind) && !s.keep) new File(s.path).delete();
        }
        stages.clear();
        broadcastStage();
    }

    /** 把一条待发/失败的文字或文件重新放进发送队列。 */
    public void enqueueItem(StageItem item) {
        if (item == null || item.isIncoming()) return;
        if (StageItem.KIND_FILE_OUT.equals(item.kind) && !new File(item.path).isFile()) {
            item.status = "失败";
            broadcastStage();
            return;
        }
        item.status = "待发";
        broadcastStage();
        outQueue.offer(item);
    }

    public void resendByTime(long time) {
        for (StageItem s : stages) {
            if (s.time == time) {
                enqueueItem(s);
                return;
            }
        }
    }

    public void shareText(String text) {
        if (text == null || text.trim().isEmpty()) return;
        StageItem s = new StageItem();
        s.kind = StageItem.KIND_TEXT_OUT;
        s.text = text;
        s.time = System.currentTimeMillis();
        s.status = "待发";
        addStage(s);
        outQueue.offer(s);
    }

    /** 把 Uri 内容复制进 outbox 并加入中转站；autoSend 为 true 时立刻尝试发到电脑。 */
    public void stageUriAsync(Uri uri, boolean autoSend) {
        new Thread(() -> {
            try {
                HubFiles.OutFile of = HubFiles.copyToOutbox(this, uri);
                StageItem s = new StageItem();
                s.kind = StageItem.KIND_FILE_OUT;
                s.path = of.file.getAbsolutePath();
                s.name = of.name;
                s.size = of.size;
                s.time = System.currentTimeMillis();
                s.status = "待发";
                addStage(s);
                if (autoSend) outQueue.offer(s);
                toast("已加入中转站：" + of.name);
            } catch (Exception e) {
                toast("加入中转站失败：" + e.getMessage());
            }
        }, "hub-stage").start();
    }

    /** 文件管理器里长按「放入中转站」：直接引用原文件、不复制缓存；离线时也能先暂存。 */
    public void stageLocalAsync(File file, boolean autoSend) {
        if (file == null || !file.isFile()) {
            toast("文件不存在，无法放入中转站");
            return;
        }
        StageItem s = new StageItem();
        s.kind = StageItem.KIND_FILE_OUT;
        s.path = file.getAbsolutePath();
        s.name = file.getName();
        s.size = file.length();
        s.time = System.currentTimeMillis();
        s.status = "待发";
        s.keep = true;
        addStage(s);
        if (autoSend) outQueue.offer(s);
        toast("已放入中转站：" + s.name);
    }

    public void dropClipData(ClipData data) {
        if (data == null) return;
        for (int i = 0; i < data.getItemCount(); i++) {
            ClipData.Item item = data.getItemAt(i);
            if (item == null) continue;
            Uri uri = item.getUri();
            if (uri == null && item.getIntent() != null) {
                Intent data1 = item.getIntent();
                uri = data1.getData();
                if (uri == null) {
                    Object stream = data1.getParcelableExtra(Intent.EXTRA_STREAM);
                    if (stream instanceof Uri) uri = (Uri) stream;
                }
            }
            CharSequence text = item.getText();
            if (uri == null && text != null) {
                String t = text.toString().trim();
                if (t.startsWith("content://") || t.startsWith("file://")) {
                    try {
                        uri = Uri.parse(t);
                    } catch (Exception ignored) {
                    }
                }
            }
            if (uri != null) {
                File local = localFileFromUri(uri);
                if (local != null) {
                    stageLocalAsync(local, prefs.autoSend());
                } else {
                    stageUriAsync(uri, prefs.autoSend());
                }
            } else if (text != null) {
                String t = text.toString();
                if (t.startsWith(HubOverlay.RESEND_PREFIX)) {
                    try {
                        resendByTime(Long.parseLong(t.substring(HubOverlay.RESEND_PREFIX.length())));
                    } catch (Exception ignored) {
                    }
                } else if (!t.trim().isEmpty()) {
                    StageItem s = new StageItem();
                    s.kind = StageItem.KIND_TEXT_OUT;
                    s.text = t;
                    s.time = System.currentTimeMillis();
                    s.status = "待发";
                    addStage(s);
                    if (prefs.autoSend()) outQueue.offer(s);
                    toast("已加入中转站");
                }
            } else if (item.getIntent() != null && item.getIntent().getStringExtra(Intent.EXTRA_TEXT) != null) {
                String t = item.getIntent().getStringExtra(Intent.EXTRA_TEXT);
                if (t != null && !t.trim().isEmpty()) {
                    StageItem s = new StageItem();
                    s.kind = StageItem.KIND_TEXT_OUT;
                    s.text = t;
                    s.time = System.currentTimeMillis();
                    s.status = "待发";
                    addStage(s);
                    if (prefs.autoSend()) outQueue.offer(s);
                }
            }
        }
    }

    @SuppressWarnings("deprecation")
    private void handleShareIntent(Intent intent) {
        LinkedHashSet<Uri> uris = new LinkedHashSet<>();
        String text = intent.getStringExtra(Intent.EXTRA_TEXT);
        ClipData clip = intent.getClipData();
        if (clip != null) {
            for (int i = 0; i < clip.getItemCount(); i++) {
                ClipData.Item it = clip.getItemAt(i);
                if (it.getUri() != null) uris.add(it.getUri());
                if (text == null && it.getText() != null) text = it.getText().toString();
            }
        }
        try {
            Object extra = intent.getParcelableExtra(Intent.EXTRA_STREAM);
            if (extra instanceof Uri) {
                uris.add((Uri) extra);
            } else if (extra instanceof ArrayList) {
                for (Object o : (ArrayList<?>) extra) {
                    if (o instanceof Uri) uris.add((Uri) o);
                }
            }
        } catch (Exception ignored) {
        }
        if (text != null && !text.trim().isEmpty() && uris.isEmpty()) {
            final String t = text;
            main.post(() -> shareText(t));
            return;
        }
        if (text != null && !text.trim().isEmpty() && !uris.isEmpty()) {
            final String t = text;
            main.post(() -> shareText(t));
        }
        if (uris.isEmpty()) {
            toast("没有可发送的内容");
            return;
        }
        boolean auto = prefs.autoSend();
        int n = 0;
        for (Uri u : uris) {
            File local = localFileFromUri(u);
            if (local != null) {
                stageLocalAsync(local, auto);
            } else {
                stageUriAsync(u, auto);
            }
            n++;
        }
        toast("已加入中转站：" + n + " 个文件");
    }

    /** 本机文件管理器拖入用的 content://dev.fmnr.hub.files/local?p=...：直接引用原文件，不复制缓存。 */
    private static File localFileFromUri(Uri uri) {
        try {
            if (uri == null || !"dev.fmnr.hub.files".equals(uri.getAuthority())) return null;
            if (uri.getPathSegments() == null || uri.getPathSegments().size() != 1
                    || !"local".equals(uri.getPathSegments().get(0))) return null;
            String p = uri.getQueryParameter("p");
            if (p == null || p.isEmpty()) return null;
            File f = new File(p);
            return f.isFile() ? f : null;
        } catch (Exception e) {
            return null;
        }
    }

    // ---------- 发送队列 ----------

    private boolean waitOnline(long maxMs) {
        long deadline = maxMs > 0 ? System.currentTimeMillis() + maxMs : Long.MAX_VALUE;
        while (running && System.currentTimeMillis() < deadline) {
            if (online && conn != null) return true;
            try {
                Thread.sleep(150);
            } catch (InterruptedException e) {
                return false;
            }
        }
        return false;
    }

    private void outLoop() {
        while (running) {
            StageItem item;
            try {
                item = outQueue.take();
            } catch (InterruptedException e) {
                break;
            }
            if (item.isIncoming()) continue;
            boolean sent = false;
            for (int attempt = 0; attempt < 2 && running && !sent; attempt++) {
                // 未连接时一直等：离线也先留在中转站，连上电脑自动发，不标失败。
                if (!waitOnline(0)) break;
                HubConn c = conn;
                if (c == null) continue;
                try {
                    if (StageItem.KIND_TEXT_OUT.equals(item.kind)) {
                        c.sendText(item.text);
                    } else {
                        File f = new File(item.path);
                        if (!f.isFile()) throw new IOException("文件已不存在");
                        c.sendFile(f, item.name);
                    }
                    sent = true;
                } catch (Exception e) {
                    // 连接可能在发送中断了：等重连后再试一次
                    try {
                        Thread.sleep(400);
                    } catch (InterruptedException ie) {
                        break;
                    }
                }
            }
            if (!running && !sent) {
                item.status = "待发";
                broadcastStage();
                break;
            }
            item.status = sent ? "已发" : "失败";
            if (sent && StageItem.KIND_FILE_OUT.equals(item.kind) && !item.keep) {
                new File(item.path).delete();
            }
            broadcastStage();
        }
    }

    // ---------- 连接循环 ----------

    private void connLoop() {
        while (running) {
            if (!prefs.hasPeer()) {
                setState(false, "未配对电脑");
                sleepQuiet(1000);
                continue;
            }
            String host = prefs.peerHost();
            int port = prefs.peerPort();
            if (host == null || host.isEmpty()) {
                setState(false, "缺少电脑地址");
                sleepQuiet(1500);
                continue;
            }
            setState(false, "正在连接 " + prefs.peerName() + "…");
            HubConn c = null;
            try {
                c = HubConn.connect(host, port, prefs.identity(), prefs.deviceName(), prefs, null);
                if (!running) {
                    c.close();
                    break;
                }
                conn = c;
                setState(true, "已连接 " + prefs.peerName());
                sendDeviceInfo(c);
                try {
                    while (running) {
                        HubConn.Incoming inc = c.next();
                        handleIncoming(c, inc);
                    }
                } catch (Exception e) {
                    failPending("连接已断开");
                    if (running) setState(false, "连接断开，重连中…");
                }
            } catch (Exception e) {
                String msg = e.getMessage();
                if (msg == null) msg = "连接失败";
                if (msg.contains("取消配对") || msg.contains("拒绝")) {
                    setState(false, "电脑未信任此手机，请重新配对");
                } else {
                    setState(false, "未连接（" + msg + "）");
                }
            } finally {
                online = false;
                conn = null;
                if (c != null) c.close();
            }
            sleepQuiet(1500);
        }
    }

    private static void sleepQuiet(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
        }
    }

    private void failPending(String err) {
        for (Long id : new ArrayList<>(pending.keySet())) {
            Pending p = pending.remove(id);
            if (p != null) {
                if (p.rx != null) p.rx.abort();
                p.error = err;
                p.done.countDown();
            }
        }
        for (Long id : new ArrayList<>(rxFiles.keySet())) {
            Rx rx = rxFiles.remove(id);
            if (rx != null) rx.abort();
        }
    }

    // ---------- 加密帧处理 ----------

    private void handleIncoming(HubConn c, HubConn.Incoming inc) {
        if (inc.isChunk) {
            Pending p = pending.get(inc.id);
            if (p != null && p.rx != null) {
                chunkInto(p.rx, inc);
                if (p.rx == null) {
                    // 出错时 chunkInto 会把错误挂到 pending 上
                }
                return;
            }
            Rx rx = rxFiles.get(inc.id);
            if (rx != null) {
                String err = chunkFrame(rx, inc);
                if (err != null) {
                    rxFiles.remove(inc.id);
                    rx.abort();
                    try {
                        c.sendAck(inc.id, false, null, err);
                    } catch (IOException ignored) {
                    }
                }
            }
            return;
        }
        JSONObject v = inc.ctrl;
        String t = v.optString("t");
        long id = v.optLong("id", 0);
        switch (t) {
            case "text": {
                String text = v.optString("text", "");
                try {
                    c.sendAck(id, true, null, null);
                } catch (IOException ignored) {
                }
                StageItem s = new StageItem();
                s.kind = StageItem.KIND_TEXT_IN;
                s.text = text;
                s.time = System.currentTimeMillis();
                s.status = "已收";
                addStage(s);
                main.post(() -> Toast.makeText(this, "电脑发来文字：" + trim(text, 40), Toast.LENGTH_SHORT).show());
                break;
            }
            case "file_begin": {
                long size = v.optLong("size", 0);
                String name = v.optString("name", "file");
                Pending pend = pending.get(id);
                if (pend != null) {
                    try {
                        ensureRemoteRx(pend, name, size);
                    } catch (Exception e) {
                        pending.remove(id);
                        pend.error = "手机建临时文件失败";
                        pend.done.countDown();
                    }
                    break;
                }
                Rx rx = new Rx();
                rx.name = HubFiles.cleanName(name);
                rx.size = size;
                try {
                    File dir = new File(getCacheDir(), "incoming");
                    if (!dir.exists()) dir.mkdirs();
                    rx.tmp = File.createTempFile("in-", ".part", dir);
                    rx.out = new FileOutputStream(rx.tmp);
                    rx.md = MessageDigest.getInstance("SHA-256");
                    rxFiles.put(id, rx);
                } catch (Exception e) {
                    rx.abort();
                    try {
                        c.sendAck(id, false, null, "手机建临时文件失败");
                    } catch (IOException ignored) {
                    }
                }
                break;
            }
            case "file_done": {
                String sha = v.optString("sha256", "");
                Pending p = pending.get(id);
                if (p != null) {
                    finishRemoteFile(c, id, p, sha);
                } else {
                    Rx rx = rxFiles.remove(id);
                    finishIncomingFile(c, id, rx, sha);
                }
                break;
            }
            case "fs_list_res": {
                long req = v.optLong("req", 0);
                Pending p = pending.remove(req);
                if (p != null) {
                    p.ctrl = v;
                    p.done.countDown();
                }
                break;
            }
            case "err": {
                long req = v.optLong("req", 0);
                Pending p = pending.remove(req);
                if (p != null) {
                    p.error = v.optString("msg", "电脑端出错");
                    p.done.countDown();
                }
                break;
            }
            case "ack":
            case "pong":
            default:
                break;
        }
    }

    private static String trim(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max) + "…";
    }

    /** 校验顺序并写块；出错返回错误文本。 */
    private static String chunkFrame(Rx rx, HubConn.Incoming inc) {
        if (rx.out == null || rx.md == null) return "文件状态不对";
        if (inc.seq != rx.nextSeq) return "文件块顺序乱了";
        rx.nextSeq = inc.seq + 1;
        rx.received += inc.data.length;
        if (rx.received > rx.size) return "收到的字节比声明的大";
        try {
            rx.out.write(inc.data);
        } catch (IOException e) {
            return "写文件失败";
        }
        rx.md.update(inc.data);
        if (inc.fin) rx.finished = true;
        return null;
    }

    private void chunkInto(Rx rx, HubConn.Incoming inc) {
        String err = chunkFrame(rx, inc);
        if (err != null) {
            // 找到对应 Pending 并报错
            for (Long k : new ArrayList<>(pending.keySet())) {
                Pending p = pending.get(k);
                if (p != null && p.rx == rx) {
                    pending.remove(k);
                    p.rx = null;
                    rx.abort();
                    p.error = err;
                    p.done.countDown();
                    break;
                }
            }
        }
    }

    private void finishIncomingFile(HubConn c, long id, Rx rx, String sha) {
        if (rx == null) {
            try {
                c.sendAck(id, false, null, "没有接收记录");
            } catch (IOException ignored) {
            }
            return;
        }
        rx.close();
        String err = null;
        if (!rx.finished) err = "文件没传完";
        else if (rx.received != rx.size) err = "文件大小对不上";
        else {
            String actual = Crypto.hex(rx.md.digest());
            if (!actual.equalsIgnoreCase(sha)) err = "文件校验不一致（SHA-256）";
        }
        if (err != null) {
            rx.abort();
            try {
                c.sendAck(id, false, null, err);
            } catch (IOException ignored) {
            }
            toast("接收失败：" + err);
            return;
        }
        String name = rx.name;
        long size = rx.size;
        File tmp = rx.tmp;
        try {
            String uri = HubFiles.saveIncoming(this, name, tmp);
            try {
                c.sendAck(id, true, name, null);
            } catch (IOException ignored) {
            }
            StageItem s = new StageItem();
            s.kind = StageItem.KIND_FILE_IN;
            s.name = name;
            s.path = uri;
            s.size = size;
            s.time = System.currentTimeMillis();
            s.status = "已收";
            addStage(s);
            toast("收到文件：" + name);
        } catch (Exception e) {
            tmp.delete();
            try {
                c.sendAck(id, false, null, "手机保存失败");
            } catch (IOException ignored) {
            }
            toast("保存文件失败：" + e.getMessage());
        }
    }

    private void finishRemoteFile(HubConn c, long id, Pending p, String sha) {
        Rx rx = p.rx;
        p.rx = null;
        pending.remove(id);
        if (rx == null) {
            p.error = "没有接收到文件";
            p.done.countDown();
            return;
        }
        rx.close();
        String err = null;
        if (!rx.finished) err = "文件没传完";
        else if (rx.received != rx.size) err = "文件大小对不上";
        else if (!Crypto.hex(rx.md.digest()).equalsIgnoreCase(sha)) err = "文件校验不一致";
        if (err != null) {
            rx.abort();
            p.error = err;
            p.done.countDown();
            try {
                c.sendAck(id, false, null, err);
            } catch (IOException ignored) {
            }
            return;
        }
        p.file = rx.tmp;
        p.fileName = rx.name;
        try {
            c.sendAck(id, true, rx.name, null);
        } catch (IOException ignored) {
        }
        p.done.countDown();
    }

    // ---------- 远端文件访问（给 RemoteActivity 用） ----------

    public Pending remoteList(String path) throws IOException {
        HubConn c = conn;
        if (c == null || !online) throw new IOException("电脑未连接");
        Pending p = new Pending();
        long req = c.nextId();
        pending.put(req, p);
        try {
            JSONObject v = new JSONObject();
            v.put("t", "fs_list");
            v.put("req", req);
            v.put("path", path);
            c.sendCtrl(v);
        } catch (Exception e) {
            pending.remove(req);
            throw new IOException(e.getMessage() == null ? "发送失败" : e.getMessage());
        }
        return p;
    }

    public Pending remoteGet(String path) throws IOException {
        HubConn c = conn;
        if (c == null || !online) throw new IOException("电脑未连接");
        Pending p = new Pending();
        long req = c.nextId();
        pending.put(req, p);
        try {
            JSONObject v = new JSONObject();
            v.put("t", "fs_get");
            v.put("req", req);
            v.put("path", path);
            c.sendCtrl(v);
        } catch (Exception e) {
            pending.remove(req);
            throw new IOException(e.getMessage() == null ? "发送失败" : e.getMessage());
        }
        return p;
    }

    /** 在 handleIncoming 的 file_begin 分支里为 fs_get 准备临时文件（在 chunk 分支前会被 rxFiles 之外单独处理）。 */
    void ensureRemoteRx(Pending p, String name, long size) throws Exception {
        Rx rx = new Rx();
        rx.name = HubFiles.cleanName(name);
        rx.size = size;
        rx.tmp = HubFiles.uniqueFile(HubFiles.remoteDir(this), rx.name);
        rx.out = new FileOutputStream(rx.tmp);
        rx.md = MessageDigest.getInstance("SHA-256");
        p.rx = rx;
    }

    // ---------- 悬浮中转窗 ----------

    public void applyOverlay() {
        main.post(() -> {
            if (!prefs.overlayEnabled()) {
                hideOverlay();
                return;
            }
            if (Build.VERSION.SDK_INT < 23 || !Settings.canDrawOverlays(this)) {
                hideOverlay();
                return;
            }
            if (overlay == null) {
                overlay = new HubOverlay(this);
                overlay.show();
            } else {
                overlay.refresh();
            }
        });
    }

    public void hideOverlay() {
        if (overlay != null) {
            overlay.hide();
            overlay = null;
        }
    }

    /** 把手机厂商/系统包/外壳适配信息发给电脑端（非个人识别信息，只在已配对加密连接里发送）。 */
    private void sendDeviceInfo(HubConn c) {
        try {
            JSONObject v = new JSONObject();
            v.put("t", "device");
            v.put("info", DeviceReg.get(this).infoJson());
            c.sendCtrl(v);
        } catch (Exception ignored) {
        }
    }

    /** 手机手势事件：只发状态与位置标量，不传画面。线程安全，不阻塞相机线程太久。 */
    public boolean sendGesture(String ev, float x, float y) {
        HubConn c = conn;
        if (c == null || !online) return false;
        try {
            JSONObject v = new JSONObject();
            v.put("t", "gesture");
            v.put("ev", ev);
            v.put("x", Math.max(0f, Math.min(1f, x)));
            v.put("y", Math.max(0f, Math.min(1f, y)));
            c.sendCtrl(v);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    public void setOverlayPref(boolean on) {
        prefs.setOverlayEnabled(on);
        if (on) applyOverlay();
        else {
            main.post(this::hideOverlay);
        }
    }

    public boolean autoSend() {
        return prefs.autoSend();
    }
}