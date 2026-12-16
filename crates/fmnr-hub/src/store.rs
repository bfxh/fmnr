//! 身份、已配对设备与设置：全部落在一个 JSON 里。

use crate::crypto::{hex, unhex, Identity, ED_PUB_LEN};
use serde::{Deserialize, Serialize};
use std::path::PathBuf;

#[derive(Clone, Debug, Serialize, Deserialize)]
pub struct PairedDevice {
    /// 设备短 ID（公钥哈希前 16 字节）；也用作文件名、UI 查找键。
    pub id: String,
    pub pubkey: String,
    pub name: String,
    pub paired_at: u64,
    /// 关掉后这台设备再来就要重新配对，而不是静默连上。
    #[serde(default = "yes")]
    pub allowed: bool,
    /// 手机是否允许直接远程看这台电脑的文件（默认允许）。
    #[serde(default = "yes")]
    pub remote_files: bool,
}

fn yes() -> bool {
    true
}

#[derive(Clone, Debug, Serialize, Deserialize)]
pub struct StoreFile {
    /// Ed25519 私钥（32 字节 hex）。
    pub identity_secret: String,
    pub device_name: String,
    /// 是否自动同意新设备配对（只建议测试或完全信任的局域网打开）。
    #[serde(default)]
    pub auto_accept_pair: bool,
    /// 手机发来的文件放这里；空 = 下载目录下的 fmnr。
    #[serde(default)]
    pub recv_dir: Option<String>,
    /// 手机能看到的根目录；空 = 用户主目录。
    #[serde(default)]
    pub share_root: Option<String>,
    #[serde(default)]
    pub paired: Vec<PairedDevice>,
}

pub struct Store {
    pub path: PathBuf,
    pub file: StoreFile,
    pub identity: Identity,
}

pub fn config_dir() -> PathBuf {
    if let Ok(d) = std::env::var("FMNR_HUB_CONFIG_DIR") {
        if !d.trim().is_empty() {
            return PathBuf::from(d);
        }
    }
    #[cfg(windows)]
    {
        if let Ok(d) = std::env::var("APPDATA") {
            return PathBuf::from(d).join("fmnr");
        }
    }
    if let Ok(d) = std::env::var("XDG_CONFIG_HOME") {
        if !d.trim().is_empty() {
            return PathBuf::from(d).join("fmnr");
        }
    }
    home_dir().join(".config").join("fmnr")
}

pub fn home_dir() -> PathBuf {
    #[cfg(windows)]
    {
        if let Ok(p) = std::env::var("USERPROFILE") {
            if !p.trim().is_empty() {
                return PathBuf::from(p);
            }
        }
    }
    if let Ok(h) = std::env::var("HOME") {
        if !h.trim().is_empty() {
            return PathBuf::from(h);
        }
    }
    PathBuf::from(".")
}

pub fn default_device_name() -> String {
    for k in ["FMNR_HUB_NAME", "COMPUTERNAME", "HOSTNAME"] {
        if let Ok(v) = std::env::var(k) {
            let t = v.trim();
            if !t.is_empty() {
                return t.chars().take(40).collect();
            }
        }
    }
    if let Ok(s) = std::fs::read_to_string("/etc/hostname") {
        let t = s.trim();
        if !t.is_empty() {
            return t.chars().take(40).collect();
        }
    }
    "电脑".into()
}

pub fn now_unix() -> u64 {
    std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|d| d.as_secs())
        .unwrap_or(0)
}

impl Store {
    pub fn load() -> Self {
        Self::load_at(config_dir().join("hub.json"))
    }

    pub fn load_at(path: PathBuf) -> Self {
        let parsed: Option<StoreFile> = std::fs::read(&path)
            .ok()
            .and_then(|b| serde_json::from_slice(&b).ok());
        if let Some(mut f) = parsed {
            if let Some(secret) =
                unhex(&f.identity_secret).and_then(|v| <[u8; 32]>::try_from(v).ok())
            {
                let identity = Identity::from_secret(&secret);
                if f.device_name.trim().is_empty() {
                    f.device_name = default_device_name();
                }
                return Self {
                    path,
                    file: f,
                    identity,
                };
            }
        }
        // 首次运行（或旧文件损坏）：生成新身份。
        let identity = Identity::generate();
        let file = StoreFile {
            identity_secret: hex(&identity.secret()),
            device_name: default_device_name(),
            auto_accept_pair: false,
            recv_dir: None,
            share_root: None,
            paired: Vec::new(),
        };
        let s = Self {
            path,
            file,
            identity,
        };
        let _ = s.save();
        s
    }

    pub fn save(&self) -> Result<(), String> {
        if let Some(dir) = self.path.parent() {
            std::fs::create_dir_all(dir).map_err(|e| format!("建不了配置目录：{e}"))?;
        }
        let body = serde_json::to_vec_pretty(&self.file).map_err(|e| e.to_string())?;
        let tmp = self.path.with_extension("json.tmp");
        std::fs::write(&tmp, &body).map_err(|e| format!("写配置失败：{e}"))?;
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            let _ = std::fs::set_permissions(&tmp, std::fs::Permissions::from_mode(0o600));
        }
        std::fs::rename(&tmp, &self.path).map_err(|e| format!("写配置失败：{e}"))
    }

    pub fn device_id(&self) -> String {
        self.identity.device_id()
    }

    pub fn find_paired(&self, device_id: &str) -> Option<&PairedDevice> {
        self.file.paired.iter().find(|p| p.id == device_id)
    }

    /// 已知且仍被允许的设备。
    pub fn is_trusted(&self, device_id: &str, pubkey: &[u8; ED_PUB_LEN]) -> Option<PairedDevice> {
        let p = self.find_paired(device_id)?;
        if !p.allowed {
            return None;
        }
        let bytes = unhex(&p.pubkey)?;
        if bytes.as_slice() == pubkey {
            Some(p.clone())
        } else {
            None
        }
    }

    pub fn add_or_update_paired(
        &mut self,
        id: &str,
        pubkey: &[u8; ED_PUB_LEN],
        name: &str,
        remote_files: bool,
    ) {
        let hexkey = hex(pubkey);
        if let Some(p) = self.file.paired.iter_mut().find(|p| p.id == id) {
            p.pubkey = hexkey;
            p.name = name.to_owned();
            p.allowed = true;
            p.remote_files = remote_files;
        } else {
            self.file.paired.push(PairedDevice {
                id: id.to_owned(),
                pubkey: hexkey,
                name: name.to_owned(),
                paired_at: now_unix(),
                allowed: true,
                remote_files,
            });
        }
        let _ = self.save();
    }

    pub fn revoke(&mut self, id: &str) -> bool {
        let before = self.file.paired.len();
        self.file.paired.retain(|p| p.id != id);
        if before != self.file.paired.len() {
            let _ = self.save();
            true
        } else {
            false
        }
    }

    /// 手机发来的文件保存目录（自动建好）。
    pub fn recv_dir(&self) -> PathBuf {
        let d = self
            .file
            .recv_dir
            .as_deref()
            .filter(|s| !s.trim().is_empty())
            .map(PathBuf::from)
            .unwrap_or_else(|| {
                let home = home_dir();
                let dl = home.join("Downloads");
                let base = if dl.is_dir() { dl } else { home };
                base.join("fmnr")
            });
        let _ = std::fs::create_dir_all(&d);
        d
    }

    /// 手机能访问的根目录（必须存在，否则退回主目录）。
    pub fn share_root(&self) -> PathBuf {
        if let Some(p) = self
            .file
            .share_root
            .as_deref()
            .filter(|s| !s.trim().is_empty())
        {
            let p = PathBuf::from(p);
            if p.is_dir() {
                return std::fs::canonicalize(&p).unwrap_or(p);
            }
        }
        let h = home_dir();
        std::fs::canonicalize(&h).unwrap_or(h)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn store_roundtrips_identity_and_pairing() {
        let dir = std::env::temp_dir().join(format!("fmnr-hub-store-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).unwrap();
        let path = dir.join("hub.json");
        let mut s = Store::load_at(path.clone());
        let id = s.device_id();
        let phone = Identity::generate();
        let phone_id = phone.device_id();
        s.add_or_update_paired(&phone_id, &phone.public(), "华为 Mate 60", true);
        assert!(s.is_trusted(&phone_id, &phone.public()).is_some());

        let s2 = Store::load_at(path);
        assert_eq!(s2.device_id(), id);
        assert_eq!(s2.file.paired.len(), 1);
        assert!(s2.is_trusted(&phone_id, &phone.public()).is_some());
        // 别人的公钥冒充同一个 id：不信任
        let fake = Identity::generate().public();
        assert!(s2.is_trusted(&phone_id, &fake).is_none());
        let _ = std::fs::remove_dir_all(&dir);
    }
}
