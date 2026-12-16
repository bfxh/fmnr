//! 小工具：纯函数 + 一个线程优先级调用。

/// 把当前线程降一档：索引 / OCR 可以慢慢跑，但不能和前台抢。
pub fn low_priority() {
    #[cfg(unix)]
    unsafe {
        // nice 10：普通用户可降不可升，失败也不影响正确性。
        let _ = libc::setpriority(0, 0, 10);
    }
    #[cfg(windows)]
    unsafe {
        use windows::Win32::System::Threading::{
            GetCurrentThread, SetThreadPriority, THREAD_PRIORITY_BELOW_NORMAL,
        };
        let _ = SetThreadPriority(GetCurrentThread(), THREAD_PRIORITY_BELOW_NORMAL);
    }
}

/// 按字符截断，超出加省略号。不要按字节切，中文会切成乱码。
pub fn ellipsis(s: &str, max_chars: usize) -> String {
    let mut it = s.chars();
    let mut out: String = it.by_ref().take(max_chars).collect();
    if it.next().is_some() {
        // 留一个字符的位置给省略号。
        let mut keep = String::new();
        for (i, c) in out.chars().enumerate() {
            if i + 1 >= max_chars.max(1) {
                break;
            }
            keep.push(c);
        }
        out = format!("{keep}…");
    }
    out
}

/// 文件图标里的小角标：扩展名最多三个字符。
pub fn ext_badge(ext: &str) -> String {
    if ext.is_empty() {
        return String::new();
    }
    ext.chars().take(3).collect::<String>().to_uppercase()
}

/// 人类可读的类型名，给预览标题用。
pub fn kind_label(is_dir: bool, ext: &str) -> &'static str {
    if is_dir {
        return "文件夹";
    }
    match ext.to_ascii_lowercase().as_str() {
        "png" | "jpg" | "jpeg" | "gif" | "webp" | "bmp" | "tif" | "tiff" => "图片",
        "md" | "markdown" => "Markdown",
        "txt" | "log" => "文本",
        "rs" => "Rust",
        "json" => "JSON",
        "toml" => "TOML",
        "pdf" => "PDF",
        "zip" | "7z" | "tar" | "gz" | "rar" => "压缩包",
        _ => "文件",
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn ellipsis_counts_characters_not_bytes() {
        assert_eq!(ellipsis("abcdef", 10), "abcdef");
        assert_eq!(ellipsis("abcdef", 4), "abc…");
        assert_eq!(ellipsis("中文文件名", 3), "中文…");
        assert_eq!(ellipsis("", 3), "");
    }

    #[test]
    fn badge_is_short_and_upper() {
        assert_eq!(ext_badge("rs"), "RS");
        assert_eq!(ext_badge("jpeg"), "JPE");
        assert_eq!(ext_badge(""), "");
    }
}
