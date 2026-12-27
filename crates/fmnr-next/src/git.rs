//! 只读的 Git 状态：给预览面板用。
//! 不链接 libgit2、不解析对象库，只调本机 `git`；拿不到就当作「不在仓库里」。

use std::collections::HashMap;
use std::io::Read;
use std::path::{Path, PathBuf};
use std::process::{Command, Stdio};
use std::sync::{Mutex, OnceLock};
use std::time::{Duration, Instant};

#[derive(Debug, Clone, Default)]
pub struct FileGit {
    pub root: PathBuf,
    pub branch: String,
    pub status: Option<char>,
    pub dirty: usize,
    pub ahead: u32,
    pub behind: u32,
}

#[derive(Debug, Default, Clone)]
pub struct RepoStatus {
    pub branch: String,
    pub dirty: usize,
    pub ahead: u32,
    pub behind: u32,
    pub entries: HashMap<String, char>,
}

fn cache() -> &'static Mutex<HashMap<PathBuf, (Instant, RepoStatus)>> {
    static C: OnceLock<Mutex<HashMap<PathBuf, (Instant, RepoStatus)>>> = OnceLock::new();
    C.get_or_init(|| Mutex::new(HashMap::new()))
}

pub fn repo_root(path: &Path) -> Option<PathBuf> {
    let start = if path.is_dir() {
        path.to_path_buf()
    } else {
        path.parent()?.to_path_buf()
    };
    let mut cur = Some(start.as_path());
    let mut hops = 0;
    while let Some(dir) = cur {
        if dir.join(".git").exists() {
            return Some(dir.to_path_buf());
        }
        hops += 1;
        if hops > 24 {
            break;
        }
        cur = dir.parent();
    }
    None
}

pub fn file_status(path: &Path) -> Option<FileGit> {
    let root = repo_root(path)?;
    let st = repo_state(&root)?;
    let rel = path
        .strip_prefix(&root)
        .ok()?
        .to_string_lossy()
        .replace('\\', "/");
    let status = st.entries.get(&rel).copied().or_else(|| {
        // 目录：只要子树里有改动就算脏。
        if path.is_dir() {
            let prefix = format!("{rel}/");
            st.entries
                .keys()
                .any(|k| k.starts_with(&prefix))
                .then_some('M')
        } else {
            None
        }
    });
    Some(FileGit {
        root,
        branch: st.branch,
        status,
        dirty: st.dirty,
        ahead: st.ahead,
        behind: st.behind,
    })
}

fn repo_state(root: &Path) -> Option<RepoStatus> {
    {
        let guard = cache().lock().ok()?;
        if let Some((at, st)) = guard.get(root) {
            if at.elapsed() < Duration::from_secs(3) {
                return Some(st.clone());
            }
        }
    }
    let raw = run_git(root, &["status", "--porcelain=v1", "-z", "--branch"])?;
    let st = parse_status(&raw);
    if let Ok(mut guard) = cache().lock() {
        guard.insert(root.to_path_buf(), (Instant::now(), st.clone()));
        if guard.len() > 32 {
            guard.retain(|_, (at, _)| at.elapsed() < Duration::from_secs(30));
        }
    }
    Some(st)
}

/// 纯解析，方便单测。输入是 `status --porcelain=v1 -z --branch` 的原始字节。
pub fn parse_status(raw: &[u8]) -> RepoStatus {
    let mut st = RepoStatus::default();
    let mut it = raw.split(|b| *b == 0).filter(|s| !s.is_empty());
    while let Some(rec) = it.next() {
        let s = String::from_utf8_lossy(rec);
        if let Some(rest) = s.strip_prefix("## ") {
            parse_branch(rest, &mut st);
            continue;
        }
        if s.len() < 4 {
            continue;
        }
        let bytes = s.as_bytes();
        let x = bytes[0] as char;
        let y = bytes[1] as char;
        let path = s[3..].to_string();
        // 重命名/复制在 -z 下把原路径放在下一条记录里，跳过。
        if matches!(x, 'R' | 'C') {
            let _ = it.next();
        }
        let code = if x == '?' {
            '?'
        } else if x == '!' {
            '!'
        } else {
            y.max(x)
        };
        st.entries.insert(path, code);
    }
    st.dirty = st.entries.len();
    st
}

fn parse_branch(rest: &str, st: &mut RepoStatus) {
    let head = rest.split("...").next().unwrap_or(rest).trim();
    st.branch = head.to_owned();
    if let Some(start) = rest.find("[ahead ") {
        st.ahead = rest[start + 7..]
            .split(|c: char| !c.is_ascii_digit())
            .next()
            .and_then(|s| s.parse().ok())
            .unwrap_or(0);
    }
    if let Some(start) = rest.find("behind ") {
        st.behind = rest[start + 7..]
            .split(|c: char| !c.is_ascii_digit())
            .next()
            .and_then(|s| s.parse().ok())
            .unwrap_or(0);
    }
}

fn run_git(root: &Path, args: &[&str]) -> Option<Vec<u8>> {
    let mut child = Command::new("git")
        .arg("-C")
        .arg(root)
        .args(args)
        .stdin(Stdio::null())
        .stdout(Stdio::piped())
        .stderr(Stdio::null())
        .spawn()
        .ok()?;
    let mut stdout = child.stdout.take()?;
    let reader = std::thread::spawn(move || {
        let mut buf = Vec::new();
        let _ = stdout.read_to_end(&mut buf);
        buf
    });
    let start = Instant::now();
    loop {
        match child.try_wait() {
            Ok(Some(_)) => break,
            Ok(None) if start.elapsed() < Duration::from_millis(900) => {
                std::thread::sleep(Duration::from_millis(5));
            }
            _ => {
                let _ = child.kill();
                let _ = child.wait();
                return None;
            }
        }
    }
    let buf = reader.join().ok()?;
    Some(buf)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_branch_ahead_behind_and_codes() {
        let raw = b"## main...origin/main [ahead 2, behind 1]\0 M src/app.rs\0?? new.txt\0";
        let st = parse_status(raw);
        assert_eq!(st.branch, "main");
        assert_eq!(st.ahead, 2);
        assert_eq!(st.behind, 1);
        assert_eq!(st.dirty, 2);
        assert_eq!(st.entries.get("src/app.rs"), Some(&'M'));
        assert_eq!(st.entries.get("new.txt"), Some(&'?'));
    }

    #[test]
    fn rename_swallows_the_extra_record() {
        // -z 下重命名是「新路径\0旧路径」，旧路径要被吞掉。
        let raw = b"## main\0R  new.rs\0old.rs\0 M keep.rs\0";
        let st = parse_status(raw);
        assert_eq!(st.dirty, 2);
        assert!(st.entries.contains_key("keep.rs"));
        assert!(st.entries.contains_key("new.rs"));
        assert!(!st.entries.contains_key("old.rs"));
    }

    #[test]
    fn detached_head_is_not_a_branch() {
        let st = parse_status(b"## HEAD (no branch)\0");
        assert!(st.branch.contains("HEAD"));
    }
}
