package dev.fmnr.hub;

import java.nio.ByteBuffer;

/** YUV_420_888 小帧直接下采样成 RGB，不生成整帧大图；纯 Java，可在 JVM 测试。 */
public final class Yuv {
    private Yuv() {
    }

    public static void downscaleRgb(
            ByteBuffer y, int yRow, int yPix,
            ByteBuffer u, int uRow, int uPix,
            ByteBuffer v, int vRow, int vPix,
            int sw, int sh,
            byte[] out, int ow, int oh) {
        if (sw < 2 || sh < 2 || ow < 2 || oh < 2 || out.length < ow * oh * 3) return;
        int oi = 0;
        for (int oy = 0; oy < oh; oy++) {
            int sy = oy * sh / oh;
            int yBase = sy * yRow;
            int uvRow = (sy >> 1);
            int uBase = uvRow * uRow;
            int vBase = uvRow * vRow;
            for (int ox = 0; ox < ow; ox++) {
                int sx = ox * sw / ow;
                int yy = y.get(yBase + sx * yPix) & 0xff;
                int uvCol = sx >> 1;
                int uu = (u.get(uBase + uvCol * uPix) & 0xff) - 128;
                int vv = (v.get(vBase + uvCol * vPix) & 0xff) - 128;
                int r = yy + ((1436 * vv) >> 10);
                int g = yy - ((352 * uu + 731 * vv) >> 10);
                int b = yy + ((1815 * uu) >> 10);
                out[oi++] = (byte) (r < 0 ? 0 : Math.min(255, r));
                out[oi++] = (byte) (g < 0 ? 0 : Math.min(255, g));
                out[oi++] = (byte) (b < 0 ? 0 : Math.min(255, b));
            }
        }
    }
}