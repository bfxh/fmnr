package dev.fmnr.hub;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;

/** 本地配置：身份种子、设备名、已配对电脑、开关。 */
public final class Prefs implements HubConn.PeerStore {
    private static final String FILE = "hub";
    private static volatile Prefs instance;

    private final SharedPreferences sp;

    private Prefs(Context ctx) {
        this.sp = ctx.getApplicationContext().getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    public static Prefs get(Context ctx) {
        if (instance == null) {
            synchronized (Prefs.class) {
                if (instance == null) instance = new Prefs(ctx);
            }
        }
        return instance;
    }

    public synchronized Crypto.Identity identity() {
        String hex = sp.getString("seed", null);
        byte[] seed = Crypto.unhex(hex == null ? "" : hex);
        if (seed == null || seed.length != 32) {
            Crypto.Identity id = Crypto.Identity.generate();
            sp.edit().putString("seed", Crypto.hex(id.seed)).apply();
            return id;
        }
        return Crypto.Identity.fromSeed(seed);
    }

    public String deviceName() {
        String n = sp.getString("device_name", null);
        if (n != null && !n.trim().isEmpty()) return n.trim();
        String model = (Build.MANUFACTURER + " " + Build.MODEL).trim();
        if (model.split("\\s+").length >= 2 && model.toLowerCase(java.util.Locale.ROOT).startsWith(Build.MANUFACTURER.toLowerCase(java.util.Locale.ROOT))) {
            return model;
        }
        return model.isEmpty() ? "安卓手机" : model;
    }

    public void setDeviceName(String name) {
        String t = Crypto.truncateName(name);
        sp.edit().putString("device_name", t).apply();
    }

    /** 先记住目标地址，握手显示确认码时 UI 才能展示是哪台电脑。 */
    public void setTarget(String host, int port) {
        sp.edit().putString("peer_host", host).putInt("peer_port", port).apply();
    }

    public boolean hasPeer() {
        String id = sp.getString("peer_id", null);
        String pub = sp.getString("peer_pub", null);
        return id != null && !id.isEmpty() && pub != null && !pub.isEmpty();
    }

    public String peerId() {
        return sp.getString("peer_id", "");
    }

    public String peerPub() {
        return sp.getString("peer_pub", "");
    }

    public String peerName() {
        return sp.getString("peer_name", "电脑");
    }

    public String peerHost() {
        return sp.getString("peer_host", "");
    }

    public int peerPort() {
        return sp.getInt("peer_port", 47655);
    }

    public void clearPeer() {
        sp.edit().remove("peer_id").remove("peer_pub").remove("peer_name").remove("peer_host").remove("peer_port").apply();
    }

    public boolean autoSend() {
        return sp.getBoolean("auto_send", true);
    }

    public void setAutoSend(boolean v) {
        sp.edit().putBoolean("auto_send", v).apply();
    }

    public boolean overlayEnabled() {
        return sp.getBoolean("overlay_on", false);
    }

    public void setOverlayEnabled(boolean v) {
        sp.edit().putBoolean("overlay_on", v).apply();
    }

    public boolean gestureFront() {
        return sp.getBoolean("gesture_front", false);
    }

    public void setGestureFront(boolean v) {
        sp.edit().putBoolean("gesture_front", v).apply();
    }

    @Override
    public boolean isPaired(String id, String pubHex) {
        return id != null && id.equals(peerId()) && pubHex != null && pubHex.equalsIgnoreCase(peerPub());
    }

    @Override
    public synchronized void savePeer(String id, String pubHex, String name) {
        sp.edit()
                .putString("peer_id", id)
                .putString("peer_pub", pubHex)
                .putString("peer_name", name == null || name.isEmpty() ? "电脑" : name)
                .apply();
    }

    public String stageJson() {
        return sp.getString("stage", "[]");
    }

    public void saveStageJson(String json) {
        sp.edit().putString("stage", json).apply();
    }
}