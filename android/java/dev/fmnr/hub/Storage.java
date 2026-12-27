package dev.fmnr.hub;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URLEncoder;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;

/** 手机本地文件管理：存储设备枚举、目录列表、快速搜索、类型识别、复制移动与打开/分享。 */
public final class Storage {
    public static final int K_FOLDER = 0;
    public static final int K_IMAGE = 1;
    public static final int K_VIDEO = 2;
    public static final int K_AUDIO = 3;
    public static final int K_DOC = 4;
    public static final int K_PPT = 5;
    public static final int K_SHEET = 6;
    public static final int K_ARCHIVE = 7;
    public static final int K_APK = 8;
    public static final int K_CODE = 9;
    public static final int K_OTHER = 10;

    private Storage() {
    }

    public static final class Volume {
        public File root;
        public String label;

        public Volume(File root, String label) {
            this.root = root;
            this.label = label;
        }
    }

    public static boolean hasPermission(Context c) {
        if (Build.VERSION.SDK_INT >= 30) return Environment.isExternalStorageManager();
        return c.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
    }

    public static List<Volume> volumes(Context c) {
        LinkedHashSet<String> roots = new LinkedHashSet<>();
        try {
            File primary = Environment.getExternalStorageDirectory();
            if (primary != null && primary.exists()) roots.add(primary.getAbsolutePath());
        } catch (Exception ignored) {
        }
        try {
            File[] dirs = c.getExternalFilesDirs(null);
            if (dirs != null) {
                for (File d : dirs) {
                    if (d == null) continue;
                    String p = d.getAbsolutePath();
                    int cut = p.indexOf("/Android/data/");
                    if (cut > 0) p = p.substring(0, cut);
                    File root = new File(p);
                    if (root.exists() && root.canRead()) roots.add(root.getAbsolutePath());
                }
            }
        } catch (Exception ignored) {
        }
        List<Volume> out = new ArrayList<>();
        int i = 0;
        for (String r : roots) {
            File f = new File(r);
            String label;
            if (i == 0) label = "手机存储";
            else if (f.getAbsolutePath().contains("/storage/")) label = "存储卡 " + (i + 1);
            else label = "外部存储 " + (i + 1);
            out.add(new Volume(f, label));
            i++;
        }
        if (out.isEmpty()) {
            File fb = c.getExternalFilesDir(null);
            if (fb == null) fb = c.getFilesDir();
            out.add(new Volume(fb, "本机文件"));
        }
        return out;
    }

    /** 默认浏览主存储（手机存储）。 */
    public static Volume primary(Context c) {
        List<Volume> vs = volumes(c);
        for (Volume v : vs) {
            if ("手机存储".equals(v.label)) return v;
        }
        return vs.get(0);
    }

    public static List<File> list(File dir) {
        List<File> out = new ArrayList<>();
        if (dir == null) return out;
        File[] arr = dir.listFiles();
        if (arr == null) return out;
        for (File f : arr) {
            if (f == null) continue;
            String n = f.getName();
            if (n.startsWith(".")) continue;
            out.add(f);
        }
        Collections.sort(out, (a, b) -> {
            boolean da = a.isDirectory(), db = b.isDirectory();
            if (da != db) return da ? -1 : 1;
            return a.getName().compareToIgnoreCase(b.getName());
        });
        return out;
    }

    /** 在指定存储卷里按文件名搜索（最多 300 条，跳过隐藏目录与 Android/data、obb）。 */
    public static List<File> search(List<Volume> vols, String query, int limit) {
        List<File> out = new ArrayList<>();
        String q = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        if (q.isEmpty()) return out;
        ArrayDeque<File> queue = new ArrayDeque<>();
        for (Volume v : vols) {
            if (v != null && v.root != null && v.root.canRead()) queue.offer(v.root);
        }
        int visited = 0;
        while (!queue.isEmpty() && out.size() < limit && visited < 80000) {
            File dir = queue.poll();
            File[] arr;
            try {
                arr = dir.listFiles();
            } catch (Exception e) {
                continue;
            }
            if (arr == null) continue;
            visited++;
            for (File f : arr) {
                if (f == null) continue;
                String n = f.getName();
                if (n.startsWith(".")) continue;
                if (n.toLowerCase(Locale.ROOT).contains(q)) out.add(f);
                if (out.size() >= limit) break;
                if (f.isDirectory() && !"Android".equals(n) && !"node_modules".equals(n)) {
                    // 不展开会触发 Scoped Storage 报错或海量遍历的目录
                    if ("/Android/data".equals(f.getAbsolutePath()) || "/Android/obb".equals(f.getAbsolutePath())) {
                        continue;
                    }
                    queue.offer(f);
                }
            }
        }
        return out;
    }

    public static int kind(File f) {
        if (f.isDirectory()) return K_FOLDER;
        String n = f.getName().toLowerCase(Locale.ROOT);
        int dot = n.lastIndexOf('.');
        String e = dot >= 0 ? n.substring(dot + 1) : "";
        if (in(e, "jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif", "avif", "raw", "dng")) return K_IMAGE;
        if (in(e, "mp4", "mkv", "mov", "avi", "webm", "3gp", "m4v", "flv", "ts", "wmv")) return K_VIDEO;
        if (in(e, "mp3", "flac", "wav", "aac", "ogg", "m4a", "wma", "ape", "opus", "amr")) return K_AUDIO;
        if (in(e, "ppt", "pptx", "key")) return K_PPT;
        if (in(e, "xls", "xlsx", "csv", "numbers")) return K_SHEET;
        if (in(e, "zip", "rar", "7z", "tar", "gz", "bz2", "xz", "iso")) return K_ARCHIVE;
        if ("apk".equals(e) || "xapk".equals(e)) return K_APK;
        if (in(e, "pdf", "doc", "docx", "txt", "md", "rtf", "epub", "mobi", "azw3", "log")) return K_DOC;
        if (in(e, "json", "xml", "html", "htm", "js", "ts", "java", "kt", "py", "rs", "c", "cpp", "h", "css", "sh", "yml", "yaml", "toml")) return K_CODE;
        return K_OTHER;
    }

    private static boolean in(String e, String... set) {
        for (String s : set) if (s.equals(e)) return true;
        return false;
    }

    public static String glyph(int kind) {
        switch (kind) {
            case K_FOLDER:
                return "📁";
            case K_IMAGE:
                return "🖼";
            case K_VIDEO:
                return "🎬";
            case K_AUDIO:
                return "🎵";
            case K_PPT:
                return "📽";
            case K_SHEET:
                return "📊";
            case K_ARCHIVE:
                return "🗜";
            case K_APK:
                return "🤖";
            case K_DOC:
                return "📄";
            case K_CODE:
                return "⌘";
            default:
                return "📄";
        }
    }

    /** 图标底色渐变（两色）。 */
    public static int[] colors(int kind) {
        switch (kind) {
            case K_FOLDER:
                return new int[]{0xFF6EC6FF, 0xFF0A84FF};
            case K_IMAGE:
                return new int[]{0xFFFFC46B, 0xFFFF7A59};
            case K_VIDEO:
                return new int[]{0xFFB69CFF, 0xFF7B61FF};
            case K_AUDIO:
                return new int[]{0xFFFF8FB8, 0xFFFF4D8D};
            case K_PPT:
                return new int[]{0xFFFFB36B, 0xFFFF7A1A};
            case K_SHEET:
                return new int[]{0xFF62E08A, 0xFF1DB954};
            case K_ARCHIVE:
                return new int[]{0xFFB8A78E, 0xFF8A7350};
            case K_APK:
                return new int[]{0xFF62D8C9, 0xFF12A594};
            case K_DOC:
                return new int[]{0xFF9BC7FF, 0xFF4A90E2};
            case K_CODE:
                return new int[]{0xFF8E9AAF, 0xFF556070};
            default:
                return new int[]{0xFFD2D2D8, 0xFF9C9CA6};
        }
    }

    public static String humanPath(File f) {
        if (f == null) return "";
        String p = f.getAbsolutePath();
        try {
            String root = Environment.getExternalStorageDirectory().getAbsolutePath();
            if (p.startsWith(root)) return "手机存储" + p.substring(root.length());
        } catch (Exception ignored) {
        }
        return p;
    }

    public static String parentLabel(File f, List<Volume> vols) {
        if (f == null) return "";
        String p = f.getParent();
        if (p == null) return "";
        for (Volume v : vols) {
            String root = v.root.getAbsolutePath();
            if (p.equals(root)) return v.label;
            if (p.startsWith(root + "/")) {
                return v.label + p.substring(root.length());
            }
        }
        return p;
    }

    public static String fmtTime(long t) {
        if (t <= 0) return "";
        try {
            Date d = new Date(t);
            SimpleDateFormat now = new SimpleDateFormat("yyyyMMdd", Locale.ROOT);
            if (now.format(d).equals(now.format(new Date()))) {
                return new SimpleDateFormat("HH:mm", Locale.ROOT).format(d);
            }
            return new SimpleDateFormat("MM-dd HH:mm", Locale.ROOT).format(d);
        } catch (Exception e) {
            return "";
        }
    }

    public static Uri localUri(File f) {
        try {
            return Uri.parse("content://" + HubFiles.AUTHORITY + "/local?p="
                    + URLEncoder.encode(f.getAbsolutePath(), "UTF-8"));
        } catch (Exception e) {
            return Uri.parse("content://" + HubFiles.AUTHORITY + "/local?p="
                    + Uri.encode(f.getAbsolutePath()));
        }
    }

    public static void open(Context ctx, File f) {
        HubFiles.openUri(ctx, localUri(f), HubConn.guessMime(f.getName()));
    }

    public static void share(Context ctx, File f) {
        try {
            Intent i = new Intent(Intent.ACTION_SEND);
            i.setType(HubConn.guessMime(f.getName()));
            i.putExtra(Intent.EXTRA_STREAM, localUri(f));
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            Intent chooser = Intent.createChooser(i, "分享 " + f.getName());
            if (!(ctx instanceof android.app.Activity)) {
                chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            }
            ctx.startActivity(chooser);
        } catch (Exception e) {
            android.widget.Toast.makeText(ctx, "没有可分享的应用", android.widget.Toast.LENGTH_SHORT).show();
        }
    }

    /** 移动/复制到目标目录；重名自动加 -2。跨卷 rename 失败时退化为复制+删除。返回最终文件。 */
    public static File moveOrCopy(File src, File destDir, boolean move) throws IOException {
        if (src == null || destDir == null) throw new IOException("参数为空");
        if (!destDir.isDirectory()) throw new IOException("目标不是文件夹");
        File destRoot;
        try {
            destRoot = destDir.getCanonicalFile();
        } catch (Exception e) {
            destRoot = destDir;
        }
        if (src.isDirectory()) {
            try {
                File srcCanon = src.getCanonicalFile();
                if (destRoot.getAbsolutePath().startsWith(srcCanon.getAbsolutePath() + File.separator)
                        || destRoot.equals(srcCanon)) {
                    throw new IOException("不能移动到自身里面");
                }
            } catch (IOException e) {
                throw e;
            } catch (Exception ignored) {
            }
        }
        if (src.getParentFile() != null && src.getParentFile().getAbsolutePath().equals(destDir.getAbsolutePath())) {
            // 同目录移动/复制：复制生成副本，移动保持原位
            if (move) return src;
        }
        File dest = uniqueName(destDir, src.getName());
        if (move && src.renameTo(dest)) return dest;
        copyRecursive(src, dest);
        if (move) deleteRecursive(src);
        return dest;
    }

    public static File uniqueName(File dir, String name) {
        File first = new File(dir, name);
        if (!first.exists()) return first;
        String stem = name, ext = "";
        int dot = name.lastIndexOf('.');
        if (dot > 0) {
            stem = name.substring(0, dot);
            ext = name.substring(dot);
        }
        for (int i = 2; i < 100000; i++) {
            File c = new File(dir, stem + "-" + i + ext);
            if (!c.exists()) return c;
        }
        return new File(dir, stem + "-" + System.currentTimeMillis() + ext);
    }

    public static void copyRecursive(File src, File dst) throws IOException {
        if (src.isDirectory()) {
            if (!dst.mkdirs() && !dst.isDirectory()) throw new IOException("建不了文件夹：" + dst.getName());
            File[] arr = src.listFiles();
            if (arr != null) {
                for (File f : arr) copyRecursive(f, new File(dst, f.getName()));
            }
            return;
        }
        File parent = dst.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        try (InputStream in = new FileInputStream(src); OutputStream out = new FileOutputStream(dst)) {
            byte[] buf = new byte[128 * 1024];
            int r;
            while ((r = in.read(buf)) >= 0) out.write(buf, 0, r);
        }
    }

    public static boolean deleteRecursive(File f) {
        if (f == null || !f.exists()) return true;
        if (f.isDirectory()) {
            File[] arr = f.listFiles();
            if (arr != null) {
                for (File c : arr) deleteRecursive(c);
            }
        }
        return f.delete();
    }

    /** 目录选择用：目标目录下可选的子文件夹（不含隐藏与 Android/data）。 */
    public static List<File> childDirs(File dir) {
        List<File> out = new ArrayList<>();
        File[] arr = dir == null ? null : dir.listFiles();
        if (arr == null) return out;
        for (File f : arr) {
            if (f.isDirectory() && !f.getName().startsWith(".") && !"Android".equals(f.getName())) out.add(f);
        }
        Collections.sort(out, (a, b) -> a.getName().compareToIgnoreCase(b.getName()));
        return out;
    }
}