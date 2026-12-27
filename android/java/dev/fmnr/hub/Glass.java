package dev.fmnr.hub;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.RippleDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 手机端「光流」视觉工具：雾白渐变光场 + 连续玻璃板 + 电光青/靛蓝/紫。
 * 不做一屏一堆卡片；层级来自连续面、发丝分隔与光的方向；电脑端不使用这套风格。
 */
public final class Glass {
    public static final int TEXT = 0xFF0E1116;
    public static final int SUB = 0xFF66707F;
    public static final int FAINT = 0xFF98A2B0;
    public static final int BLUE = 0xFF2F63FF;
    public static final int CYAN = 0xFF00B8D4;
    public static final int VIOLET = 0xFF7B5CFF;
    public static final int GREEN = 0xFF16C784;
    public static final int GRAY = 0xFFB8C0CC;
    public static final int RED = 0xFFFF4D6D;
    public static final int ORANGE = 0xFFFF9F0A;
    public static final int TEAL = 0xFF12B8C9;
    public static final int PURPLE = 0xFF8B5CFF;
    public static final int INDIGO = 0xFF4F55E8;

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

    /** 雾白光场：冷白渐变 + 青/紫/薄荷三个柔光团，给玻璃面可折射的颜色。 */
    public static Drawable wallpaper(Context c) {
        GradientDrawable base = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{0xFFEEF7FF, 0xFFF6F1FF, 0xFFECFBF6});
        GradientDrawable cyan = blob(0x5500C8F0, dp(c, 390));
        GradientDrawable violet = blob(0x44826AFF, dp(c, 360));
        GradientDrawable mint = blob(0x4445E3C6, dp(c, 340));
        GradientDrawable warm = blob(0x33FFB7D5, dp(c, 320));
        int w = Math.max(1, c.getResources().getDisplayMetrics().widthPixels);
        int h = Math.max(1, c.getResources().getDisplayMetrics().heightPixels);
        LayerDrawable ld = new LayerDrawable(new Drawable[]{base, cyan, violet, mint, warm});
        ld.setLayerInset(1, -w / 4, -h / 3, w / 2, h / 2);
        ld.setLayerInset(2, w / 2, -h / 4, -w / 3, h / 2);
        ld.setLayerInset(3, -w / 6, h / 2, w / 2, -h / 5);
        ld.setLayerInset(4, w / 3, h / 2, -w / 4, -h / 6);
        return ld;
    }

    private static GradientDrawable blob(int color, float radiusPx) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setGradientType(GradientDrawable.RADIAL_GRADIENT);
        g.setGradientRadius(Math.max(1f, radiusPx));
        g.setColors(new int[]{color, Color.TRANSPARENT});
        return g;
    }

    /** 连续文件板 / 普通玻璃面。 */
    public static GradientDrawable panel(Context c, float radiusDp) {
        GradientDrawable g = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{0xCEFFFFFF, 0x8CF4F8FF, 0xA8FFFFFF});
        g.setCornerRadius(dp(c, radiusDp));
        g.setStroke(Math.max(1, dp(c, 1f)), 0xE6FFFFFF);
        return g;
    }

    /** 命令胶囊 / 流转条：更厚的玻璃，顶亮底柔。 */
    public static GradientDrawable chrome(Context c, float radiusDp) {
        GradientDrawable g = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xEBFFFFFF, 0xD1E9F0FC});
        g.setCornerRadius(dp(c, radiusDp));
        g.setStroke(Math.max(1, dp(c, 1f)), 0xF2FFFFFF);
        return g;
    }

    public static GradientDrawable pill(Context c, float radiusDp) {
        GradientDrawable g = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xE6FFFFFF, 0xB8F4F8FF});
        g.setCornerRadius(dp(c, radiusDp));
        g.setStroke(Math.max(1, dp(c, 0.9f)), 0xCCFFFFFF);
        return g;
    }

    /** 电光主色：青→蓝→紫。用于主按钮、核心光点和进度。 */
    public static GradientDrawable accent(Context c, float radiusDp) {
        GradientDrawable g = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{0xFF16C4E4, 0xFF4C63FF, 0xFF7B55F5});
        g.setCornerRadius(dp(c, radiusDp));
        g.setStroke(Math.max(1, dp(c, 0.9f)), 0x88FFFFFF);
        return g;
    }

    public static GradientDrawable selectedPill(Context c, float radiusDp) {
        return accent(c, radiusDp);
    }

    /** 光环菜单的玻璃圆光点；active 时更亮、更实。 */
    public static GradientDrawable haloOrb(Context c, boolean active) {
        GradientDrawable g = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                active
                        ? new int[]{0xF28FF2FF, 0xE84D6BFF, 0xE46A4DF0}
                        : new int[]{0x55FFFFFF, 0x1FFFFFFF});
        g.setCornerRadius(dp(c, 80));
        g.setStroke(Math.max(1, dp(c, active ? 2f : 1.2f)), active ? 0xFFFFFFFF : 0x80FFFFFF);
        return g;
    }

    public static GradientDrawable haloCore(Context c, boolean active) {
        GradientDrawable g = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                active
                        ? new int[]{0xFFC4FAFF, 0xFF6E8CFF, 0xFF7A5CFF}
                        : new int[]{0xFFA7F4FF, 0xFF4B6DFF, 0xFF5A46E8});
        g.setCornerRadius(dp(c, 100));
        g.setStroke(Math.max(1, dp(c, 1.5f)), 0xCCFFFFFF);
        return g;
    }

    public static GradientDrawable circle(Context c, int color) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(color);
        return g;
    }

    public static Drawable pressable(Drawable normal) {
        return new RippleDrawable(ColorStateList.valueOf(0x1A0E1116), normal, null);
    }

    public static Drawable pressableAccent(Context c, float radiusDp) {
        return new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), accent(c, radiusDp), null);
    }

    /** 连续文件板里每行的水波：底透明，不把连续面切成卡片。 */
    public static Drawable rowRipple() {
        return new RippleDrawable(ColorStateList.valueOf(0x140E1116), new ColorDrawable(0x00000000), null);
    }

    public static GradientDrawable badge(Context c, int c1, int c2) {
        GradientDrawable g = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR, new int[]{c1, c2});
        g.setCornerRadius(dp(c, 13));
        return g;
    }

    public static GradientDrawable progressFill(Context c) {
        GradientDrawable g = new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0xFF00C8E0, 0xFF4767FF, 0xFF8B5CFF});
        g.setCornerRadius(dp(c, 2));
        return g;
    }

    public static GradientDrawable scrim(Context c) {
        GradientDrawable g = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x14081020, 0x66081020, 0x9E081020});
        return g;
    }

    public static LinearLayout panelCard(Context c) {
        return card(c);
    }

    public static LinearLayout card(Context c) {
        LinearLayout box = new LinearLayout(c);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(panel(c, 22));
        box.setPadding(dp(c, 15), dp(c, 13), dp(c, 15), dp(c, 13));
        box.setElevation(dp(c, 2));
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

    public static void margins(ViewGroup.LayoutParams p, int l, int t, int r, int b) {
        if (p instanceof ViewGroup.MarginLayoutParams) {
            ((ViewGroup.MarginLayoutParams) p).setMargins(l, t, r, b);
        }
    }
}