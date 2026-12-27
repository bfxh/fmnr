//! 远程 Linux：直接复用系统自带的 `ssh`（Windows 10+、Linux、macOS 都有），
//! 不引第三方 SSH 库，也不在 Linux 那边装任何东西。
//!
//! 只读：列目录、读文件（预览）、下载到缓存后交给系统打开。
//! 删除、重命名、上传都留在本地——远程写操作等远程那一侧有守护进程再说。

use crate::model::{Entry, RemoteHost};
use std::io::{Read, Write};
use std::path::{Path, PathBuf};
use std::process::{Command, Stdio};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Arc;
use std::time::{Duration, Instant, UNIX_EPOCH};

const LIST_CAP: usize = 16 * 1024 * 1024;
const LIST_TIMEOUT: Duration = Duration::from_secs(10);
const READ_TIMEOUT: Duration = Duration::from_secs(25);
/// 远程文件「打开」时最多下载这么多，防止一个 ISO 把缓存盘塞满。
pub const OPEN_CAP: u64 = 256 * 1024 * 1024;

/// 测试时可以换掉 ssh 可执行文件；平时就是 PATH 里的 `ssh`。
fn ssh_program() -> String {
    std::env::var("FMNR_SSH")
        .ok()
        .filter(|s| !s.trim().is_empty())
        .unwrap_or_else(|| "ssh".into())
}

/// POSIX shell 单引号转义：`it's` → `'it'\''s'`。
pub fn quote(s: &str) -> String {
    format!("'{}'", s.replace('\'', "'\\''"))
}

/// 把用户输入的远程路径收拾成干净的绝对路径。
pub fn normalize(path: &str) -> String {
    let p = path.trim().replace('\\', "/");
    if p.is_empty() {
        return "/".into();
    }
    let mut out = String::with_capacity(p.len() + 1);
    if !p.starts_with('/') {
        out.push('/');
    }
    let mut last_slash = false;
    for c in p.chars() {
        if c == '/' {
            if !last_slash {
                out.push('/');
            }
            last_slash = true;
        } else {
            out.push(c);
            last_slash = false;
        }
    }
    while out.len() > 1 && out.ends_with('/') {
        out.pop();
    }
    out
}

/// 远程路径一律按 POSIX 字符串拼，绝不走 `Path::join`（Windows 上会变反斜杠）。
pub fn join(dir: &str, name: &str) -> String {
    let d = normalize(dir);
    if d == "/" {
        format!("/{name}")
    } else {
        format!("{d}/{name}")
    }
}

pub fn parent(path: &str) -> Option<String> {
    let p = normalize(path);
    if p == "/" {
        return None;
    }
    match p.rfind('/') {
        Some(0) | None => Some("/".into()),
        Some(i) => Some(p[..i].to_string()),
    }
}

/// 面包屑：第一段是主机名（落到 `/`），后面每级一个目录。
pub fn crumbs(host: &RemoteHost, path: &str) -> Vec<(String, String)> {
    let p = normalize(path);
    let mut out = vec![(host.label().to_owned(), "/".to_owned())];
    let mut acc = String::new();
    for seg in p.split('/').filter(|s| !s.is_empty()) {
        acc.push('/');
        acc.push_str(seg);
        out.push((seg.to_owned(), acc.clone()));
    }
    out
}

/// 缓存文件名：主机 + 路径哈希 + 原文件名（清理成安全字符）。
pub fn cache_file(host: &RemoteHost, path: &str, name: &str) -> PathBuf {
    use std::hash::{Hash, Hasher};
    let mut h = std::collections::hash_map::DefaultHasher::new();
    host.target().hash(&mut h);
    host.port.hash(&mut h);
    path.hash(&mut h);
    let dir = dirs::cache_dir()
        .unwrap_or_else(std::env::temp_dir)
        .join("fmnr")
        .join("remote");
    let safe: String = name
        .chars()
        .map(|c| {
            if c.is_alphanumeric() || matches!(c, '.' | '_' | '-') {
                c
            } else {
                '_'
            }
        })
        .collect();
    let safe = if safe.is_empty() || safe.chars().all(|c| c == '.') {
        "file".to_owned()
    } else {
        safe
    };
    dir.join(format!("{:016x}-{safe}", h.finish()))
}

fn command(host: &RemoteHost, remote_cmd: &str) -> Command {
    let mut c = Command::new(ssh_program());
    c.arg("-o")
        .arg("BatchMode=yes")
        .arg("-o")
        .arg("ConnectTimeout=6")
        .arg("-o")
        .arg("ServerAliveInterval=5")
        .arg("-o")
        .arg("ServerAliveCountMax=2")
        .arg("-o")
        .arg("LogLevel=ERROR")
        .arg("-p")
        .arg(if host.port == 0 { 22 } else { host.port }.to_string());
    let hostname = host.host.trim();
    if host.user.trim().is_empty() {
        c.arg(hostname);
    } else {
        c.arg(format!("{}@{hostname}", host.user.trim()));
    }
    c.arg(remote_cmd);
    c.stdin(Stdio::null())
        .stdout(Stdio::piped())
        .stderr(Stdio::piped());
    c
}

fn spawn_err(e: std::io::Error, host: &RemoteHost) -> String {
    if e.kind() == std::io::ErrorKind::NotFound {
        "找不到 ssh 命令：Windows 10+ 自带的 OpenSSH 客户端要开着".into()
    } else {
        format!("无法启动 ssh（连 {}）：{e}", host.target())
    }
}

fn friendly(err: &str, host: &RemoteHost) -> String {
    let first = err.lines().next().unwrap_or("").trim();
    let l = err.to_ascii_lowercase();
    if l.contains("host key verification failed") {
        return "第一次连这台机器：先在终端里 ssh 一次，输 yes 接受主机指纹".into();
    }
    if l.contains("permission denied") {
        return "登录被拒：这台机器需要配好 SSH 密钥（免密登录）".into();
    }
    if l.contains("connection refused") {
        return format!(
            "{} 拒绝连接（端口 {} 对吗？sshd 开着吗？）",
            host.target(),
            if host.port == 0 { 22 } else { host.port }
        );
    }
    if l.contains("timed out")
        || l.contains("no route to host")
        || l.contains("network is unreachable")
    {
        return format!("连不上 {}（检查地址、网络和端口）", host.target());
    }
    if l.contains("no such file or directory") {
        return "找不到这个目录（或者没有权限）".into();
    }
    if l.contains("could not resolve hostname") {
        return format!("找不到主机 {}", host.host);
    }
    if l.contains("connection closed") || l.contains("connection reset") {
        return format!("和 {} 的连接断了", host.target());
    }
    if first.is_empty() {
        format!("{} 没有返回内容", host.target())
    } else {
        format!("远程：{first}")
    }
}

/// 跑一条远程命令，stdout 最多收 `cap` 字节。
/// 返回 `(字节, 是否被截断)`；被截断时直接掐掉 ssh，不等它把剩下的吐完。
fn capture(
    host: &RemoteHost,
    remote_cmd: &str,
    cap: usize,
    timeout: Duration,
) -> Result<(Vec<u8>, bool), String> {
    let mut child = command(host, remote_cmd)
        .spawn()
        .map_err(|e| spawn_err(e, host))?;
    let out = child.stdout.take().ok_or("ssh 没有输出管道")?;
    let err = child.stderr.take().ok_or("ssh 没有错误管道")?;
    let overflow = Arc::new(AtomicBool::new(false));
    let of = overflow.clone();
    let out_reader = std::thread::spawn(move || {
        let mut buf = Vec::new();
        let _ = out.take(cap as u64 + 1).read_to_end(&mut buf);
        if buf.len() > cap {
            buf.truncate(cap);
            of.store(true, Ordering::Relaxed);
        }
        buf
    });
    let err_reader = std::thread::spawn(move || {
        let mut buf = Vec::new();
        let _ = err.take(8192).read_to_end(&mut buf);
        buf
    });
    let start = Instant::now();
    let mut timed_out = false;
    let mut killed = false;
    let status = loop {
        match child.try_wait() {
            Ok(Some(st)) => break Some(st),
            Ok(None) => {
                if overflow.load(Ordering::Relaxed) {
                    let _ = child.kill();
                    let _ = child.wait();
                    killed = true;
                    break None;
                }
                if start.elapsed() >= timeout {
                    let _ = child.kill();
                    let _ = child.wait();
                    timed_out = true;
                    break None;
                }
                std::thread::sleep(Duration::from_millis(8));
            }
            Err(_) => {
                let _ = child.kill();
                let _ = child.wait();
                timed_out = true;
                break None;
            }
        }
    };
    let out = out_reader.join().unwrap_or_default();
    let err = String::from_utf8_lossy(&err_reader.join().unwrap_or_default())
        .trim()
        .to_owned();
    if timed_out {
        return Err(format!("连 {} 超时", host.target()));
    }
    if killed {
        return Ok((out, true));
    }
    let ok = status.map(|s| s.success()).unwrap_or(false);
    if !ok {
        return Err(friendly(&err, host));
    }
    Ok((out, false))
}

/// 解析 `find -printf '%Y\t%s\t%T@\t%f\0'` 的输出。
pub fn parse_listing(dir: &str, data: &[u8]) -> Vec<Entry> {
    let mut out = Vec::new();
    for rec in data.split(|b| *b == 0) {
        if rec.is_empty() {
            continue;
        }
        let s = String::from_utf8_lossy(rec);
        let mut it = s.splitn(4, '\t');
        let (Some(ty), Some(size), Some(mtime), Some(name)) =
            (it.next(), it.next(), it.next(), it.next())
        else {
            continue;
        };
        if name.is_empty() {
            continue;
        }
        let is_dir = ty == "d";
        let size: u64 = if is_dir { 0 } else { size.parse().unwrap_or(0) };
        let secs = mtime
            .split('.')
            .next()
            .and_then(|x| x.parse::<u64>().ok())
            .unwrap_or(0);
        let modified = if secs > 0 {
            UNIX_EPOCH.checked_add(Duration::from_secs(secs))
        } else {
            None
        };
        let path = join(dir, name);
        out.push(Entry {
            path: PathBuf::from(&path),
            name: name.to_string(),
            key: name.to_lowercase(),
            is_dir,
            size,
            modified,
        });
    }
    out
}

pub fn list(host: &RemoteHost, dir: &str) -> Result<Vec<Entry>, String> {
    let dir = normalize(dir);
    let cmd = format!(
        "LC_ALL=C find {} -mindepth 1 -maxdepth 1 -printf '%Y\\t%s\\t%T@\\t%f\\0'",
        quote(&dir)
    );
    let (out, _) = capture(host, &cmd, LIST_CAP, LIST_TIMEOUT)?;
    Ok(parse_listing(&dir, &out))
}

/// 读远程文件的前 `cap` 字节（预览用）。
pub fn read(host: &RemoteHost, path: &str, cap: usize) -> Result<(Vec<u8>, bool), String> {
    let cmd = format!("cat -- {}", quote(&normalize(path)));
    capture(host, &cmd, cap, READ_TIMEOUT)
}

/// 登录后的默认目录：配置里填了就听配置的，没填就问远端 `pwd`。
pub fn initial_dir(host: &RemoteHost) -> Result<String, String> {
    if !host.path.trim().is_empty() {
        return Ok(normalize(&host.path));
    }
    let (out, _) = capture(host, "pwd", 4096, Duration::from_secs(8))?;
    let s = String::from_utf8_lossy(&out);
    let s = s.lines().next().unwrap_or("").trim();
    if s.is_empty() {
        Ok("/".into())
    } else {
        Ok(normalize(s))
    }
}

/// 把远程文件流式下载到本地缓存（不经过内存整块缓冲）。
pub fn download(host: &RemoteHost, path: &str, dest: &Path, cap: u64) -> Result<u64, String> {
    if let Some(parent) = dest.parent() {
        std::fs::create_dir_all(parent).map_err(|e| format!("建缓存目录失败：{e}"))?;
    }
    let mut child = command(host, &format!("cat -- {}", quote(&normalize(path))))
        .spawn()
        .map_err(|e| spawn_err(e, host))?;
    let mut stdout = child.stdout.take().ok_or("ssh 没有输出管道")?;
    let stderr = child.stderr.take().ok_or("ssh 没有错误管道")?;
    let err_reader = std::thread::spawn(move || {
        let mut buf = Vec::new();
        let _ = stderr.take(8192).read_to_end(&mut buf);
        buf
    });
    let mut file = std::fs::File::create(dest).map_err(|e| format!("写缓存失败：{e}"))?;
    let mut buf = [0u8; 64 * 1024];
    let mut total = 0u64;
    let mut overflow = false;
    let mut io_err: Option<String> = None;
    loop {
        match stdout.read(&mut buf) {
            Ok(0) => break,
            Ok(n) => {
                total += n as u64;
                if total > cap {
                    overflow = true;
                    break;
                }
                if let Err(e) = file.write_all(&buf[..n]) {
                    io_err = Some(e.to_string());
                    break;
                }
            }
            Err(e) => {
                io_err = Some(e.to_string());
                break;
            }
        }
    }
    if overflow || io_err.is_some() {
        let _ = child.kill();
    }
    let status = child.wait().map_err(|e| format!("等待 ssh 失败：{e}"))?;
    let err = String::from_utf8_lossy(&err_reader.join().unwrap_or_default())
        .trim()
        .to_owned();
    if let Some(e) = io_err {
        let _ = std::fs::remove_file(dest);
        return Err(format!("下载失败：{e}"));
    }
    if overflow {
        let _ = std::fs::remove_file(dest);
        return Err(format!("文件超过 {} MB，不下载到本地", cap / (1024 * 1024)));
    }
    if !status.success() {
        let _ = std::fs::remove_file(dest);
        return Err(friendly(&err, host));
    }
    drop(file);
    Ok(total)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn quote_escapes_single_quotes() {
        assert_eq!(quote("/home/me"), "'/home/me'");
        assert_eq!(quote("/tmp/it's"), "'/tmp/it'\\''s'");
    }

    #[test]
    fn normalize_join_parent_behave_on_posix_strings() {
        assert_eq!(normalize(""), "/");
        assert_eq!(normalize("/home//me/"), "/home/me");
        assert_eq!(normalize("srv/data"), "/srv/data");
        assert_eq!(join("/", "etc"), "/etc");
        assert_eq!(join("/home/me/", "a.txt"), "/home/me/a.txt");
        assert_eq!(parent("/home/me").as_deref(), Some("/home"));
        assert_eq!(parent("/home").as_deref(), Some("/"));
        assert_eq!(parent("/"), None);
        assert_eq!(parent("").as_deref(), None);
    }

    #[test]
    fn crumbs_start_with_host_and_end_at_path() {
        let host = RemoteHost {
            name: "开发机".into(),
            host: "10.0.0.2".into(),
            user: "me".into(),
            port: 22,
            path: String::new(),
        };
        let c = crumbs(&host, "/srv/app");
        let labels: Vec<&str> = c.iter().map(|(l, _)| l.as_str()).collect();
        assert_eq!(labels, ["开发机", "srv", "app"]);
        assert_eq!(c[2].1, "/srv/app");
        assert_eq!(crumbs(&host, "/").len(), 1);
    }

    #[test]
    fn listing_parses_types_sizes_times_and_odd_names() {
        let data = b"d\t4096\t1765000000.2500000000\tsrc\0f\t128\t1765000100.0000000000\tnote with\ttab.txt\0l\t10\t0\tlink\0";
        let v = parse_listing("/srv", data);
        assert_eq!(v.len(), 3);
        assert!(v[0].is_dir);
        assert_eq!(v[0].path, PathBuf::from("/srv/src"));
        assert_eq!(v[1].name, "note with\ttab.txt");
        assert_eq!(v[1].size, 128);
        assert!(!v[1].is_dir);
        assert!(v[1].modified.is_some());
        // 符号链接（%Y 给目标类型）统一按普通条目处理
        assert!(!v[2].is_dir);
        assert_eq!(v[2].path, PathBuf::from("/srv/link"));
    }

    #[test]
    fn cache_file_is_stable_and_safe() {
        let host = RemoteHost {
            name: String::new(),
            host: "box".into(),
            user: "me".into(),
            port: 22,
            path: String::new(),
        };
        let a = cache_file(&host, "/srv/图 1.png", "图 1.png");
        let b = cache_file(&host, "/srv/图 1.png", "图 1.png");
        assert_eq!(a, b);
        let name = a.file_name().unwrap().to_string_lossy().into_owned();
        assert!(name.ends_with("-图_1.png"), "{name}");
        assert!(
            a.parent().unwrap().ends_with("fmnr/remote")
                || a.parent().unwrap().ends_with("fmnr\\remote")
        );
    }
}
