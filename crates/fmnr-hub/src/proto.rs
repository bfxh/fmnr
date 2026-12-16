//! 传输帧、文件收发与远端文件访问的路径边界。

use crate::crypto::FrameCipher;
use serde_json::{json, Value};
use sha2::{Digest, Sha256};
use std::collections::HashMap;
use std::fs::File;
use std::io::{Read, Write};
use std::net::TcpStream;
use std::path::{Component, Path, PathBuf};
use std::sync::{Arc, Mutex};
use std::time::{SystemTime, UNIX_EPOCH};

pub const DISCOVERY_PORT: u16 = 47654;
pub const TCP_PORT: u16 = 47655;
pub const DISCOVER_MAGIC: &[u8] = b"FMH1-DISCOVER";
pub const CHUNK_MAX: usize = 128 * 1024;
const MAX_HS_FRAME: usize = 8192;
const MAX_ENC_FRAME: usize = 8 * 1024 * 1024;

pub const MSG_CTRL: u8 = 0x01;
pub const MSG_CHUNK: u8 = 0x02;

pub fn hs_write(stream: &mut TcpStream, kind: u8, body: &[u8]) -> Result<(), String> {
    let len = (body.len() + 1) as u32;
    let mut buf = Vec::with_capacity(4 + body.len() + 1);
    buf.extend_from_slice(&len.to_be_bytes());
    buf.push(kind);
    buf.extend_from_slice(body);
    stream
        .write_all(&buf)
        .map_err(|e| format!("发送握手失败：{e}"))
}

pub fn hs_read(stream: &mut TcpStream) -> Result<(u8, Vec<u8>), String> {
    let mut lb = [0u8; 4];
    stream
        .read_exact(&mut lb)
        .map_err(|e| format!("读握手失败：{e}"))?;
    let n = u32::from_be_bytes(lb) as usize;
    if n == 0 || n > MAX_HS_FRAME {
        return Err("握手帧长度不合法".into());
    }
    let mut body = vec![0u8; n];
    stream
        .read_exact(&mut body)
        .map_err(|e| format!("读握手失败：{e}"))?;
    let kind = body[0];
    body.remove(0);
    Ok((kind, body))
}

struct Writer {
    stream: TcpStream,
    cipher: Arc<Mutex<FrameCipher>>,
    next_id: u64,
}

/// 已完成握手的加密连接：可并发发送，接收只应由一个线程调用。
pub struct SecureConn {
    reader: TcpStream,
    cipher: Arc<Mutex<FrameCipher>>,
    writer: Arc<Mutex<Writer>>,
}

pub enum Incoming {
    Ctrl(Value),
    Chunk {
        id: u64,
        seq: u32,
        fin: bool,
        data: Vec<u8>,
    },
}

impl SecureConn {
    pub fn new(stream: TcpStream, cipher: FrameCipher) -> Result<Self, String> {
        let reader = stream
            .try_clone()
            .map_err(|e| format!("连接复制失败：{e}"))?;
        let cipher = Arc::new(Mutex::new(cipher));
        let seed = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .map(|d| d.as_nanos() as u64)
            .unwrap_or(1);
        let next_id = (seed & 0x000f_ffff_ffff_ffff).max(1000);
        let writer = Writer {
            stream,
            cipher: cipher.clone(),
            next_id,
        };
        Ok(Self {
            reader,
            cipher,
            writer: Arc::new(Mutex::new(writer)),
        })
    }

    /// 主动断开这条连接（让对端重连后按最新权限/共享目录生效）。
    pub fn close(&self) {
        let _ = self.reader.shutdown(std::net::Shutdown::Both);
    }

    fn send_frame(&self, plaintext: &[u8]) -> Result<(), String> {
        let mut w = self.writer.lock().map_err(|_| "发送锁坏了".to_string())?;
        let ct = w
            .cipher
            .lock()
            .map_err(|_| "加密锁坏了".to_string())?
            .seal(plaintext)?;
        let mut out = Vec::with_capacity(4 + ct.len());
        out.extend_from_slice(&(ct.len() as u32).to_be_bytes());
        out.extend_from_slice(&ct);
        w.stream
            .write_all(&out)
            .map_err(|e| format!("发送失败：{e}"))
    }

    pub fn recv(&self) -> Result<Incoming, String> {
        let mut lb = [0u8; 4];
        let mut r = &self.reader;
        r.read_exact(&mut lb)
            .map_err(|_| "连接已断开".to_string())?;
        let n = u32::from_be_bytes(lb) as usize;
        if !(17..=MAX_ENC_FRAME).contains(&n) {
            return Err("加密帧长度不合法".into());
        }
        let mut ct = vec![0u8; n];
        r.read_exact(&mut ct)
            .map_err(|_| "连接已断开".to_string())?;
        let pt = self
            .cipher
            .lock()
            .map_err(|_| "加密锁坏了".to_string())?
            .open(&ct)?;
        if pt.is_empty() {
            return Err("空帧".into());
        }
        let kind = pt[0];
        let body = &pt[1..];
        match kind {
            MSG_CTRL => {
                let v: Value =
                    serde_json::from_slice(body).map_err(|e| format!("消息解析失败：{e}"))?;
                Ok(Incoming::Ctrl(v))
            }
            MSG_CHUNK => {
                if body.len() < 13 {
                    return Err("文件块太短".into());
                }
                let id = u64::from_be_bytes(body[0..8].try_into().unwrap_or([0; 8]));
                let seq = u32::from_be_bytes(body[8..12].try_into().unwrap_or([0; 4]));
                let fin = body[12] != 0;
                Ok(Incoming::Chunk {
                    id,
                    seq,
                    fin,
                    data: body[13..].to_vec(),
                })
            }
            other => Err(format!("未知帧类型 {other}")),
        }
    }

    pub fn send_ctrl(&self, v: &Value) -> Result<(), String> {
        let body = serde_json::to_vec(v).map_err(|e| e.to_string())?;
        let mut pt = Vec::with_capacity(1 + body.len());
        pt.push(MSG_CTRL);
        pt.extend_from_slice(&body);
        self.send_frame(&pt)
    }

    pub fn next_id(&self) -> u64 {
        if let Ok(mut w) = self.writer.lock() {
            let id = w.next_id;
            w.next_id = id.wrapping_add(1).max(1000);
            id
        } else {
            1000
        }
    }

    pub fn send_text(&self, text: &str) -> Result<u64, String> {
        let id = self.next_id();
        self.send_ctrl(&json!({"t":"text","id":id,"text":text}))?;
        Ok(id)
    }

    pub fn send_chunk(&self, id: u64, seq: u32, fin: bool, data: &[u8]) -> Result<(), String> {
        let mut pt = Vec::with_capacity(14 + data.len());
        pt.push(MSG_CHUNK);
        pt.extend_from_slice(&id.to_be_bytes());
        pt.extend_from_slice(&seq.to_be_bytes());
        pt.push(if fin { 1 } else { 0 });
        pt.extend_from_slice(data);
        self.send_frame(&pt)
    }

    /// 把本地文件作为一条 file_begin → chunks → file_done 流发出。
    /// `forced_id` 用于 fs_get 的应答（id = 请求号）。
    pub fn send_file_stream(
        &self,
        path: &Path,
        name: &str,
        forced_id: Option<u64>,
    ) -> Result<u64, String> {
        let md = std::fs::metadata(path).map_err(|e| format!("读不到文件：{e}"))?;
        if !md.is_file() {
            return Err("不是普通文件".into());
        }
        let size = md.len();
        let id = forced_id.unwrap_or_else(|| self.next_id());
        let mut f = File::open(path).map_err(|e| format!("打不开文件：{e}"))?;
        self.send_ctrl(&json!({
            "t":"file_begin", "id": id, "name": name, "size": size, "mime": guess_mime(name)
        }))?;
        let mut hasher = Sha256::new();
        let mut seq: u32 = 0;
        let mut buf = vec![0u8; CHUNK_MAX];
        // 先读一块，用「下一块是不是空」判断当前块是否为最后一块（每块都尽量读满）。
        let read_chunk = |f: &mut File, buf: &mut [u8]| -> Result<usize, String> {
            let mut n = 0usize;
            while n < buf.len() {
                match f.read(&mut buf[n..]) {
                    Ok(0) => break,
                    Ok(k) => n += k,
                    Err(e) if e.kind() == std::io::ErrorKind::Interrupted => continue,
                    Err(e) => return Err(format!("读文件失败：{e}")),
                }
            }
            Ok(n)
        };
        let mut cur = read_chunk(&mut f, &mut buf)?;
        loop {
            let next = if cur == buf.len() {
                read_chunk(&mut f, &mut buf)?
            } else {
                0
            };
            let fin = next == 0;
            hasher.update(&buf[..cur]);
            self.send_chunk(id, seq, fin, &buf[..cur])?;
            seq = seq.wrapping_add(1);
            if fin {
                break;
            }
            cur = next;
        }
        let digest = hasher.finalize();
        self.send_ctrl(&json!({"t":"file_done","id":id,"sha256":crate::crypto::hex(&digest)}))?;
        Ok(id)
    }

    pub fn send_file(&self, path: &Path) -> Result<u64, String> {
        let name = path
            .file_name()
            .map(|s| s.to_string_lossy().into_owned())
            .unwrap_or_else(|| "file".into());
        self.send_file_stream(path, &name, None)
    }

    pub fn send_ack(
        &self,
        id: u64,
        ok: bool,
        saved: Option<&str>,
        err: Option<&str>,
    ) -> Result<(), String> {
        let mut v = json!({"t":"ack","id":id,"ok":ok});
        if let Some(s) = saved {
            v["saved"] = json!(s);
        }
        if let Some(e) = err {
            v["err"] = json!(e);
        }
        self.send_ctrl(&v)
    }
}

pub fn guess_mime(name: &str) -> &'static str {
    let ext = Path::new(name)
        .extension()
        .and_then(|e| e.to_str())
        .unwrap_or("")
        .to_ascii_lowercase();
    match ext.as_str() {
        "jpg" | "jpeg" => "image/jpeg",
        "png" => "image/png",
        "gif" => "image/gif",
        "webp" => "image/webp",
        "mp4" => "video/mp4",
        "mp3" => "audio/mpeg",
        "txt" | "md" => "text/plain",
        "pdf" => "application/pdf",
        "apk" => "application/vnd.android.package-archive",
        _ => "application/octet-stream",
    }
}

/// 收文件：按 id 建 .part，校验大小和 SHA-256 后再改名落到目标目录。
pub struct RxFiles {
    pub dir: PathBuf,
    inner: HashMap<u64, RxFile>,
}

struct RxFile {
    name: String,
    size: u64,
    part: PathBuf,
    file: File,
    hasher: Sha256,
    received: u64,
    finished: bool,
    next_seq: u32,
}

#[derive(Debug, Clone)]
pub struct Completed {
    pub id: u64,
    pub name: String,
    pub path: PathBuf,
    pub size: u64,
}

pub fn sanitize_file_name(name: &str) -> String {
    let base = name.rsplit(['/', '\\']).next().unwrap_or("").trim();
    let cleaned: String = base
        .chars()
        .filter(|c| !c.is_control() && !matches!(c, ':' | '*' | '?' | '"' | '<' | '>' | '|'))
        .collect();
    let cleaned = cleaned.trim().trim_matches('.').to_owned();
    if cleaned.is_empty() {
        "file".into()
    } else {
        cleaned.chars().take(180).collect()
    }
}

/// `notes.txt` 已存在 → `notes-2.txt`。
pub fn unique_dest(dir: &Path, name: &str) -> PathBuf {
    let p = Path::new(name);
    let stem = p
        .file_stem()
        .map(|s| s.to_string_lossy().into_owned())
        .filter(|s| !s.is_empty())
        .unwrap_or_else(|| "file".into());
    let ext = p
        .extension()
        .map(|e| e.to_string_lossy().into_owned())
        .unwrap_or_default();
    let make = |s: &str| {
        if ext.is_empty() {
            dir.join(s)
        } else {
            dir.join(format!("{s}.{ext}"))
        }
    };
    let first = make(&stem);
    if !first.exists() {
        return first;
    }
    for i in 2..100_000u32 {
        let c = make(&format!("{stem}-{i}"));
        if !c.exists() {
            return c;
        }
    }
    make(&format!("{stem}-{}", std::process::id()))
}

impl RxFiles {
    pub fn new(dir: PathBuf) -> Self {
        let _ = std::fs::create_dir_all(&dir);
        Self {
            dir,
            inner: HashMap::new(),
        }
    }

    pub fn knows(&self, id: u64) -> bool {
        self.inner.contains_key(&id)
    }

    pub fn begin(&mut self, id: u64, name: &str, size: u64) -> Result<(), String> {
        let clean = sanitize_file_name(name);
        let part = self.dir.join(format!(".fmnr-{id:x}.part"));
        let file = File::create(&part).map_err(|e| format!("建临时文件失败：{e}"))?;
        self.inner.insert(
            id,
            RxFile {
                name: clean,
                size,
                part,
                file,
                hasher: Sha256::new(),
                received: 0,
                finished: false,
                next_seq: 0,
            },
        );
        Ok(())
    }

    pub fn chunk(&mut self, id: u64, seq: u32, fin: bool, data: &[u8]) -> Result<(), String> {
        let Some(r) = self.inner.get_mut(&id) else {
            return Err("收到未知文件块".into());
        };
        if seq != r.next_seq {
            return Err("文件块顺序乱了".into());
        }
        r.next_seq = seq.wrapping_add(1);
        r.received = r
            .received
            .checked_add(data.len() as u64)
            .ok_or("文件太大")?;
        if r.received > r.size {
            return Err("收到的字节比声明的大".into());
        }
        r.file
            .write_all(data)
            .map_err(|e| format!("写文件失败：{e}"))?;
        r.hasher.update(data);
        if fin {
            r.finished = true;
        }
        Ok(())
    }

    pub fn abort(&mut self, id: u64) {
        if let Some(r) = self.inner.remove(&id) {
            let _ = std::fs::remove_file(&r.part);
        }
    }

    pub fn done(&mut self, id: u64, sha_hex: &str) -> Result<Completed, String> {
        let Some(mut r) = self.inner.remove(&id) else {
            return Err("没有这个文件的接收记录".into());
        };
        let fail = |r: &RxFile, msg: String| {
            let _ = std::fs::remove_file(&r.part);
            msg
        };
        if !r.finished {
            let msg = fail(&r, "文件没传完就收到结束消息".into());
            drop(r);
            return Err(msg);
        }
        if r.received != r.size {
            let msg = fail(&r, "文件大小对不上".into());
            drop(r);
            return Err(msg);
        }
        let _ = r.file.flush();
        let actual = crate::crypto::hex(&r.hasher.clone().finalize());
        if actual != sha_hex.to_ascii_lowercase() {
            let msg = fail(&r, "文件校验不一致（SHA-256）".into());
            drop(r.file);
            return Err(msg);
        }
        drop(r.file);
        let dest = unique_dest(&self.dir, &r.name);
        if let Err(e) = std::fs::rename(&r.part, &dest) {
            let _ = std::fs::remove_file(&r.part);
            return Err(format!("落盘失败：{e}"));
        }
        let name = dest
            .file_name()
            .map(|s| s.to_string_lossy().into_owned())
            .unwrap_or_else(|| r.name.clone());
        Ok(Completed {
            id,
            name,
            path: dest,
            size: r.size,
        })
    }
}

#[derive(Debug, Clone)]
pub struct FsEntry {
    pub name: String,
    pub dir: bool,
    pub size: u64,
    pub mtime: u64,
}

/// 把手机发来的虚拟路径限制在共享根内：`/a/b` 或 `a/b` 都相对根，禁止 `..` 逃逸。
pub fn resolve_shared(root: &Path, vpath: &str) -> Result<PathBuf, String> {
    let root = std::fs::canonicalize(root).map_err(|e| format!("共享目录打不开：{e}"))?;
    let rel = vpath.trim().trim_start_matches(['/', '\\']);
    let mut out = root.clone();
    if !rel.is_empty() {
        for comp in Path::new(rel).components() {
            match comp {
                Component::Normal(s) => out.push(s),
                Component::CurDir => {}
                _ => return Err("路径不允许".into()),
            }
        }
    }
    if !out.exists() {
        return Err("找不到这个路径".into());
    }
    let canon = std::fs::canonicalize(&out).map_err(|e| format!("路径打不开：{e}"))?;
    if !canon.starts_with(&root) {
        return Err("只能访问共享目录里的文件".into());
    }
    Ok(canon)
}

/// 虚拟路径（相对共享根，/ 分隔）用于回显。
pub fn virtual_path(root: &Path, real: &Path) -> String {
    match real.strip_prefix(root) {
        Ok(rel) => {
            let s = rel.to_string_lossy().replace('\\', "/");
            if s.is_empty() {
                "/".into()
            } else {
                format!("/{s}")
            }
        }
        Err(_) => "/".into(),
    }
}

pub fn list_shared(root: &Path, vpath: &str) -> Result<(String, Vec<FsEntry>), String> {
    let dir = resolve_shared(root, vpath)?;
    if !dir.is_dir() {
        return Err("这不是文件夹".into());
    }
    let root = std::fs::canonicalize(root).unwrap_or_else(|_| root.to_path_buf());
    let mut out = Vec::new();
    let rd = std::fs::read_dir(&dir).map_err(|e| format!("读目录失败：{e}"))?;
    for ent in rd.flatten() {
        let name = ent.file_name().to_string_lossy().into_owned();
        if name.starts_with('.') {
            continue;
        }
        let md = match ent.metadata() {
            Ok(m) => m,
            Err(_) => continue,
        };
        let mtime = md
            .modified()
            .ok()
            .and_then(|t| t.duration_since(UNIX_EPOCH).ok())
            .map(|d| d.as_secs())
            .unwrap_or(0);
        out.push(FsEntry {
            name,
            dir: md.is_dir(),
            size: if md.is_dir() { 0 } else { md.len() },
            mtime,
        });
    }
    out.sort_by(|a, b| {
        b.dir
            .cmp(&a.dir)
            .then_with(|| a.name.to_lowercase().cmp(&b.name.to_lowercase()))
    });
    Ok((virtual_path(&root, &dir), out))
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::crypto::derive_keys;
    use std::net::TcpListener;

    fn cipher_pair() -> (FrameCipher, FrameCipher) {
        let k = derive_keys(&[7u8; 32], &[8u8; 32], &[9u8; 32]);
        (FrameCipher::client(&k), FrameCipher::server(&k))
    }

    #[test]
    fn encrypted_stream_transfers_file_and_verifies() {
        let root = std::env::temp_dir().join(format!("fmnr-hub-xfer-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&root);
        let src_dir = root.join("src");
        let dst_dir = root.join("dst");
        std::fs::create_dir_all(&src_dir).unwrap();
        std::fs::create_dir_all(&dst_dir).unwrap();
        let src = src_dir.join("big.bin");
        let data: Vec<u8> = (0..(CHUNK_MAX * 2 + 1234))
            .map(|i| (i * 7 + 3) as u8)
            .collect();
        std::fs::write(&src, &data).unwrap();

        let lis = TcpListener::bind("127.0.0.1:0").unwrap();
        let addr = lis.local_addr().unwrap();
        let (c1, s1) = cipher_pair();
        let t = std::thread::spawn(move || {
            let (stream, _) = lis.accept().unwrap();
            let conn = SecureConn::new(stream, c1).unwrap();
            conn.send_file(&src).unwrap();
        });
        let stream = TcpStream::connect(addr).unwrap();
        let conn = SecureConn::new(stream, s1).unwrap();
        let mut rx = RxFiles::new(dst_dir.clone());
        let completed;
        loop {
            match conn.recv().unwrap() {
                Incoming::Ctrl(v) => match v["t"].as_str() {
                    Some("file_begin") => {
                        rx.begin(
                            v["id"].as_u64().unwrap(),
                            v["name"].as_str().unwrap(),
                            v["size"].as_u64().unwrap(),
                        )
                        .unwrap();
                    }
                    Some("file_done") => {
                        let done = rx
                            .done(v["id"].as_u64().unwrap(), v["sha256"].as_str().unwrap())
                            .unwrap();
                        conn.send_ack(done.id, true, Some(&done.name), None)
                            .unwrap();
                        completed = done;
                        break;
                    }
                    _ => {}
                },
                Incoming::Chunk { id, seq, fin, data } => {
                    rx.chunk(id, seq, fin, &data).unwrap();
                }
            }
        }
        t.join().unwrap();
        let done = completed;
        assert_eq!(std::fs::read(&done.path).unwrap(), data);
        assert_eq!(done.size as usize, data.len());
        // 再传一次同名 → 自动 -2
        let name = unique_dest(&dst_dir, &done.name);
        assert_eq!(name.file_name().unwrap().to_string_lossy(), "big-2.bin");
        let _ = std::fs::remove_dir_all(&root);
    }

    #[test]
    fn rx_rejects_bad_checksum() {
        let dir = std::env::temp_dir().join(format!("fmnr-hub-bad-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        let mut rx = RxFiles::new(dir.clone());
        rx.begin(5, "a.txt", 3).unwrap();
        rx.chunk(5, 0, true, b"abc").unwrap();
        assert!(rx.done(5, "deadbeef").is_err());
        assert!(!dir.join("a.txt").exists());
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn shared_root_blocks_escape() {
        let root = std::env::temp_dir().join(format!("fmnr-hub-root-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&root);
        std::fs::create_dir_all(root.join("docs")).unwrap();
        std::fs::write(root.join("docs/a.txt"), b"hi").unwrap();
        std::fs::write(root.join("top.txt"), b"top").unwrap();
        assert!(resolve_shared(&root, "/docs/a.txt").is_ok());
        assert!(resolve_shared(&root, "docs/../top.txt").is_err());
        assert!(resolve_shared(&root, "../../etc/passwd").is_err());
        let (vp, list) = list_shared(&root, "/").unwrap();
        assert_eq!(vp, "/");
        assert_eq!(list.len(), 2);
        assert!(list[0].dir);
        assert_eq!(list[0].name, "docs");
        let (vp2, list2) = list_shared(&root, "/docs").unwrap();
        assert_eq!(vp2, "/docs");
        assert_eq!(list2[0].name, "a.txt");
        let _ = std::fs::remove_dir_all(&root);
    }

    #[test]
    fn sanitize_and_guess() {
        assert_eq!(sanitize_file_name("../../evil\\x.txt"), "x.txt");
        assert_eq!(sanitize_file_name(".."), "file");
        assert_eq!(sanitize_file_name("照片 2026.png"), "照片 2026.png");
        assert_eq!(guess_mime("a.JPG"), "image/jpeg");
    }
}
