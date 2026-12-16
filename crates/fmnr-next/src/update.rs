//! 更新检查：只读 GitHub Releases，不自动下载、不自动替换。
//! 用系统 `curl`（Win10 1803+ / macOS / 主流 Linux 都自带），不引 HTTP 栈。

use std::process::Command;

#[derive(Debug, Clone)]
pub struct Update {
    pub version: String,
    pub url: String,
    pub notes: String,
}

pub fn check() -> Result<Option<Update>, String> {
    let out = Command::new("curl")
        .args([
            "-sSL",
            "--max-time",
            "8",
            "-H",
            "User-Agent: fmnr-update",
            "-H",
            "Accept: application/vnd.github+json",
            "https://api.github.com/repos/bfxh/fmnr/releases/latest",
        ])
        .output()
        .map_err(|e| format!("系统没有 curl：{e}"))?;
    if !out.status.success() {
        return Err(format!(
            "检查更新失败（curl 退出码 {}）",
            out.status.code().unwrap_or(-1)
        ));
    }
    let v: serde_json::Value =
        serde_json::from_slice(&out.stdout).map_err(|e| format!("更新信息解析失败：{e}"))?;
    let tag = v
        .get("tag_name")
        .and_then(|x| x.as_str())
        .ok_or("release 没有 tag_name")?
        .trim_start_matches('v')
        .to_owned();
    let url = v
        .get("html_url")
        .and_then(|x| x.as_str())
        .unwrap_or("https://github.com/bfxh/fmnr/releases")
        .to_owned();
    let notes = v
        .get("body")
        .and_then(|x| x.as_str())
        .unwrap_or("")
        .lines()
        .take(4)
        .collect::<Vec<_>>()
        .join("\n");
    if is_newer(&tag, env!("CARGO_PKG_VERSION")) {
        Ok(Some(Update {
            version: tag,
            url,
            notes,
        }))
    } else {
        Ok(None)
    }
}

/// 语义化版本比较：只比较前 3 段数字，预发布后缀一律算「不更新」。
pub fn is_newer(candidate: &str, current: &str) -> bool {
    let parse = |s: &str| -> Vec<u64> {
        s.split(['.', '-', '+'])
            .take(3)
            .map(|p| p.parse::<u64>().unwrap_or(0))
            .collect()
    };
    let a = parse(candidate);
    let b = parse(current);
    for i in 0..3 {
        let x = a.get(i).copied().unwrap_or(0);
        let y = b.get(i).copied().unwrap_or(0);
        if x != y {
            return x > y;
        }
    }
    false
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn compares_three_segments() {
        assert!(is_newer("0.2.0", "0.1.9"));
        assert!(!is_newer("0.1.0", "0.1.0"));
        assert!(!is_newer("0.1.0", "0.2.0"));
        assert!(is_newer("1.0", "0.9.9"));
        assert!(!is_newer("1.0.0-beta", "1.0.0"));
    }
}
