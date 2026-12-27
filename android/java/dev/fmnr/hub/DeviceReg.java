package dev.fmnr.hub;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.os.Build;
import android.os.Build.VERSION;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * 手机设备登记：把厂商、系统包、机型与外壳适配键写入应用私有 device.json（不联网、不上报），
 * 连接电脑时也只发送这些非个人识别信息，供电脑端在已配对手机下显示。
 */
public final class DeviceReg {
    private static volatile DeviceReg instance;

    public final String manufacturer;
    public final String brand;
    public final String model;
    public final String device;
    public final String product;
    public final String hardware;
    public final String android;
    public final String sdk;
    public final String securityPatch;
    public final String display;
    public final String fingerprint;
    public final String appVersion;
    public final String packageName;
    public final String shellSkin = "white-porcelain";
    public final String shellLayout = "phone-hub";
    public final String adapter;
    public final String packageLabel;
    private final long firstSeen;
    private final long lastSeen;
    private final long launches;
    private final File file;

    private DeviceReg(Context ctx) {
        Context app = ctx.getApplicationContext();
        manufacturer = clean(Build.MANUFACTURER);
        brand = clean(Build.BRAND);
        model = clean(Build.MODEL);
        device = clean(Build.DEVICE);
        product = clean(Build.PRODUCT);
        hardware = clean(Build.HARDWARE);
        android = clean(VERSION.RELEASE);
        sdk = String.valueOf(VERSION.SDK_INT);
        securityPatch = VERSION.SDK_INT >= 23 ? clean(VERSION.SECURITY_PATCH) : "";
        display = clean(Build.DISPLAY);
        fingerprint = clean(Build.FINGERPRINT);
        packageName = app.getPackageName();
        String ver = "0.1.0";
        long code = 1;
        try {
            PackageInfo pi = app.getPackageManager().getPackageInfo(packageName, 0);
            if (pi.versionName != null) ver = pi.versionName;
            if (VERSION.SDK_INT >= 28) code = pi.getLongVersionCode();
            else code = pi.versionCode;
        } catch (Exception ignored) {
        }
        appVersion = ver;
        String vend = manufacturer.isEmpty() ? brand : manufacturer;
        adapter = (vend + "-android" + sdk).toLowerCase(Locale.ROOT).replaceAll("\\s+", "-");
        packageLabel = (vend + " " + display).trim();
        file = new File(app.getFilesDir(), "device.json");
        long first = 0;
        long count = 0;
        try {
            if (file.isFile()) {
                String old = new String(java.nio.file.Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
                JSONObject jo = new JSONObject(old);
                first = jo.optLong("first_seen", 0);
                count = jo.optLong("launches", 0);
            }
        } catch (Exception ignored) {
        }
        long now = System.currentTimeMillis() / 1000L;
        firstSeen = first > 0 ? first : now;
        lastSeen = now;
        launches = count + 1;
        write();
    }

    public static DeviceReg get(Context ctx) {
        if (instance == null) {
            synchronized (DeviceReg.class) {
                if (instance == null) instance = new DeviceReg(ctx);
            }
        }
        return instance;
    }

    public static String clean(String s) {
        if (s == null) return "";
        String t = s.trim().replaceAll("[\\r\\n\\t]+", " ");
        return t.length() > 80 ? t.substring(0, 80) : t;
    }

    public String summary() {
        String vend = manufacturer.isEmpty() ? brand : manufacturer;
        String head = (vend + " " + model).trim();
        return head + " · Android " + android + " (SDK " + sdk + ") · " + adapter;
    }

    /** 发给电脑端的非个人识别信息。 */
    public JSONObject infoJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("manufacturer", manufacturer);
            o.put("brand", brand);
            o.put("model", model);
            o.put("device", device);
            o.put("product", product);
            o.put("hardware", hardware);
            o.put("android", android);
            o.put("sdk", sdk);
            o.put("package", packageLabel);
            o.put("display", display);
            o.put("shell", shellSkin);
            o.put("adapter", adapter);
            o.put("app_version", appVersion);
        } catch (Exception ignored) {
        }
        return o;
    }

    public JSONObject fileJson() {
        JSONObject root = new JSONObject();
        try {
            root.put("version", 1);
            JSONObject app = new JSONObject();
            app.put("name", "终 · 中转站");
            app.put("version", appVersion);
            app.put("package", packageName);
            root.put("app", app);
            JSONObject sys = new JSONObject();
            sys.put("os", "android");
            sys.put("os_name", "Android " + android);
            sys.put("os_version", android);
            sys.put("package", packageLabel);
            sys.put("kernel", "");
            String abi = Build.SUPPORTED_ABIS.length > 0 ? Build.SUPPORTED_ABIS[0] : "";
            sys.put("arch", abi);
            sys.put("vendor", manufacturer);
            sys.put("brand", brand);
            sys.put("model", model);
            sys.put("device", device);
            sys.put("product", product);
            sys.put("hardware", hardware);
            sys.put("firmware", display);
            sys.put("hostname", model);
            sys.put("sdk", sdk);
            sys.put("security_patch", securityPatch);
            sys.put("fingerprint", fingerprint);
            root.put("system", sys);
            JSONObject shell = new JSONObject();
            shell.put("skin", shellSkin);
            shell.put("layout", shellLayout);
            shell.put("adapter", adapter);
            root.put("shell", shell);
            root.put("first_seen", firstSeen);
            root.put("last_seen", lastSeen);
            root.put("launches", launches);
        } catch (Exception ignored) {
        }
        return root;
    }

    private void write() {
        try {
            byte[] data = fileJson().toString(2).getBytes(StandardCharsets.UTF_8);
            File tmp = new File(file.getParentFile(), "device.json.tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(data);
            }
            if (file.exists()) // noinspection ResultOfMethodCallIgnored
                file.delete();
            //noinspection ResultOfMethodCallIgnored
            tmp.renameTo(file);
        } catch (Exception ignored) {
        }
    }
}