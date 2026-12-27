package dev.fmnr.hub;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * 轻量快转：图片 → PNG / JPEG / WebP，文本 → UTF-8 / GBK。
 * 全部在本机内存/磁盘完成，结果另存同目录（重名自动 -2），原文件不动；无第三方依赖。
 */
public final class FlowConvert {
    public static final class Format {
        public final String id;
        public final String label;
        public final String sub;

        Format(String id, String label, String sub) {
            this.id = id;
            this.label = label;
            this.sub = sub;
        }
    }

    private static final String[] IMAGE_EXT = {
            "jpg", "jpeg", "png", "webp", "bmp", "gif", "heic", "heif", "avif", "dng", "raw"
    };
    private static final String[] TEXT_EXT = {
            "txt", "md", "json", "xml", "csv", "log", "yml", "yaml", "toml", "ini", "conf",
            "properties", "html", "htm", "css", "js", "ts", "java", "kt", "py", "rs", "c",
            "cpp", "h", "sh", "sql", "srt", "ass"
    };

    private FlowConvert() {
    }

    private static String ext(File f) {
        String n = f.getName().toLowerCase(Locale.ROOT);
        int d = n.lastIndexOf('.');
        return d >= 0 ? n.substring(d + 1) : "";
    }

    private static boolean in(String e, String[] arr) {
        for (String s : arr) if (s.equals(e)) return true;
        return false;
    }

    public static boolean isImage(File f) {
        return f != null && !f.isDirectory() && in(ext(f), IMAGE_EXT);
    }

    public static boolean isText(File f) {
        return f != null && !f.isDirectory() && in(ext(f), TEXT_EXT);
    }

    /** 该文件可转的目标格式；空列表表示暂不支持。 */
    public static List<Format> options(File f) {
        List<Format> out = new ArrayList<>();
        if (f == null || f.isDirectory()) return out;
        String e = ext(f);
        if (in(e, IMAGE_EXT)) {
            out.add(new Format("png", "PNG", "无损 · 大"));
            out.add(new Format("jpg", "JPEG", "90% · 通用"));
            out.add(new Format("webp", "WebP", "小 · 现代"));
        } else if (in(e, TEXT_EXT)) {
            out.add(new Format("utf8", "UTF-8", "跨平台"));
            out.add(new Format("gbk", "GBK", "旧软件"));
        }
        return out;
    }

    private static String stem(File f) {
        String n = f.getName();
        int d = n.lastIndexOf('.');
        return d > 0 ? n.substring(0, d) : n;
    }

    public static File convert(File src, Format fmt) throws IOException {
        if (src == null || !src.isFile()) throw new IOException("原文件不存在");
        if (fmt == null) throw new IOException("没有选择格式");
        if (isImage(src)) {
            return convertImage(src, fmt);
        }
        if (isText(src)) {
            return convertText(src, fmt);
        }
        throw new IOException("暂只支持图片和文本转格式");
    }

    private static File convertImage(File src, FlowConvert.Format fmt) throws IOException {
        Bitmap.CompressFormat cf;
        String ext;
        int quality;
        if ("png".equals(fmt.id)) {
            cf = Bitmap.CompressFormat.PNG;
            ext = "png";
            quality = 100;
        } else if ("jpg".equals(fmt.id)) {
            cf = Bitmap.CompressFormat.JPEG;
            ext = "jpg";
            quality = 90;
        } else if ("webp".equals(fmt.id)) {
            cf = Bitmap.CompressFormat.WEBP;
            ext = "webp";
            quality = 90;
        } else {
            throw new IOException("不支持的图片格式");
        }
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(src.getAbsolutePath(), bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw new IOException("解码不了这张图片");
        }
        long pixels = (long) bounds.outWidth * (long) bounds.outHeight;
        if (pixels > 64_000_000L) {
            throw new IOException("图片太大（超过 6400 万像素），暂不转换以控制内存");
        }
        BitmapFactory.Options opt = new BitmapFactory.Options();
        opt.inPreferredConfig = Bitmap.Config.ARGB_8888;
        Bitmap bmp;
        try {
            bmp = BitmapFactory.decodeFile(src.getAbsolutePath(), opt);
        } catch (OutOfMemoryError e) {
            throw new IOException("图片太大，内存不足");
        }
        if (bmp == null) throw new IOException("解码不了这张图片");
        Bitmap outBmp = bmp;
        try {
            if ("jpg".equals(fmt.id) && bmp.hasAlpha()) {
                try {
                    Bitmap white = Bitmap.createBitmap(bmp.getWidth(), bmp.getHeight(), Bitmap.Config.ARGB_8888);
                    Canvas canvas = new Canvas(white);
                    canvas.drawColor(Color.WHITE);
                    canvas.drawBitmap(bmp, 0, 0, null);
                    outBmp = white;
                } catch (OutOfMemoryError oom) {
                    throw new IOException("图片太大，内存不足");
                }
            }
            File dir = src.getParentFile();
            if (dir == null) throw new IOException("原文件目录不可用");
            File out = Storage.uniqueName(dir, stem(src) + "-" + fmt.id + "." + ext);
            boolean ok;
            try (FileOutputStream fos = new FileOutputStream(out)) {
                ok = outBmp.compress(cf, quality, fos);
                fos.flush();
            } catch (Exception e) {
                //noinspection ResultOfMethodCallIgnored
                out.delete();
                throw new IOException("写入失败：" + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
            }
            if (!ok) {
                //noinspection ResultOfMethodCallIgnored
                out.delete();
                throw new IOException("编码失败");
            }
            return out;
        } finally {
            if (outBmp != bmp) outBmp.recycle();
            bmp.recycle();
        }
    }

    private static String decodeStrict(byte[] data, Charset cs) throws CharacterCodingException {
        CharsetDecoder dec = cs.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        return dec.decode(ByteBuffer.wrap(data)).toString();
    }

    private static String decodeBest(byte[] data) {
        if (data.length >= 2) {
            int b0 = data[0] & 0xFF, b1 = data[1] & 0xFF;
            if (b0 == 0xFF && b1 == 0xFE) {
                return new String(data, 2, data.length - 2, StandardCharsets.UTF_16LE);
            }
            if (b0 == 0xFE && b1 == 0xFF) {
                return new String(data, 2, data.length - 2, StandardCharsets.UTF_16BE);
            }
        }
        try {
            return decodeStrict(data, StandardCharsets.UTF_8);
        } catch (Exception ignored) {
        }
        try {
            return decodeStrict(data, Charset.forName("GBK"));
        } catch (Exception ignored) {
        }
        return new String(data, StandardCharsets.UTF_8);
    }

    private static byte[] readAll(File f, long max) throws IOException {
        if (f.length() > max) throw new IOException("文本超过 30 MB，暂不转换");
        try (FileInputStream in = new FileInputStream(f);
             ByteArrayOutputStream bos = new ByteArrayOutputStream((int) Math.min(Math.max(f.length(), 1024), 4 * 1024 * 1024))) {
            byte[] buf = new byte[64 * 1024];
            int r;
            while ((r = in.read(buf)) >= 0) bos.write(buf, 0, r);
            return bos.toByteArray();
        }
    }

    private static File convertText(File src, FlowConvert.Format fmt) throws IOException {
        Charset target;
        String tag;
        if ("utf8".equals(fmt.id)) {
            target = StandardCharsets.UTF_8;
            tag = "utf8";
        } else if ("gbk".equals(fmt.id)) {
            try {
                target = Charset.forName("GBK");
            } catch (Exception e) {
                throw new IOException("这台设备没有 GBK 编码支持");
            }
            tag = "gbk";
        } else {
            throw new IOException("不支持的文本编码");
        }
        byte[] all = readAll(src, 30L * 1024 * 1024);
        String text = decodeBest(all);
        byte[] encoded = text.getBytes(target);
        File dir = src.getParentFile();
        if (dir == null) throw new IOException("原文件目录不可用");
        String origExt = ext(src);
        if (origExt.isEmpty()) origExt = "txt";
        File out = Storage.uniqueName(dir, stem(src) + "-" + tag + "." + origExt);
        try (FileOutputStream fos = new FileOutputStream(out)) {
            fos.write(encoded);
            fos.flush();
        } catch (Exception e) {
            //noinspection ResultOfMethodCallIgnored
            out.delete();
            throw new IOException("写入失败");
        }
        return out;
    }

    /** 给界面显示的小标签，例如 "图片 · PNG / JPEG / WebP"。 */
    public static String summary(File f) {
        List<Format> opts = options(f);
        if (opts.isEmpty()) return "暂不支持";
        StringBuilder sb = new StringBuilder();
        for (Format o : opts) {
            if (sb.length() > 0) sb.append(" / ");
            sb.append(o.label);
        }
        return sb.toString();
    }
}