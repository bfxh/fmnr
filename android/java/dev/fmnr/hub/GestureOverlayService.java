package dev.fmnr.hub;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/**
 * 后台手势：不要求停留在「终」的手势页，切到相册、桌面或任何其他应用时仍可用手机摄像头认手，
 * 把状态与位置标量经已配对加密连接发给电脑。只显示一个很小的玻璃状态条，不显示相机画面。
 * 人脸区域在识别前先清零；画面不保存、不传输。
 */
public class GestureOverlayService extends Service implements GestureCamera.Listener {
    private static final String CHANNEL = "fmnr_gesture";
    private static final int NOTIF_ID = 0x47A2;
    public static final String ACTION_STOP = "dev.fmnr.hub.GESTURE_STOP";

    public static volatile boolean running = false;

    private final Handler main = new Handler(Looper.getMainLooper());
    private GestureCamera camera;
    private WindowManager wm;
    private LinearLayout pill;
    private TextView dot;
    private TextView label;
    private TextView status;
    private WindowManager.LayoutParams lp;
    private boolean added;
    private boolean online;
    private int lastShown = -1;

    @Override
    public void onCreate() {
        super.onCreate();
        running = true;
        wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
        createChannel();
        if (!startAsForeground()) {
            running = false;
            stopSelf();
        }
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm == null) return;
        NotificationChannel ch = new NotificationChannel(CHANNEL, "手机手势", NotificationManager.IMPORTANCE_LOW);
        ch.setDescription("在其他应用里也可用手机摄像头手势控制电脑（本机识别手，不显示/不传输画面）");
        ch.setShowBadge(false);
        nm.createNotificationChannel(ch);
    }

    private boolean startAsForeground() {
        Notification.Builder b = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle("终 · 手机手势运行中")
                .setContentText("可切到其他应用，摄像头只在本机认手，不显示/不保存/不传输画面")
                .setOngoing(true)
                .setOnlyAlertOnce(true);
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIF_ID, b.build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA);
            } else {
                startForeground(NOTIF_ID, b.build());
            }
            return true;
        } catch (Exception e) {
            try {
                startForeground(NOTIF_ID, b.build());
                return true;
            } catch (Exception e2) {
                Toast.makeText(this, "无法启动后台手势：" + e2.getMessage(), Toast.LENGTH_LONG).show();
                return false;
            }
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        showPill();
        if (camera == null) {
            if (!hasCameraPermission()) {
                Toast.makeText(this, "没有相机权限，无法使用手机手势", Toast.LENGTH_LONG).show();
                stopSelf();
                return START_NOT_STICKY;
            }
            camera = new GestureCamera(this, this);
            camera.start(Prefs.get(this).gestureFront());
        }
        return START_STICKY;
    }

    private boolean hasCameraPermission() {
        return checkSelfPermission(android.Manifest.permission.CAMERA) == android.content.pm.PackageManager.PERMISSION_GRANTED;
    }

    private int dp(float v) {
        return Glass.dp(this, v);
    }

    private void showPill() {
        if (added || wm == null) return;
        pill = new LinearLayout(this);
        pill.setOrientation(LinearLayout.HORIZONTAL);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        GradientDrawable bg = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{0xE6FFFFFF, 0xC8EEF3FF, 0xD9FFFFFF});
        bg.setCornerRadius(dp(22));
        bg.setStroke(Math.max(1, dp(1)), 0xE6FFFFFF);
        pill.setBackground(bg);
        pill.setElevation(dp(8));
        pill.setPadding(dp(12), dp(7), dp(8), dp(7));

        dot = Glass.tv(this, "●", 11, Glass.GRAY, false);
        pill.addView(dot);
        label = Glass.tv(this, "手势", 12, Glass.TEXT, true);
        LinearLayout.LayoutParams llp = Glass.wrap();
        llp.leftMargin = dp(5);
        pill.addView(label, llp);
        status = Glass.tv(this, "待机", 11, Glass.SUB, false);
        LinearLayout.LayoutParams slp = Glass.wrap();
        slp.leftMargin = dp(6);
        pill.addView(status, slp);
        TextView stop = Glass.tv(this, "×", 16, Glass.SUB, false);
        stop.setPadding(dp(10), 0, dp(4), dp(2));
        stop.setOnClickListener(v -> stopSelf());
        LinearLayout.LayoutParams xlp = Glass.wrap();
        xlp.leftMargin = dp(4);
        pill.addView(stop, xlp);

        lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.END;
        lp.x = dp(12);
        lp.y = dp(76);
        pill.setOnTouchListener(new DragTouch());
        try {
            wm.addView(pill, lp);
            added = true;
        } catch (Exception e) {
            added = false;
        }
        online = HubService.shared != null && HubService.shared.isOnline();
        refreshHud(lastShown);
    }

    private void refreshHud(int state) {
        if (!added || pill == null) return;
        lastShown = state;
        boolean on = HubService.shared != null && HubService.shared.isOnline();
        online = on;
        if (!on) {
            dot.setTextColor(Glass.GRAY);
            status.setText("未连电脑");
            return;
        }
        if (state == GestureVision.OPEN) {
            dot.setTextColor(Glass.GREEN);
            status.setText("张手 · 抓");
        } else if (state == GestureVision.FIST) {
            dot.setTextColor(Glass.BLUE);
            status.setText("握拳 · 放");
        } else {
            dot.setTextColor(Glass.GRAY);
            status.setText("等待手");
        }
    }

    private void removePill() {
        if (!added || wm == null) return;
        added = false;
        try {
            wm.removeView(pill);
        } catch (Exception ignored) {
        }
    }

    @Override
    public void onDestroy() {
        running = false;
        if (camera != null) {
            camera.stop();
            camera = null;
        }
        removePill();
        sendBroadcast(new Intent(HubService.ACTION_STATE).setPackage(getPackageName()));
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    // ---- GestureCamera.Listener（相机线程回调） ----

    @Override
    public void onScan(GestureVision.Scan scan) {
        final int state = scan.handFound ? scan.state : GestureVision.NONE;
        if (state != lastShown) main.post(() -> refreshHud(state));
    }

    @Override
    public void onEvent(String kind, float x, float y) {
        HubService s = HubService.shared;
        if (s != null && s.isOnline()) s.sendGesture(kind, x, y);
    }

    @Override
    public void onError(String msg) {
        main.post(() -> {
            Toast.makeText(this, "手机手势已停止：" + msg, Toast.LENGTH_LONG).show();
            stopSelf();
        });
    }

    @Override
    public void onReady(boolean front) {
    }

    /** 小状态条可上下拖动；点 × 停止。 */
    private final class DragTouch implements View.OnTouchListener {
        private float downX, downY;
        private int startX, startY;
        private boolean moved;

        @Override
        public boolean onTouch(View v, MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = e.getRawX();
                    downY = e.getRawY();
                    startX = lp.x;
                    startY = lp.y;
                    moved = false;
                    return true;
                case MotionEvent.ACTION_MOVE:
                    float dx = e.getRawX() - downX;
                    float dy = e.getRawY() - downY;
                    if (!moved && (Math.abs(dx) > dp(4) || Math.abs(dy) > dp(4))) moved = true;
                    if (moved) {
                        lp.x = Math.max(0, startX - (int) dx);
                        lp.y = Math.max(0, startY + (int) dy);
                        try {
                            wm.updateViewLayout(pill, lp);
                        } catch (Exception ignored) {
                        }
                    }
                    return moved;
                default:
                    return false;
            }
        }
    }
}