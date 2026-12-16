//! 快而小的「基础工具」：文本转 UTF-8 副本、图片转 PNG/JPEG 副本。
//!
//! 规则只有四条：
//! 1. 永远写同目录新文件，原文件不动；重名自动加 `-2`、`-3`。
//! 2. 先写 `.tmp` 再 rename，不留半截文件。
//! 3. 编码求快：PNG 用 Fast/Sub，JPEG 固定 q88；不做放大、不做锐化、不调色。
//! 4. 在后台线程跑，界面不等它；做完状态栏一句话 + 刷新列表。

use std::fs::File;
use std::io::{BufWriter, Write};
use std::path::{Path, PathBuf};

/// 整份转码的源文件上限：再大就直接说，不把内存吃光。
pub const TEXT_CONVERT_CAP: u64 = 64 * 1024 * 1024;
/// 整张转换的图片上限。
pub const IMAGE_CONVERT_CAP: u64 = 80 * 1024 * 1024;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum ImageOut {
    Png,
    Jpeg,
}

impl ImageOut {
    pub fn ext(self) -> &'static str {
        match self {
            ImageOut::Png => "png",
            ImageOut::Jpeg => "jpg",
        }
    }

    pub fn label(self) -> &'static str {
        match self {
            ImageOut::Png => "PNG",
            ImageOut::Jpeg => "JPEG",
        }
    }
}

/// `notes.txt` + `.utf8` → `notes.utf8.txt`；`照片.png` → `照片-2.png`。
fn unique_sibling(src: &Path, tag: &str, ext: &str) -> PathBuf {
    let dir = src.parent().unwrap_or_else(|| Path::new("."));
    let stem = src
        .file_stem()
        .map(|s| s.to_string_lossy().into_owned())
        .filter(|s| !s.is_empty())
        .unwrap_or_else(|| "file".into());
    let base = format!("{stem}{tag}");
    let make = |prefix: &str| {
        if ext.is_empty() {
            dir.join(prefix)
        } else {
            dir.join(format!("{prefix}.{ext}"))
        }
    };
    let first = make(&base);
    if !first.exists() {
        return first;
    }
    for i in 2..10_000 {
        let p = make(&format!("{base}-{i}"));
        if !p.exists() {
            return p;
        }
    }
    make(&format!("{base}-{}", std::process::id()))
}

fn write_atomic(dest: &Path, bytes: &[u8]) -> Result<(), String> {
    let tmp = dest.with_extension(format!(
        "{}.tmp",
        dest.extension()
            .map(|e| e.to_string_lossy().into_owned())
            .unwrap_or_default()
    ));
    if let Err(e) = std::fs::write(&tmp, bytes) {
        let _ = std::fs::remove_file(&tmp);
        return Err(format!("写入失败：{e}"));
    }
    if let Err(e) = std::fs::rename(&tmp, dest) {
        let _ = std::fs::remove_file(&tmp);
        return Err(format!("写入失败：{e}"));
    }
    Ok(())
}

/// 把源文本（UTF-8 / GB18030 / UTF-16）另存一份 UTF-8 副本。
pub fn save_utf8_copy(src: &Path) -> Result<PathBuf, String> {
    let md = std::fs::metadata(src).map_err(|e| format!("读不到源文件：{e}"))?;
    if md.len() > TEXT_CONVERT_CAP {
        return Err(format!(
            "文件 {:.1} MB，超过 {} MB，不整份转码",
            md.len() as f64 / 1048576.0,
            TEXT_CONVERT_CAP / 1048576
        ));
    }
    let bytes = std::fs::read(src).map_err(|e| format!("读不到源文件：{e}"))?;
    let utf16 = bytes.starts_with(&[0xFF, 0xFE]) || bytes.starts_with(&[0xFE, 0xFF]);
    if !utf16 && bytes[..bytes.len().min(8192)].contains(&0) {
        return Err("这不像文本文件，不转码".into());
    }
    let (text, _) = crate::preview::decode_text_bytes(&bytes, false);
    let ext = src
        .extension()
        .map(|e| e.to_string_lossy().into_owned())
        .unwrap_or_default();
    let dest = unique_sibling(src, ".utf8", &ext);
    write_atomic(&dest, text.as_bytes())?;
    Ok(dest)
}

/// 图片转 PNG / JPEG 副本。
pub fn convert_image(src: &Path, out: ImageOut) -> Result<PathBuf, String> {
    let md = std::fs::metadata(src).map_err(|e| format!("读不到源文件：{e}"))?;
    if md.len() > IMAGE_CONVERT_CAP {
        return Err(format!(
            "图片 {:.1} MB，超过 {} MB，不整张转换",
            md.len() as f64 / 1048576.0,
            IMAGE_CONVERT_CAP / 1048576
        ));
    }
    let img = image::open(src).map_err(|e| format!("图片解码失败：{e}"))?;
    let dest = unique_sibling(src, "", out.ext());
    let tmp = dest.with_extension(format!("{}.tmp", out.ext()));
    let res = match out {
        ImageOut::Png => write_png(&img, &tmp),
        ImageOut::Jpeg => write_jpeg(&img, &tmp),
    };
    if let Err(e) = res {
        let _ = std::fs::remove_file(&tmp);
        return Err(e);
    }
    if let Err(e) = std::fs::rename(&tmp, &dest) {
        let _ = std::fs::remove_file(&tmp);
        return Err(format!("写入失败：{e}"));
    }
    Ok(dest)
}

fn write_png(img: &image::DynamicImage, path: &Path) -> Result<(), String> {
    use image::codecs::png::{CompressionType, FilterType, PngEncoder};
    use image::ImageEncoder;
    let file = File::create(path).map_err(|e| format!("写入失败：{e}"))?;
    let mut w = BufWriter::new(file);
    let (width, height) = (img.width(), img.height());
    // 快压：只求能看、别太大，不追求最小体积。常见 8 位图直接编码，不复制像素。
    let enc = PngEncoder::new_with_quality(&mut w, CompressionType::Fast, FilterType::Sub);
    let res = match img {
        image::DynamicImage::ImageRgba8(b) => {
            enc.write_image(b.as_raw(), width, height, image::ExtendedColorType::Rgba8)
        }
        image::DynamicImage::ImageRgb8(b) => {
            enc.write_image(b.as_raw(), width, height, image::ExtendedColorType::Rgb8)
        }
        image::DynamicImage::ImageLuma8(b) => {
            enc.write_image(b.as_raw(), width, height, image::ExtendedColorType::L8)
        }
        other => {
            let rgba = other.to_rgba8();
            enc.write_image(
                rgba.as_raw(),
                width,
                height,
                image::ExtendedColorType::Rgba8,
            )
        }
    };
    res.map_err(|e| format!("PNG 编码失败：{e}"))?;
    w.flush().map_err(|e| format!("写入失败：{e}"))?;
    Ok(())
}

fn write_jpeg(img: &image::DynamicImage, path: &Path) -> Result<(), String> {
    use image::ImageEncoder;
    let file = File::create(path).map_err(|e| format!("写入失败：{e}"))?;
    let mut w = BufWriter::new(file);
    let (width, height) = (img.width(), img.height());
    // 常见 RGB / 灰度图不用绕 RGBA，直接编码；只有带透明通道的才按白底合成。
    let res = match img {
        image::DynamicImage::ImageRgb8(b) => image::codecs::jpeg::JpegEncoder::new_with_quality(
            &mut w, 88,
        )
        .write_image(b.as_raw(), width, height, image::ExtendedColorType::Rgb8),
        image::DynamicImage::ImageLuma8(b) => image::codecs::jpeg::JpegEncoder::new_with_quality(
            &mut w, 88,
        )
        .write_image(b.as_raw(), width, height, image::ExtendedColorType::L8),
        other => {
            let rgba = other.to_rgba8();
            let mut rgb = Vec::with_capacity(width as usize * height as usize * 3);
            for p in rgba.pixels() {
                let a = p[3] as u32;
                let over_white = |c: u8| -> u8 { ((c as u32 * a + 255 * (255 - a)) / 255) as u8 };
                rgb.push(over_white(p[0]));
                rgb.push(over_white(p[1]));
                rgb.push(over_white(p[2]));
            }
            image::codecs::jpeg::JpegEncoder::new_with_quality(&mut w, 88).write_image(
                &rgb,
                width,
                height,
                image::ExtendedColorType::Rgb8,
            )
        }
    };
    res.map_err(|e| format!("JPEG 编码失败：{e}"))?;
    w.flush().map_err(|e| format!("写入失败：{e}"))?;
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    fn tmp_dir(tag: &str) -> PathBuf {
        let d = std::env::temp_dir().join(format!("fmnr-convert-{tag}-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&d);
        std::fs::create_dir_all(&d).unwrap();
        d
    }

    #[test]
    fn gbk_text_saves_as_utf8_copy_without_touching_source() {
        let dir = tmp_dir("utf8");
        let src = dir.join("notes.txt");
        std::fs::write(&src, [0xD6, 0xD0, 0xCE, 0xC4]).unwrap(); // GBK「中文」
        let dest = save_utf8_copy(&src).unwrap();
        assert_eq!(dest, dir.join("notes.utf8.txt"));
        assert_eq!(std::fs::read_to_string(&dest).unwrap(), "中文");
        assert_eq!(std::fs::read(&src).unwrap(), [0xD6, 0xD0, 0xCE, 0xC4]);
        // 再来一次不覆盖，自动加 -2
        let dest2 = save_utf8_copy(&src).unwrap();
        assert_eq!(dest2, dir.join("notes.utf8-2.txt"));
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn binary_is_refused_by_text_convert() {
        let dir = tmp_dir("bin");
        let src = dir.join("a.bin");
        std::fs::write(&src, [0u8, 1, 2, 3]).unwrap();
        assert!(save_utf8_copy(&src).is_err());
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn png_converts_to_jpeg_and_png_fast() {
        let dir = tmp_dir("img");
        let src = dir.join("dot.png");
        let mut img = image::RgbaImage::new(4, 3);
        for p in img.pixels_mut() {
            *p = image::Rgba([200, 30, 30, 128]);
        }
        img.save(&src).unwrap();

        let jpg = convert_image(&src, ImageOut::Jpeg).unwrap();
        assert_eq!(jpg, dir.join("dot.jpg"));
        let back = image::open(&jpg).unwrap();
        assert_eq!((back.width(), back.height()), (4, 3));

        let png = convert_image(&src, ImageOut::Png).unwrap();
        assert_eq!(png, dir.join("dot-2.png"));
        let _ = std::fs::remove_dir_all(&dir);
    }
}
