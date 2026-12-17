package dev.fmnr.hub;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

/** 自绘 iOS 风格开关：半透明玻璃轨道 + 白色圆钮 + 弹簧位移，完全不用安卓 Switch。 */
public class FlowSwitch extends View {
    public interface OnCheckedChangeListener {
        void onCheckedChanged(FlowSwitch sw, boolean checked);
    }

    private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint knobPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint knobHi = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private boolean checked = false;
    private float animT = 0f;
    private ValueAnimator animator;
    private OnCheckedChangeListener listener;
    private final float dp;

    public FlowSwitch(Context c) {
        super(c);
        dp = c.getResources().getDisplayMetrics().density;
        setClickable(true);
        setFocusable(true);
        setLayerType(LAYER_TYPE_SOFTWARE, null);
        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setStrokeWidth(Math.max(1f, dp));
        knobPaint.setColor(Color.WHITE);
        knobPaint.setShadowLayer(dp * 2.2f, 0f, dp * 1.4f, 0x40000000);
        knobHi.setShader(new LinearGradient(0, 0, 0, 1, 0xCCFFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP));
        setOnClickListener(v -> {
            if (!isEnabled()) return;
            toggle(true);
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        });
    }

    public void setOnCheckedChangeListener(OnCheckedChangeListener l) {
        listener = l;
    }

    public boolean isChecked() {
        return checked;
    }

    public void setChecked(boolean v) {
        setChecked(v, false);
    }

    public void setChecked(boolean v, boolean animate) {
        if (checked == v && !animate) {
            animT = v ? 1f : 0f;
            invalidate();
            return;
        }
        checked = v;
        float target = v ? 1f : 0f;
        if (animator != null) animator.cancel();
        if (!animate) {
            animT = target;
            invalidate();
            return;
        }
        animator = ValueAnimator.ofFloat(animT, target);
        animator.setDuration(330);
        animator.setInterpolator(FlowInterpolators.spring());
        animator.addUpdateListener(a -> {
            animT = Math.max(0f, Math.min(1f, (float) a.getAnimatedValue()));
            invalidate();
        });
        animator.start();
    }

    private void toggle(boolean animate) {
        checked = !checked;
        setChecked(checked, animate);
        if (listener != null) listener.onCheckedChanged(this, checked);
        sendAccessibilityEvent(AccessibilityEvent.TYPE_VIEW_CLICKED);
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int dw = Math.round(54 * dp);
        int dh = Math.round(34 * dp);
        setMeasuredDimension(resolveSize(dw, widthMeasureSpec), resolveSize(dh, heightMeasureSpec));
    }

    private int lerpColor(int a, int b, float t) {
        float u = Math.max(0f, Math.min(1f, t));
        int aa = (int) (Color.alpha(a) + (Color.alpha(b) - Color.alpha(a)) * u);
        int ar = (int) (Color.red(a) + (Color.red(b) - Color.red(a)) * u);
        int ag = (int) (Color.green(a) + (Color.green(b) - Color.green(a)) * u);
        int ab = (int) (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * u);
        return Color.argb(aa, ar, ag, ab);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float w = getWidth();
        float h = getHeight();
        if (w <= 0 || h <= 0) return;
        float pad = dp * 1.5f;
        float trackH = h - pad * 2f;
        float top = (h - trackH) / 2f;
        float radius = trackH / 2f;
        rect.set(0f, top, w, top + trackH);

        int offColor = 0x52101828;
        int onColor = 0xF234C759;
        trackPaint.setShader(null);
        trackPaint.setColor(lerpColor(offColor, onColor, animT));
        canvas.drawRoundRect(rect, radius, radius, trackPaint);

        int alpha = (int) (0x99 + (0xCC - 0x99) * animT);
        strokePaint.setColor(Color.argb(alpha, 0xFF, 0xFF, 0xFF));
        canvas.drawRoundRect(rect, radius, radius, strokePaint);

        float knobD = trackH - dp * 3f;
        float knobR = knobD / 2f;
        float minX = pad + dp * 1.2f + knobR;
        float maxX = w - pad - dp * 1.2f - knobR;
        float cx = minX + (maxX - minX) * animT;
        float cy = h / 2f;
        canvas.drawCircle(cx, cy, knobR, knobPaint);
        knobHi.setShader(new LinearGradient(0, cy - knobR, 0, cy + knobR,
                0xE6FFFFFF, 0xB8F4F8FF, Shader.TileMode.CLAMP));
        canvas.drawCircle(cx, cy, knobR * 0.92f, knobHi);
        Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
        ring.setStyle(Paint.Style.STROKE);
        ring.setStrokeWidth(Math.max(1f, dp * 0.7f));
        ring.setColor(0x33000000);
        canvas.drawCircle(cx, cy, knobR, ring);
    }

    @Override
    public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info);
        info.setClassName("android.widget.Switch");
        info.setCheckable(true);
        info.setChecked(checked);
    }
}