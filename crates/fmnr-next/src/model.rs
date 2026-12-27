//! 数据模型与配置。配置只有一个文件、只做向后兼容的加法。

use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;
use std::path::{Path, PathBuf};
use std::time::SystemTime;

#[derive(Debug, Clone)]
pub struct Entry {
    pub path: PathBuf,
    pub name: String,
    /// 小写名字，排序和搜索共用，避免每次比较都分配。
    pub key: String,
    pub is_dir: bool,
    pub size: u64,
    pub modified: Option<SystemTime>,
}

impl Entry {
    pub fn new(path: PathBuf) -> std::io::Result<Self> {
        let md = std::fs::symlink_metadata(&path)?;
        let name = path
            .file_name()
            .map(|s| s.to_string_lossy().into_owned())
            .unwrap_or_else(|| path.display().to_string());
        let is_dir = md.is_dir();
        Ok(Self {
            key: name.to_lowercase(),
            name,
            path,
            is_dir,
            size: if is_dir { 0 } else { md.len() },
            modified: md.modified().ok(),
        })
    }

    pub fn ext(&self) -> &str {
        Path::new(&self.name)
            .extension()
            .and_then(|e| e.to_str())
            .unwrap_or("")
    }

    pub fn is_image(&self) -> bool {
        matches!(
            self.ext().to_ascii_lowercase().as_str(),
            "png" | "jpg" | "jpeg" | "gif" | "bmp" | "webp" | "tif" | "tiff"
        )
    }

    pub fn is_text(&self) -> bool {
        matches!(
            self.ext().to_ascii_lowercase().as_str(),
            "txt"
                | "md"
                | "markdown"
                | "rs"
                | "toml"
                | "json"
                | "yaml"
                | "yml"
                | "js"
                | "ts"
                | "tsx"
                | "jsx"
                | "css"
                | "html"
                | "htm"
                | "py"
                | "go"
                | "c"
                | "h"
                | "cpp"
                | "hpp"
                | "java"
                | "kt"
                | "sh"
                | "zsh"
                | "fish"
                | "bat"
                | "ps1"
                | "ini"
                | "conf"
                | "cfg"
                | "log"
                | "csv"
                | "tsv"
                | "xml"
                | "sql"
                | "lua"
                | "rb"
        )
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "lowercase")]
pub enum DeleteMode {
    /// 进回收站（默认）。
    #[default]
    Recycle,
    /// 直接删除，不进回收站。
    Permanent,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(default)]
pub struct VolumeRule {
    pub mode: DeleteMode,
    /// 占用率达到这个百分比就清理该卷回收站里超过 `min_age_days` 的条目。
    /// `None` = 不自动清理。
    pub auto_empty_percent: Option<u8>,
    pub min_age_days: u32,
}

impl Default for VolumeRule {
    fn default() -> Self {
        Self {
            mode: DeleteMode::Recycle,
            auto_empty_percent: None,
            min_age_days: 7,
        }
    }
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(default)]
pub struct TrashConfig {
    /// 没单独配置的卷走这里。
    pub default_rule: VolumeRule,
    /// 键是卷根（`C:\`、`/`、`/home`…），值是该卷的覆盖规则。
    pub volumes: BTreeMap<String, VolumeRule>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(default)]
pub struct IndexConfig {
    pub enabled: bool,
    pub roots: Vec<String>,
    pub max_entries: usize,
    pub excludes: Vec<String>,
}

fn default_index_roots() -> Vec<String> {
    // 不默认扫整个主目录：真实机器上可能是几十万文件，首次启动会扫很久。
    // 只扫用户真正放文件的三处；都没有就留空，搜索框仍会过滤当前文件夹。
    let mut out: Vec<String> = Vec::new();
    for dir in [
        dirs::desktop_dir(),
        dirs::download_dir(),
        dirs::document_dir(),
    ]
    .into_iter()
    .flatten()
    {
        if dir.is_dir() {
            let s = dir.display().to_string();
            if !out.contains(&s) {
                out.push(s);
            }
        }
    }
    out
}

impl Default for IndexConfig {
    fn default() -> Self {
        Self {
            enabled: true,
            roots: default_index_roots(),
            max_entries: 300_000,
            excludes: vec![
                ".git".into(),
                "node_modules".into(),
                "target".into(),
                ".cache".into(),
                ".venv".into(),
                "venv".into(),
                "__pycache__".into(),
                "$RECYCLE.BIN".into(),
                "System Volume Information".into(),
            ],
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(default)]
pub struct OcrConfig {
    pub enabled: bool,
    /// tesseract 语言包；Windows 原生 OCR 用系统语言，不看这个。
    pub langs: String,
    pub max_file_mb: u64,
    pub max_docs: usize,
    /// 用户最后一次操作后静默这么久才开始 OCR（毫秒）。
    pub idle_ms: u64,
}

impl Default for OcrConfig {
    fn default() -> Self {
        Self {
            enabled: true,
            langs: "chi_sim+eng".into(),
            max_file_mb: 20,
            max_docs: 20_000,
            idle_ms: 900,
        }
    }
}

/// 一台远程 Linux 主机。Windows 端直接用它连过去，不在 Linux 上再装一个文件管理器。
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(default)]
pub struct RemoteHost {
    /// 显示名，留空就用主机名。
    pub name: String,
    pub host: String,
    pub user: String,
    pub port: u16,
    /// 连接后进入的目录；留空 = 登录用户的 home。
    pub path: String,
}

impl Default for RemoteHost {
    fn default() -> Self {
        Self {
            name: String::new(),
            host: String::new(),
            user: String::new(),
            port: 22,
            path: String::new(),
        }
    }
}

impl RemoteHost {
    pub fn label(&self) -> &str {
        if self.name.trim().is_empty() {
            &self.host
        } else {
            &self.name
        }
    }

    /// `user@host`，给错误提示和命令行用。
    pub fn target(&self) -> String {
        if self.user.is_empty() {
            self.host.clone()
        } else {
            format!("{}@{}", self.user, self.host)
        }
    }

    pub fn same_as(&self, other: &RemoteHost) -> bool {
        self.host == other.host && self.user == other.user && self.port == other.port
    }
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(default)]
pub struct RemoteConfig {
    pub hosts: Vec<RemoteHost>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(default)]
pub struct GestureConfig {
    pub enabled: bool,
    /// 识别灵敏度 0.6–1.4，越大越容易把手认出来。
    pub sensitivity: f32,
    /// 默认复制（手势误触不会丢原文件）；关掉 = 移动。
    pub copy: bool,
}

impl Default for GestureConfig {
    fn default() -> Self {
        Self {
            enabled: false,
            sensitivity: 1.0,
            copy: true,
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(default)]
pub struct Config {
    pub version: u32,
    pub trash: TrashConfig,
    pub index: IndexConfig,
    pub ocr: OcrConfig,
    pub preview_open: bool,
    pub show_hidden: bool,
    pub remote: RemoteConfig,
    pub gesture: GestureConfig,
}

impl Default for Config {
    fn default() -> Self {
        Self {
            version: 1,
            trash: TrashConfig::default(),
            index: IndexConfig::default(),
            ocr: OcrConfig::default(),
            preview_open: true,
            show_hidden: false,
            remote: RemoteConfig::default(),
            gesture: GestureConfig::default(),
        }
    }
}

impl Config {
    pub fn path() -> Option<PathBuf> {
        dirs::config_dir().map(|p| p.join("fmnr").join("config.json"))
    }

    pub fn load() -> Self {
        let Some(path) = Self::path() else {
            return Self::default();
        };
        let Ok(text) = std::fs::read_to_string(&path) else {
            return Self::default();
        };
        // 配置坏了就回默认值，但不要覆盖原文件：用户可能只是手抖。
        serde_json::from_str(&text).unwrap_or_default()
    }

    pub fn save(&self) -> std::io::Result<()> {
        let Some(path) = Self::path() else {
            return Ok(());
        };
        if let Some(dir) = path.parent() {
            std::fs::create_dir_all(dir)?;
        }
        let text = serde_json::to_string_pretty(self).map_err(std::io::Error::other)?;
        let tmp = path.with_extension("json.tmp");
        std::fs::write(&tmp, text)?;
        // Windows 上 rename 不能覆盖已有文件。
        let _ = std::fs::remove_file(&path);
        std::fs::rename(tmp, path)
    }

    pub fn rule_for(&self, root: &Path) -> &VolumeRule {
        let key = root.display().to_string();
        self.trash
            .volumes
            .get(&key)
            .unwrap_or(&self.trash.default_rule)
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum SortKey {
    Name,
    Modified,
    Size,
}

/// 目录在前，然后按指定键；名称用预计算的小写键。
pub fn sort_entries(entries: &mut [Entry], key: SortKey, desc: bool) {
    entries.sort_by(|a, b| {
        b.is_dir.cmp(&a.is_dir).then_with(|| {
            let ord = match key {
                SortKey::Name => a.key.cmp(&b.key),
                SortKey::Modified => a.modified.cmp(&b.modified),
                SortKey::Size => a.size.cmp(&b.size),
            };
            if desc {
                ord.reverse()
            } else {
                ord
            }
        })
    });
}

pub fn format_size(bytes: u64) -> String {
    const UNITS: [&str; 5] = ["B", "KB", "MB", "GB", "TB"];
    let mut v = bytes as f64;
    let mut u = 0;
    while v >= 1024.0 && u < UNITS.len() - 1 {
        v /= 1024.0;
        u += 1;
    }
    if u == 0 {
        format!("{bytes} B")
    } else if v >= 10.0 {
        format!("{v:.0} {}", UNITS[u])
    } else {
        format!("{v:.1} {}", UNITS[u])
    }
}

/// 相对时间 + 具体日期：今天只显示时:分，今年显示月-日，跨年显示年-月-日。
pub fn format_time(t: Option<SystemTime>) -> String {
    let Some(t) = t else {
        return "—".into();
    };
    let Ok(now) = time::OffsetDateTime::now_local() else {
        return "—".into();
    };
    let Ok(t) = time::OffsetDateTime::from_unix_timestamp(
        t.duration_since(SystemTime::UNIX_EPOCH)
            .map(|d| d.as_secs() as i64)
            .unwrap_or(0),
    ) else {
        return "—".into();
    };
    let t = t.to_offset(now.offset());
    if now.date() == t.date() {
        format!("{:02}:{:02}", t.hour(), t.minute())
    } else if now.year() == t.year() {
        format!("{:02}-{:02}", t.month() as u8, t.day())
    } else {
        format!("{}-{:02}-{:02}", t.year(), t.month() as u8, t.day())
    }
}

pub fn human_ago(t: Option<SystemTime>) -> String {
    let Some(t) = t else {
        return "未知".into();
    };
    let Ok(d) = SystemTime::now().duration_since(t) else {
        return "刚刚".into();
    };
    let s = d.as_secs();
    if s < 60 {
        "刚刚".into()
    } else if s < 3600 {
        format!("{} 分钟前", s / 60)
    } else if s < 86400 {
        format!("{} 小时前", s / 3600)
    } else if s < 86400 * 30 {
        format!("{} 天前", s / 86400)
    } else {
        format_time(Some(t))
    }
}

pub fn home() -> PathBuf {
    dirs::home_dir().unwrap_or_else(|| PathBuf::from("."))
}

/// 卷根：Windows 是盘符，Unix 是 `/`（更细的挂载点由侧栏列出）。
pub fn volume_root(path: &Path) -> PathBuf {
    #[cfg(windows)]
    {
        let s = path.display().to_string();
        let bytes = s.as_bytes();
        if bytes.len() >= 2 && bytes[1] == b':' {
            return PathBuf::from(format!("{}:\\", &s[..1]));
        }
        PathBuf::from(r"C:\")
    }
    #[cfg(not(windows))]
    {
        let _ = path;
        PathBuf::from("/")
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn size_units_read_like_a_person_wrote_them() {
        assert_eq!(format_size(0), "0 B");
        assert_eq!(format_size(999), "999 B");
        assert_eq!(format_size(1024), "1.0 KB");
        assert_eq!(format_size(10 * 1024), "10 KB");
        assert_eq!(format_size(1024 * 1024), "1.0 MB");
        assert_eq!(format_size(3 * 1024 * 1024 * 1024), "3.0 GB");
    }

    #[test]
    fn config_roundtrips_and_keeps_unknown_fields_out() {
        let mut c = Config::default();
        c.trash.volumes.insert(
            "/data".into(),
            VolumeRule {
                mode: DeleteMode::Permanent,
                auto_empty_percent: Some(90),
                min_age_days: 3,
            },
        );
        let text = serde_json::to_string(&c).unwrap();
        let back: Config = serde_json::from_str(&text).unwrap();
        assert_eq!(back.version, 1);
        assert_eq!(
            back.rule_for(Path::new("/data")).mode,
            DeleteMode::Permanent
        );
        assert_eq!(back.rule_for(Path::new("/other")).mode, DeleteMode::Recycle);
    }

    #[test]
    fn missing_fields_fall_back_to_defaults() {
        let c: Config = serde_json::from_str(r#"{"version":1}"#).unwrap();
        assert!(c.index.enabled);
        assert_eq!(c.ocr.langs, "chi_sim+eng");
        assert!(c.remote.hosts.is_empty());
    }

    #[test]
    fn remote_host_roundtrips_and_defaults_port() {
        let c: Config = serde_json::from_str(
            r#"{"remote":{"hosts":[{"host":"192.168.1.9","user":"me","path":"/srv"}]}}"#,
        )
        .unwrap();
        let h = &c.remote.hosts[0];
        assert_eq!(h.port, 22);
        assert_eq!(h.label(), "192.168.1.9");
        assert_eq!(h.target(), "me@192.168.1.9");
    }

    #[test]
    fn sorting_keeps_directories_first_and_is_stable() {
        let mk = |name: &str, dir: bool| Entry {
            path: PathBuf::from(name),
            name: name.into(),
            key: name.to_lowercase(),
            is_dir: dir,
            size: name.len() as u64,
            modified: None,
        };
        let mut v = vec![mk("b.txt", false), mk("A", true), mk("a.txt", false)];
        sort_entries(&mut v, SortKey::Name, false);
        assert_eq!(
            v.iter().map(|e| e.name.as_str()).collect::<Vec<_>>(),
            ["A", "a.txt", "b.txt"]
        );
    }

    #[test]
    fn volume_root_finds_drive_or_slash() {
        let r = volume_root(Path::new("/home/me/x"));
        #[cfg(windows)]
        assert_eq!(r, PathBuf::from(r"C:\"));
        #[cfg(not(windows))]
        assert_eq!(r, PathBuf::from("/"));
    }
}
