package dev.fmnr.hub;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.SystemClock;
import android.util.AttributeSet;
import android.view.View;

/**
 * 流动极光背景：高饱和的冷蓝/紫/青/粉光团缓慢漂移，所有玻璃控件都浮在它上面。
 * 因为背景有真实颜色和明暗，半透明玻璃才看得出来是「透」的。
 */
public class FlowBackgroundView extends View {
    private Bitmap small;
    private final Paint bmpPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint light1 = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint light2 = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF dst = new RectF();
    private float phase = 0.7f;
    private long lastTick = 0;
    private boolean running = false;
    private float w, h;

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (!running) return;
            long now = SystemClock.uptimeMillis();
            if (now - lastTick >= 33) {
                lastTick = now;
                phase += 0.016f;
                invalidate();
            }
            postOnAnimation(this);
        }
    };

    public FlowBackgroundView(Context c) {
        super(c);
        init();
    }

    public FlowBackgroundView(Context c, AttributeSet a) {
        super(c, a);
        init();
    }

    private void init() {
        setClickable(false);
        setFocusable(false);
        bmpPaint.setDither(true);
        // 不强制硬件层：保持轻量，也保证弹层做真实模糊截图时能正确画出背景
        setLayerType(LAYER_TYPE_NONE, null);
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        this.w = Math.max(1, w);
        this.h = Math.max(1, h);
        build();
    }

    private void build() {
        if (w <= 1 || h <= 1) return;
        int bw = Math.max(48, Math.round(w / 4f));
        int bh = Math.max(96, Math.round(h / 4f));
        if (small != null) small.recycle();
        Bitmap bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        c.drawColor(0xFFEAF4FF);
        p.setShader(new LinearGradient(0, 0, bw * 0.25f, bh,
                new int[]{0xFFBFE3FF, 0xFFE3D3FF, 0xFFCFF7ED, 0xFFFFE2F0},
                new float[]{0f, 0.36f, 0.72f, 1f}, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, bw, bh, p);

        p.setShader(blob(bw * 0.62f, 0xFF198CFF, bw * 0.15f, bh * 0.18f, bw * 0.66f));
        c.drawCircle(bw * 0.15f, bh * 0.18f, bw * 0.66f, p);
        p.setShader(blob(bw * 0.58f, 0xFF8E5CFF, bw * 0.88f, bh * 0.32f, bw * 0.60f));
        c.drawCircle(bw * 0.88f, bh * 0.32f, bw * 0.60f, p);
        p.setShader(blob(bw * 0.66f, 0xFF18D8CC, bw * 0.10f, bh * 0.74f, bw * 0.62f));
        c.drawCircle(bw * 0.10f, bh * 0.74f, bw * 0.62f, p);
        p.setShader(blob(bw * 0.55f, 0xFFFF8FC2, bw * 0.88f, bh * 0.80f, bw * 0.56f));
        c.drawCircle(bw * 0.88f, bh * 0.80f, bw * 0.56f, p);
        p.setShader(blob(bw * 0.44f, 0xFFFFD37A, bw * 0.52f, bh * 0.05f, bw * 0.42f));
        c.drawCircle(bw * 0.52f, bh * 0.05f, bw * 0.42f, p);

        // 一条斜向高光带，像玻璃折射后的亮纹
        c.save();
        c.rotate(-28f, bw * 0.5f, bh * 0.45f);
        p.setShader(new LinearGradient(0, bh * 0.28f, 0, bh * 0.55f,
                new int[]{0x00FFFFFF, 0x30FFFFFF, 0x00FFFFFF}, null, Shader.TileMode.CLAMP));
        c.drawRect(-bw, bh * 0.28f, bw * 2f, bh * 0.55f, p);
        c.restore();
        p.setShader(null);
        small = bmp;

        light1.setShader(new RadialGradient(0, 0, Math.max(80f, w * 0.42f),
                0x22FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP));
        light2.setShader(new RadialGradient(0, 0, Math.max(70f, w * 0.34f),
                0x1A9AD8FF, 0x00FFFFFF, Shader.TileMode.CLAMP));
    }

    private Shader blob(float radius, int color, float cx, float cy, float heightScale) {
        return new RadialGradient(cx, cy, Math.max(8f, radius),
                new int[]{color, color & 0x00FFFFFF}, new float[]{0f, 1f}, Shader.TileMode.CLAMP);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (small == null) return;
        float t = phase;
        float dx = (float) Math.sin(t * 0.62f) * w * 0.018f;
        float dy = (float) Math.cos(t * 0.47f) * h * 0.012f;
        float rot = (float) Math.sin(t * 0.33f) * 1.1f;
        canvas.save();
        canvas.translate(dx, dy);
        canvas.rotate(rot, w / 2f, h / 2f);
        dst.set(-w * 0.04f, -h * 0.03f, w * 1.04f, h * 1.03f);
        canvas.drawBitmap(small, null, dst, bmpPaint);
        canvas.restore();

        float x1 = w * (0.32f + 0.20f * (float) Math.sin(t * 0.5f));
        float y1 = h * (0.30f + 0.10f * (float) Math.cos(t * 0.4f));
        canvas.save();
        canvas.translate(x1, y1);
        canvas.drawCircle(0, 0, w * 0.42f, light1);
        canvas.restore();

        float x2 = w * (0.74f + 0.14f * (float) Math.cos(t * 0.37f));
        float y2 = h * (0.70f + 0.10f * (float) Math.sin(t * 0.44f));
        canvas.save();
        canvas.translate(x2, y2);
        canvas.drawCircle(0, 0, w * 0.34f, light2);
        canvas.restore();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        running = true;
        lastTick = 0;
        postOnAnimation(tick);
    }

    @Override
    protected void onDetachedFromWindow() {
        running = false;
        removeCallbacks(tick);
        if (small != null) {
            small.recycle();
            small = null;
        }
        super.onDetachedFromWindow();
    }

    @Override
    protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        if (visibility == VISIBLE) {
            if (!running) {
                running = true;
                lastTick = 0;
                postOnAnimation(tick);
            }
        } else {
            running = false;
            removeCallbacks(tick);
        }
    }
}