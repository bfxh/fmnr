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
 * 华为中转站式玻璃悬浮小窗（所有安卓通用）：68dp 圆泡「终 · 拖入」，点开是最近中转条目；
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

    private static final int C_BG = 0xF2FFFFFF;
    private static final int C_STROKE = 0xE6FFFFFF;
    private static final int C_TEXT = Glass.TEXT;
    private static final int C_SUB = Glass.SUB;
    private static final int C_GREEN = Glass.GREEN;
    private static final int C_GRAY = Glass.GRAY;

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

    private GradientDrawable dragBg() {
        GradientDrawable g = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{0x4D0A84FF, 0x330A84FF});
        g.setCornerRadius(dp(18));
        g.setStroke(Math.max(1, dp(1.5f)), 0xFF0A84FF);
        return g;
    }

    private void build() {
        Context ctx = svc;

        root = new FrameLayout(ctx);

        // 收起状态：玻璃圆泡「终」，可直接接收拖入
        bubble = new FrameLayout(ctx);
        bubble.setBackground(Glass.chrome(ctx, 34));
        bubble.setElevation(dp(8));
        LinearLayout bubbleCol = new LinearLayout(ctx);
        bubbleCol.setOrientation(LinearLayout.VERTICAL);
        bubbleCol.setGravity(Gravity.CENTER);
        TextView mark = new TextView(ctx);
        mark.setText("终");
        mark.setTextColor(Glass.TEXT);
        mark.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        mark.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        mark.setGravity(Gravity.CENTER);
        bubbleCol.addView(mark);
        TextView dropHint = new TextView(ctx);
        dropHint.setText("拖入");
        dropHint.setTextColor(Glass.BLUE);
        dropHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 8.5f);
        dropHint.setGravity(Gravity.CENTER);
        bubbleCol.addView(dropHint);
        bubble.addView(bubbleCol, new FrameLayout.LayoutParams(dp(68), dp(68)));

        dot = new View(ctx);
        dot.setBackground(Glass.circle(ctx, Glass.GRAY));
        FrameLayout.LayoutParams dlp = new FrameLayout.LayoutParams(dp(9), dp(9));
        dlp.gravity = Gravity.TOP | Gravity.END;
        dlp.topMargin = dp(7);
        dlp.rightMargin = dp(7);
        bubble.addView(dot, dlp);

        root.addView(bubble, new FrameLayout.LayoutParams(dp(68), dp(68)));
        bubble.setOnTouchListener(new BubbleTouch());

        // 展开状态：玻璃小卡片
        panel = new LinearLayout(ctx);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackground(Glass.chrome(ctx, 24));
        panel.setElevation(dp(10));
        panel.setPadding(dp(14), dp(12), dp(14), dp(12));
        panel.setVisibility(View.GONE);

        LinearLayout header = new LinearLayout(ctx);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        headerDot = new View(ctx);
        headerDot.setBackground(Glass.circle(ctx, Glass.GRAY));
        LinearLayout.LayoutParams hdlp = new LinearLayout.LayoutParams(dp(8), dp(8));
        hdlp.rightMargin = dp(7);
        header.addView(headerDot, hdlp);
        TextView title = new TextView(ctx);
        title.setText("中转站");
        title.setTextColor(Glass.TEXT);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        header.addView(title);
        statusView = new TextView(ctx);
        statusView.setTextColor(Glass.SUB);
        statusView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        statusView.setSingleLine(true);
        statusView.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        slp.leftMargin = dp(8);
        header.addView(statusView, slp);
        TextView collapse = new TextView(ctx);
        collapse.setText("收起");
        collapse.setTextColor(Glass.BLUE);
        collapse.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        collapse.setPadding(dp(8), dp(4), 0, dp(4));
        collapse.setOnClickListener(v -> setExpanded(false));
        header.addView(collapse);
        panel.addView(header);

        View divider = new View(ctx);
        divider.setBackgroundColor(0x1A1C1C1E);
        LinearLayout.LayoutParams divlp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1));
        divlp.topMargin = dp(8);
        divlp.bottomMargin = dp(4);
        panel.addView(divider, divlp);

        list = new LinearLayout(ctx);
        list.setOrientation(LinearLayout.VERTICAL);
        panel.addView(list, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        TextView hint = new TextView(ctx);
        hint.setText("把照片/视频/任意文件拖到这里；没连电脑也先存着，连上自动发。");
        hint.setTextColor(Glass.SUB);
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
                    panel.setBackground(dragBg());
                    bubble.setBackground(dragBg());
                    setExpanded(true);
                    return true;
                case DragEvent.ACTION_DRAG_EXITED:
                    panel.setBackground(Glass.chrome(svc, 24));
                    bubble.setBackground(Glass.chrome(svc, 34));
                    return true;
                case DragEvent.ACTION_DROP:
                    panel.setBackground(Glass.chrome(svc, 24));
                    bubble.setBackground(Glass.chrome(svc, 34));
                    svc.dropClipData(event.getClipData());
                    return true;
                case DragEvent.ACTION_DRAG_ENDED:
                    panel.setBackground(Glass.chrome(svc, 24));
                    bubble.setBackground(Glass.chrome(svc, 34));
                    return true;
                default:
                    return true;
            }
        });
    }

    public void show() {
        if (wm == null || added) return;
        bubbleX = Math.max(0, screenW - dp(84));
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
            dot.setBackground(Glass.circle(svc, color));
            headerDot.setBackground(Glass.circle(svc, color));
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
            empty.setText("还没有东西。把照片/视频/任意文件拖进小窗，或在别的应用里分享过来；没连电脑也会先存着。");
            empty.setTextColor(Glass.SUB);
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
                        nx = Math.max(0, Math.min(screenW - dp(68), nx));
                        ny = Math.max(0, Math.min(screenH - dp(68), ny));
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