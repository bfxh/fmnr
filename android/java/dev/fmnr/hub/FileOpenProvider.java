package dev.fmnr.hub;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;

/** 只读、仅本应用可授权访问：cache/remote、cache/outbox、兜底下载目录，以及手机存储里的本地文件。 */
public class FileOpenProvider extends ContentProvider {
    @Override
    public boolean onCreate() {
        return true;
    }

    private File resolve(Uri uri) throws FileNotFoundException {
        Context ctx = getContext();
        if (ctx == null) throw new FileNotFoundException("无上下文");
        java.util.List<String> seg = uri.getPathSegments();
        // content://dev.fmnr.hub.files/local?p=<绝对路径>：用于打开/分享手机里的任意文件（受存储根目录约束）。
        if (seg != null && seg.size() == 1 && "local".equals(seg.get(0))) {
            String raw = uri.getQueryParameter("p");
            if (raw == null || raw.isEmpty()) throw new FileNotFoundException("缺少路径");
            try {
                File f = new File(raw).getCanonicalFile();
                boolean allowed = false;
                for (Storage.Volume v : Storage.volumes(ctx)) {
                    String root = v.root.getCanonicalPath();
                    if (f.getPath().equals(root) || f.getPath().startsWith(root + File.separator)) {
                        allowed = true;
                        break;
                    }
                }
                if (!allowed) throw new FileNotFoundException("文件不可访问");
                if (!f.isFile()) throw new FileNotFoundException("文件不存在");
                return f;
            } catch (FileNotFoundException e) {
                throw e;
            } catch (Exception e) {
                throw new FileNotFoundException("路径不合法");
            }
        }
        if (seg == null || seg.size() != 2) throw new FileNotFoundException("路径不对");
        String key = seg.get(0);
        String name = seg.get(1);
        if (name.isEmpty() || name.equals(".") || name.equals("..") || name.contains("/") || name.contains("\\") || name.indexOf('\0') >= 0) {
            throw new FileNotFoundException("文件名不合法");
        }
        File base;
        if ("cache".equals(key)) {
            base = HubFiles.remoteDir(ctx);
        } else if ("outbox".equals(key)) {
            base = HubFiles.outboxDir(ctx);
        } else if ("files".equals(key)) {
            base = ctx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
            if (base == null) base = new File(ctx.getFilesDir(), "Download");
        } else {
            throw new FileNotFoundException("未知目录");
        }
        try {
            File dir = base.getCanonicalFile();
            File f = new File(dir, name).getCanonicalFile();
            if (!dir.equals(f.getParentFile()) || !f.isFile()) throw new FileNotFoundException("文件不存在");
            return f;
        } catch (FileNotFoundException e) {
            throw e;
        } catch (Exception e) {
            throw new FileNotFoundException("路径不合法");
        }
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (mode != null && !mode.equals("r")) throw new SecurityException("只读");
        File f = resolve(uri);
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public String getType(Uri uri) {
        String path = uri.getLastPathSegment();
        if (path == null) path = "";
        if ("local".equals(path)) {
            String raw = uri.getQueryParameter("p");
            if (raw != null) path = raw;
        }
        return HubConn.guessMime(path);
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        try {
            File f = resolve(uri);
            MatrixCursor c = new MatrixCursor(new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE});
            c.addRow(new Object[]{f.getName(), f.length()});
            return c;
        } catch (Exception e) {
            return null;
        }
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        return 0;
    }
}