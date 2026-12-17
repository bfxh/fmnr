package dev.fmnr.hub;

import android.view.animation.Interpolator;
import android.view.animation.PathInterpolator;

/** Apple 式缓动：平滑减速、带轻微回弹的弹簧、快速收拢。 */
public final class FlowInterpolators {
    private FlowInterpolators() {
    }

    /** 标准流畅减速（类似 iOS 的 ease-out-spring，无过冲）。 */
    public static Interpolator smooth() {
        return new PathInterpolator(0.22f, 1f, 0.36f, 1f);
    }

    /** 交互弹簧：轻微过冲（easeOutBack 近似），用于弹出、恢复、开关与目标光环。 */
    public static Interpolator spring() {
        return t -> {
            float u = t - 1f;
            float c1 = 1.10f;
            float c3 = c1 + 1f;
            return 1f + c3 * u * u * u + c1 * u * u;
        };
    }

    /** 收拢/按下的快速响应。 */
    public static Interpolator quick() {
        return new PathInterpolator(0.4f, 0f, 0.2f, 1f);
    }
}