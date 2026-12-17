package dev.fmnr.hub;

import android.view.MotionEvent;
import android.view.View;

/** 按压反馈：替代安卓水波纹，用弹簧缩放 + 玻璃亮度变化。 */
public final class FlowPress {
    private FlowPress() {
    }

    public static void attach(View v) {
        attach(v, 0.94f);
    }

    public static void attach(View v, float pressedScale) {
        if (v == null) return;
        v.setOnTouchListener((view, event) -> {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    view.animate().cancel();
                    view.animate()
                            .scaleX(pressedScale).scaleY(pressedScale)
                            .setDuration(90)
                            .setInterpolator(FlowInterpolators.quick())
                            .start();
                    break;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    view.animate().cancel();
                    view.animate()
                            .scaleX(1f).scaleY(1f)
                            .setDuration(300)
                            .setInterpolator(FlowInterpolators.spring())
                            .start();
                    break;
                default:
                    break;
            }
            return false;
        });
    }
}