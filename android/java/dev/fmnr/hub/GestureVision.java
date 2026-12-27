package dev.fmnr.hub;

import java.util.Arrays;

/**
 * 手机端单帧手势识别（纯 Java，可在 JVM 上测试）：
 * 1) 只在小帧上做肤色粗筛；
 * 2) 先把画面上半部中央“像脸的大块肤色”当作隐私区，逐像素从工作帧里清零并从肤色掩码剔除；
 * 3) 再从剩余像素里找最大的合格色块当手，用凸包实心度 + 48 格径向峰区分张开/握拳。
 *
 * 不做人脸识别/特征提取，不保存画面，不把画面传出手机；对外只给出标量和位置。
 */
public final class GestureVision {
    public static final int NONE = 0;
    public static final int OPEN = 1;
    public static final int FIST = 2;

    public static final class Scan {
        public int state = NONE;
        /** 已按摄像头方向归一化：0..1，PC 端按窗口宽高映射。 */
        public float x = 0.5f;
        public float y = 0.5f;
        public float confidence;
        public boolean faceMasked;
        public boolean handFound;

        void reset() {
            state = NONE;
            x = 0.5f;
            y = 0.5f;
            confidence = 0f;
            faceMasked = false;
            handFound = false;
        }
    }

    private GestureVision() {
    }

    public static final class Analyzer {
        private final int w;
        private final int h;
        private final int n;
        private final boolean[] skin;
        private final int[] labels;
        private final int[] stack;
        private final int maxComps;
        private final int[] cMinX;
        private final int[] cMinY;
        private final int[] cMaxX;
        private final int[] cMaxY;
        private final int[] cArea;
        private final int[] cSx;
        private final int[] cSy;
        private final int[] cLabel;
        private final int[] pixels;
        private final int[] boundary;
        private final int[] hull;
        private final float[] radial = new float[48];
        private int compCount;
        private int pixelCount;
        private int boundaryCount;

        public final Scan scan = new Scan();

        public Analyzer(int width, int height) {
            w = width;
            h = height;
            n = w * h;
            skin = new boolean[n];
            labels = new int[n];
            stack = new int[n];
            maxComps = Math.max(64, n / 8);
            cMinX = new int[maxComps];
            cMinY = new int[maxComps];
            cMaxX = new int[maxComps];
            cMaxY = new int[maxComps];
            cArea = new int[maxComps];
            cSx = new int[maxComps];
            cSy = new int[maxComps];
            cLabel = new int[maxComps];
            pixels = new int[n];
            boundary = new int[n];
            hull = new int[2 * n + 4];
        }

        public int width() {
            return w;
        }

        public int height() {
            return h;
        }

        /**
         * @param rgb       小帧 RGB，长度 >= w*h*3；返回前会把识别到的人脸矩形像素清零
         * @param sensitivity 0.6..1.4
         * @param mirror      前置摄像头左右镜像；后置不镜像
         */
        public Scan analyze(byte[] rgb, float sensitivity, boolean mirror) {
            scan.reset();
            if (w < 8 || h < 8 || rgb == null || rgb.length < n * 3) return scan;
            float sens = Math.max(0.5f, Math.min(1.6f, sensitivity));

            // 1. YCbCr 肤色粗筛（只做颜色范围判断）。
            for (int i = 0; i < n; i++) {
                int o = i * 3;
                int r = rgb[o] & 0xff;
                int g = rgb[o + 1] & 0xff;
                int b = rgb[o + 2] & 0xff;
                int y = (77 * r + 150 * g + 29 * b) >> 8;
                int cb = 128 + ((-43 * r - 85 * g + 128 * b) >> 8);
                int cr = 128 + ((128 * r - 107 * g - 21 * b) >> 8);
                skin[i] = y > 36 && cb >= 77 && cb <= 127 && cr >= 133 && cr <= 173;
            }

            // 2. 找上半部中央的脸形大色块，仅用于隐私遮挡。
            labelComponents();
            int face = -1;
            for (int c = 0; c < compCount; c++) {
                int cw = cMaxX[c] - cMinX[c] + 1;
                int ch = cMaxY[c] - cMinY[c] + 1;
                float aspect = cw / (float) Math.max(1, ch);
                float fill = cArea[c] / (float) Math.max(1, cw * ch);
                float cx = cSx[c] / (float) Math.max(1, cArea[c]);
                float cy = cSy[c] / (float) Math.max(1, cArea[c]);
                if (cArea[c] < Math.max(48, n / 120)
                        || cy > h * 0.62f
                        || Math.abs(cx - w * 0.5f) > w * 0.30f
                        || aspect < 0.45f || aspect > 2.0f
                        || fill < 0.35f) {
                    continue;
                }
                if (face < 0 || cArea[c] > cArea[face]) face = c;
            }

            boolean faceMasked = false;
            if (face >= 0) {
                int fw = cMaxX[face] - cMinX[face] + 1;
                int fh = cMaxY[face] - cMinY[face] + 1;
                int padX = (int) Math.ceil(fw * 0.18f);
                int padY = (int) Math.ceil(fh * 0.18f);
                int x0 = Math.max(0, cMinX[face] - padX);
                int y0 = Math.max(0, cMinY[face] - padY);
                int x1 = Math.min(w - 1, cMaxX[face] + padX);
                int y1 = Math.min(h - 1, cMaxY[face] + padY);
                // 把隐私区从工作帧和工作掩码里直接抹掉；之后任何步骤都看不到这块像素。
                for (int y = y0; y <= y1; y++) {
                    int row = y * w;
                    for (int x = x0; x <= x1; x++) {
                        int i = row + x;
                        skin[i] = false;
                        int o = i * 3;
                        rgb[o] = 0;
                        rgb[o + 1] = 0;
                        rgb[o + 2] = 0;
                    }
                }
                faceMasked = true;
            }

            // 3. 在清掉人脸后的像素里重新找连通块，最大的合格块当作手。
            labelComponents();
            int minArea = Math.max(32, Math.round(n * 0.006f / sens));
            int maxArea = (int) (n * 0.45f);
            int best = -1;
            for (int c = 0; c < compCount; c++) {
                if (cArea[c] < minArea || cArea[c] > maxArea) continue;
                int cw = cMaxX[c] - cMinX[c] + 1;
                int ch = cMaxY[c] - cMinY[c] + 1;
                float aspect = cw / (float) Math.max(1, ch);
                if (aspect < 0.2f || aspect > 3.2f) continue;
                if (best < 0 || cArea[c] > cArea[best]) best = c;
            }
            if (best < 0) {
                scan.faceMasked = faceMasked;
                return scan;
            }

            // 4. 收集该连通块的像素与边界点。
            int label = cLabel[best];
            pixelCount = 0;
            boundaryCount = 0;
            for (int y = 0; y < h; y++) {
                int row = y * w;
                for (int x = 0; x < w; x++) {
                    int i = row + x;
                    if (labels[i] != label) continue;
                    pixels[pixelCount++] = i;
                    boolean edge = x == 0 || y == 0 || x + 1 == w || y + 1 == h
                            || labels[i - 1] != label || labels[i + 1] != label
                            || labels[i - w] != label || labels[i + w] != label;
                    if (edge) boundary[boundaryCount++] = (x << 16) | y;
                }
            }
            float area = pixelCount;
            int bw = cMaxX[best] - cMinX[best] + 1;
            int bh = cMaxY[best] - cMinY[best] + 1;
            float fill = area / (float) Math.max(1, bw * bh);
            float solidity = solidity(area);
            float cx = cSx[best] / (float) Math.max(1, cArea[best]);
            float cy = cSy[best] / (float) Math.max(1, cArea[best]);
            int peaks = radialPeaks(cx, cy, sens);
            float aspect = bw / (float) Math.max(1, bh);

            int state = NONE;
            float confidence = 0f;
            if (peaks >= 2 && solidity < 0.84f - Math.min(sens - 1f, 0f) * 0.04f && aspect < 2.3f) {
                state = OPEN;
                confidence = Math.min(1f, 0.35f + peaks * 0.12f + Math.max(0f, 0.84f - solidity));
            } else if (solidity < 0.74f && aspect < 1.9f && fill < 0.62f) {
                state = OPEN;
                confidence = 0.6f;
            } else if (solidity >= 0.80f && fill >= 0.48f && aspect < 1.8f && peaks <= 2) {
                state = FIST;
                confidence = Math.max(0.5f, Math.min(1f, 0.55f + (solidity - 0.78f) * 1.2f));
            }

            float nx = mirror ? (1f - cx / w) : (cx / w);
            scan.state = state;
            scan.x = Math.max(0.02f, Math.min(0.98f, nx));
            scan.y = Math.max(0.02f, Math.min(0.98f, cy / h));
            scan.confidence = confidence;
            scan.faceMasked = faceMasked;
            scan.handFound = state != NONE;
            return scan;
        }

        private void labelComponents() {
            Arrays.fill(labels, 0);
            compCount = 0;
            int nextLabel = 1;
            for (int start = 0; start < n; start++) {
                if (!skin[start] || labels[start] != 0) continue;
                int id = nextLabel++;
                int top = 0;
                stack[top++] = start;
                labels[start] = id;
                int area = 0;
                int sx = 0, sy = 0;
                int minx = Integer.MAX_VALUE, miny = Integer.MAX_VALUE, maxx = 0, maxy = 0;
                while (top > 0) {
                    int i = stack[--top];
                    int x = i % w;
                    int y = i / w;
                    area++;
                    sx += x;
                    sy += y;
                    if (x < minx) minx = x;
                    if (x > maxx) maxx = x;
                    if (y < miny) miny = y;
                    if (y > maxy) maxy = y;
                    if (x > 0) {
                        int j = i - 1;
                        if (skin[j] && labels[j] == 0) { labels[j] = id; stack[top++] = j; }
                    }
                    if (x + 1 < w) {
                        int j = i + 1;
                        if (skin[j] && labels[j] == 0) { labels[j] = id; stack[top++] = j; }
                    }
                    if (y > 0) {
                        int j = i - w;
                        if (skin[j] && labels[j] == 0) { labels[j] = id; stack[top++] = j; }
                    }
                    if (y + 1 < h) {
                        int j = i + w;
                        if (skin[j] && labels[j] == 0) { labels[j] = id; stack[top++] = j; }
                    }
                }
                // 小于 16 像素的噪点不值得保留；标签 id 仍唯一。
                if (area >= 16 && compCount < maxComps) {
                    cMinX[compCount] = minx;
                    cMinY[compCount] = miny;
                    cMaxX[compCount] = maxx;
                    cMaxY[compCount] = maxy;
                    cArea[compCount] = area;
                    cSx[compCount] = sx;
                    cSy[compCount] = sy;
                    cLabel[compCount] = id;
                    compCount++;
                }
            }
        }

        private float solidity(float area) {
            if (boundaryCount < 3) return 1f;
            Arrays.sort(boundary, 0, boundaryCount);
            int u = 0;
            for (int i = 0; i < boundaryCount; i++) {
                if (i == 0 || boundary[i] != boundary[i - 1]) boundary[u++] = boundary[i];
            }
            if (u < 3) return 1f;
            int m = 0;
            for (int i = 0; i < u; i++) {
                int p = boundary[i];
                while (m >= 2 && cross(hull[m - 2], hull[m - 1], p) <= 0) m--;
                hull[m++] = p;
            }
            int lower = m + 1;
            for (int i = u - 2; i >= 0; i--) {
                int p = boundary[i];
                while (m >= lower && cross(hull[m - 2], hull[m - 1], p) <= 0) m--;
                hull[m++] = p;
            }
            if (m > 0) m--;
            if (m < 3) return 1f;
            double twice = 0;
            for (int k = 0; k < m; k++) {
                int a = hull[k];
                int b = hull[(k + 1) % m];
                double ax = a >>> 16, ay = a & 0xffff;
                double bx = b >>> 16, by = b & 0xffff;
                twice += ax * by - bx * ay;
            }
            float hullArea = (float) (Math.abs(twice) * 0.5);
            return Math.max(0f, Math.min(1f, area / Math.max(hullArea, area)));
        }

        private static long cross(int o, int a, int b) {
            long ox = o >>> 16, oy = o & 0xffff;
            long ax = a >>> 16, ay = a & 0xffff;
            long bx = b >>> 16, by = b & 0xffff;
            return (ax - ox) * (by - oy) - (ay - oy) * (bx - ox);
        }

        private int radialPeaks(float cx, float cy, float sens) {
            Arrays.fill(radial, 0f);
            int bc = boundaryCount;
            // boundary 在 solidity 里被排序过，顺序不影响径向统计。
            for (int i = 0; i < bc; i++) {
                int p = boundary[i];
                int x = p >>> 16;
                int y = p & 0xffff;
                float dx = x - cx;
                float dy = y - cy;
                float r = (float) Math.sqrt(dx * dx + dy * dy);
                double ang = Math.atan2(dy, dx);
                if (ang < 0) ang += Math.PI * 2;
                int bin = (int) ((ang / (Math.PI * 2)) * 48) % 48;
                if (r > radial[bin]) radial[bin] = r;
            }
            float sum = 0;
            int count = 0;
            for (float r : radial) {
                if (r > 0) {
                    sum += r;
                    count++;
                }
            }
            if (count < 8) return 0;
            float threshold = (sum / count) * (1.16f + Math.max(0f, 1f - sens) * 0.06f);
            long high = 0;
            int highs = 0;
            for (int i = 0; i < 48; i++) {
                if (radial[i] > threshold) {
                    high |= (1L << i);
                    highs++;
                }
            }
            if (highs == 0 || highs == 48) return 0;
            int start = 0;
            while (start < 48 && ((high >>> start) & 1L) != 0) start++;
            if (start >= 48) return 0;
            int runs = 0;
            boolean inRun = false;
            for (int k = 0; k < 48; k++) {
                boolean b = ((high >>> ((start + k) % 48)) & 1L) != 0;
                if (b && !inRun) runs++;
                inRun = b;
            }
            return runs;
        }
    }
}