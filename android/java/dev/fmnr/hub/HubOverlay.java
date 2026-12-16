package dev.fmnr.hub;

import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.DragEvent;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.List;
import java.util.Locale;

/**
 * 华为中转站式悬浮小窗（所有安卓通用）：白色圆气泡「终」，点开是最近中转条目；
 * 可拖动、接收从其他应用拖进来的文件/文字（DragEvent + ClipData），也可从分享菜单加入。
 */
public final class HubOverlay {
    public static final String RESEND_PREFIX = "fmnr-resend:";

    private final HubService svc;
    private final WindowManager wm;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final float density;

    private FrameLayout root;
    private FrameLayout bubble;
    private LinearLayout panel;
    private LinearLayout list;
    private TextView statusView;
    private View dot;
    private View headerDot;

    private WindowManager.LayoutParams lp;
    private int bubbleX;
    private int bubbleY;
    private int screenW;
    private int screenH;
    private boolean expanded;
    private boolean added;

    private static final int C_BG = 0xFFFDFDFB;
    private static final int C_STROKE = 0xFFE7E5DF;
    private static final int C_TEXT = 0xFF2B2B2B;
    private static final int C_SUB = 0xFF8A8882;
    private static final int C_GREEN = 0xFF3FAE7A;
    private static final int C_GRAY = 0xFFC9C7C1;

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            refresh();
        }
    };

    public HubOverlay(HubService svc) {
        this.svc = svc;
        this.wm = (WindowManager) svc.getSystemService(Context.WINDOW_SERVICE);
        this.density = svc.getResources().getDisplayMetrics().density;
        Point p = new Point();
        if (wm != null && wm.getDefaultDisplay() != null) wm.getDefaultDisplay().getRealSize(p);
        screenW = p.x > 0 ? p.x : 1080;
        screenH = p.y > 0 ? p.y : 1920;
        build();
    }

    private int dp(float v) {
        return Math.round(v * density);
    }

    private GradientDrawable roundBg(int color, float radiusDp, int strokeColor) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(radiusDp));
        if (strokeColor != 0) g.setStroke(Math.max(1, dp(1)), strokeColor);
        return g;
    }

    private void build() {
        Context ctx = svc;

        root = new FrameLayout(ctx);

        // 收起状态：白色圆气泡
        bubble = new FrameLayout(ctx);
        bubble.setBackground(roundBg(C_BG, 28, C_STROKE));
        bubble.setElevation(dp(6));
        TextView mark = new TextView(ctx);
        mark.setText("终");
        mark.setTextColor(C_TEXT);
        mark.setTextSize(TypedValue.COMPLEX_UNIT_SP, 19);
        mark.setTypeface(Typeface.DEFAULT_BOLD);
        mark.setGravity(Gravity.CENTER);
        bubble.addView(mark, new FrameLayout.LayoutParams(dp(56), dp(56)));

        dot = new View(ctx);
        dot.setBackground(roundBg(C_GRAY, 4, 0));
        FrameLayout.LayoutParams dlp = new FrameLayout.LayoutParams(dp(9), dp(9));
        dlp.gravity = Gravity.TOP | Gravity.END;
        dlp.topMargin = dp(5);
        dlp.rightMargin = dp(5);
        bubble.addView(dot, dlp);

        root.addView(bubble, new FrameLayout.LayoutParams(dp(56), dp(56)));
        bubble.setOnTouchListener(new BubbleTouch());

        // 展开状态：白色小卡片
        panel = new LinearLayout(ctx);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackground(roundBg(C_BG, 18, C_STROKE));
        panel.setElevation(dp(8));
        panel.setPadding(dp(14), dp(12), dp(14), dp(12));
        panel.setVisibility(View.GONE);

        LinearLayout header = new LinearLayout(ctx);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        headerDot = new View(ctx);
        headerDot.setBackground(roundBg(C_GRAY, 4, 0));
        LinearLayout.LayoutParams hdlp = new LinearLayout.LayoutParams(dp(8), dp(8));
        hdlp.rightMargin = dp(7);
        header.addView(headerDot, hdlp);
        TextView title = new TextView(ctx);
        title.setText("中转站");
        title.setTextColor(C_TEXT);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        header.addView(title);
        statusView = new TextView(ctx);
        statusView.setTextColor(C_SUB);
        statusView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        statusView.setSingleLine(true);
        statusView.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        slp.leftMargin = dp(8);
        header.addView(statusView, slp);
        TextView collapse = new TextView(ctx);
        collapse.setText("收起");
        collapse.setTextColor(C_SUB);
        collapse.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        collapse.setPadding(dp(8), dp(4), 0, dp(4));
        collapse.setOnClickListener(v -> setExpanded(false));
        header.addView(collapse);
        panel.addView(header);

        View divider = new View(ctx);
        divider.setBackgroundColor(0xFFF0EEE9);
        LinearLayout.LayoutParams divlp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1));
        divlp.topMargin = dp(8);
        divlp.bottomMargin = dp(4);
        panel.addView(divider, divlp);

        list = new LinearLayout(ctx);
        list.setOrientation(LinearLayout.VERTICAL);
        panel.addView(list, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        TextView hint = new TextView(ctx);
        hint.setText("把文件拖到这里，或从分享菜单选「终 · 中转站」");
        hint.setTextColor(C_SUB);
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        hint.setPadding(0, dp(6), 0, 0);
        panel.addView(hint);

        FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(dp(288), LinearLayout.LayoutParams.WRAP_CONTENT);
        root.addView(panel, plp);

        root.setOnDragListener((v, event) -> {
            switch (event.getAction()) {
                case DragEvent.ACTION_DRAG_STARTED:
                    return true;
                case DragEvent.ACTION_DRAG_ENTERED:
                    panel.setBackground(roundBg(0xFFFFFFFF, 18, 0xFFBFBDB6));
                    setExpanded(true);
                    return true;
                case DragEvent.ACTION_DRAG_EXITED:
                    panel.setBackground(roundBg(C_BG, 18, C_STROKE));
                    return true;
                case DragEvent.ACTION_DROP:
                    panel.setBackground(roundBg(C_BG, 18, C_STROKE));
                    svc.dropClipData(event.getClipData());
                    return true;
                case DragEvent.ACTION_DRAG_ENDED:
                    panel.setBackground(roundBg(C_BG, 18, C_STROKE));
                    return true;
                default:
                    return true;
            }
        });
    }

    public void show() {
        if (wm == null || added) return;
        bubbleX = Math.max(0, screenW - dp(72));
        bubbleY = dp(190);
        lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                Build.VERSION.SDK_INT >= 26 ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY : WindowManager.LayoutParams.TYPE_PHONE,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.x = bubbleX;
        lp.y = bubbleY;
        try {
            wm.addView(root, lp);
            added = true;
        } catch (Exception e) {
            added = false;
            return;
        }
        IntentFilter f = new IntentFilter();
        f.addAction(HubService.ACTION_STATE);
        f.addAction(HubService.ACTION_STAGE);
        if (Build.VERSION.SDK_INT >= 33) {
            svc.registerReceiver(receiver, f, Context.RECEIVER_NOT_EXPORTED);
        } else {
            svc.registerReceiver(receiver, f);
        }
        refresh();
    }

    public void hide() {
        if (!added) return;
        added = false;
        try {
            svc.unregisterReceiver(receiver);
        } catch (Exception ignored) {
        }
        try {
            if (wm != null) wm.removeView(root);
        } catch (Exception ignored) {
        }
    }

    public void refresh() {
        main.post(() -> {
            if (!added) return;
            boolean online = svc.isOnline();
            int color = online ? C_GREEN : C_GRAY;
            dot.setBackground(roundBg(color, 4, 0));
            headerDot.setBackground(roundBg(color, 4, 0));
            statusView.setText(svc.stateText());
            rebuildList();
        });
    }

    private void rebuildList() {
        if (list == null) return;
        list.removeAllViews();
        List<StageItem> items = svc.stages();
        if (items.isEmpty()) {
            TextView empty = new TextView(svc);
            empty.setText("还没有东西。长按文件拖进这个卡片，或在别的应用里分享过来。");
            empty.setTextColor(C_SUB);
            empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
            empty.setPadding(0, dp(6), 0, dp(4));
            list.addView(empty);
            return;
        }
        int n = Math.min(4, items.size());
        for (int i = 0; i < n; i++) {
            final StageItem s = items.get(i);
            TextView row = new TextView(svc);
            String prefix = s.isFile() ? (s.isIncoming() ? "↓ " : "↑ ") : "“";
            String title = s.title().replace('\n', ' ');
            if (title.length() > 16) title = title.substring(0, 16) + "…";
            if (!s.isFile()) title = title + "”";
            String meta = s.status;
            if (s.isFile() && s.size > 0) meta = HubFiles.fmtSize(s.size) + " · " + s.status;
            row.setText(prefix + title + "   " + meta);
            row.setTextColor(C_TEXT);
            row.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            row.setSingleLine(true);
            row.setEllipsize(TextUtils.TruncateAt.END);
            row.setPadding(0, dp(5), 0, dp(5));
            row.setOnClickListener(v -> {
                if (s.isIncoming() && s.isFile() && !s.path.isEmpty()) {
                    HubFiles.openUri(svc, Uri.parse(s.path), HubConn.guessMime(s.name));
                } else if (!s.isIncoming() && ("待发".equals(s.status) || "失败".equals(s.status))) {
                    svc.enqueueItem(s);
                }
            });
            list.addView(row);
        }
        if (items.size() > 4) {
            TextView more = new TextView(svc);
            more.setText(String.format(Locale.ROOT, "还有 %d 条，打开「终」查看", items.size() - 4));
            more.setTextColor(C_SUB);
            more.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
            more.setPadding(0, dp(3), 0, 0);
            list.addView(more);
        }
    }

    private void setExpanded(boolean want) {
        if (expanded == want || !added || wm == null) return;
        expanded = want;
        bubble.setVisibility(want ? View.GONE : View.VISIBLE);
        panel.setVisibility(want ? View.VISIBLE : View.GONE);
        if (want) {
            int panelW = dp(288);
            int maxX = Math.max(0, screenW - panelW - dp(6));
            lp.x = Math.min(Math.max(0, bubbleX), maxX);
            lp.y = Math.min(Math.max(0, bubbleY - dp(30)), Math.max(0, screenH - dp(260)));
        } else {
            lp.x = bubbleX;
            lp.y = bubbleY;
            root.getWidth();
            bubble.bringToFront();
        }
        try {
            wm.updateViewLayout(root, lp);
        } catch (Exception ignored) {
        }
        if (want) rebuildList();
    }

    private final class BubbleTouch implements View.OnTouchListener {
        private float downRawX, downRawY;
        private int startX, startY;
        private boolean moved;

        @Override
        public boolean onTouch(View v, MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downRawX = e.getRawX();
                    downRawY = e.getRawY();
                    startX = lp.x;
                    startY = lp.y;
                    moved = false;
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    float dx = e.getRawX() - downRawX;
                    float dy = e.getRawY() - downRawY;
                    if (!moved && (Math.abs(dx) > dp(6) || Math.abs(dy) > dp(6))) moved = true;
                    if (moved) {
                        int nx = (int) (startX + dx);
                        int ny = (int) (startY + dy);
                        nx = Math.max(0, Math.min(screenW - dp(56), nx));
                        ny = Math.max(0, Math.min(screenH - dp(56), ny));
                        lp.x = nx;
                        lp.y = ny;
                        bubbleX = nx;
                        bubbleY = ny;
                        try {
                            wm.updateViewLayout(root, lp);
                        } catch (Exception ignored) {
                        }
                    }
                    return true;
                }
                case MotionEvent.ACTION_UP:
                    if (!moved) setExpanded(true);
                    return true;
                default:
                    return false;
            }
        }
    }
}