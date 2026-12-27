//! 本地文件系统这一层：列目录、卷、占用、打开、复制/移动/删除。
//! 只做本地盘；网络与归档留给以后，不在这里预留抽象。

use crate::model::{DeleteMode, Entry};
use std::path::{Path, PathBuf};

#[derive(Debug, Clone)]
pub struct VolumeInfo {
    pub root: PathBuf,
    pub label: String,
    pub total: u64,
    pub free: u64,
}

impl VolumeInfo {
    pub fn used_percent(&self) -> u8 {
        if self.total == 0 {
            return 0;
        }
        (((self.total - self.free) as f64 / self.total as f64) * 100.0).round() as u8
    }
}

pub fn list_dir(path: &Path, show_hidden: bool) -> std::io::Result<Vec<Entry>> {
    let mut out = Vec::new();
    for item in std::fs::read_dir(path)? {
        let Ok(item) = item else { continue };
        let p = item.path();
        if !show_hidden && is_hidden(&p) {
            continue;
        }
        if let Ok(e) = Entry::new(p) {
            out.push(e);
        }
    }
    Ok(out)
}

pub fn is_hidden(path: &Path) -> bool {
    let dot = path
        .file_name()
        .map(|n| n.to_string_lossy().starts_with('.'))
        .unwrap_or(false);
    if dot {
        return true;
    }
    #[cfg(windows)]
    {
        use std::os::windows::fs::MetadataExt;
        if let Ok(md) = std::fs::symlink_metadata(path) {
            // FILE_ATTRIBUTE_HIDDEN = 0x2, SYSTEM = 0x4
            return md.file_attributes() & 0x6 != 0;
        }
    }
    false
}

pub fn volumes() -> Vec<VolumeInfo> {
    let mut out = Vec::new();
    #[cfg(windows)]
    {
        for letter in b'A'..=b'Z' {
            let root = PathBuf::from(format!("{}:\\", letter as char));
            if root.exists() {
                if let Some((total, free)) = usage(&root) {
                    out.push(VolumeInfo {
                        label: format!("{}:", letter as char),
                        root,
                        total,
                        free,
                    });
                }
            }
        }
    }
    #[cfg(not(windows))]
    {
        let mut roots: Vec<PathBuf> = vec![PathBuf::from("/")];
        let user = std::env::var("USER").unwrap_or_default();
        for base in ["/media", "/mnt", "/run/media", "/Volumes"] {
            let dir = if base == "/run/media" || base == "/media" {
                Path::new(base).join(&user)
            } else {
                PathBuf::from(base)
            };
            if let Ok(rd) = std::fs::read_dir(&dir) {
                for e in rd.flatten() {
                    let p = e.path();
                    if p.is_dir() {
                        roots.push(p);
                    }
                }
            }
        }
        roots.sort();
        roots.dedup();
        for root in roots {
            if let Some((total, free)) = usage(&root) {
                if total == 0 {
                    continue;
                }
                let label = if root == Path::new("/") {
                    "根目录".to_owned()
                } else {
                    root.file_name()
                        .map(|s| s.to_string_lossy().into_owned())
                        .unwrap_or_else(|| root.display().to_string())
                };
                out.push(VolumeInfo {
                    root,
                    label,
                    total,
                    free,
                });
            }
        }
    }
    out
}

/// `(总字节, 可用字节)`。拿不到就 None——不要用 0 冒充。
pub fn usage(path: &Path) -> Option<(u64, u64)> {
    #[cfg(unix)]
    {
        use std::ffi::CString;
        let c = CString::new(path.to_string_lossy().as_bytes()).ok()?;
        let mut st: libc::statvfs = unsafe { std::mem::zeroed() };
        let rc = unsafe { libc::statvfs(c.as_ptr(), &mut st) };
        if rc != 0 {
            return None;
        }
        let total = st.f_blocks as u64 * st.f_frsize as u64;
        let free = st.f_bavail as u64 * st.f_frsize as u64;
        Some((total, free))
    }
    #[cfg(windows)]
    {
        use windows::core::HSTRING;
        use windows::Win32::Storage::FileSystem::GetDiskFreeSpaceExW;
        let wide = HSTRING::from(path.as_os_str());
        let mut free = 0u64;
        let mut total = 0u64;
        let mut total_free = 0u64;
        unsafe {
            GetDiskFreeSpaceExW(
                &wide,
                Some(&mut free),
                Some(&mut total),
                Some(&mut total_free),
            )
            .ok()?;
        }
        let _ = free;
        Some((total, total_free))
    }
}

pub fn open_path(path: &Path) -> Result<(), String> {
    #[cfg(windows)]
    {
        use windows::core::HSTRING;
        use windows::Win32::UI::Shell::ShellExecuteW;
        use windows::Win32::UI::WindowsAndMessaging::SW_SHOWNORMAL;
        let op = HSTRING::from("open");
        let file = HSTRING::from(path.as_os_str());
        let rc = unsafe {
            ShellExecuteW(
                None,
                &op,
                &file,
                windows::core::PCWSTR::null(),
                windows::core::PCWSTR::null(),
                SW_SHOWNORMAL,
            )
        };
        if rc.0 as isize > 32 {
            Ok(())
        } else {
            Err(format!(
                "系统没有能打开它的程序（ShellExecute={}）",
                rc.0 as isize
            ))
        }
    }
    #[cfg(target_os = "macos")]
    {
        std::process::Command::new("open")
            .arg(path)
            .spawn()
            .map(|_| ())
            .map_err(|e| e.to_string())
    }
    #[cfg(all(unix, not(target_os = "macos")))]
    {
        std::process::Command::new("xdg-open")
            .arg(path)
            .spawn()
            .map(|_| ())
            .map_err(|e| e.to_string())
    }
}

pub fn unique_dest(dest: &Path) -> PathBuf {
    if !dest.exists() {
        return dest.to_path_buf();
    }
    let stem = dest
        .file_stem()
        .map(|s| s.to_string_lossy().into_owned())
        .unwrap_or_else(|| "未命名".into());
    let ext = dest
        .extension()
        .map(|s| format!(".{}", s.to_string_lossy()))
        .unwrap_or_default();
    let dir = dest.parent().unwrap_or_else(|| Path::new("."));
    for i in 2..10_000 {
        let cand = dir.join(format!("{stem} ({i}){ext}"));
        if !cand.exists() {
            return cand;
        }
    }
    dest.to_path_buf()
}

pub fn copy_path(src: &Path, dest_dir: &Path) -> Result<PathBuf, String> {
    if src.is_dir() && dest_dir.starts_with(src) {
        return Err("不能把文件夹复制到它自己里面".into());
    }
    let name = src.file_name().ok_or("没有文件名")?;
    let dest = unique_dest(&dest_dir.join(name));
    if src.is_dir() {
        copy_dir(src, &dest)?;
    } else {
        std::fs::copy(src, &dest).map_err(|e| format!("复制失败：{e}"))?;
    }
    Ok(dest)
}

fn copy_dir(src: &Path, dest: &Path) -> Result<(), String> {
    std::fs::create_dir_all(dest).map_err(|e| format!("建目录失败：{e}"))?;
    for item in std::fs::read_dir(src).map_err(|e| e.to_string())?.flatten() {
        let p = item.path();
        let to = dest.join(item.file_name());
        if p.is_dir() {
            copy_dir(&p, &to)?;
        } else {
            std::fs::copy(&p, &to).map_err(|e| format!("复制失败：{e}"))?;
        }
    }
    Ok(())
}

pub fn move_path(src: &Path, dest_dir: &Path) -> Result<PathBuf, String> {
    let name = src.file_name().ok_or("没有文件名")?;
    let dest = unique_dest(&dest_dir.join(name));
    match std::fs::rename(src, &dest) {
        Ok(()) => Ok(dest),
        Err(_) => {
            // 跨卷 rename 会失败：退化成复制 + 删除。
            let copied = copy_path(src, dest_dir)?;
            delete_paths(&[src.to_path_buf()], DeleteMode::Permanent)?;
            Ok(copied)
        }
    }
}

pub fn delete_paths(paths: &[PathBuf], mode: DeleteMode) -> Result<usize, String> {
    let mut n = 0;
    for p in paths {
        match mode {
            DeleteMode::Permanent => {
                let r = if p.is_dir() && !p.is_symlink() {
                    std::fs::remove_dir_all(p)
                } else {
                    std::fs::remove_file(p)
                };
                r.map_err(|e| format!("删除 {} 失败：{e}", p.display()))?;
            }
            DeleteMode::Recycle => {
                trash::delete(p).map_err(|e| format!("送入回收站失败：{e}"))?;
            }
        }
        n += 1;
    }
    Ok(n)
}

pub fn breadcrumb(path: &Path) -> Vec<(String, PathBuf)> {
    let mut out = Vec::new();
    let mut cur = PathBuf::new();
    for c in path.components() {
        cur.push(c.as_os_str());
        let label = match c {
            std::path::Component::RootDir => {
                #[cfg(windows)]
                {
                    cur.display().to_string()
                }
                #[cfg(not(windows))]
                {
                    "/".to_owned()
                }
            }
            std::path::Component::Prefix(p) => p.as_os_str().to_string_lossy().into_owned(),
            std::path::Component::Normal(s) => s.to_string_lossy().into_owned(),
            _ => continue,
        };
        out.push((label, cur.clone()));
    }
    out
}

pub fn parent_of(path: &Path) -> Option<PathBuf> {
    path.parent().map(|p| p.to_path_buf())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn unique_dest_counts_from_two() {
        let dir = std::env::temp_dir().join(format!("fmnr-next-test-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).unwrap();
        let f = dir.join("a.txt");
        std::fs::write(&f, "x").unwrap();
        assert_eq!(unique_dest(&dir.join("b.txt")), dir.join("b.txt"));
        assert_eq!(unique_dest(&f), dir.join("a (2).txt"));
        std::fs::write(dir.join("a (2).txt"), "x").unwrap();
        assert_eq!(unique_dest(&f), dir.join("a (3).txt"));
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn breadcrumb_ends_at_the_same_path() {
        let p = Path::new("/home/me/docs");
        let crumbs = breadcrumb(p);
        assert_eq!(crumbs.last().unwrap().1, p);
        assert_eq!(crumbs.first().unwrap().0, std::path::MAIN_SEPARATOR_STR);
    }

    #[test]
    fn usage_of_root_is_plausible() {
        let (total, free) = usage(Path::new("/")).expect("statvfs");
        assert!(total > 0);
        assert!(free <= total);
    }
}
