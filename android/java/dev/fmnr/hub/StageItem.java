package dev.fmnr.hub;

import org.json.JSONObject;

/** 中转站里的一条东西：文字或文件（收/发）。 */
public final class StageItem {
    public static final String KIND_TEXT_OUT = "text-out";
    public static final String KIND_TEXT_IN = "text-in";
    public static final String KIND_FILE_OUT = "file-out";
    public static final String KIND_FILE_IN = "file-in";

    public String kind;
    public String text = "";
    /** 文件：发出去的是本地缓存路径或原文件路径；收到的是可打开的 uri 字符串。 */
    public String path = "";
    public String name = "";
    public long size;
    public long time;
    /** 待发 / 已发 / 已收 / 失败 */
    public String status = "";
    /** true 表示直接引用手机原文件（文件管理器加入中转站），发送后不删除原文件。 */
    public boolean keep;

    public boolean isFile() {
        return KIND_FILE_OUT.equals(kind) || KIND_FILE_IN.equals(kind);
    }

    public boolean isIncoming() {
        return KIND_TEXT_IN.equals(kind) || KIND_FILE_IN.equals(kind);
    }

    public String title() {
        return isFile() ? (name == null || name.isEmpty() ? "文件" : name) : (text == null ? "" : text);
    }

    public JSONObject toJson() {
        try {
            JSONObject o = new JSONObject();
            o.put("kind", kind);
            o.put("text", text);
            o.put("path", path);
            o.put("name", name);
            o.put("size", size);
            o.put("time", time);
            o.put("status", status);
            o.put("keep", keep);
            return o;
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    public static StageItem fromJson(JSONObject o) {
        StageItem s = new StageItem();
        s.kind = o.optString("kind", KIND_TEXT_OUT);
        s.text = o.optString("text", "");
        s.path = o.optString("path", "");
        s.name = o.optString("name", "");
        s.size = o.optLong("size", 0);
        s.time = o.optLong("time", 0);
        s.status = o.optString("status", "");
        s.keep = o.optBoolean("keep", false);
        return s;
    }
}