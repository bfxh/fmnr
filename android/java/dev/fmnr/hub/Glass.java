package dev.fmnr.hub;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 手机端「光流」v0.5 视觉工具：真正半透明的 Liquid Glass 材质 + 动态极光光场。
 * 不再使用 Material 水波纹、实心白板或系统控件；电脑端不使用这套风格。
 */
public final class Glass {
    public static final int TEXT = 0xFF0B1220;
    public static final int SUB = 0xAD0B1220;
    public static final int FAINT = 0x6B0B1220;
    public static final int BLUE = 0xFF0A84FF;
    public static final int CYAN = 0xFF32ADE6;
    public static final int VIOLET = 0xFF7C5CFF;
    public static final int GREEN = 0xFF34C759;
    public static final int GRAY = 0xFFB4BCC8;
    public static final int RED = 0xFFFF3B30;
    public static final int ORANGE = 0xFFFF9500;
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

    /** 供系统弹窗/悬浮窗兜底使用的静态渐变光场；主页面与子页面用 FlowBackgroundView 动态版。 */
    public static Drawable wallpaper(Context c) {
        GradientDrawable base = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{0xFFBFE3FF, 0xFFE3D3FF, 0xFFCFF7ED, 0xFFFFE2F0});
        int w = Math.max(1, c.getResources().getDisplayMetrics().widthPixels);
        int h = Math.max(1, c.getResources().getDisplayMetrics().heightPixels);
        LayerDrawable ld = new LayerDrawable(new Drawable[]{
                base,
                blob(0x66198CFF, dp(c, 320)),
                blob(0x668E5CFF, dp(c, 300)),
                blob(0x6618D8CC, dp(c, 280)),
                blob(0x55FF8FC2, dp(c, 260))
        });
        ld.setLayerInset(1, -w / 3, -h / 4, w / 2, h / 2);
        ld.setLayerInset(2, w / 2, -h / 5, -w / 3, h / 2);
        ld.setLayerInset(3, -w / 5, h / 2, w / 2, -h / 4);
        ld.setLayerInset(4, w / 3, h / 2, -w / 4, -h / 5);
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

    private static int alphaOf(float a) {
        return Math.max(0, Math.min(255, Math.round(a * 255f)));
    }

    /**
     * 核心玻璃：alpha 是顶部白色浓度（0.2~0.62），底部更清透。
     * 后面的极光/内容会真实透出来，再叠一圈白色高光边与顶部反射。
     */
    public static Drawable glass(Context c, float radiusDp, float alpha) {
        int aTop = alphaOf(alpha);
        int aBot = alphaOf(alpha * 0.58f);
        int top = (aTop << 24) | 0x00FFFFFF;
        int bottom = (aBot << 24) | 0x00F2F7FF;
        int aStroke = alphaOf(Math.min(0.92f, alpha + 0.30f));
        int stroke = (aStroke << 24) | 0x00FFFFFF;
        return new LiquidGlassDrawable(dp(c, radiusDp), top, bottom, stroke,
                Math.max(1f, dp(c, 0.9f)), 64);
    }

    /** 内容区里最轻的一层玻璃。 */
    public static Drawable glassSoft(Context c, float radiusDp) {
        return glass(c, radiusDp, 0.24f);
    }

    /** 浮在内容上方的独立控制层（命令条、流转条、控制台）。 */
    public static Drawable chrome(Context c, float radiusDp) {
        return glass(c, radiusDp, 0.58f);
    }

    /** 连续文件板 / 普通玻璃面。 */
    public static Drawable panel(Context c, float radiusDp) {
        return glass(c, radiusDp, 0.36f);
    }

    public static Drawable pill(Context c, float radiusDp) {
        return glass(c, radiusDp, 0.44f);
    }

    /** 按下的行高光：只显示一层很淡的玻璃，不把整列切成卡片。 */
    public static Drawable pressedRow(Context c) {
        return glass(c, 20, 0.30f);
    }

    /** 主色玻璃按钮：iOS 蓝→靛蓝，仍然保留玻璃高光。 */
    public static Drawable accent(Context c, float radiusDp) {
        return new LiquidGlassDrawable(dp(c, radiusDp),
                0xF20A84FF, 0xE65E5CE6, 0x99FFFFFF,
                Math.max(1f, dp(c, 0.9f)), 86);
    }

    /** 轻染色玻璃（红/绿/橙等状态动作）。 */
    public static Drawable tinted(Context c, float radiusDp, int color, float alpha) {
        int r = Color.red(color), g = Color.green(color), b = Color.blue(color);
        int aTop = alphaOf(alpha);
        int aBot = alphaOf(alpha * 0.62f);
        int top = (aTop << 24) | (r << 16) | (g << 8) | b;
        int bot = (aBot << 24) | ((r * 3 / 4) << 16) | ((g * 3 / 4) << 8) | (b * 3 / 4);
        int stroke = (alphaOf(0.72f) << 24) | 0x00FFFFFF;
        return new LiquidGlassDrawable(dp(c, radiusDp), top, bot, stroke,
                Math.max(1f, dp(c, 0.9f)), 70);
    }

    public static Drawable selectedPill(Context c, float radiusDp) {
        return accent(c, radiusDp);
    }

    /** 光环菜单的玻璃圆光点；active 时更亮、更实。 */
    public static Drawable haloOrb(Context c, boolean active) {
        return new LiquidGlassDrawable(dp(c, 80),
                active ? 0xF2EAF4FF : 0x66FFFFFF,
                active ? 0xE64D6BFF : 0x24FFFFFF,
                active ? 0xFFFFFFFF : 0xA6FFFFFF,
                Math.max(1f, dp(c, active ? 2f : 1.2f)), active ? 110 : 40);
    }

    public static Drawable haloCore(Context c, boolean active) {
        return new LiquidGlassDrawable(dp(c, 100),
                active ? 0xFFCFF8FF : 0xFF9FEFFF,
                active ? 0xFF4B6DFF : 0xFF4B5FE8,
                0xE6FFFFFF, Math.max(1f, dp(c, 1.5f)), 95);
    }

    public static Drawable circle(Context c, int color) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(color);
        return g;
    }

    /** 不再生成 RippleDrawable；按压反馈统一用 FlowPress 弹簧缩放。 */
    public static Drawable pressable(Drawable normal) {
        return normal;
    }

    public static Drawable pressableAccent(Context c, float radiusDp) {
        return accent(c, radiusDp);
    }

    /** 行水波已移除；按下反馈由 FlowPress 的弹簧与 pressedRow 高光负责。 */
    public static Drawable rowRipple() {
        return new ColorDrawable(0x00000000);
    }

    public static Drawable badge(Context c, int c1, int c2) {
        GradientDrawable g = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR, new int[]{c1, c2});
        g.setCornerRadius(dp(c, 13));
        g.setStroke(Math.max(1, dp(c, 0.8f)), 0x66FFFFFF);
        return g;
    }

    public static Drawable progressFill(Context c) {
        GradientDrawable g = new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0xFF32D6F5, 0xFF0A84FF, 0xFF7C5CFF});
        g.setCornerRadius(dp(c, 2));
        return g;
    }

    public static Drawable scrim(Context c) {
        GradientDrawable g = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x33081020, 0x8C081020, 0xC2081020});
        return g;
    }

    public static LinearLayout panelCard(Context c) {
        LinearLayout box = new LinearLayout(c);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(glass(c, 22, 0.28f));
        box.setPadding(dp(c, 15), dp(c, 13), dp(c, 15), dp(c, 13));
        return box;
    }

    public static LinearLayout card(Context c) {
        return panelCard(c);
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