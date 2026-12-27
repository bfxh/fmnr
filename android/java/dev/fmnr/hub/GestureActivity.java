package dev.fmnr.hub;

import android.Manifest;
import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 手机摄像头手势遥控页（横屏白瓷）：
 * 后置/前置摄像头只在本机识别手掌，事件走已有的 FMH1 加密连接发给电脑。
 * 不显示、不保存、不传输任何相机画面；人脸区域在找手之前先清零。
 */
public class GestureActivity extends Activity implements GestureCamera.Listener {
    private static final int REQ_CAM = 21;
    private static final int C_BG = 0xFFFAFAF7;
    private static final int C_TEXT = 0xFF262626;
    private static final int C_SUB = 0xFF8B8983;
    private static final int C_ACCENT = 0xFF2F6F5E;

    private Prefs prefs;
    private GestureCamera camera;
    private PointerView pointerView;
    private TextView statusText;
    private TextView hintText;
    private TextView switchBtn;
    private boolean preferFront;
    private boolean online;
    private boolean hintWarned;

    private final BroadcastReceiver stateReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (HubService.ACTION_STATE.equals(intent.getAction())) {
                online = intent.getBooleanExtra(HubService.EXTRA_ONLINE, false);
                refreshConnection();
            }
        }
    };

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = Prefs.get(this);
        preferFront = prefs.gestureFront();
        DeviceReg.get(this);
        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setContentView(buildUi());
        startForegroundService(new Intent(this, HubService.class).setAction(HubService.ACTION_START));
        online = HubService.shared != null && HubService.shared.isOnline();
        refreshConnection();
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.CAMERA}, REQ_CAM);
        }
    }

    private View buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(C_BG);
        root.setPadding(dp(22), dp(16), dp(22), dp(14));

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = new TextView(this);
        title.setText("手机手势");
        title.setTextSize(20);
        title.setTextColor(C_TEXT);
        title.setTypeface(null, android.graphics.Typeface.BOLD);
        top.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        switchBtn = new TextView(this);
        switchBtn.setTextSize(13);
        switchBtn.setTextColor(C_ACCENT);
        switchBtn.setPadding(dp(12), dp(8), dp(12), dp(8));
        switchBtn.setOnClickListener(v -> {
            preferFront = !preferFront;
            prefs.setGestureFront(preferFront);
            restartCamera();
            refreshSwitchLabel();
        });
        top.addView(switchBtn);

        TextView close = new TextView(this);
        close.setText("完成");
        close.setTextSize(13);
        close.setTextColor(C_TEXT);
        close.setPadding(dp(14), dp(8), dp(4), dp(8));
        close.setOnClickListener(v -> finish());
        top.addView(close);
        root.addView(top);

        pointerView = new PointerView(this);
        root.addView(pointerView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        statusText = new TextView(this);
        statusText.setTextSize(14);
        statusText.setTextColor(C_TEXT);
        statusText.setSingleLine(true);
        root.addView(statusText);

        hintText = new TextView(this);
        hintText.setTextSize(11.5f);
        hintText.setTextColor(C_SUB);
        hintText.setLineSpacing(dp(2), 1f);
        hintText.setPadding(0, dp(3), 0, 0);
        root.addView(hintText);
        refreshSwitchLabel();
        return root;
    }

    private void refreshSwitchLabel() {
        if (switchBtn != null) {
            switchBtn.setText(preferFront ? "切到后置" : "切到前置");
        }
    }

    private void refreshConnection() {
        if (statusText == null) return;
        boolean on = HubService.shared != null && HubService.shared.isOnline();
        online = on;
        String peer = HubService.shared != null ? HubService.shared.peerName() : "电脑";
        statusText.setText(on ? "已连接 " + peer + " · 张开手掌抓起，握拳放下"
                : "未连接电脑 · 先回主页点「连接电脑」");
        statusText.setTextColor(on ? C_ACCENT : C_SUB);
        if (on) {
            hintWarned = false;
            hintText.setText("把手机横放，摄像头对着手和电脑屏幕；先在电脑上选中一个文件。\n"
                    + "只在本机识别手，不显示/不保存/不联网传画面；人脸区域先抹除。");
        } else {
            hintText.setText("手机相机只在本机识别手掌；人脸区域在找手之前先清零，画面不显示、不保存、不传输。");
        }
    }

    private void restartCamera() {
        if (camera != null) {
            camera.stop();
            camera = null;
        }
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return;
        camera = new GestureCamera(this, this);
        camera.start(preferFront);
        if (pointerView != null) pointerView.clear();
    }

    @Override
    protected void onStart() {
        super.onStart();
        IntentFilter f = new IntentFilter(HubService.ACTION_STATE);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(stateReceiver, f, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(stateReceiver, f);
        }
        refreshConnection();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
                && camera == null) {
            restartCamera();
        }
    }

    @Override
    protected void onPause() {
        sendGesture(GestureTracker.HIDE, 0.5f, 0.5f);
        if (camera != null) {
            camera.stop();
            camera = null;
        }
        if (pointerView != null) pointerView.clear();
        super.onPause();
    }

    @Override
    protected void onStop() {
        try {
            unregisterReceiver(stateReceiver);
        } catch (Exception ignored) {
        }
        super.onStop();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_CAM) {
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                restartCamera();
            } else {
                hintText.setText("没有相机权限：手势未开启；可回主页继续用文件传输功能。");
            }
        }
    }

    private boolean sendGesture(String kind, float x, float y) {
        HubService s = HubService.shared;
        if (s == null || !s.isOnline()) return false;
        return s.sendGesture(kind, x, y);
    }

    // ---- GestureCamera.Listener（相机线程回调） ----

    @Override
    public void onScan(GestureVision.Scan scan) {
        final boolean found = scan.handFound;
        final float x = scan.x;
        final float y = scan.y;
        final int state = scan.state;
        runOnUiThread(() -> {
            if (pointerView != null) pointerView.setPointer(found, x, y, state);
        });
    }

    @Override
    public void onEvent(String kind, float x, float y) {
        boolean ok = sendGesture(kind, x, y);
        if (GestureTracker.DROP.equals(kind) || GestureTracker.HIDE.equals(kind)) {
            runOnUiThread(() -> {
                if (pointerView != null) pointerView.clear();
            });
        }
        if (!ok && !GestureTracker.HIDE.equals(kind) && !hintWarned) {
            hintWarned = true;
            runOnUiThread(() -> {
                if (!online) hintText.setText("还没连上电脑：先回主页点「连接电脑」，连上后再回来做手势。");
            });
        }
    }

    @Override
    public void onError(String msg) {
        runOnUiThread(() -> {
            if (hintText != null) hintText.setText("相机不可用：" + msg + "\n仍可用主页的文件传输与悬浮窗。");
        });
    }

    @Override
    public void onReady(boolean front) {
        // 画面不显示，仅用于内部状态；若前置/后置自动回退，同步按钮文案。
        if (front != preferFront) {
            preferFront = front;
            runOnUiThread(this::refreshSwitchLabel);
        }
    }

    /** 只有一个小圆点跟着手走；不画任何相机画面。手离开立刻清空。 */
    private final class PointerView extends View {
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
        private boolean visible;
        private float nx = 0.5f, ny = 0.5f;
        private int state;

        PointerView(Context context) {
            super(context);
            fill.setStyle(Paint.Style.FILL);
            ring.setStyle(Paint.Style.STROKE);
            ring.setStrokeWidth(dp(2.5f));
            ring.setColor(Color.WHITE);
        }

        void setPointer(boolean found, float x, float y, int st) {
            visible = found;
            nx = x;
            ny = y;
            state = st;
            invalidate();
        }

        void clear() {
            if (visible) {
                visible = false;
                invalidate();
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            if (!visible) return;
            float cx = nx * getWidth();
            float cy = ny * getHeight();
            float r = state == GestureVision.OPEN ? dp(13) : dp(9);
            fill.setColor(state == GestureVision.OPEN ? C_ACCENT : 0xFF6A707A);
            canvas.drawCircle(cx, cy, r, fill);
            canvas.drawCircle(cx, cy, r + dp(1.5f), ring);
        }
    }
}