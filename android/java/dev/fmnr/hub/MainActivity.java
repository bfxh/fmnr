package dev.fmnr.hub;

import android.Manifest;
import android.app.AlertDialog;
import android.app.ProgressDialog;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.text.InputType;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 「终 · 中转站」主界面：白瓷底、信息按「状态 → 发送 → 中转站 → 设置」排，
 * 主按钮只有一个大动作，其他全部收进一张卡片里。
 */
public class MainActivity extends android.app.Activity {
    private static final int REQ_PICK_FILE = 11;
    private static final int REQ_OVERLAY = 12;

    private static final int C_BG = 0xFFFAFAF7;
    private static final int C_CARD = 0xFFFFFFFF;
    private static final int C_STROKE = 0xFFECEAE3;
    private static final int C_TEXT = 0xFF262626;
    private static final int C_SUB = 0xFF8B8983;
    private static final int C_ACCENT = 0xFF2F6F5E;
    private static final int C_GREEN = 0xFF3FAE7A;
    private static final int C_GRAY = 0xFFC9C7C1;

    private Prefs prefs;

    private View statusDot;
    private TextView statusText;
    private TextView statusSub;
    private TextView btnRemote;
    private TextView btnUnpair;
    private LinearLayout stageList;
    private EditText sendInput;
    private EditText nameInput;
    private Switch swAuto;
    private Switch swOverlay;
    private boolean updatingSwitches;

    private final BroadcastReceiver uiReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            refreshAll();
        }
    };

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private GradientDrawable bg(int color, float radiusDp, int strokeColor) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(radiusDp));
        if (strokeColor != 0) g.setStroke(Math.max(1, dp(1)), strokeColor);
        return g;
    }

    private TextView text(String s, float sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private TextView pill(String s, boolean primary) {
        TextView t = text(s, 13, primary ? Color.WHITE : C_TEXT, true);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(16), dp(9), dp(16), dp(9));
        t.setBackground(bg(primary ? C_ACCENT : C_CARD, 22, primary ? 0 : C_STROKE));
        t.setClickable(true);
        t.setFocusable(true);
        return t;
    }

    private LinearLayout card() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(bg(C_CARD, 16, C_STROKE));
        c.setPadding(dp(16), dp(14), dp(16), dp(14));
        c.setElevation(dp(1));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(12);
        c.setLayoutParams(lp);
        return c;
    }

    private LinearLayout row() {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        return r;
    }

    private LinearLayout.LayoutParams lpW(float weight) {
        return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, weight);
    }

    private LinearLayout.LayoutParams lpWrap() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = Prefs.get(this);
        DeviceReg.get(this);
        setContentView(buildUi());
        startForegroundService(new Intent(this, HubService.class).setAction(HubService.ACTION_START));
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 9);
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        IntentFilter f = new IntentFilter();
        f.addAction(HubService.ACTION_STATE);
        f.addAction(HubService.ACTION_STAGE);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(uiReceiver, f, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(uiReceiver, f);
        }
        refreshAll();
    }

    @Override
    protected void onStop() {
        try {
            unregisterReceiver(uiReceiver);
        } catch (Exception ignored) {
        }
        super.onStop();
    }

    @Override
    protected void onResume() {
        super.onResume();
        updatingSwitches = true;
        if (prefs.overlayEnabled() && !Settings.canDrawOverlays(this)) {
            prefs.setOverlayEnabled(false);
        }
        swOverlay.setChecked(prefs.overlayEnabled());
        swAuto.setChecked(prefs.autoSend());
        swAuto.setOnCheckedChangeListener((b, checked) -> {
            if (!updatingSwitches) prefs.setAutoSend(checked);
        });
        updatingSwitches = false;
        if (HubService.shared != null) HubService.shared.applyOverlay();
        refreshAll();
    }

    // ---------- 界面搭建 ----------

    private View buildUi() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(C_BG);
        scroll.setFillViewport(true);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(18), dp(22), dp(18), dp(36));
        scroll.addView(root);

        // 标题
        LinearLayout head = row();
        TextView logo = text("终", 34, C_TEXT, true);
        head.addView(logo);
        LinearLayout headCol = new LinearLayout(this);
        headCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams hclp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        hclp.leftMargin = dp(12);
        head.addView(headCol, hclp);
        headCol.addView(text("中转站", 16, C_TEXT, true));
        headCol.addView(text("手机 ↔ 电脑 · 局域网后量子加密直传", 11, C_SUB, false));
        root.addView(head);

        // 1) 状态卡
        LinearLayout status = card();
        LinearLayout statusRow = row();
        statusDot = new View(this);
        statusDot.setBackground(bg(C_GRAY, 5, 0));
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dp(10), dp(10));
        dlp.rightMargin = dp(8);
        statusRow.addView(statusDot, dlp);
        statusText = text("未配对电脑", 15, C_TEXT, true);
        statusRow.addView(statusText, lpW(1f));
        status.addView(statusRow);
        statusSub = text("点下面「连接电脑」，配对一次以后自动连", 11, C_SUB, false);
        statusSub.setPadding(0, dp(5), 0, dp(12));
        status.addView(statusSub);

        LinearLayout actions = row();
        TextView btnConnect = pill("连接电脑", true);
        btnConnect.setOnClickListener(v -> beginConnectFlow());
        actions.addView(btnConnect);
        btnRemote = pill("打开电脑文件", false);
        LinearLayout.LayoutParams brlp = lpWrap();
        brlp.leftMargin = dp(10);
        actions.addView(btnRemote, brlp);
        btnRemote.setOnClickListener(v -> {
            if (HubService.shared == null || !HubService.shared.isOnline()) {
                toast("电脑还没连上");
                return;
            }
            startActivity(new Intent(this, RemoteActivity.class));
        });
        TextView btnGesture = pill("手机手势", false);
        LinearLayout.LayoutParams bglp = lpWrap();
        bglp.leftMargin = dp(10);
        actions.addView(btnGesture, bglp);
        btnGesture.setOnClickListener(v -> startActivity(new Intent(this, GestureActivity.class)));
        status.addView(actions);

        btnUnpair = text("取消配对", 11, C_SUB, false);
        btnUnpair.setPadding(0, dp(12), dp(8), 0);
        btnUnpair.setOnClickListener(v -> confirmUnpair());
        status.addView(btnUnpair);
        root.addView(status);

        // 2) 发送卡
        LinearLayout send = card();
        send.addView(text("发到电脑", 12, C_SUB, true));
        LinearLayout sendRow = row();
        LinearLayout.LayoutParams srlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        srlp.topMargin = dp(8);
        sendInput = new EditText(this);
        sendInput.setHint("输入文字，直接发到电脑");
        sendInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        sendInput.setTextColor(C_TEXT);
        sendInput.setHintTextColor(0xFFB5B3AC);
        sendInput.setBackground(bg(0xFFF6F5F1, 12, 0));
        sendInput.setPadding(dp(12), dp(10), dp(12), dp(10));
        sendInput.setMaxLines(4);
        sendRow.addView(sendInput, srlp);
        TextView btnSend = pill("发送", true);
        LinearLayout.LayoutParams bslp = lpWrap();
        bslp.leftMargin = dp(8);
        sendRow.addView(btnSend, bslp);
        btnSend.setOnClickListener(v -> {
            String t = sendInput.getText().toString();
            if (t.trim().isEmpty()) return;
            if (HubService.shared != null) {
                HubService.shared.shareText(t);
                sendInput.setText("");
            }
        });
        send.addView(sendRow);

        LinearLayout pickRow = row();
        LinearLayout.LayoutParams prlp = lpWrap();
        prlp.topMargin = dp(10);
        TextView btnPick = pill("选择文件发送", false);
        pickRow.addView(btnPick, prlp);
        TextView pickHint = text("长按下面的条目可拖到悬浮窗重发", 10, C_SUB, false);
        LinearLayout.LayoutParams phlp = lpWrap();
        phlp.leftMargin = dp(10);
        pickRow.addView(pickHint, phlp);
        send.addView(pickRow);
        btnPick.setOnClickListener(v -> {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            try {
                startActivityForResult(i, REQ_PICK_FILE);
            } catch (Exception e) {
                toast("没有文件选择器");
            }
        });
        root.addView(send);

        // 3) 中转站卡
        LinearLayout stageCard = card();
        LinearLayout stageHead = row();
        stageHead.addView(text("中转站", 12, C_SUB, true), lpW(1f));
        TextView clear = text("清空", 11, C_SUB, false);
        clear.setPadding(dp(8), dp(2), 0, dp(2));
        clear.setOnClickListener(v -> {
            if (HubService.shared != null) HubService.shared.clearStage();
            refreshAll();
        });
        stageHead.addView(clear);
        stageCard.addView(stageHead);
        stageList = new LinearLayout(this);
        stageList.setOrientation(LinearLayout.VERTICAL);
        stageList.setPadding(0, dp(6), 0, 0);
        stageCard.addView(stageList);
        root.addView(stageCard);

        // 4) 设置卡
        LinearLayout settings = card();
        settings.addView(text("设置", 12, C_SUB, true));
        LinearLayout nameRow = row();
        LinearLayout.LayoutParams nrlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        nrlp.topMargin = dp(8);
        nameInput = new EditText(this);
        nameInput.setText(prefs.deviceName());
        nameInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        nameInput.setTextColor(C_TEXT);
        nameInput.setSingleLine(true);
        nameInput.setHint("手机在电脑上显示的名字");
        nameInput.setBackground(bg(0xFFF6F5F1, 12, 0));
        nameInput.setPadding(dp(12), dp(9), dp(12), dp(9));
        nameRow.addView(nameInput, nrlp);
        TextView btnSaveName = pill("改名", false);
        LinearLayout.LayoutParams snlp = lpWrap();
        snlp.leftMargin = dp(8);
        nameRow.addView(btnSaveName, snlp);
        btnSaveName.setOnClickListener(v -> {
            String n = nameInput.getText().toString().trim();
            if (n.isEmpty()) return;
            prefs.setDeviceName(n);
            nameInput.setText(prefs.deviceName());
            toast("设备名已保存");
            if (HubService.shared != null) {
                startService(new Intent(this, HubService.class).setAction(HubService.ACTION_RECONNECT));
            }
        });
        settings.addView(nameRow);

        swAuto = new Switch(this);
        swAuto.setText("分享后立刻发到电脑（关闭则只放进中转站）");
        swAuto.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        swAuto.setTextColor(C_TEXT);
        swAuto.setPadding(0, dp(10), 0, dp(4));
        settings.addView(swAuto);

        swOverlay = new Switch(this);
        swOverlay.setText("悬浮中转窗（像华为中转站，可拖文件进来）");
        swOverlay.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        swOverlay.setTextColor(C_TEXT);
        swOverlay.setPadding(0, dp(4), 0, dp(4));
        swOverlay.setOnCheckedChangeListener((b, checked) -> {
            if (updatingSwitches) return;
            if (checked && !Settings.canDrawOverlays(this)) {
                prefs.setOverlayEnabled(true);
                toast("请允许「显示在其他应用上层」，返回后小窗出现");
                try {
                    startActivityForResult(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:" + getPackageName())), REQ_OVERLAY);
                } catch (Exception e) {
                    toast("无法打开悬浮窗权限页");
                }
            } else {
                prefs.setOverlayEnabled(checked);
                if (HubService.shared != null) HubService.shared.setOverlayPref(checked);
            }
        });
        settings.addView(swOverlay);

        TextView deviceNote = text("本机登记：" + DeviceReg.get(this).summary(),
                10, C_SUB, false);
        deviceNote.setTextIsSelectable(true);
        deviceNote.setPadding(0, dp(10), 0, 0);
        settings.addView(deviceNote);

        TextView footNote = text("配对只需一次：首次连接双方确认同一个 6 位确认码，之后自动连。\n电脑端：运行 zhong →「手机中转站」；本机文件读不到时可在电脑设置里撤销配对。",
                10, C_SUB, false);
        footNote.setLineSpacing(dp(2), 1f);
        footNote.setPadding(0, dp(10), 0, 0);
        settings.addView(footNote);
        root.addView(settings);

        TextView cryptoFoot = text("FMH1 · X25519 + ML-KEM-768 · AES-256-GCM · SHA-256 无损校验", 10, 0xFFB0AEA7, false);
        cryptoFoot.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams cflp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cflp.topMargin = dp(16);
        root.addView(cryptoFoot, cflp);

        return scroll;
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    // ---------- 刷新 ----------

    private void refreshAll() {
        if (statusText == null) return;
        HubService svc = HubService.shared;
        boolean online = svc != null && svc.isOnline();
        String st = svc != null ? svc.stateText()
                : (prefs.hasPeer() ? "未连接" : "未配对电脑");
        statusText.setText(st);
        statusDot.setBackground(bg(online ? C_GREEN : C_GRAY, 5, 0));
        if (prefs.hasPeer()) {
            statusSub.setText("电脑：" + prefs.peerName() + "  ·  手机：" + prefs.deviceName());
        } else {
            statusSub.setText("点「连接电脑」，配对一次以后自动连");
        }
        btnUnpair.setVisibility(prefs.hasPeer() ? View.VISIBLE : View.GONE);
        btnRemote.setEnabled(prefs.hasPeer() && online);
        btnRemote.setAlpha(prefs.hasPeer() && online ? 1f : 0.45f);
        renderStages();
    }

    private void renderStages() {
        if (stageList == null) return;
        stageList.removeAllViews();
        HubService svc = HubService.shared;
        List<StageItem> items = svc != null ? svc.stages() : new ArrayList<>();
        if (items.isEmpty()) {
            TextView empty = text("还没有内容。分享文件/文字到「终 · 中转站」，或用悬浮窗拖进来。", 11, C_SUB, false);
            empty.setPadding(0, dp(6), 0, dp(2));
            stageList.addView(empty);
            return;
        }
        int shown = 0;
        for (final StageItem s : items) {
            if (shown >= 12) break;
            shown++;
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setPadding(dp(12), dp(10), dp(12), dp(10));
            row.setBackground(bg(0xFFF8F7F3, 12, 0));
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.topMargin = dp(6);
            row.setLayoutParams(rlp);

            String title = s.title().replace('\n', ' ');
            if (!s.isFile() && title.length() > 80) title = title.substring(0, 80) + "…";
            TextView t = text(title, 13, C_TEXT, false);
            t.setMaxLines(2);
            t.setEllipsize(TextUtils.TruncateAt.END);
            row.addView(t);

            StringBuilder meta = new StringBuilder();
            if (s.isFile()) meta.append(HubFiles.fmtSize(s.size)).append(" · ");
            meta.append(s.status).append(" · ").append(new SimpleDateFormat("HH:mm", Locale.ROOT).format(new Date(s.time)));
            if (s.isIncoming()) meta.append(" · 来自电脑");
            else if ("待发".equals(s.status) || "失败".equals(s.status)) meta.append(" · 点一下重发");
            TextView m = text(meta.toString(), 10, C_SUB, false);
            m.setPadding(0, dp(3), 0, 0);
            row.addView(m);

            row.setOnClickListener(v -> onStageClick(s));
            row.setOnLongClickListener(v -> {
                ClipData cd = ClipData.newPlainText("fmnr", HubOverlay.RESEND_PREFIX + s.time);
                v.startDragAndDrop(cd, new View.DragShadowBuilder(v), null, 0);
                toast("拖到悬浮的「终」气泡上松手即可发送");
                return true;
            });
            stageList.addView(row);
        }
        if (items.size() > 12) {
            TextView more = text("还有 " + (items.size() - 12) + " 条更早的记录", 10, C_SUB, false);
            more.setPadding(0, dp(6), 0, 0);
            stageList.addView(more);
        }
    }

    private void onStageClick(StageItem s) {
        if (s.isIncoming()) {
            if (s.isFile() && !s.path.isEmpty()) {
                HubFiles.openUri(this, Uri.parse(s.path), HubConn.guessMime(s.name));
            } else if (!s.isFile()) {
                android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("fmnr", s.text));
                toast("已复制电脑发来的文字");
            }
            return;
        }
        if (HubService.shared == null) return;
        if ("待发".equals(s.status) || "失败".equals(s.status)) {
            HubService.shared.enqueueItem(s);
            toast("重新发送");
        } else if ("已发".equals(s.status)) {
            toast("已经发到电脑了");
        }
    }

    // ---------- 连接 / 配对 ----------

    private void beginConnectFlow() {
        ProgressDialog pd = new ProgressDialog(this);
        pd.setMessage("正在找同一 Wi-Fi 下的电脑…");
        pd.setCancelable(false);
        pd.show();
        new Thread(() -> {
            List<HubDiscovery.Found> list = HubDiscovery.discover(this, 1700);
            runOnUiThread(() -> {
                dismissQuiet(pd);
                if (isFinishing()) return;
                showPickDialog(list);
            });
        }, "hub-discover").start();
    }

    private void dismissQuiet(android.app.Dialog d) {
        try {
            if (d != null && d.isShowing()) d.dismiss();
        } catch (Exception ignored) {
        }
    }

    private void showPickDialog(List<HubDiscovery.Found> list) {
        List<String> labels = new ArrayList<>();
        for (HubDiscovery.Found f : list) labels.add(f.name + "  ·  " + f.addr);
        labels.add("手动输入 IP…");
        new AlertDialog.Builder(this)
                .setTitle(list.isEmpty() ? "没找到电脑" : "选择电脑")
                .setItems(labels.toArray(new String[0]), (d, which) -> {
                    if (which == list.size()) {
                        manualIpDialog();
                    } else {
                        HubDiscovery.Found f = list.get(which);
                        pairTo(f.addr, f.port);
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void manualIpDialog() {
        EditText input = new EditText(this);
        input.setHint("例如 192.168.1.5 或 192.168.1.5:47655");
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        input.setSingleLine(true);
        int pad = dp(16);
        LinearLayout box = new LinearLayout(this);
        box.setPadding(pad, dp(8), pad, 0);
        box.addView(input, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        new AlertDialog.Builder(this)
                .setTitle("电脑的 IP 地址")
                .setView(box)
                .setPositiveButton("连接", (d, w) -> {
                    String raw = input.getText().toString().trim();
                    if (raw.isEmpty()) return;
                    String host = raw;
                    int port = HubDiscovery.TCP_PORT;
                    int colon = raw.lastIndexOf(':');
                    if (colon > 0 && raw.indexOf(':') == colon) {
                        host = raw.substring(0, colon).trim();
                        try {
                            port = Integer.parseInt(raw.substring(colon + 1).trim());
                        } catch (Exception ignored) {
                        }
                    }
                    if (!host.isEmpty()) pairTo(host, port);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void pairTo(String host, int port) {
        final String oldHost = prefs.peerHost();
        final int oldPort = prefs.peerPort();
        final boolean hadPeer = prefs.hasPeer();
        final String oldId = prefs.peerId();
        prefs.setTarget(host, port);
        ProgressDialog wait = new ProgressDialog(this);
        wait.setMessage("正在连接 " + host + "…");
        wait.setCancelable(false);
        wait.show();
        new Thread(() -> {
            try {
                HubConn c = HubConn.connect(host, port, prefs.identity(), prefs.deviceName(), prefs, this::askPairBlocking);
                String name = c.serverName;
                boolean pairedNow = c.pairedNow;
                c.close();
                runOnUiThread(() -> {
                    dismissQuiet(wait);
                    toast((pairedNow ? "配对成功：" : "已连接：") + name);
                    refreshAll();
                });
                startService(new Intent(this, HubService.class).setAction(HubService.ACTION_RECONNECT));
            } catch (Exception e) {
                if (hadPeer && oldId.equals(prefs.peerId())) {
                    prefs.setTarget(oldHost, oldPort);
                }
                String msg = e.getMessage() == null ? "连接失败" : e.getMessage();
                runOnUiThread(() -> {
                    dismissQuiet(wait);
                    if (isFinishing()) return;
                    new AlertDialog.Builder(this)
                            .setTitle("连接失败")
                            .setMessage(msg)
                            .setPositiveButton("知道了", null)
                            .show();
                });
            }
        }, "hub-pair").start();
    }

    private boolean askPairBlocking(String name, String sas, String sid) {
        final CountDownLatch latch = new CountDownLatch(1);
        final AtomicBoolean ok = new AtomicBoolean(false);
        runOnUiThread(() -> {
            if (isFinishing()) {
                latch.countDown();
                return;
            }
            AlertDialog d = new AlertDialog.Builder(this)
                    .setTitle("配对电脑")
                    .setMessage("电脑：" + name + "\n\n确认码：" + sas
                            + "\n\n请确认电脑屏幕上显示相同的 6 位数字。\n确认一次后会记住这台电脑，以后自动连接。")
                    .setPositiveButton("一致，配对", (dd, w) -> {
                        ok.set(true);
                        latch.countDown();
                    })
                    .setNegativeButton("取消", (dd, w) -> latch.countDown())
                    .setCancelable(false)
                    .create();
            d.setOnDismissListener(dd -> latch.countDown());
            d.show();
        });
        try {
            latch.await(180, TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
        }
        return ok.get();
    }

    private void confirmUnpair() {
        new AlertDialog.Builder(this)
                .setTitle("取消配对？")
                .setMessage("这台手机会忘记「" + prefs.peerName() + "」。电脑端若仍保留记录，下次连接时电脑会再问一次。")
                .setPositiveButton("取消配对", (d, w) -> {
                    prefs.clearPeer();
                    if (HubService.shared != null) HubService.shared.hideOverlay();
                    startService(new Intent(this, HubService.class).setAction(HubService.ACTION_RECONNECT));
                    refreshAll();
                })
                .setNegativeButton("算了", null)
                .show();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PICK_FILE && resultCode == RESULT_OK && data != null && data.getData() != null) {
            if (HubService.shared != null) {
                HubService.shared.stageUriAsync(data.getData(), true);
            } else {
                startForegroundService(new Intent(this, HubService.class).setAction(HubService.ACTION_START));
                toast("中转站刚启动，请再选一次文件");
            }
        } else if (requestCode == REQ_OVERLAY) {
            if (Settings.canDrawOverlays(this) && prefs.overlayEnabled() && HubService.shared != null) {
                HubService.shared.applyOverlay();
            }
            refreshAll();
        }
    }
}