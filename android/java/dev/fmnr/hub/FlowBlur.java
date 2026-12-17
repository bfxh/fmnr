package dev.fmnr.hub;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;

/**
 * 玻璃背景模糊：把当前画面缩到很小再做三次盒式模糊，再放大回来铺在浮层后面。
 * 不依赖 RenderScript / AndroidX，Android 8+ 都能用，耗时只有几毫秒。
 */
public final class FlowBlur {
    private FlowBlur() {
    }

    /** 返回缩小并磨砂化的画面；传给 ImageView 用 CENTER_CROP 铺满即可。 */
    public static Bitmap frost(Bitmap src, int downscale) {
        if (src == null || src.getWidth() <= 0 || src.getHeight() <= 0) return null;
        int f = Math.max(2, downscale);
        int w = Math.max(2, src.getWidth() / f);
        int h = Math.max(2, src.getHeight() / f);
        Bitmap small = Bitmap.createScaledBitmap(src, w, h, true);
        int radius = Math.max(2, Math.round(Math.min(w, h) * 0.028f));
        int[] pix = new int[w * h];
        small.getPixels(pix, 0, w, 0, 0, w, h);
        for (int pass = 0; pass < 3; pass++) {
            boxH(pix, w, h, radius);
            boxV(pix, w, h, radius);
        }
        small.setPixels(pix, 0, w, 0, 0, w, h);
        return small;
    }

    /** 把整张 View 树画成位图（调用前浮层应处于 GONE/INVISIBLE）。 */
    public static Bitmap snapshot(android.view.View v) {
        if (v == null || v.getWidth() <= 0 || v.getHeight() <= 0) return null;
        try {
            Bitmap bmp = Bitmap.createBitmap(v.getWidth(), v.getHeight(), Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(bmp);
            v.draw(c);
            return bmp;
        } catch (Exception e) {
            return null;
        }
    }

    private static void boxH(int[] pix, int w, int h, int r) {
        int div = r * 2 + 1;
        int[] out = new int[pix.length];
        for (int y = 0; y < h; y++) {
            int row = y * w;
            int a = 0, rr = 0, gg = 0, bb = 0;
            for (int k = -r; k <= r; k++) {
                int p = pix[row + clamp(k, 0, w - 1)];
                a += (p >>> 24) & 0xFF;
                rr += (p >>> 16) & 0xFF;
                gg += (p >>> 8) & 0xFF;
                bb += p & 0xFF;
            }
            for (int x = 0; x < w; x++) {
                out[row + x] = ((a / div) << 24) | ((rr / div) << 16) | ((gg / div) << 8) | (bb / div);
                int add = pix[row + clamp(x + r + 1, 0, w - 1)];
                int sub = pix[row + clamp(x - r, 0, w - 1)];
                a += ((add >>> 24) & 0xFF) - ((sub >>> 24) & 0xFF);
                rr += ((add >>> 16) & 0xFF) - ((sub >>> 16) & 0xFF);
                gg += ((add >>> 8) & 0xFF) - ((sub >>> 8) & 0xFF);
                bb += (add & 0xFF) - (sub & 0xFF);
            }
        }
        System.arraycopy(out, 0, pix, 0, pix.length);
    }

    private static void boxV(int[] pix, int w, int h, int r) {
        int div = r * 2 + 1;
        int[] out = new int[pix.length];
        for (int x = 0; x < w; x++) {
            int a = 0, rr = 0, gg = 0, bb = 0;
            for (int k = -r; k <= r; k++) {
                int p = pix[clamp(k, 0, h - 1) * w + x];
                a += (p >>> 24) & 0xFF;
                rr += (p >>> 16) & 0xFF;
                gg += (p >>> 8) & 0xFF;
                bb += p & 0xFF;
            }
            for (int y = 0; y < h; y++) {
                out[y * w + x] = ((a / div) << 24) | ((rr / div) << 16) | ((gg / div) << 8) | (bb / div);
                int add = pix[clamp(y + r + 1, 0, h - 1) * w + x];
                int sub = pix[clamp(y - r, 0, h - 1) * w + x];
                a += ((add >>> 24) & 0xFF) - ((sub >>> 24) & 0xFF);
                rr += ((add >>> 16) & 0xFF) - ((sub >>> 16) & 0xFF);
                gg += ((add >>> 8) & 0xFF) - ((sub >>> 8) & 0xFF);
                bb += (add & 0xFF) - (sub & 0xFF);
            }
        }
        System.arraycopy(out, 0, pix, 0, pix.length);
    }

    private static int clamp(int v, int lo, int hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }
}