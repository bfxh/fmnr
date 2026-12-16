package dev.fmnr.hub;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.RippleDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 手机端 iOS 26 风格「液态玻璃」视觉工具：浅色渐变壁纸 + 半透明白玻璃卡片/胶囊/悬浮底栏。
 * 不依赖 RenderEffect 或第三方库，老机器也能保持轻量；电脑端不使用这一套风格。
 */
public final class Glass {
    public static final int TEXT = 0xFF1C1C1E;
    public static final int SUB = 0xFF6E6E73;
    public static final int FAINT = 0xFF9A9AA0;
    public static final int BLUE = 0xFF0A84FF;
    public static final int GREEN = 0xFF30D158;
    public static final int GRAY = 0xFFB8B8BF;
    public static final int RED = 0xFFFF453A;
    public static final int ORANGE = 0xFFFF9F0A;
    public static final int TEAL = 0xFF30B0C7;
    public static final int PURPLE = 0xFFAF52DE;
    public static final int INDIGO = 0xFF5856D6;

    private Glass() {
    }

    public static int dp(Context c, float v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }

    public static TextView tv(Context c, String s, float sp, int color, boolean bold) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return t;
    }

    /** 浅色柔和渐变壁纸：淡蓝 / 淡粉 / 淡绿光斑叠在冷白底上，给玻璃一点可折射的颜色。 */
    public static Drawable wallpaper(Context c) {
        GradientDrawable base = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{0xFFEEF4FF, 0xFFF7F2FA, 0xFFEFF8F4});
        GradientDrawable blue = blob(0x669FCBFF);
        GradientDrawable pink = blob(0x55FFC6DE);
        GradientDrawable mint = blob(0x554FD8C2);
        GradientDrawable warm = blob(0x44FFE0A3);
        int w = c.getResources().getDisplayMetrics().widthPixels;
        int h = c.getResources().getDisplayMetrics().heightPixels;
        LayerDrawable ld = new LayerDrawable(new Drawable[]{
                base, blue, pink, mint, warm
        });
        ld.setLayerInset(1, Math.max(0, w / 12), -h / 3, Math.max(0, w / 2), h / 2);
        ld.setLayerInset(2, w / 2, -h / 4, -w / 5, h / 2);
        ld.setLayerInset(3, -w / 6, h / 2, w / 2, -h / 5);
        ld.setLayerInset(4, w / 3, h / 2, -w / 4, -h / 6);
        return ld;
    }

    private static GradientDrawable blob(int color) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setGradientType(GradientDrawable.RADIAL_GRADIENT);
        g.setGradientRadius(420);
        g.setColors(new int[]{color, Color.TRANSPARENT});
        return g;
    }

    /** 半透明玻璃面板：顶部更亮、底部微透，带 1dp 高光描边。 */
    public static GradientDrawable panel(Context c, float radiusDp) {
        GradientDrawable g = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{0xD9FFFFFF, 0xA8F3F5FA, 0xCCFFFFFF});
        g.setCornerRadius(dp(c, radiusDp));
        g.setStroke(Math.max(1, dp(c, 0.9f)), 0xCCFFFFFF);
        return g;
    }

    /** 底部悬浮导航/搜索栏用的更「厚」一点的玻璃。 */
    public static GradientDrawable chrome(Context c, float radiusDp) {
        GradientDrawable g = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xF2FFFFFF, 0xD9EEF1F7});
        g.setCornerRadius(dp(c, radiusDp));
        g.setStroke(Math.max(1, dp(c, 1f)), 0xE6FFFFFF);
        return g;
    }

    public static GradientDrawable pill(Context c, float radiusDp) {
        GradientDrawable g = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xE6FFFFFF, 0xB8FFFFFF});
        g.setCornerRadius(dp(c, radiusDp));
        g.setStroke(Math.max(1, dp(c, 0.8f)), 0xAAFFFFFF);
        return g;
    }

    public static GradientDrawable selectedPill(Context c, float radiusDp) {
        GradientDrawable g = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{0xE60A84FF, 0xD94A9BFF});
        g.setCornerRadius(dp(c, radiusDp));
        g.setStroke(Math.max(1, dp(c, 0.8f)), 0x66FFFFFF);
        return g;
    }

    public static GradientDrawable circle(Context c, int color) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(color);
        return g;
    }

    /** 点击有轻微水波，不改变玻璃底。 */
    public static Drawable pressable(Drawable normal) {
        return new RippleDrawable(ColorStateList.valueOf(0x1F000000), normal, null);
    }

    public static GradientDrawable badge(Context c, int c1, int c2) {
        GradientDrawable g = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR, new int[]{c1, c2});
        g.setCornerRadius(dp(c, 12));
        return g;
    }

    public static LinearLayout card(Context c) {
        LinearLayout box = new LinearLayout(c);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(panel(c, 24));
        box.setPadding(dp(c, 16), dp(c, 14), dp(c, 16), dp(c, 14));
        box.setElevation(dp(c, 3));
        return box;
    }

    public static LinearLayout row(Context c) {
        LinearLayout r = new LinearLayout(c);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        return r;
    }

    public static LinearLayout.LayoutParams wrap() {
        return new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
    }

    public static LinearLayout.LayoutParams weight(float w) {
        return new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, w);
    }

    public static LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
    }

    }