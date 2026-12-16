// 纯 JVM 测试：不用安卓设备也能验证手机手势识别/去抖/YUV 下采样。
// 编译运行（JDK 11+）：
//   javac -d build-test java/dev/fmnr/hub/GestureVision.java java/dev/fmnr/hub/GestureTracker.java java/dev/fmnr/hub/Yuv.java test/GestureLogicTest.java
//   java -cp build-test GestureLogicTest

import dev.fmnr.hub.GestureTracker;
import dev.fmnr.hub.GestureVision;
import dev.fmnr.hub.Yuv;
import java.nio.ByteBuffer;

public class GestureLogicTest {
    static final int W = 160, H = 120;
    static final int SKIN_R = 200, SKIN_G = 150, SKIN_B = 120;

    static void check(boolean ok, String msg) {
        if (!ok) throw new AssertionError(msg);
    }

    static byte[] bg() {
        byte[] rgb = new byte[W * H * 3];
        java.util.Arrays.fill(rgb, (byte) 245);
        return rgb;
    }

    static void dot(byte[] rgb, int x, int y) {
        if (x < 0 || y < 0 || x >= W || y >= H) return;
        int o = (y * W + x) * 3;
        rgb[o] = (byte) SKIN_R;
        rgb[o + 1] = (byte) SKIN_G;
        rgb[o + 2] = (byte) SKIN_B;
    }

    static void disc(byte[] rgb, int cx, int cy, int r) {
        for (int y = cy - r; y <= cy + r; y++) {
            for (int x = cx - r; x <= cx + r; x++) {
                if ((x - cx) * (x - cx) + (y - cy) * (y - cy) <= r * r) dot(rgb, x, y);
            }
        }
    }

    static void finger(byte[] rgb, int cx, int cy, double deg, int len, int halfW) {
        double a = Math.toRadians(deg);
        double dx = Math.cos(a), dy = Math.sin(a);
        for (int t = 0; t <= len; t++) {
            double px = cx + dx * t, py = cy + dy * t;
            for (int ox = -halfW; ox <= halfW; ox++) {
                for (int oy = -halfW; oy <= halfW; oy++) {
                    dot(rgb, (int) Math.round(px) + ox, (int) Math.round(py) + oy);
                }
            }
        }
    }

    static void openPalm(byte[] rgb, int cx, int cy) {
        disc(rgb, cx, cy, 12);
        int[] angles = {200, 238, 270, 302, 340};
        int[] lens = {22, 26, 28, 26, 22};
        for (int i = 0; i < angles.length; i++) finger(rgb, cx, cy, angles[i], lens[i], 2);
    }

    static void fist(byte[] rgb, int cx, int cy) {
        disc(rgb, cx, cy, 17);
    }

    static void face(byte[] rgb, int cx, int cy) {
        // 椭圆脸：宽 26 高 32，中心在上半部中央，填充度高，会被当成隐私区抹掉。
        for (int y = cy - 16; y <= cy + 16; y++) {
            for (int x = cx - 13; x <= cx + 13; x++) {
                double dx = (x - cx) / 13.0, dy = (y - cy) / 16.0;
                if (dx * dx + dy * dy <= 1.0) dot(rgb, x, y);
            }
        }
    }

    static int countNonZero(byte[] rgb) {
        int c = 0;
        for (int i = 0; i < W * H; i++) {
            int o = i * 3;
            if (rgb[o] != 0 || rgb[o + 1] != 0 || rgb[o + 2] != 0) c++;
        }
        return c;
    }
    public static void main(String[] args) {
        GestureVision.Analyzer an = new GestureVision.Analyzer(W, H);
        float sens = 1.0f;

        // 1) 张开手掌：只在手的位置被识别为 OPEN，画面里没有脸所以 faceMasked=false。
        byte[] rgb = bg();
        openPalm(rgb, 48, 94);
        int facePixelsBefore = countNonZero(rgb);
        GestureVision.Scan s = an.analyze(rgb, sens, false);
        System.out.println("open: state=" + s.state + " x=" + s.x + " y=" + s.y + " conf=" + s.confidence
                + " faceMasked=" + s.faceMasked + " handFound=" + s.handFound
                + " nonzero=" + countNonZero(rgb) + "/" + facePixelsBefore);
        check(s.state == GestureVision.OPEN, "张开手掌应识别为 OPEN");
        check(!s.faceMasked, "没有脸时不应触发人脸遮挡");
        check(s.handFound, "张开手掌 handFound 应为 true");
        check(Math.abs(s.x - 48f / W) < 0.08f && Math.abs(s.y - 94f / H) < 0.08f, "张开手掌位置应靠近手");
        float baseX = s.x;
        check(countNonZero(rgb) == facePixelsBefore, "无脸时不应抹掉像素");

        // 2) 前置镜像：x 应左右翻转。
        byte[] rgbM = bg();
        openPalm(rgbM, 48, 94);
        GestureVision.Scan sm = an.analyze(rgbM, sens, true);
        check(sm.state == GestureVision.OPEN, "镜像帧仍应为 OPEN");
        check(Math.abs((1f - baseX) - sm.x) < 0.02f, "前置镜像 x 应翻转: base=" + baseX + " sm=" + sm.x);

        // 3) 握拳：实心圆，识别为 FIST。
        byte[] fistRgb = bg();
        fist(fistRgb, 40, 88);
        GestureVision.Scan sf = an.analyze(fistRgb, sens, false);
        System.out.println("fist: state=" + sf.state + " x=" + sf.x + " y=" + sf.y + " conf=" + sf.confidence
                + " faceMasked=" + sf.faceMasked);
        check(sf.state == GestureVision.FIST, "握拳应识别为 FIST");
        check(!sf.faceMasked, "偏下偏左的拳头不应被误判为人脸");

        // 4) 脸 + 张开手：上半部中央的脸必须被清零，且不能被当成手。
        byte[] faceOnly = bg();
        face(faceOnly, 80, 28);
        // 记录脸区域像素原本是非零的。
        int beforeFace = countNonZero(faceOnly);
        check(beforeFace > 500, "合成脸应有一定面积");
        GestureVision.Scan sFace = an.analyze(faceOnly, sens, false);
        System.out.println("faceOnly: state=" + sFace.state + " faceMasked=" + sFace.faceMasked
                + " nonzero=" + countNonZero(faceOnly));
        check(sFace.faceMasked, "上半部中央的脸形大色块应触发遮挡标记");
        check(sFace.state == GestureVision.NONE && !sFace.handFound, "只剩脸时不应识别出手");
        // 脸的外接框（含 18% padding）内所有像素都必须被清成 0。
        int fx0 = 80 - 13 - 4, fx1 = 80 + 13 + 4, fy0 = 28 - 16 - 6, fy1 = 28 + 16 + 6;
        for (int y = fy0; y <= fy1; y++) {
            for (int x = fx0; x <= fx1; x++) {
                int o = (y * W + x) * 3;
                check(faceOnly[o] == 0 && faceOnly[o + 1] == 0 && faceOnly[o + 2] == 0,
                        "人脸区域像素必须清零 @" + x + "," + y);
            }
        }

        byte[] both = bg();
        face(both, 80, 28);
        openPalm(both, 48, 94);
        GestureVision.Scan sb = an.analyze(both, sens, false);
        System.out.println("face+hand: state=" + sb.state + " faceMasked=" + sb.faceMasked
                + " x=" + sb.x + " y=" + sb.y);
        check(sb.faceMasked, "脸+手同框时脸应被遮挡");
        check(sb.state == GestureVision.OPEN, "抹掉脸后仍应识别出手的 OPEN");
        check(sb.x < 0.5f && sb.y > 0.55f, "识别结果应是下方的手而不是上方的脸");
        // 脸中心区域仍为零。
        int fc = ((28 * W) + 80) * 3;
        check(both[fc] == 0 && both[fc + 1] == 0 && both[fc + 2] == 0, "同框时脸中心像素必须为零");

        // 5) 去抖状态机：OPEN*3 -> GRAB，移动 -> MOVE，FIST*3 -> DROP（用上一位置），
        //    松开后 NONE 超过 hideMs -> HIDE。
        GestureTracker tr = new GestureTracker(3, 200);
        GestureVision.Scan open = new GestureVision.Scan();
        open.state = GestureVision.OPEN;
        open.x = 0.40f;
        open.y = 0.60f;
        open.handFound = true;
        GestureVision.Scan fistScan = new GestureVision.Scan();
        fistScan.state = GestureVision.FIST;
        fistScan.x = 0.9f; // 放下位置应使用上一帧手位，不该跳到拳头位置
        fistScan.y = 0.9f;
        fistScan.handFound = true;
        GestureVision.Scan none = new GestureVision.Scan();
        none.state = GestureVision.NONE;

        GestureTracker.Event e;
        e = tr.update(open, 0);
        check(e == null, "第 1 帧 OPEN 不应立即触发");
        e = tr.update(open, 40);
        check(e == null, "第 2 帧 OPEN 仍在去抖");
        e = tr.update(open, 80);
        check(e != null && e.kind.equals(GestureTracker.GRAB), "连续 3 帧 OPEN 应触发 grab");
        check(Math.abs(e.x - 0.40f) < 1e-4 && Math.abs(e.y - 0.60f) < 1e-4, "grab 位置应来自手");
        GestureVision.Scan moved = new GestureVision.Scan();
        moved.state = GestureVision.OPEN;
        moved.x = 0.60f;
        moved.y = 0.60f;
        moved.handFound = true;
        e = tr.update(moved, 120);
        check(e != null && e.kind.equals(GestureTracker.MOVE), "稳定张手移动应触发 move");
        // FIST 连续三帧后 drop
        tr.update(fistScan, 160);
        tr.update(fistScan, 200);
        e = tr.update(fistScan, 240);
        check(e != null && e.kind.equals(GestureTracker.DROP), "拖拽中握拳应触发 drop");
        check(e.x < 0.8f && e.y < 0.8f, "drop 位置应为上一帧手位而不是拳头位置: " + e.x + "," + e.y);
        check(!tr.isDragging(), "drop 后应结束拖拽");
        // 稳定握拳（非拖拽）只给 hover
        e = tr.update(fistScan, 280);
        check(e != null && e.kind.equals(GestureTracker.HOVER), "未拖拽握拳只应 hover");
        // 手离开：NONE 1 帧 -> 3 帧去抖转 NONE 时若可见直接 HIDE
        GestureVision.Scan none2 = new GestureVision.Scan();
        none2.state = GestureVision.NONE;
        check(tr.update(none2, 320) == null, "第 1 帧 NONE 不应立即隐藏");
        check(tr.update(none2, 360) == null, "第 2 帧 NONE 仍在去抖");
        check(tr.update(none2, 400) == null, "离开未满 hideMs 不应隐藏");
        e = tr.update(none2, 520);
        check(e != null && e.kind.equals(GestureTracker.HIDE), "手离开超过 hideMs 应触发 hide");

        // 6) YUV 下采样：纯灰 4x4 -> 2x2，颜色应接近 (128,128,128)。
        ByteBuffer y = ByteBuffer.allocateDirect(4 * 4);
        ByteBuffer u = ByteBuffer.allocateDirect(2 * 2);
        ByteBuffer v = ByteBuffer.allocateDirect(2 * 2);
        for (int i = 0; i < 16; i++) y.put((byte) 128);
        for (int i = 0; i < 4; i++) { u.put((byte) 128); v.put((byte) 128); }
        byte[] out = new byte[2 * 2 * 3];
        Yuv.downscaleRgb(y, 4, 1, u, 2, 1, v, 2, 1, 4, 4, out, 2, 2);
        for (int i = 0; i < 4; i++) {
            int r = out[i * 3] & 0xff, g = out[i * 3 + 1] & 0xff, b = out[i * 3 + 2] & 0xff;
            check(Math.abs(r - 128) <= 2 && Math.abs(g - 128) <= 2 && Math.abs(b - 128) <= 2,
                    "灰帧 YUV->RGB 应接近 128: " + r + "," + g + "," + b);
        }
        // pixelStride=2（交错 U/V）与行尾 padding 的读取不能越界。
        ByteBuffer y2 = ByteBuffer.allocateDirect(8 * 4);
        ByteBuffer u2 = ByteBuffer.allocateDirect(6 * 2);
        ByteBuffer v2 = ByteBuffer.allocateDirect(6 * 2);
        for (int i = 0; i < 32; i++) y2.put((byte) 128);
        for (int i = 0; i < 12; i++) { u2.put((byte) 128); v2.put((byte) 128); }
        Yuv.downscaleRgb(y2, 8, 2, u2, 6, 2, v2, 6, 2, 4, 4, out, 2, 2);
        System.out.println("GestureLogicTest OK");
    }
}