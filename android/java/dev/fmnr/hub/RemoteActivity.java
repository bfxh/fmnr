package dev.fmnr.hub;

import android.app.Activity;
import android.content.ClipData;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.Locale;

/** 手机直接看电脑共享目录（只读）：点文件夹进入，点文件取回到手机并交给系统打开。 */
public class RemoteActivity extends Activity {
    private static final int C_BG = 0xFFFAFAF7;
    private static final int C_CARD = 0xFFFFFFFF;
    private static final int C_STROKE = 0xFFECEAE3;
    private static final int C_TEXT = 0xFF262626;
    private static final int C_SUB = 0xFF8B8983;

    private TextView pathView;
    private TextView statusView;
    private LinearLayout listBox;
    private String currentPath = "/";

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private GradientDrawable bg(int color, float r, int stroke) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(r));
        if (stroke != 0) g.setStroke(Math.max(1, dp(1)), stroke);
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

    private TextView pill(String s) {
        TextView t = text(s, 12, C_TEXT, true);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(12), dp(7), dp(12), dp(7));
        t.setBackground(bg(C_CARD, 18, C_STROKE));
        t.setClickable(true);
        return t;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(C_BG);
        root.setPadding(dp(16), dp(18), dp(16), dp(16));

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView up = pill("← 上级");
        up.setOnClickListener(v -> {
            if ("/".equals(currentPath)) return;
            int cut = currentPath.lastIndexOf('/');
            load(cut <= 0 ? "/" : currentPath.substring(0, cut));
        });
        top.addView(up);
        pathView = text("/", 13, C_TEXT, true);
        pathView.setSingleLine(true);
        pathView.setEllipsize(TextUtils.TruncateAt.START);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        plp.leftMargin = dp(10);
        plp.rightMargin = dp(10);
        top.addView(pathView, plp);
        TextView refresh = pill("刷新");
        refresh.setOnClickListener(v -> load(currentPath));
        top.addView(refresh);
        root.addView(top);

        TextView hint = text("电脑上的共享目录（只读）· 点文件直接取回到手机打开", 10, C_SUB, false);
        hint.setPadding(dp(2), dp(8), 0, dp(6));
        root.addView(hint);

        statusView = text("", 12, C_SUB, false);
        statusView.setPadding(dp(2), dp(2), 0, dp(6));
        root.addView(statusView);

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        listBox = new LinearLayout(this);
        listBox.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(listBox);
        root.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(root);
        load("/");
    }

    private void load(final String path) {
        HubService svc = HubService.shared;
        if (svc == null || !svc.isOnline()) {
            statusView.setText("电脑未连接：请回到「终」主页，确认已配对并连上电脑。");
            listBox.removeAllViews();
            return;
        }
        statusView.setText("正在读取…");
        new Thread(() -> {
            try {
                HubService.Pending p = svc.remoteList(path);
                JSONObject res = p.awaitJson(12000);
                runOnUiThread(() -> {
                    if (isFinishing()) return;
                    currentPath = res.optString("path", path);
                    pathView.setText(currentPath);
                    statusView.setText("");
                    render(res.optJSONArray("entries"));
                });
            } catch (Exception e) {
                String msg = e.getMessage() == null ? "读取失败" : e.getMessage();
                runOnUiThread(() -> {
                    if (isFinishing()) return;
                    statusView.setText("读取失败：" + msg);
                    listBox.removeAllViews();
                });
            }
        }, "hub-remote-list").start();
    }

    private void render(JSONArray entries) {
        listBox.removeAllViews();
        if (entries == null || entries.length() == 0) {
            TextView empty = text("这个文件夹是空的", 12, C_SUB, false);
            empty.setPadding(dp(4), dp(12), 0, 0);
            listBox.addView(empty);
            return;
        }
        for (int i = 0; i < entries.length(); i++) {
            JSONObject e = entries.optJSONObject(i);
            if (e == null) continue;
            final String name = e.optString("name");
            final boolean dir = e.optBoolean("dir", false);
            final long size = e.optLong("size", 0);
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackground(bg(C_CARD, 12, C_STROKE));
            row.setPadding(dp(14), dp(12), dp(14), dp(12));
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.topMargin = dp(8);
            row.setLayoutParams(rlp);

            TextView title = text((dir ? "📁  " : "📄  ") + name, 14, C_TEXT, dir);
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            row.addView(title, tlp);
            TextView meta = text(dir ? "" : HubFiles.fmtSize(size), 11, C_SUB, false);
            row.addView(meta);

            final String child = "/".equals(currentPath) ? "/" + name : currentPath + "/" + name;
            row.setOnClickListener(v -> {
                if (dir) {
                    load(child);
                } else {
                    download(child, name);
                }
            });
            // 长按文件：把远端条目也拖到悬浮窗？远端文件需先取回，保持简单——不提供拖拽。
            listBox.addView(row);
        }
    }

    private void download(final String vpath, final String name) {
        HubService svc = HubService.shared;
        if (svc == null || !svc.isOnline()) {
            statusView.setText("电脑已断开");
            return;
        }
        statusView.setText("正在取回 " + name + "…");
        new Thread(() -> {
            try {
                HubService.Pending p = svc.remoteGet(vpath);
                File f = p.awaitFile(300000);
                String fname = p.fileName == null ? name : p.fileName;
                runOnUiThread(() -> {
                    if (isFinishing()) return;
                    statusView.setText("已取回 " + fname + "，正在打开…");
                    Uri uri = HubFiles.uriForRemote(f);
                    HubFiles.openUri(this, uri, HubConn.guessMime(fname));
                });
            } catch (Exception e) {
                String msg = e.getMessage() == null ? "取回失败" : e.getMessage();
                runOnUiThread(() -> {
                    if (isFinishing()) return;
                    statusView.setText("取回失败：" + msg);
                    Toast.makeText(this, "取回失败：" + msg, Toast.LENGTH_SHORT).show();
                });
            }
        }, "hub-remote-get").start();
    }
}