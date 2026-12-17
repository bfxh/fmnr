package dev.fmnr.hub;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;

/** 手机直接看电脑共享目录（只读）：点文件夹进入，点文件取回到手机并交给系统打开。透明玻璃版。 */
public class RemoteActivity extends Activity implements FlowNotice.Host {
    private TextView pathView;
    private TextView statusView;
    private LinearLayout listBox;
    private String currentPath = "/";
    private FlowSpinner statusSpinner;
    private LinearLayout statusRow;
    private FrameLayout frame;
    private TextView toastView;
    private Runnable toastHide;
    private final Handler main = new Handler(Looper.getMainLooper());

    private int dp(float v) {
        return Glass.dp(this, v);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        applyWindow();
        setContentView(build());
        load("/");
    }

    private void applyWindow() {
        try {
            Window w = getWindow();
            w.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
            w.setStatusBarColor(0xFFDCEBFF);
            w.setNavigationBarColor(0xFFE7E4FF);
            int flags = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            if (Build.VERSION.SDK_INT >= 26) flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            w.getDecorView().setSystemUiVisibility(flags);
        } catch (Exception ignored) {
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        FlowNotice.setHost(this);
    }

    @Override
    protected void onPause() {
        FlowNotice.clearHost(this);
        super.onPause();
    }

    @Override
    public void showNotice(String msg) {
        showToast(msg);
    }

    private TextView pill(String text, boolean accent) {
        TextView t = Glass.tv(this, text, 12, accent ? Color.WHITE : Glass.TEXT, true);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(12), dp(8), dp(12), dp(8));
        t.setBackground(accent ? Glass.accent(this, 18) : Glass.glass(this, 18, 0.34f));
        FlowPress.attach(t, 0.93f);
        return t;
    }

    private TextView circleBtn(String glyph, float sp) {
        TextView t = Glass.tv(this, glyph, sp, Glass.TEXT, true);
        t.setGravity(Gravity.CENTER);
        t.setBackground(Glass.glass(this, 19, 0.34f));
        FlowPress.attach(t, 0.88f);
        return t;
    }

    private View build() {
        frame = new FrameLayout(this);
        frame.addView(new FlowBackgroundView(this), new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(8), dp(16), dp(10));

        LinearLayout top = Glass.row(this);
        TextView back = circleBtn("←", 17);
        back.setOnClickListener(v -> finish());
        top.addView(back, new LinearLayout.LayoutParams(dp(38), dp(38)));

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        clp.leftMargin = dp(12);
        clp.rightMargin = dp(8);
        TextView kicker = Glass.tv(this, "R E M O T E · 只读", 9.5f, Glass.BLUE, true);
        kicker.setLetterSpacing(0.10f);
        col.addView(kicker);
        String peer = "";
        HubService svc = HubService.shared;
        if (svc != null) peer = svc.peerName();
        if (peer == null || peer.isEmpty()) peer = "电脑";
        TextView title = Glass.tv(this, "电脑文件", 22, Glass.TEXT, true);
        col.addView(title);
        TextView sub = Glass.tv(this, peer + " · 点文件取回到手机打开", 10.5f, Glass.SUB, false);
        sub.setPadding(0, dp(1), 0, 0);
        sub.setSingleLine(true);
        sub.setEllipsize(TextUtils.TruncateAt.END);
        col.addView(sub);
        top.addView(col, clp);

        TextView refresh = pill("刷新", false);
        refresh.setOnClickListener(v -> load(currentPath));
        top.addView(refresh);
        root.addView(top, Glass.matchWrap());

        LinearLayout pathBar = Glass.row(this);
        pathBar.setBackground(Glass.glass(this, 20, 0.30f));
        pathBar.setPadding(dp(12), dp(7), dp(7), dp(7));
        LinearLayout.LayoutParams plp = Glass.matchWrap();
        plp.topMargin = dp(12);
        root.addView(pathBar, plp);
        pathView = Glass.tv(this, "/", 12.5f, Glass.TEXT, true);
        pathView.setSingleLine(true);
        pathView.setEllipsize(TextUtils.TruncateAt.START);
        pathBar.addView(pathView, Glass.weight(1f));
        TextView up = Glass.tv(this, "↑ 上一级", 11.5f, Glass.TEXT, true);
        up.setGravity(Gravity.CENTER);
        up.setPadding(dp(10), dp(6), dp(10), dp(6));
        up.setBackground(Glass.glass(this, 15, 0.30f));
        FlowPress.attach(up, 0.9f);
        up.setOnClickListener(v -> {
            if ("/".equals(currentPath)) return;
            int cut = currentPath.lastIndexOf('/');
            load(cut <= 0 ? "/" : currentPath.substring(0, cut));
        });
        pathBar.addView(up);
        root.addView(pathBar, Glass.matchWrap());

        statusRow = Glass.row(this);
        statusRow.setPadding(dp(4), dp(10), dp(4), dp(4));
        statusSpinner = new FlowSpinner(this);
        statusSpinner.setVisibility(View.GONE);
        LinearLayout.LayoutParams splp = new LinearLayout.LayoutParams(dp(16), dp(16));
        splp.rightMargin = dp(7);
        statusRow.addView(statusSpinner, splp);
        statusView = Glass.tv(this, "", 11.5f, Glass.SUB, false);
        statusRow.addView(statusView);
        root.addView(statusRow, Glass.matchWrap());

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        scroll.setClipToPadding(false);
        listBox = new LinearLayout(this);
        listBox.setOrientation(LinearLayout.VERTICAL);
        listBox.setPadding(dp(0), dp(2), dp(0), dp(96));
        scroll.addView(listBox, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        frame.addView(root, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        toastView = Glass.tv(this, "", 13, Glass.TEXT, true);
        toastView.setGravity(Gravity.CENTER);
        toastView.setBackground(Glass.glass(this, 24, 0.62f));
        toastView.setPadding(dp(16), dp(10), dp(16), dp(10));
        toastView.setElevation(dp(14));
        toastView.setVisibility(View.INVISIBLE);
        toastView.setAlpha(0f);
        FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        tlp.topMargin = dp(54);
        tlp.leftMargin = dp(20);
        tlp.rightMargin = dp(20);
        frame.addView(toastView, tlp);
        return frame;
    }

    private void setStatus(String msg, boolean loading) {
        if (statusView == null) return;
        statusView.setText(msg == null ? "" : msg);
        statusView.setTextColor("读取失败".equals(msg) || (msg != null && msg.startsWith("取回失败"))
                ? Glass.RED : Glass.SUB);
        if (statusSpinner != null) {
            if (loading) {
                statusSpinner.setVisibility(View.VISIBLE);
                statusSpinner.start();
            } else {
                statusSpinner.stop();
                statusSpinner.setVisibility(View.GONE);
            }
        }
    }

    private void load(final String path) {
        HubService svc = HubService.shared;
        if (svc == null || !svc.isOnline()) {
            setStatus("电脑未连接：请回到「终」主页，确认已配对并连上电脑。", false);
            listBox.removeAllViews();
            return;
        }
        setStatus("正在读取…", true);
        new Thread(() -> {
            try {
                HubService.Pending p = svc.remoteList(path);
                JSONObject res = p.awaitJson(12000);
                runOnUiThread(() -> {
                    if (isFinishing()) return;
                    currentPath = res.optString("path", path);
                    pathView.setText(currentPath);
                    setStatus("", false);
                    render(res.optJSONArray("entries"));
                });
            } catch (Exception e) {
                String msg = e.getMessage() == null ? "读取失败" : e.getMessage();
                runOnUiThread(() -> {
                    if (isFinishing()) return;
                    setStatus("读取失败：" + msg, false);
                    listBox.removeAllViews();
                });
            }
        }, "hub-remote-list").start();
    }

    private void render(JSONArray entries) {
        listBox.removeAllViews();
        if (entries == null || entries.length() == 0) {
            TextView empty = Glass.tv(this, "这个文件夹是空的", 13, Glass.SUB, false);
            empty.setGravity(Gravity.CENTER);
            empty.setBackground(Glass.glass(this, 24, 0.26f));
            empty.setPadding(dp(22), dp(18), dp(22), dp(18));
            LinearLayout.LayoutParams lp = Glass.matchWrap();
            lp.leftMargin = dp(6);
            lp.rightMargin = dp(6);
            lp.topMargin = dp(8);
            listBox.addView(empty, lp);
            return;
        }
        for (int i = 0; i < entries.length(); i++) {
            JSONObject e = entries.optJSONObject(i);
            if (e == null) continue;
            final String name = e.optString("name");
            final boolean dir = e.optBoolean("dir", false);
            final long size = e.optLong("size", 0);
            final String child = "/".equals(currentPath) ? "/" + name : currentPath + "/" + name;

            LinearLayout row = Glass.row(this);
            row.setBackground(null);
            row.setPadding(dp(8), dp(9), dp(8), dp(9));
            row.setClickable(true);
            FlowPress.attach(row, 0.985f);

            int kind = dir ? Storage.K_FOLDER : Storage.kind(new File(name));
            int[] cs = Storage.colors(kind);
            TextView badge = Glass.tv(this, Storage.glyph(kind), 17, Color.WHITE, true);
            badge.setGravity(Gravity.CENTER);
            badge.setBackground(Glass.badge(this, cs[0], cs[1]));
            row.addView(badge, new LinearLayout.LayoutParams(dp(40), dp(40)));

            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            clp.leftMargin = dp(12);
            TextView title = Glass.tv(this, name, 14.5f, Glass.TEXT, true);
            title.setSingleLine(true);
            title.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            TextView meta = Glass.tv(this, dir ? "文件夹" : (HubFiles.fmtSize(size) + " · 点一下取回并打开"),
                    11, Glass.SUB, false);
            meta.setPadding(0, dp(2), 0, 0);
            col.addView(title);
            col.addView(meta);
            row.addView(col, clp);

            TextView trail = Glass.tv(this, dir ? "›" : "↓", dir ? 21 : 16, dir ? Glass.FAINT : Glass.BLUE, true);
            trail.setGravity(Gravity.CENTER);
            if (!dir) trail.setBackground(Glass.glass(this, 16, 0.30f));
            row.addView(trail, new LinearLayout.LayoutParams(dp(32), dp(32)));

            row.setAlpha(0f);
            row.setTranslationY(dp(10));
            row.animate().alpha(1f).translationY(0f).setStartDelay(Math.min(180, i * 22L))
                    .setDuration(300).setInterpolator(FlowInterpolators.smooth()).start();
            row.setOnClickListener(v -> {
                if (dir) {
                    load(child);
                } else {
                    download(child, name);
                }
            });
            listBox.addView(row, Glass.matchWrap());
        }
    }

    private void download(final String vpath, final String name) {
        HubService svc = HubService.shared;
        if (svc == null || !svc.isOnline()) {
            setStatus("电脑已断开", false);
            return;
        }
        setStatus("正在取回 " + name + "…", true);
        new Thread(() -> {
            try {
                HubService.Pending p = svc.remoteGet(vpath);
                File f = p.awaitFile(300000);
                String fname = p.fileName == null ? name : p.fileName;
                runOnUiThread(() -> {
                    if (isFinishing()) return;
                    setStatus("已取回 " + fname + "，正在打开…", false);
                    Uri uri = HubFiles.uriForRemote(f);
                    HubFiles.openUri(this, uri, HubConn.guessMime(fname));
                });
            } catch (Exception e) {
                String msg = e.getMessage() == null ? "取回失败" : e.getMessage();
                runOnUiThread(() -> {
                    if (isFinishing()) return;
                    setStatus("取回失败：" + msg, false);
                    showToast("取回失败：" + msg);
                });
            }
        }, "hub-remote-get").start();
    }

    private void showToast(String msg) {
        if (toastView == null || msg == null) return;
        if (toastHide != null) main.removeCallbacks(toastHide);
        toastView.animate().cancel();
        toastView.setText(msg);
        toastView.setVisibility(View.VISIBLE);
        toastView.setAlpha(0f);
        toastView.setTranslationY(-dp(14));
        toastView.setScaleX(0.9f);
        toastView.setScaleY(0.9f);
        toastView.animate().alpha(1f).translationY(0f).scaleX(1f).scaleY(1f)
                .setDuration(360).setInterpolator(FlowInterpolators.spring()).start();
        toastHide = () -> {
            if (toastView == null) return;
            toastView.animate().alpha(0f).translationY(-dp(10)).setDuration(190)
                    .setInterpolator(FlowInterpolators.quick())
                    .withEndAction(() -> {
                        if (toastView != null) toastView.setVisibility(View.INVISIBLE);
                    }).start();
        };
        main.postDelayed(toastHide, 2300);
    }
}