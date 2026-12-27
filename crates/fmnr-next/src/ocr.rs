//! 轻量 OCR：不捆模型、不常驻大内存。
//!
//! - Windows：系统自带的 `Windows.Media.Ocr`（零额外安装，语言包跟系统走）。
//! - Linux / macOS：调用本机 `tesseract`（没装就没有，不替用户下载 100 MB 模型）。
//! - 只索引图片；队列单线程、空闲才跑、结果落盘，内存里只留截断后的文本。

use serde::{Deserialize, Serialize};
use std::collections::HashSet;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::mpsc::{channel, Receiver, Sender};
use std::sync::{Arc, Mutex, RwLock};
use std::time::{Duration, Instant, SystemTime};

#[derive(Debug, Clone, PartialEq, Eq)]
#[allow(dead_code)] // 三个分支都是跨平台协议的一部分，各平台只构造其中之一。
pub enum Engine {
    None(String),
    Tesseract(String),
    #[cfg(windows)]
    Windows,
}

impl Engine {
    pub fn label(&self) -> String {
        match self {
            Engine::None(why) => format!("未启用（{why}）"),
            Engine::Tesseract(langs) => format!("tesseract · {langs}"),
            #[cfg(windows)]
            Engine::Windows => "Windows 系统 OCR".into(),
        }
    }

    pub fn available(&self) -> bool {
        !matches!(self, Engine::None(_))
    }
}

pub fn detect(langs: &str) -> Engine {
    #[cfg(unix)]
    {
        let out = std::process::Command::new("tesseract")
            .arg("--list-langs")
            .output();
        match out {
            Ok(o) if o.status.success() => {
                let text = String::from_utf8_lossy(&o.stdout);
                let have: Vec<&str> = text
                    .lines()
                    .skip(1)
                    .map(str::trim)
                    .filter(|s| !s.is_empty())
                    .collect();
                let wanted: Vec<&str> = langs.split('+').filter(|s| !s.is_empty()).collect();
                let use_langs: Vec<&str> = wanted
                    .iter()
                    .copied()
                    .filter(|w| have.contains(w))
                    .collect();
                if use_langs.is_empty() {
                    if have.contains(&"eng") {
                        Engine::Tesseract("eng".into())
                    } else {
                        Engine::None("tesseract 没有可用语言包".into())
                    }
                } else {
                    Engine::Tesseract(use_langs.join("+"))
                }
            }
            _ => Engine::None("没装 tesseract".into()),
        }
    }
    #[cfg(windows)]
    {
        let _ = langs;
        Engine::Windows
    }
    #[cfg(all(not(unix), not(windows)))]
    {
        let _ = langs;
        Engine::None("此平台未实现".into())
    }
}

pub fn recognize(engine: &Engine, path: &Path) -> Result<String, String> {
    match engine {
        Engine::None(why) => Err(why.clone()),
        Engine::Tesseract(langs) => {
            let out = std::process::Command::new("tesseract")
                .arg(path)
                .arg("stdout")
                .arg("-l")
                .arg(langs)
                .arg("--psm")
                .arg("3")
                .output()
                .map_err(|e| format!("启动 tesseract 失败：{e}"))?;
            if !out.status.success() {
                return Err(format!(
                    "tesseract 退出码 {}：{}",
                    out.status.code().unwrap_or(-1),
                    String::from_utf8_lossy(&out.stderr)
                        .lines()
                        .next()
                        .unwrap_or("")
                ));
            }
            Ok(String::from_utf8_lossy(&out.stdout).trim().to_owned())
        }
        #[cfg(windows)]
        Engine::Windows => crate::ocr_win::recognize(path),
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
struct Doc {
    /// 路径
    p: String,
    /// mtime（秒）
    m: u64,
    /// 识别文本（已截断）
    t: String,
}

#[derive(Debug, Default, Clone)]
pub struct Status {
    pub done: usize,
    pub queued: usize,
    pub failed: usize,
    pub running: bool,
    pub last_error: Option<String>,
}

pub struct Service {
    engine: Engine,
    tx: Sender<Job>,
    store: Arc<RwLock<Vec<Doc>>>,
    status: Arc<Mutex<Status>>,
    last_input: Arc<AtomicU64>,
    paused: Arc<AtomicBool>,
    pending: Arc<Mutex<HashSet<String>>>,
    started: Instant,
}

struct Job {
    path: PathBuf,
    mtime: u64,
}

impl Service {
    pub fn start(langs: &str, max_docs: usize, max_mb: u64, idle_ms: u64) -> Self {
        let engine = detect(langs);
        let store = Arc::new(RwLock::new(load(max_docs)));
        let status = Arc::new(Mutex::new(Status {
            done: store.read().map(|s| s.len()).unwrap_or(0),
            ..Default::default()
        }));
        let last_input = Arc::new(AtomicU64::new(0));
        let paused = Arc::new(AtomicBool::new(false));
        let pending = Arc::new(Mutex::new(HashSet::new()));
        let (tx, rx) = channel::<Job>();
        {
            let engine = engine.clone();
            let store = store.clone();
            let status = status.clone();
            let last_input = last_input.clone();
            let paused = paused.clone();
            let pending = pending.clone();
            std::thread::Builder::new()
                .name("fmnr-ocr".into())
                .spawn(move || {
                    worker(
                        WorkerCtx {
                            engine,
                            store,
                            status,
                            last_input,
                            paused,
                            pending,
                            max_docs,
                            max_mb,
                            idle_ms,
                        },
                        rx,
                    )
                })
                .ok();
        }
        Self {
            engine,
            tx,
            store,
            status,
            last_input,
            paused,
            pending,
            started: Instant::now(),
        }
    }

    pub fn engine(&self) -> &Engine {
        &self.engine
    }

    pub fn status(&self) -> Status {
        self.status.lock().map(|s| s.clone()).unwrap_or_default()
    }

    pub fn note_input(&self) {
        self.last_input
            .store(self.started.elapsed().as_millis() as u64, Ordering::Relaxed);
    }

    pub fn set_paused(&self, p: bool) {
        self.paused.store(p, Ordering::Relaxed);
    }

    pub fn enqueue(&self, path: &Path) {
        if !self.engine.available() || !is_image(path) {
            return;
        }
        let md = match std::fs::metadata(path) {
            Ok(m) => m,
            Err(_) => return,
        };
        if md.len() > 32 * 1024 * 1024 {
            return;
        }
        let mtime = md
            .modified()
            .ok()
            .and_then(|t| t.duration_since(SystemTime::UNIX_EPOCH).ok())
            .map(|d| d.as_secs())
            .unwrap_or(0);
        let key = path.display().to_string();
        if self.has(&key, mtime) {
            return;
        }
        if let Ok(mut set) = self.pending.lock() {
            if !set.insert(key) {
                return;
            }
        }
        let _ = self.tx.send(Job {
            path: path.to_path_buf(),
            mtime,
        });
        if let Ok(mut s) = self.status.lock() {
            s.queued += 1;
        }
    }

    fn has(&self, path: &str, mtime: u64) -> bool {
        self.store
            .read()
            .map(|s| s.iter().any(|d| d.p == path && d.m == mtime))
            .unwrap_or(false)
    }

    /// 已缓存的识别文本（预览面板用），不触发识别。
    pub fn text_for(&self, path: &Path) -> Option<String> {
        let key = path.display().to_string();
        self.store
            .read()
            .ok()?
            .iter()
            .rev()
            .find(|d| d.p == key)
            .map(|d| d.t.clone())
    }

    /// 内容搜索：只在名称结果不够时调用，扫描的是已缓存文本，不触发新 OCR。
    pub fn search(&self, q: &str, limit: usize) -> Vec<(PathBuf, String)> {
        let q = q.trim().to_lowercase();
        if q.is_empty() {
            return Vec::new();
        }
        let Ok(store) = self.store.read() else {
            return Vec::new();
        };
        let mut out = Vec::new();
        for d in store.iter().rev() {
            if let Some(pos) = d.t.to_lowercase().find(&q) {
                out.push((PathBuf::from(&d.p), snippet(&d.t, pos, q.len())));
                if out.len() >= limit {
                    break;
                }
            }
        }
        out
    }
}

struct WorkerCtx {
    engine: Engine,
    store: Arc<RwLock<Vec<Doc>>>,
    status: Arc<Mutex<Status>>,
    last_input: Arc<AtomicU64>,
    paused: Arc<AtomicBool>,
    pending: Arc<Mutex<HashSet<String>>>,
    max_docs: usize,
    max_mb: u64,
    idle_ms: u64,
}

fn worker(ctx: WorkerCtx, rx: Receiver<Job>) {
    let WorkerCtx {
        engine,
        store,
        status,
        last_input,
        paused,
        pending,
        max_docs,
        max_mb,
        idle_ms,
    } = ctx;
    crate::util::low_priority();
    while let Ok(job) = rx.recv() {
        let key = job.path.display().to_string();
        // 等用户停手：OCR 不许和打字抢 CPU。
        loop {
            if paused.load(Ordering::Relaxed) {
                std::thread::sleep(Duration::from_millis(250));
                continue;
            }
            let now = last_input.load(Ordering::Relaxed);
            if now == 0 || now >= idle_ms {
                break;
            }
            std::thread::sleep(Duration::from_millis(50));
        }
        if let Ok(md) = std::fs::metadata(&job.path) {
            if md.len() > max_mb * 1024 * 1024 {
                if let Ok(mut s) = status.lock() {
                    s.queued = s.queued.saturating_sub(1);
                }
                if let Ok(mut p) = pending.lock() {
                    p.remove(&key);
                }
                continue;
            }
        }
        if let Ok(mut s) = status.lock() {
            s.running = true;
        }
        let result = recognize(&engine, &job.path);
        match result {
            Ok(text) => {
                let text: String = text.chars().take(4000).collect();
                let doc = Doc {
                    p: key.clone(),
                    m: job.mtime,
                    t: text,
                };
                append(&doc);
                if let Ok(mut s) = store.write() {
                    s.retain(|d| d.p != key);
                    s.push(doc);
                    if s.len() > max_docs {
                        let cut = s.len() - max_docs;
                        s.drain(0..cut);
                    }
                }
                if let Ok(mut s) = status.lock() {
                    s.done += 1;
                    s.queued = s.queued.saturating_sub(1);
                    s.running = false;
                }
            }
            Err(e) => {
                if let Ok(mut s) = status.lock() {
                    s.failed += 1;
                    s.queued = s.queued.saturating_sub(1);
                    s.running = false;
                    s.last_error = Some(e);
                }
            }
        }
        if let Ok(mut p) = pending.lock() {
            p.remove(&key);
        }
    }
}

fn snippet(text: &str, byte_pos: usize, qlen: usize) -> String {
    let start = text[..byte_pos]
        .char_indices()
        .rev()
        .take(24)
        .last()
        .map(|(i, _)| i)
        .unwrap_or(0);
    let end_byte = (byte_pos + qlen).min(text.len());
    let end = text[end_byte..]
        .char_indices()
        .take(36)
        .last()
        .map(|(i, c)| end_byte + i + c.len_utf8())
        .unwrap_or(text.len());
    let mut s = text[start..end].replace(['\n', '\r', '\t'], " ");
    if start > 0 {
        s.insert(0, '…');
    }
    if end < text.len() {
        s.push('…');
    }
    s
}

fn store_path() -> Option<PathBuf> {
    dirs::cache_dir().map(|d| d.join("fmnr").join("ocr.jsonl"))
}

fn load(max_docs: usize) -> Vec<Doc> {
    let Some(path) = store_path() else {
        return Vec::new();
    };
    let Ok(text) = std::fs::read_to_string(path) else {
        return Vec::new();
    };
    let mut docs: Vec<Doc> = text
        .lines()
        .filter_map(|l| serde_json::from_str(l).ok())
        .collect();
    if docs.len() > max_docs {
        let cut = docs.len() - max_docs;
        docs.drain(0..cut);
    }
    docs
}

fn append(doc: &Doc) {
    let Some(path) = store_path() else { return };
    if let Some(dir) = path.parent() {
        let _ = std::fs::create_dir_all(dir);
    }
    let Ok(line) = serde_json::to_string(doc) else {
        return;
    };
    use std::io::Write;
    if let Ok(mut f) = std::fs::OpenOptions::new()
        .create(true)
        .append(true)
        .open(path)
    {
        let _ = writeln!(f, "{line}");
    }
}

pub fn is_image(path: &Path) -> bool {
    matches!(
        path.extension()
            .and_then(|e| e.to_str())
            .unwrap_or("")
            .to_ascii_lowercase()
            .as_str(),
        "png" | "jpg" | "jpeg" | "gif" | "bmp" | "webp" | "tif" | "tiff"
    )
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn detect_never_panics() {
        let e = detect("chi_sim+eng");
        assert!(e.available() || matches!(e, Engine::None(_)));
    }

    #[test]
    fn snippet_keeps_utf8_boundaries() {
        let text = "前面很多字很多字很多字很多字很多字很多字很多字很多字关键字后面还有很多字很多字";
        let pos = text.find("关键字").unwrap();
        let s = snippet(text, pos, "关键字".len());
        assert!(s.contains("关键字"));
        assert!(s.starts_with('…') || s.len() < text.len());
    }

    #[test]
    fn image_filter_is_extension_based() {
        assert!(is_image(Path::new("a.PNG")));
        assert!(!is_image(Path::new("a.txt")));
    }
}
