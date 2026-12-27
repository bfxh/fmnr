//! 应用与电脑登记：记录应用版本、系统包、硬件厂商/型号，供外壳（白瓷主题/布局）按设备识别。
//! 只写本地 `~/.config/fmnr/device.json`（Windows `%APPDATA%\fmnr\device.json`），不联网、不上报。

use serde::{Deserialize, Serialize};
use std::path::PathBuf;
use std::time::{SystemTime, UNIX_EPOCH};

#[derive(Debug, Clone, Serialize, Deserialize, Default)]
pub struct AppInfo {
    pub name: String,
    pub version: String,
    pub binary: String,
    pub package: String,
}

#[derive(Debug, Clone, Serialize, Deserialize, Default)]
pub struct SystemInfo {
    pub os: String,
    pub os_name: String,
    pub os_version: String,
    pub package: String,
    pub kernel: String,
    pub arch: String,
    pub vendor: String,
    pub model: String,
    pub firmware: String,
    pub hostname: String,
}

#[derive(Debug, Clone, Serialize, Deserialize, Default)]
pub struct ShellInfo {
    /// 外壳风格（白瓷）。
    pub skin: String,
    /// 布局：三栏文件夹优先。
    pub layout: String,
    /// 外壳适配键：由厂商 + 系统主版本合成，不存任何个人标识。
    pub adapter: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct DeviceFile {
    pub version: u32,
    pub app: AppInfo,
    pub system: SystemInfo,
    pub shell: ShellInfo,
    pub first_seen: u64,
    pub last_seen: u64,
    pub launches: u64,
}

impl Default for DeviceFile {
    fn default() -> Self {
        Self {
            version: 1,
            app: AppInfo::default(),
            system: SystemInfo::default(),
            shell: ShellInfo::default(),
            first_seen: 0,
            last_seen: 0,
            launches: 0,
        }
    }
}

impl DeviceFile {
    pub fn path() -> Option<PathBuf> {
        dirs::config_dir().map(|p| p.join("fmnr").join("device.json"))
    }

    pub fn load() -> Option<Self> {
        let p = Self::path()?;
        let text = std::fs::read_to_string(p).ok()?;
        serde_json::from_str(&text).ok()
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
        let _ = std::fs::remove_file(&path);
        std::fs::rename(tmp, path)
    }

    /// 一行摘要，给设置/关于页展示。
    pub fn summary(&self) -> String {
        let vendor = if self.system.vendor.is_empty() {
            "未知厂商"
        } else {
            &self.system.vendor
        };
        let model = if self.system.model.is_empty() {
            ""
        } else {
            &self.system.model
        };
        format!(
            "{} {} · {} · 外壳 {}",
            vendor, model, self.system.package, self.shell.adapter
        )
        .trim()
        .replace("  ", " ")
    }

    pub fn same_machine(&self, other: &DeviceFile) -> bool {
        self.system.os == other.system.os
            && self.system.os_name == other.system.os_name
            && self.system.package == other.system.package
            && self.system.vendor == other.system.vendor
            && self.system.model == other.system.model
            && self.system.hostname == other.system.hostname
            && self.app.version == other.app.version
    }
}

fn now_secs() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_secs())
        .unwrap_or(0)
}

pub fn collect_app() -> AppInfo {
    let version = env!("CARGO_PKG_VERSION").to_string();
    AppInfo {
        name: "终".into(),
        version: version.clone(),
        binary: "zhong".into(),
        package: format!("zhong/{version} portable"),
    }
}

pub fn collect_system() -> SystemInfo {
    let mut s = SystemInfo {
        os: std::env::consts::OS.into(),
        arch: std::env::consts::ARCH.into(),
        kernel: String::new(),
        hostname: std::env::var("COMPUTERNAME")
            .or_else(|_| std::env::var("HOSTNAME"))
            .unwrap_or_default(),
        ..Default::default()
    };
    #[cfg(target_os = "linux")]
    {
        fill_linux(&mut s);
    }
    #[cfg(target_os = "windows")]
    {
        fill_windows(&mut s);
    }
    #[cfg(target_os = "macos")]
    {
        s.os_name = "macOS".into();
        s.os_version = std::env::var("MACOSX_DEPLOYMENT_TARGET").unwrap_or_default();
        s.package = format!("macos {}", s.os_version);
    }
    if s.os_name.is_empty() {
        s.os_name = s.os.clone();
    }
    if s.package.is_empty() {
        s.package = format!("{} {}", s.os_name, s.os_version);
    }
    s
}

pub fn collect_shell(system: &SystemInfo) -> ShellInfo {
    let vendor_key = system
        .vendor
        .split_whitespace()
        .next()
        .unwrap_or("generic")
        .to_ascii_lowercase();
    let os_key = system
        .os
        .chars()
        .filter(|c| c.is_ascii_alphanumeric())
        .collect::<String>();
    ShellInfo {
        skin: "white-porcelain".into(),
        layout: "three-pane".into(),
        adapter: format!("{vendor_key}-{os_key}"),
    }
}

/// 启动时登记一次：同机只更新 last_seen / launches，换机器则记下新的当前设备（保留 first_seen）。
pub fn ensure_registered() -> DeviceFile {
    let app = collect_app();
    let system = collect_system();
    let shell = collect_shell(&system);
    let now = now_secs();
    let mut d = DeviceFile {
        version: 1,
        app,
        system,
        shell,
        first_seen: now,
        last_seen: now,
        launches: 1,
    };
    if let Some(old) = DeviceFile::load() {
        d.first_seen = if old.first_seen > 0 {
            old.first_seen
        } else {
            now
        };
        d.launches = old.launches.saturating_add(1);
        if old.same_machine(&d) {
            // 同机同版本：保留原记录的时间与字段，只更新心跳。
            d.first_seen = old.first_seen;
            d.launches = old.launches.saturating_add(1);
        } else {
            d.launches = 1;
            d.first_seen = now;
        }
    }
    let _ = d.save();
    d
}

#[cfg(target_os = "linux")]
fn read_trim(path: &str) -> String {
    std::fs::read_to_string(path)
        .map(|s| s.trim().to_string())
        .unwrap_or_default()
}

#[cfg(target_os = "linux")]
fn fill_linux(s: &mut SystemInfo) {
    s.kernel = read_trim("/proc/sys/kernel/osrelease");
    let os_release = std::fs::read_to_string("/etc/os-release").unwrap_or_default();
    let os = parse_os_release(&os_release);
    s.os_name = os.0;
    s.os_version = os.1;
    s.package = os.2;
    s.vendor = read_trim("/sys/class/dmi/id/sys_vendor");
    s.model = read_trim("/sys/class/dmi/id/product_name");
    s.firmware = read_trim("/sys/class/dmi/id/bios_version");
    if s.hostname.is_empty() {
        s.hostname = read_trim("/etc/hostname");
    }
}

#[cfg(any(target_os = "linux", test))]
pub fn parse_os_release(text: &str) -> (String, String, String) {
    let mut name = String::new();
    let mut version = String::new();
    let mut id = String::new();
    let mut pretty = String::new();
    for line in text.lines() {
        let Some((k, v)) = line.split_once('=') else {
            continue;
        };
        let v = v.trim().trim_matches('"').to_string();
        match k.trim() {
            "NAME" => name = v,
            "VERSION_ID" => version = v,
            "ID" => id = v,
            "PRETTY_NAME" => pretty = v,
            _ => {}
        }
    }
    if pretty.is_empty() {
        pretty = format!("{} {}", name, version).trim().to_string();
    }
    let package = format!("{} {}", if id.is_empty() { "linux" } else { &id }, version)
        .trim()
        .to_string();
    (pretty, version, package)
}

#[cfg(target_os = "windows")]
fn fill_windows(s: &mut SystemInfo) {
    let cv = query_reg(
        r"HKLM\SOFTWARE\Microsoft\Windows NT\CurrentVersion",
        &[
            "ProductName",
            "DisplayVersion",
            "CurrentBuild",
            "CurrentBuildNumber",
            "UBR",
            "EditionID",
        ],
    );
    let get = |k: &str| {
        cv.iter()
            .find(|(n, _)| n.eq_ignore_ascii_case(k))
            .map(|(_, v)| v.clone())
            .unwrap_or_default()
    };
    let product = get("ProductName");
    let display = {
        let d = get("DisplayVersion");
        if d.is_empty() {
            get("ReleaseId")
        } else {
            d
        }
    };
    let build = {
        let b = get("CurrentBuild");
        if b.is_empty() {
            get("CurrentBuildNumber")
        } else {
            b
        }
    };
    let ubr = get("UBR");
    let edition = get("EditionID");
    s.os_name = if product.is_empty() {
        "Windows".into()
    } else {
        product
    };
    s.os_version = format!(
        "{}.{}{}",
        if display.is_empty() { "-" } else { &display },
        if build.is_empty() { "-" } else { &build },
        if ubr.is_empty() {
            String::new()
        } else {
            format!(".{ubr}")
        }
    );
    s.package = format!(
        "windows {} {} ({})",
        display.trim(),
        build.trim(),
        edition.trim()
    )
    .trim()
    .to_string();
    s.kernel = format!("Windows NT {build}");
    let bios = query_reg(
        r"HKLM\HARDWARE\DESCRIPTION\System\BIOS",
        &["SystemManufacturer", "SystemProductName", "BIOSVersion"],
    );
    let bget = |k: &str| {
        bios.iter()
            .find(|(n, _)| n.eq_ignore_ascii_case(k))
            .map(|(_, v)| v.clone())
            .unwrap_or_default()
    };
    s.vendor = bget("SystemManufacturer");
    s.model = bget("SystemProductName");
    s.firmware = bget("BIOSVersion");
}

/// 解析 `reg query KEY /v Name` 的输出：一行里以 REG_* 类型分隔值与名字。
#[cfg(any(target_os = "windows", test))]
pub fn parse_reg_line(line: &str) -> Option<(String, String)> {
    let t = line.trim();
    if t.is_empty() || t.starts_with("HKEY_") {
        return None;
    }
    let parts: Vec<&str> = t.split_whitespace().collect();
    if parts.len() < 3 {
        return None;
    }
    let type_at = parts.iter().position(|p| p.starts_with("REG_"))?;
    if type_at == 0 || type_at + 1 >= parts.len() {
        return None;
    }
    let name = parts[..type_at].join(" ");
    let value = parts[type_at + 1..].join(" ");
    Some((name, value))
}

#[cfg(target_os = "windows")]
fn query_reg(key: &str, names: &[&str]) -> Vec<(String, String)> {
    use std::os::windows::process::CommandExt;
    let mut out = Vec::new();
    for name in names {
        let Ok(o) = std::process::Command::new("reg")
            .args(["query", key, "/v", name])
            .creation_flags(0x0800_0000)
            .output()
        else {
            continue;
        };
        let text = String::from_utf8_lossy(&o.stdout);
        for line in text.lines() {
            if let Some((n, v)) = parse_reg_line(line) {
                out.push((n, v));
            }
        }
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn os_release_parsing() {
        let sample = "NAME=\"Ubuntu\"\nVERSION_ID=\"24.04\"\nID=ubuntu\nPRETTY_NAME=\"Ubuntu 24.04.1 LTS\"\n";
        let (pretty, ver, pkg) = parse_os_release(sample);
        assert_eq!(pretty, "Ubuntu 24.04.1 LTS");
        assert_eq!(ver, "24.04");
        assert_eq!(pkg, "ubuntu 24.04");
    }

    #[test]
    fn reg_output_parsing() {
        let line = "    SystemManufacturer    REG_SZ    LENOVO";
        assert_eq!(
            parse_reg_line(line),
            Some(("SystemManufacturer".into(), "LENOVO".into()))
        );
        let line = "    ProductName    REG_SZ    Windows 11 Pro";
        assert_eq!(
            parse_reg_line(line),
            Some(("ProductName".into(), "Windows 11 Pro".into()))
        );
        assert_eq!(parse_reg_line("HKEY_LOCAL_MACHINE\\SOFTWARE\\..."), None);
    }

    #[test]
    fn shell_adapter_uses_vendor_and_os() {
        let sys = SystemInfo {
            os: "windows".into(),
            vendor: "LENOVO".into(),
            ..Default::default()
        };
        let shell = collect_shell(&sys);
        assert_eq!(shell.skin, "white-porcelain");
        assert_eq!(shell.adapter, "lenovo-windows");
    }

    #[test]
    fn collection_is_non_empty() {
        let app = collect_app();
        assert_eq!(app.binary, "zhong");
        assert!(!app.version.is_empty());
        let sys = collect_system();
        assert!(!sys.os.is_empty());
        assert!(!sys.package.is_empty());
    }
}
