package dev.fmnr.hub;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;

/**
 * Liquid Glass 材质：清透的上下渐变、顶部高光、内缘折射与一圈极细的亮边。
 * 自身只画半透明玻璃，不填充整块白色，让后面的光场/内容真正透出来。
 */
public class LiquidGlassDrawable extends Drawable {
    private final float radiusPx;
    private final int topColor;
    private final int bottomColor;
    private final int strokeColor;
    private final float strokePx;
    private final int glowAlpha;
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shade = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final Path clip = new Path();

    public LiquidGlassDrawable(float radiusPx, int topColor, int bottomColor,
                               int strokeColor, float strokePx, int glowAlpha) {
        this.radiusPx = Math.max(0f, radiusPx);
        this.topColor = topColor;
        this.bottomColor = bottomColor;
        this.strokeColor = strokeColor;
        this.strokePx = Math.max(0f, strokePx);
        this.glowAlpha = Math.max(0, Math.min(120, glowAlpha));
        fill.setStyle(Paint.Style.FILL);
        stroke.setStyle(Paint.Style.STROKE);
        glow.setStyle(Paint.Style.FILL);
        shade.setStyle(Paint.Style.FILL);
    }

    @Override
    public void draw(Canvas canvas) {
        Rect b = getBounds();
        if (b.width() <= 0 || b.height() <= 0) return;
        rect.set(b);
        float r = Math.min(radiusPx, Math.min(b.width(), b.height()) / 2f);
        fill.setShader(new LinearGradient(0, b.top, 0, b.bottom, topColor, bottomColor, Shader.TileMode.CLAMP));
        canvas.drawRoundRect(rect, r, r, fill);

        // 内部高光与底部暗边，裁在圆角里面，制造玻璃厚度
        clip.reset();
        clip.addRoundRect(rect, r, r, Path.Direction.CW);
        int save = canvas.save();
        canvas.clipPath(clip);
        float gh = Math.min(b.height() * 0.48f, Math.max(8f, r * 1.3f));
        if (glowAlpha > 0) {
            glow.setShader(new LinearGradient(0, b.top, 0, b.top + gh,
                    (glowAlpha << 24) | 0xFFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP));
            canvas.drawRect(b.left, b.top, b.right, b.top + gh, glow);
        }
        float sh = Math.min(b.height() * 0.30f, 12f);
        shade.setShader(new LinearGradient(0, b.bottom - sh, 0, b.bottom,
                0x00000000, 0x14000000, Shader.TileMode.CLAMP));
        canvas.drawRect(b.left, b.bottom - sh, b.right, b.bottom, shade);
        canvas.restoreToCount(save);

        if (strokePx > 0f) {
            stroke.setShader(null);
            stroke.setColor(strokeColor);
            stroke.setStrokeWidth(strokePx);
            float inset = strokePx / 2f;
            rect.inset(inset, inset);
            canvas.drawRoundRect(rect, Math.max(0f, r - inset), Math.max(0f, r - inset), stroke);
        }
    }

    @Override
    public void setAlpha(int alpha) {
        // 颜色里已经带透明度，这里留作兼容
    }

    @Override
    public void setColorFilter(ColorFilter colorFilter) {
    }

    @Override
    public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }
}