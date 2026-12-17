package dev.fmnr.hub;

import android.content.Context;
import android.widget.Toast;

/**
 * 统一提示出口：App 在前台时交给当前 Activity 显示玻璃胶囊提示（完全不用系统 Toast 外观）；
 * 只有 App 在后台、没有前台页面可承载时才退回系统提示。
 */
public final class FlowNotice {
    public interface Host {
        void showNotice(String msg);
    }

    private static Host host;

    private FlowNotice() {
    }

    public static void setHost(Host h) {
        host = h;
    }

    public static void clearHost(Host h) {
        if (host == h) host = null;
    }

    public static void show(Context ctx, String msg) {
        if (msg == null || msg.isEmpty()) return;
        Host h = host;
        if (h != null) {
            h.showNotice(msg);
            return;
        }
        try {
            Toast.makeText(ctx.getApplicationContext(), msg, Toast.LENGTH_SHORT).show();
        } catch (Exception ignored) {
        }
    }
}