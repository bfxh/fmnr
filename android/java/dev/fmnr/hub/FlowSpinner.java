package dev.fmnr.hub;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.SweepGradient;
import android.view.View;
import android.view.animation.LinearInterpolator;

/** 自绘玻璃进度弧：不用安卓 ProgressDialog / ProgressBar。 */
public class FlowSpinner extends View {
    private final Paint track = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint arc = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF box = new RectF();
    private float angle = 0f;
    private ValueAnimator anim;
    private final float dp;

    public FlowSpinner(Context c) {
        super(c);
        dp = c.getResources().getDisplayMetrics().density;
        track.setStyle(Paint.Style.STROKE);
        track.setStrokeWidth(Math.max(2f, dp * 2.4f));
        track.setColor(0x2E0B1220);
        arc.setStyle(Paint.Style.STROKE);
        arc.setStrokeWidth(Math.max(2f, dp * 2.4f));
        arc.setStrokeCap(Paint.Cap.ROUND);
        arc.setColor(Glass.BLUE);
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int d = Math.round(24 * dp);
        setMeasuredDimension(resolveSize(d, widthMeasureSpec), resolveSize(d, heightMeasureSpec));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth(), h = getHeight();
        float r = Math.min(w, h) / 2f - dp * 2f;
        if (r <= 0) return;
        float cx = w / 2f, cy = h / 2f;
        box.set(cx - r, cy - r, cx + r, cy + r);
        canvas.drawCircle(cx, cy, r, track);
        canvas.save();
        canvas.rotate(angle, cx, cy);
        arc.setShader(new SweepGradient(cx, cy,
                new int[]{0x000A84FF, 0x660A84FF, 0xFF0A84FF, 0xFF7C5CFF, 0x000A84FF},
                new float[]{0f, 0.25f, 0.55f, 0.78f, 1f}));
        canvas.drawArc(box, 0, 260, false, arc);
        canvas.restore();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        start();
    }

    @Override
    protected void onDetachedFromWindow() {
        stop();
        super.onDetachedFromWindow();
    }

    public void start() {
        stop();
        anim = ValueAnimator.ofFloat(0f, 360f);
        anim.setDuration(920);
        anim.setRepeatCount(ValueAnimator.INFINITE);
        anim.setInterpolator(new LinearInterpolator());
        anim.addUpdateListener(a -> {
            angle = (float) a.getAnimatedValue();
            invalidate();
        });
        anim.start();
    }

    public void stop() {
        if (anim != null) {
            anim.cancel();
            anim = null;
        }
    }
}