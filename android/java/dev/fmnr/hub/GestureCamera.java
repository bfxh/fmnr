package dev.fmnr.hub;

import android.content.Context;
import android.graphics.ImageFormat;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.Image;
import android.media.ImageReader;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.util.Size;
import android.view.Surface;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.List;

/**
 * Camera2 小帧采集：只取 160×120 的工作帧做本地手势识别，不显示相机画面、不保存、不传输画面。
 * 处理完一帧立刻把工作缓冲清零并关闭 Image。
 */
public final class GestureCamera {
    public interface Listener {
        void onScan(GestureVision.Scan scan);

        void onEvent(String kind, float x, float y);

        void onError(String msg);

        void onReady(boolean front);
    }

    private static final int W = 160;
    private static final int H = 120;
    private static final long MIN_FRAME_MS = 60; // 最多 ~16fps，别让手机发热

    private final Context ctx;
    private final Listener listener;
    private final byte[] rgb = new byte[W * H * 3];
    private final GestureVision.Analyzer analyzer = new GestureVision.Analyzer(W, H);
    private final GestureTracker tracker = new GestureTracker();
    private HandlerThread thread;
    private Handler handler;
    private CameraDevice device;
    private CameraCaptureSession session;
    private ImageReader reader;
    private String cameraId;
    private boolean front;
    private boolean running;
    private int sw = 320;
    private int sh = 240;
    private long lastFrameMs;

    public GestureCamera(Context ctx, Listener listener) {
        this.ctx = ctx.getApplicationContext();
        this.listener = listener;
    }

    public boolean isFront() {
        return front;
    }

    public void start(boolean preferFront) {
        stop();
        running = true;
        thread = new HandlerThread("fmnr-gesture-cam");
        thread.start();
        handler = new Handler(thread.getLooper());
        try {
            CameraManager cm = (CameraManager) ctx.getSystemService(Context.CAMERA_SERVICE);
            if (cm == null) throw new IllegalStateException("没有相机服务");
            chooseCamera(cm, preferFront);
            if (cameraId == null) throw new IllegalStateException("没有可用摄像头");
            CameraCharacteristics ch = cm.getCameraCharacteristics(cameraId);
            StreamConfigurationMap map = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
            Size size = pickSize(map == null ? null : map.getOutputSizes(ImageFormat.YUV_420_888));
            sw = size.getWidth();
            sh = size.getHeight();
            cm.openCamera(cameraId, deviceCallback, handler);
        } catch (SecurityException e) {
            listener.onError("没有相机权限");
        } catch (Exception e) {
            listener.onError(e.getMessage() == null ? "打不开摄像头" : e.getMessage());
        }
    }

    public void stop() {
        running = false;
        try {
            if (session != null) session.close();
        } catch (Exception ignored) {
        }
        try {
            if (device != null) device.close();
        } catch (Exception ignored) {
        }
        try {
            if (reader != null) reader.close();
        } catch (Exception ignored) {
        }
        session = null;
        device = null;
        reader = null;
        if (thread != null) {
            thread.quitSafely();
            try {
                thread.join(400);
            } catch (InterruptedException ignored) {
            }
        }
        thread = null;
        handler = null;
    }

    private void chooseCamera(CameraManager cm, boolean preferFront) throws Exception {
        String[] ids = cm.getCameraIdList();
        String fallback = null;
        for (String id : ids) {
            CameraCharacteristics ch = cm.getCameraCharacteristics(id);
            Integer facing = ch.get(CameraCharacteristics.LENS_FACING);
            boolean isFront = facing != null && facing == CameraCharacteristics.LENS_FACING_FRONT;
            boolean isBack = facing != null && facing == CameraCharacteristics.LENS_FACING_BACK;
            if (fallback == null) fallback = id;
            if (preferFront && isFront) {
                cameraId = id;
                front = true;
                return;
            }
            if (!preferFront && isBack) {
                cameraId = id;
                front = false;
                return;
            }
        }
        cameraId = fallback;
        front = false;
        if (fallback != null) {
            Integer facing = cm.getCameraCharacteristics(fallback).get(CameraCharacteristics.LENS_FACING);
            front = facing != null && facing == CameraCharacteristics.LENS_FACING_FRONT;
        }
    }

    private static Size pickSize(Size[] sizes) {
        if (sizes == null || sizes.length == 0) return new Size(320, 240);
        Size best = sizes[0];
        int bestScore = Integer.MAX_VALUE;
        for (Size s : sizes) {
            int w = Math.max(s.getWidth(), s.getHeight());
            int h = Math.min(s.getWidth(), s.getHeight());
            if (w < 160 || h < 120) continue;
            int score = Math.abs(w - 320) + Math.abs(h - 240);
            if (score < bestScore) {
                bestScore = score;
                best = s;
            }
        }
        return best;
    }

    private final CameraDevice.StateCallback deviceCallback = new CameraDevice.StateCallback() {
        @Override
        public void onOpened(CameraDevice camera) {
            if (!running) {
                camera.close();
                return;
            }
            device = camera;
            try {
                reader = ImageReader.newInstance(sw, sh, ImageFormat.YUV_420_888, 2);
                reader.setOnImageAvailableListener(GestureCamera.this::onImage, handler);
                Surface surface = reader.getSurface();
                camera.createCaptureSession(java.util.Collections.singletonList(surface),
                        new CameraCaptureSession.StateCallback() {
                            @Override
                            public void onConfigured(CameraCaptureSession s) {
                                if (!running) {
                                    s.close();
                                    return;
                                }
                                session = s;
                                try {
                                    CaptureRequest.Builder req = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
                                    req.addTarget(surface);
                                    req.set(CaptureRequest.CONTROL_AF_MODE,
                                            CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO);
                                    s.setRepeatingRequest(req.build(), null, handler);
                                    listener.onReady(front);
                                } catch (Exception e) {
                                    listener.onError("启动摄像头失败");
                                }
                            }

                            @Override
                            public void onConfigureFailed(CameraCaptureSession s) {
                                listener.onError("摄像头配置失败");
                            }
                        }, handler);
            } catch (Exception e) {
                listener.onError("打开摄像头画面失败");
            }
        }

        @Override
        public void onDisconnected(CameraDevice camera) {
            camera.close();
            if (running) listener.onError("摄像头被其他程序占用");
        }

        @Override
        public void onError(CameraDevice camera, int error) {
            camera.close();
            if (running) listener.onError("摄像头不可用");
        }
    };

    private void onImage(ImageReader r) {
        Image img = null;
        try {
            img = r.acquireLatestImage();
            if (img == null || !running) return;
            long now = SystemClock.uptimeMillis();
            if (lastFrameMs != 0 && now - lastFrameMs < MIN_FRAME_MS) return;
            lastFrameMs = now;
            Image.Plane[] p = img.getPlanes();
            if (p.length < 3) return;
            ByteBuffer yb = p[0].getBuffer();
            ByteBuffer ub = p[1].getBuffer();
            ByteBuffer vb = p[2].getBuffer();
            Yuv.downscaleRgb(
                    yb, p[0].getRowStride(), p[0].getPixelStride(),
                    ub, p[1].getRowStride(), p[1].getPixelStride(),
                    vb, p[2].getRowStride(), p[2].getPixelStride(),
                    img.getWidth(), img.getHeight(), rgb, W, H);
            GestureVision.Scan scan = analyzer.analyze(rgb, 1.0f, front);
            listener.onScan(scan);
            GestureTracker.Event ev = tracker.update(scan, now);
            if (ev != null) listener.onEvent(ev.kind, ev.x, ev.y);
        } catch (Exception ignored) {
        } finally {
            if (img != null) img.close();
            // 隐私：这一帧用完立刻清零，不在内存里留画面（人脸区已在分析时先抹掉）。
            Arrays.fill(rgb, (byte) 0);
        }
    }
}