package dev.fmnr.hub;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Locale;

/** 手机上的文件落地：收到的进系统「下载/fmnr」，发出去的暂存在应用缓存 outbox。 */
public final class HubFiles {
    public static final String AUTHORITY = "dev.fmnr.hub.files";

    private HubFiles() {}

    public static final class OutFile {
        public File file;
        public String name;
        public long size;
    }

    public static File outboxDir(Context ctx) {
        File d = new File(ctx.getCacheDir(), "outbox");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    public static File remoteDir(Context ctx) {
        File d = new File(ctx.getCacheDir(), "remote");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    public static String cleanName(String name) {
        if (name == null) return "file";
        int cut = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
        String base = (cut >= 0 ? name.substring(cut + 1) : name).trim();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < base.length() && sb.length() < 160; i++) {
            char c = base.charAt(i);
            if (c < 32 || "<>:\"|?*".indexOf(c) >= 0) continue;
            sb.append(c);
        }
        String s = sb.toString().trim();
        while (s.startsWith(".")) s = s.substring(1);
        return s.isEmpty() ? "file" : s;
    }

    public static File uniqueFile(File dir, String name) {
        String clean = cleanName(name);
        File first = new File(dir, clean);
        if (!first.exists()) return first;
        String stem = clean;
        String ext = "";
        int dot = clean.lastIndexOf('.');
        if (dot > 0) {
            stem = clean.substring(0, dot);
            ext = clean.substring(dot);
        }
        for (int i = 2; i < 100000; i++) {
            File c = new File(dir, stem + "-" + i + ext);
            if (!c.exists()) return c;
        }
        return new File(dir, stem + "-" + System.currentTimeMillis() + ext);
    }

    public static String queryName(Context ctx, Uri uri, String fallback) {
        try (Cursor c = ctx.getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                String n = c.getString(0);
                if (n != null && !n.trim().isEmpty()) return n;
            }
        } catch (Exception ignored) {
        }
        String last = uri.getLastPathSegment();
        return last == null || last.isEmpty() ? fallback : last;
    }

    public static long querySize(Context ctx, Uri uri) {
        try (Cursor c = ctx.getContentResolver().query(uri, new String[]{OpenableColumns.SIZE}, null, null, null)) {
            if (c != null && c.moveToFirst() && !c.isNull(0)) return c.getLong(0);
        } catch (Exception ignored) {
        }
        return -1;
    }

    /** 把分享/拖进来的内容复制到 outbox（拿到稳定文件名和真实字节数，发送时不再依赖原始权限）。 */
    public static OutFile copyToOutbox(Context ctx, Uri uri) throws IOException {
        String name = cleanName(queryName(ctx, uri, "file"));
        File dir = outboxDir(ctx);
        File dest = uniqueFile(dir, name);
        long n = 0;
        try (InputStream in = ctx.getContentResolver().openInputStream(uri)) {
            if (in == null) throw new IOException("打不开这个文件");
            try (OutputStream out = new FileOutputStream(dest)) {
                byte[] buf = new byte[128 * 1024];
                int r;
                while ((r = in.read(buf)) >= 0) {
                    out.write(buf, 0, r);
                    n += r;
                }
            }
        } catch (IOException e) {
            dest.delete();
            throw e;
        }
        OutFile of = new OutFile();
        of.file = dest;
        of.name = dest.getName();
        of.size = n;
        return of;
    }

    /** 收到的文件落到系统「下载/fmnr」，返回可直接打开的 uri 字符串。 */
    public static String saveIncoming(Context ctx, String name, File tmp) throws IOException {
        String clean = cleanName(name);
        if (Build.VERSION.SDK_INT >= 29) {
            ContentValues v = new ContentValues();
            v.put(MediaStore.Downloads.DISPLAY_NAME, clean);
            v.put(MediaStore.Downloads.MIME_TYPE, HubConn.guessMime(clean));
            v.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/fmnr");
            v.put(MediaStore.Downloads.IS_PENDING, 1);
            ContentResolver cr = ctx.getContentResolver();
            Uri uri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
            if (uri != null) {
                try (InputStream in = new FileInputStream(tmp);
                     OutputStream out = cr.openOutputStream(uri)) {
                    if (out == null) throw new IOException("写不进下载目录");
                    byte[] buf = new byte[128 * 1024];
                    int r;
                    while ((r = in.read(buf)) >= 0) out.write(buf, 0, r);
                } catch (IOException e) {
                    try {
                        cr.delete(uri, null, null);
                    } catch (Exception ignored) {
                    }
                    throw e;
                }
                ContentValues done = new ContentValues();
                done.put(MediaStore.Downloads.IS_PENDING, 0);
                cr.update(uri, done, null, null);
                tmp.delete();
                return uri.toString();
            }
        }
        File dir = ctx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
        if (dir == null) dir = new File(ctx.getFilesDir(), "Download");
        if (!dir.exists()) dir.mkdirs();
        File dest = uniqueFile(dir, clean);
        if (!tmp.renameTo(dest)) {
            try (InputStream in = new FileInputStream(tmp); OutputStream out = new FileOutputStream(dest)) {
                byte[] buf = new byte[128 * 1024];
                int r;
                while ((r = in.read(buf)) >= 0) out.write(buf, 0, r);
            }
            tmp.delete();
        }
        return "content://" + AUTHORITY + "/files/" + Uri.encode(dest.getName());
    }

    public static Uri uriForRemote(File f) {
        return Uri.parse("content://" + AUTHORITY + "/cache/" + Uri.encode(f.getName()));
    }

    public static void openUri(Context ctx, Uri uri, String mime) {
        try {
            Intent i = new Intent(Intent.ACTION_VIEW);
            String m = mime == null || mime.isEmpty() ? "application/octet-stream" : mime;
            i.setDataAndType(uri, m);
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            if (!(ctx instanceof android.app.Activity)) {
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            }
            ctx.startActivity(i);
        } catch (Exception e) {
            String m = mime == null ? "" : mime;
            String tip = "application/octet-stream".equals(m) ? "（未知格式，手机里可能没有对应应用）" : "";
            FlowNotice.show(ctx, "没有能打开这种文件的应用" + tip);
        }
    }

    public static String fmtSize(long n) {
        if (n < 1024) return n + " B";
        double kb = n / 1024.0;
        if (kb < 1024) return String.format(Locale.ROOT, "%.1f KB", kb);
        double mb = kb / 1024.0;
        if (mb < 1024) return String.format(Locale.ROOT, "%.1f MB", mb);
        return String.format(Locale.ROOT, "%.2f GB", mb / 1024.0);
    }
}