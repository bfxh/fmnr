//! 回收站策略：按卷决定「删了去哪」和「占用到多少自动清」。
//!
//! 只用 `trash` crate 的跨平台枚举/清理；不做自己的回收站格式。

use crate::model::{TrashConfig, VolumeRule};
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex, RwLock};
use std::time::{Duration, SystemTime};

pub fn should_purge(used_percent: u8, rule: &VolumeRule) -> bool {
    match rule.auto_empty_percent {
        Some(limit) => used_percent >= limit.min(100),
        None => false,
    }
}

pub fn in_root(original_parent: &Path, root: &Path) -> bool {
    original_parent == root || original_parent.starts_with(root)
}

pub fn is_old(deleted_at: i64, now: i64, days: u32) -> bool {
    if days == 0 {
        return false;
    }
    // 未来时间（时钟漂移）不算旧，避免误删。
    deleted_at > 0 && deleted_at <= now && now - deleted_at >= days as i64 * 86_400
}

#[derive(Debug, Default, Clone)]
pub struct PurgeReport {
    pub root: PathBuf,
    pub removed: usize,
    pub failed: usize,
    pub used_percent: u8,
}

/// 只在占用过线时调用；按卷过滤，别把别的盘的东西一起清了。
pub fn purge_for(root: &Path, rule: &VolumeRule) -> Result<PurgeReport, String> {
    let (total, free) = crate::fsx::usage(root).ok_or("读不到卷占用")?;
    let used = if total == 0 {
        0
    } else {
        (((total - free) as f64 / total as f64) * 100.0).round() as u8
    };
    let mut report = PurgeReport {
        root: root.to_path_buf(),
        used_percent: used,
        ..Default::default()
    };
    if !should_purge(used, rule) {
        return Ok(report);
    }
    let items = trash::os_limited::list().map_err(|e| format!("读回收站失败：{e}"))?;
    let now = SystemTime::now()
        .duration_since(SystemTime::UNIX_EPOCH)
        .map(|d| d.as_secs() as i64)
        .unwrap_or(0);
    let mut doomed = Vec::new();
    for it in items {
        if in_root(&it.original_parent, root) && is_old(it.time_deleted, now, rule.min_age_days) {
            doomed.push(it);
        }
    }
    let n = doomed.len();
    if n > 0 {
        match trash::os_limited::purge_all(doomed) {
            Ok(()) => report.removed = n,
            Err(e) => {
                report.failed = n;
                return Err(format!("清理回收站失败：{e}"));
            }
        }
    }
    Ok(report)
}

/// 后台清扫：每 10 分钟看一眼配置里的卷；只做配置允许的事。
pub fn spawn_janitor(cfg: Arc<RwLock<TrashConfig>>) -> Arc<Mutex<Option<String>>> {
    let last = Arc::new(Mutex::new(None));
    let out = last.clone();
    std::thread::Builder::new()
        .name("fmnr-trash".into())
        .spawn(move || {
            // 启动先等 20 秒，别和索引抢磁盘。
            std::thread::sleep(Duration::from_secs(20));
            loop {
                let snap = cfg.read().map(|c| c.clone()).ok();
                if let Some(c) = snap {
                    for (root, rule) in &c.volumes {
                        if rule.auto_empty_percent.is_none() {
                            continue;
                        }
                        let p = Path::new(root);
                        if let Ok(r) = purge_for(p, rule) {
                            if r.removed > 0 {
                                if let Ok(mut m) = last.lock() {
                                    *m = Some(format!(
                                        "已清理 {} 的回收站：{} 项（占用 {}%）",
                                        r.root.display(),
                                        r.removed,
                                        r.used_percent
                                    ));
                                }
                            }
                        }
                    }
                }
                std::thread::sleep(Duration::from_secs(600));
            }
        })
        .ok();
    out
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::model::DeleteMode;

    fn rule(limit: Option<u8>, days: u32) -> VolumeRule {
        VolumeRule {
            mode: DeleteMode::Recycle,
            auto_empty_percent: limit,
            min_age_days: days,
        }
    }

    #[test]
    fn threshold_is_inclusive_and_off_by_default() {
        assert!(!should_purge(99, &rule(None, 7)));
        assert!(!should_purge(89, &rule(Some(90), 7)));
        assert!(should_purge(90, &rule(Some(90), 7)));
        assert!(should_purge(100, &rule(Some(120), 7)));
    }

    #[test]
    fn age_must_be_older_and_not_in_the_future() {
        let now = 1_000_000;
        assert!(!is_old(now - 10, now, 7));
        assert!(is_old(now - 8 * 86_400, now, 7));
        assert!(!is_old(now + 999, now, 7));
        assert!(!is_old(now - 999 * 86_400, now, 0));
    }

    #[test]
    fn root_filter_does_not_cross_drives() {
        assert!(in_root(Path::new("/home/a"), Path::new("/home")));
        assert!(in_root(Path::new("/home"), Path::new("/home")));
        assert!(!in_root(Path::new("/home2/a"), Path::new("/home")));
    }
}
