package dev.fmnr.hub;

/** 把逐帧的掌/拳结果去抖成稳定拖拽事件：张开手掌 = 抓起并拖动，握拳 = 放下。 */
public final class GestureTracker {
    public static final String HOVER = "hover";
    public static final String GRAB = "grab";
    public static final String MOVE = "move";
    public static final String DROP = "drop";
    public static final String HIDE = "hide";

    public static final class Event {
        public String kind = "";
        public float x;
        public float y;
        public boolean valid;

        void set(String k, float x, float y) {
            this.kind = k;
            this.x = x;
            this.y = y;
            this.valid = true;
        }
    }

    private final int debounce;
    private final long hideMs;
    private int state = GestureVision.NONE;
    private int cand = GestureVision.NONE;
    private int candN = 0;
    private boolean dragging = false;
    private boolean visible = false;
    private long lastSeenMs = 0;
    private boolean hasLastPos = false;
    private float lastX = 0.5f, lastY = 0.5f;
    private boolean hasSmooth = false;
    private float smoothX = 0.5f, smoothY = 0.5f;
    public final Event event = new Event();

    public GestureTracker() {
        this(3, 1000);
    }

    public GestureTracker(int debounce, long hideMs) {
        this.debounce = Math.max(1, debounce);
        this.hideMs = Math.max(100, hideMs);
    }

    public boolean isDragging() {
        return dragging;
    }

    public int state() {
        return state;
    }

    public Event update(GestureVision.Scan scan, long nowMs) {
        event.valid = false;
        int s = scan.state;
        if (s == state) {
            cand = state;
            candN = 0;
        } else {
            if (s == cand) {
                candN = Math.min(255, candN + 1);
            } else {
                cand = s;
                candN = 1;
            }
            if (candN >= debounce) {
                int prev = state;
                state = cand;
                candN = 0;
                if (state == GestureVision.FIST && dragging) {
                    float x = hasLastPos ? lastX : scan.x;
                    float y = hasLastPos ? lastY : scan.y;
                    dragging = false;
                    hasLastPos = false;
                    hasSmooth = false;
                    event.set(DROP, x, y);
                    return event;
                }
                if (prev == GestureVision.OPEN && state == GestureVision.NONE) {
                    dragging = false;
                    hasLastPos = false;
                    hasSmooth = false;
                    visible = false;
                    event.set(HIDE, 0.5f, 0.5f);
                    return event;
                }
            }
        }

        if (s != state) return null;

        if (s == GestureVision.NONE) {
            if (visible && nowMs - lastSeenMs >= hideMs) {
                visible = false;
                dragging = false;
                hasLastPos = false;
                hasSmooth = false;
                event.set(HIDE, 0.5f, 0.5f);
                return event;
            }
            return null;
        }

        lastSeenMs = nowMs;
        float sx, sy;
        if (hasSmooth) {
            sx = smoothX * 0.55f + scan.x * 0.45f;
            sy = smoothY * 0.55f + scan.y * 0.45f;
        } else {
            sx = scan.x;
            sy = scan.y;
        }
        smoothX = sx;
        smoothY = sy;
        hasSmooth = true;

        if (state == GestureVision.OPEN) {
            if (!dragging) {
                dragging = true;
                visible = true;
                lastX = sx;
                lastY = sy;
                hasLastPos = true;
                event.set(GRAB, sx, sy);
                return event;
            }
            boolean moved = !hasLastPos || Math.abs(lastX - sx) + Math.abs(lastY - sy) > 0.004f;
            lastX = sx;
            lastY = sy;
            hasLastPos = true;
            if (moved) {
                event.set(MOVE, sx, sy);
                return event;
            }
            return null;
        }

        // Fist：没在拖拽时只做悬停，不触发点击，避免误操作。
        visible = true;
        lastX = sx;
        lastY = sy;
        hasLastPos = true;
        event.set(HOVER, sx, sy);
        return event;
    }
}