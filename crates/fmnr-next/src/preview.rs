//! 预览：只做三件事——文本、图片、目录摘要。
//! 不做插件、不做 PDF、不做视频；打不开就明确说，然后给「用系统程序打开」。
//! 远程文件走同一个解码路径：ssh 取回字节（有上限），其余一样。

use crate::model::RemoteHost;
use eframe::egui::{Color32, ColorImage};
use std::path::{Path, PathBuf};

pub const TEXT_CAP: usize = 512 * 1024;
pub const IMAGE_CAP: u64 = 32 * 1024 * 1024;

pub enum Content {
    Empty,
    Dir {
        items: usize,
    },
    Text {
        text: String,
        truncated: bool,
        /// 识别出来的编码名：UTF-8 / GB18030 / UTF-16 LE / UTF-16 BE
        encoding: &'static str,
    },
    Image {
        image: ColorImage,
        w: u32,
        h: u32,
    },
    Binary {
        size: u64,
    },
    Loading,
    Error(String),
}

pub struct Preview {
    pub path: Option<PathBuf>,
    pub content: Content,
    /// 图片纹理的 key（path + mtime），app 用它做缓存失效。
    pub texture_key: Option<String>,
    pub texture: Option<egui::TextureHandle>,
    pub git: Option<crate::git::FileGit>,
    pub is_dir: bool,
    pub mtime: Option<std::time::SystemTime>,
    /// 远程预览时写 `user@host`，本地为 None。
    pub origin: Option<String>,
}

impl Default for Preview {
    fn default() -> Self {
        Self {
            path: None,
            content: Content::Empty,
            texture_key: None,
            texture: None,
            git: None,
            is_dir: false,
            mtime: None,
            origin: None,
        }
    }
}

impl Preview {
    /// 选中后先占位，真正的读盘/解码在后台线程里做。
    pub fn loading(path: PathBuf, is_dir: bool) -> Self {
        Self {
            path: Some(path),
            content: Content::Loading,
            is_dir,
            ..Default::default()
        }
    }
}

pub fn load(path: &Path, show_hidden: bool) -> Preview {
    let md = std::fs::metadata(path);
    let mut p = Preview {
        path: Some(path.to_path_buf()),
        is_dir: md.as_ref().map(|m| m.is_dir()).unwrap_or(false),
        mtime: md.as_ref().ok().and_then(|m| m.modified().ok()),
        ..Default::default()
    };
    if p.is_dir {
        let items = std::fs::read_dir(path)
            .map(|rd| {
                rd.flatten()
                    .filter(|e| show_hidden || !e.file_name().to_string_lossy().starts_with('.'))
                    .count()
            })
            .unwrap_or(0);
        p.content = Content::Dir { items };
    } else {
        match md {
            Ok(m) if m.len() > IMAGE_CAP && is_image(path) => {
                p.content = Content::Error(format!(
                    "图片 {:.1} MB，超过 {} MB 预览上限",
                    m.len() as f64 / 1048576.0,
                    IMAGE_CAP / 1048576
                ));
            }
            Ok(_) => {
                p.content = load_file(path);
                if matches!(p.content, Content::Image { .. }) {
                    p.texture_key = Some(texture_key(path));
                }
            }
            Err(e) => p.content = Content::Error(format!("读不到：{e}")),
        }
    }
    p.git = crate::git::file_status(path);
    p
}

/// 远程文件预览：`size` 来自目录列表，先看大小再决定要不要走 ssh 取内容。
pub fn load_remote(
    host: &RemoteHost,
    path: &str,
    name: &str,
    is_dir: bool,
    size: u64,
    show_hidden: bool,
) -> Preview {
    let mut p = Preview {
        path: Some(PathBuf::from(path)),
        content: Content::Loading,
        is_dir,
        mtime: None,
        origin: Some(host.target()),
        ..Default::default()
    };
    if is_dir {
        p.content = match crate::remote::list(host, path) {
            Ok(v) => Content::Dir {
                items: v
                    .iter()
                    .filter(|e| show_hidden || !e.name.starts_with('.'))
                    .count(),
            },
            Err(e) => Content::Error(e),
        };
        return p;
    }
    let fake = Path::new(name);
    if is_image(fake) {
        if size > IMAGE_CAP {
            p.content = Content::Error(format!(
                "图片 {:.1} MB，超过 {} MB 预览上限",
                size as f64 / 1048576.0,
                IMAGE_CAP / 1048576
            ));
            return p;
        }
        match crate::remote::read(host, path, IMAGE_CAP as usize) {
            Ok((bytes, _)) => {
                p.content = decode_image(&bytes);
                if matches!(p.content, Content::Image { .. }) {
                    p.texture_key = Some(format!("remote|{}|{}|{}", host.target(), path, size));
                }
            }
            Err(e) => p.content = Content::Error(e),
        }
        return p;
    }
    if size > TEXT_CAP as u64 * 4 && !looks_texty(fake) {
        p.content = Content::Binary { size };
        return p;
    }
    match crate::remote::read(host, path, TEXT_CAP) {
        Ok((bytes, _)) => p.content = decode_text(bytes, size),
        Err(e) => p.content = Content::Error(e),
    }
    p
}

fn is_image(path: &Path) -> bool {
    matches!(
        path.extension()
            .and_then(|e| e.to_str())
            .unwrap_or("")
            .to_ascii_lowercase()
            .as_str(),
        "png" | "jpg" | "jpeg" | "gif" | "bmp" | "webp" | "tif" | "tiff"
    )
}

fn decode_image(bytes: &[u8]) -> Content {
    match image::load_from_memory(bytes) {
        Ok(img) => {
            // 预览不需要原图分辨率：超过 1600px 先缩，纹理内存直接降一个量级。
            let img = if img.width() > 1600 || img.height() > 1600 {
                img.thumbnail(1600, 1600)
            } else {
                img
            };
            let (w, h) = (img.width(), img.height());
            let rgba = img.to_rgba8();
            Content::Image {
                image: ColorImage::from_rgba_unmultiplied([w as usize, h as usize], rgba.as_raw()),
                w,
                h,
            }
        }
        Err(e) => Content::Error(format!("图片解码失败：{e}")),
    }
}

/// 把一段文本字节解成字符串：BOM → UTF-8 → GB18030 回退。
/// 中文环境里最常见的“打开是乱码”就是 GBK/GB2312 文本，这里默认兜住。
/// 返回 `(文本, 编码名)`；识别不了时给有损 UTF-8，编码名标「未知」。
pub fn decode_text_bytes(bytes: &[u8], truncated: bool) -> (String, &'static str) {
    if let Some((enc, bom)) = encoding_rs::Encoding::for_bom(bytes) {
        let (cow, _, _) = enc.decode(&bytes[bom..]);
        let name = if enc == encoding_rs::UTF_8 {
            "UTF-8"
        } else if enc == encoding_rs::UTF_16LE {
            "UTF-16 LE"
        } else {
            "UTF-16 BE"
        };
        return (cow.into_owned(), name);
    }
    match std::str::from_utf8(bytes) {
        Ok(s) => (s.to_owned(), "UTF-8"),
        // 只有末尾被截断的半个字符：仍按 UTF-8 处理
        Err(e) if e.error_len().is_none() => {
            let s = std::str::from_utf8(&bytes[..e.valid_up_to()]).unwrap_or("");
            (s.to_owned(), "UTF-8")
        }
        Err(_) => {
            let (cow, _, had_errors) = encoding_rs::GB18030.decode(bytes);
            if !had_errors || truncated {
                (cow.into_owned(), "GB18030")
            } else {
                (String::from_utf8_lossy(bytes).into_owned(), "未知")
            }
        }
    }
}

fn decode_text(bytes: Vec<u8>, size: u64) -> Content {
    let utf16_bom = bytes.starts_with(&[0xFF, 0xFE]) || bytes.starts_with(&[0xFE, 0xFF]);
    let probe = &bytes[..bytes.len().min(8192)];
    if !utf16_bom && probe.contains(&0) {
        return Content::Binary { size };
    }
    let truncated = size > bytes.len() as u64;
    let (text, encoding) = decode_text_bytes(&bytes, truncated);
    Content::Text {
        text,
        truncated,
        encoding,
    }
}

fn load_file(path: &Path) -> Content {
    if is_image(path) {
        return match std::fs::read(path) {
            Ok(bytes) => decode_image(&bytes),
            Err(e) => Content::Error(format!("读不到：{e}")),
        };
    }

    let md = match std::fs::metadata(path) {
        Ok(m) => m,
        Err(e) => return Content::Error(format!("读不到：{e}")),
    };
    if md.len() > TEXT_CAP as u64 * 4 && !looks_texty(path) {
        return Content::Binary { size: md.len() };
    }
    let bytes = match read_head(path, TEXT_CAP) {
        Ok(b) => b,
        Err(e) => return Content::Error(format!("读不到：{e}")),
    };
    decode_text(bytes, md.len())
}

fn looks_texty(path: &Path) -> bool {
    matches!(
        path.extension()
            .and_then(|e| e.to_str())
            .unwrap_or("")
            .to_ascii_lowercase()
            .as_str(),
        "txt"
            | "md"
            | "rs"
            | "toml"
            | "json"
            | "yaml"
            | "yml"
            | "js"
            | "ts"
            | "css"
            | "html"
            | "py"
            | "go"
            | "c"
            | "h"
            | "cpp"
            | "sh"
            | "ini"
            | "conf"
            | "log"
            | "csv"
            | "xml"
    )
}

fn read_head(path: &Path, cap: usize) -> std::io::Result<Vec<u8>> {
    use std::io::Read;
    let mut f = std::fs::File::open(path)?;
    let mut buf = vec![0u8; cap];
    let mut n = 0;
    while n < cap {
        match f.read(&mut buf[n..])? {
            0 => break,
            k => n += k,
        }
    }
    buf.truncate(n);
    Ok(buf)
}

fn texture_key(path: &Path) -> String {
    let mtime = std::fs::metadata(path)
        .and_then(|m| m.modified())
        .ok()
        .and_then(|t| t.duration_since(std::time::UNIX_EPOCH).ok())
        .map(|d| d.as_millis())
        .unwrap_or(0);
    format!("{}|{mtime}", path.display())
}

/// 把预览里的图片挂到 egui 纹理上。文本/目录不会调用。
pub fn ensure_texture(ctx: &egui::Context, p: &mut Preview) {
    let Some(key) = p.texture_key.clone() else {
        return;
    };
    if p.texture.is_some() {
        return;
    }
    if let Content::Image { image, .. } = &p.content {
        p.texture = Some(ctx.load_texture(key, image.clone(), egui::TextureOptions::LINEAR));
    }
}

pub fn tint_for_ext(ext: &str) -> Color32 {
    match ext.to_ascii_lowercase().as_str() {
        "png" | "jpg" | "jpeg" | "gif" | "webp" | "bmp" | "tif" | "tiff" => {
            Color32::from_rgb(62, 112, 100)
        }
        "rs" | "py" | "go" | "c" | "h" | "cpp" | "js" | "ts" | "tsx" | "jsx" => {
            Color32::from_rgb(80, 92, 140)
        }
        "md" | "txt" | "log" => Color32::from_rgb(104, 108, 116),
        "zip" | "7z" | "tar" | "gz" | "rar" => Color32::from_rgb(140, 104, 76),
        _ => Color32::from_rgb(104, 108, 116),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn text_preview_truncates_at_cap() {
        let dir = std::env::temp_dir().join(format!("fmnr-prev-{}", std::process::id()));
        let _ = std::fs::create_dir_all(&dir);
        let f = dir.join("a.txt");
        std::fs::write(&f, "hello").unwrap();
        let p = load(&f, false);
        match p.content {
            Content::Text {
                text,
                truncated,
                encoding,
            } => {
                assert_eq!(text, "hello");
                assert!(!truncated);
                assert_eq!(encoding, "UTF-8");
            }
            _ => panic!("应是文本"),
        }
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn binary_is_not_dumped_into_the_pane() {
        let dir = std::env::temp_dir().join(format!("fmnr-prev-bin-{}", std::process::id()));
        let _ = std::fs::create_dir_all(&dir);
        let f = dir.join("a.bin");
        std::fs::write(&f, [0u8, 1, 2, 3, 0, 9]).unwrap();
        assert!(matches!(load(&f, false).content, Content::Binary { .. }));
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn decode_text_marks_truncation_from_full_size() {
        match decode_text(b"abc".to_vec(), 100) {
            Content::Text {
                text,
                truncated,
                encoding,
            } => {
                assert_eq!(text, "abc");
                assert!(truncated);
                assert_eq!(encoding, "UTF-8");
            }
            _ => panic!("应是文本"),
        }
        assert!(matches!(
            decode_text(vec![0, 1, 2], 3),
            Content::Binary { size: 3 }
        ));
    }

    #[test]
    fn gbk_and_utf16_text_are_readable_without_mojibake() {
        // GBK/GB18030 的「中文」
        let gbk = vec![0xD6, 0xD0, 0xCE, 0xC4];
        match decode_text(gbk, 4) {
            Content::Text { text, encoding, .. } => {
                assert_eq!(text, "中文");
                assert_eq!(encoding, "GB18030");
            }
            _ => panic!("GBK 应识别为文本"),
        }
        // UTF-16 LE BOM + 「hi」
        let utf16 = vec![0xFF, 0xFE, b'h', 0, b'i', 0];
        match decode_text(utf16, 6) {
            Content::Text { text, encoding, .. } => {
                assert_eq!(text, "hi");
                assert_eq!(encoding, "UTF-16 LE");
            }
            _ => panic!("UTF-16 应识别为文本"),
        }
        // 合法 UTF-8 不受影响
        let (text, enc) = decode_text_bytes("终".as_bytes(), false);
        assert_eq!((text.as_str(), enc), ("终", "UTF-8"));
    }
}
