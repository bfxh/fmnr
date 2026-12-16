//! 名称索引：一个紧凑快照 + 一个搜索线程 + 一个构建线程。
//!
//! 不做 trigram 倒排：个人盘 10 万级文件，前缀二分 + 子串线性扫已经够快，
//! 而倒排会为了「可能更快的模糊查询」常驻几十 MB——这笔账不划算。

use std::collections::hash_map::DefaultHasher;
use std::hash::{Hash, Hasher};
use std::path::{Path, PathBuf};

use std::sync::mpsc::{channel, Receiver, Sender};
use std::sync::{Arc, Mutex, RwLock};
use std::time::{Duration, Instant, SystemTime};
use walkdir::WalkDir;

#[derive(Debug, Clone)]
pub struct Record {
    pub path: Arc<str>,
    pub lower: Box<str>,
    pub is_dir: bool,
    pub mtime: u64,
    pub size: u64,
}

#[derive(Default)]
pub struct Snapshot {
    pub records: Vec<Record>,
    /// 按 `lower` 排好的下标，前缀查询走二分。
    pub sorted: Vec<u32>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Source {
    Name,
    Path,
    Content,
}

#[derive(Debug, Clone)]
pub struct Hit {
    pub path: PathBuf,
    pub name: String,
    pub score: u32,
    pub source: Source,
    pub parent: String,
}

#[derive(Debug, Default, Clone)]
pub struct Status {
    pub building: bool,
    pub indexed: usize,
    pub last_ms: u128,
    pub error: Option<String>,
}

pub struct Service {
    tx: Sender<Cmd>,
    rx: Receiver<Reply>,
    pub status: Arc<Mutex<Status>>,
    pub generation: u64,
}

enum Cmd {
    Search {
        id: u64,
        query: String,
        limit: usize,
    },
    Stop,
}

enum Reply {
    Hits { id: u64, hits: Vec<Hit>, ms: u128 },
}

impl Service {
    pub fn start(roots: Vec<PathBuf>, max_entries: usize, excludes: Vec<String>) -> Self {
        let (tx, cmd_rx) = channel::<Cmd>();
        let (reply_tx, rx) = channel::<Reply>();
        let status = Arc::new(Mutex::new(Status::default()));

        // 构建线程：先读缓存（立即可搜），再全量扫一遍替换快照。
        let shared: Arc<RwLock<Arc<Snapshot>>> =
            Arc::new(RwLock::new(Arc::new(Snapshot::default())));
        {
            let shared = shared.clone();
            let status = status.clone();
            std::thread::Builder::new()
                .name("fmnr-index-build".into())
                .spawn(move || build_loop(roots, max_entries, excludes, shared, status))
                .ok();
        }

        // 搜索线程：只读快照，120ms 内的重复查询由 UI 去抖；这里按 id 只回最新一条。
        {
            let shared = shared.clone();
            std::thread::Builder::new()
                .name("fmnr-index-search".into())
                .spawn(move || {
                    while let Ok(cmd) = cmd_rx.recv() {
                        match cmd {
                            Cmd::Stop => break,
                            Cmd::Search { id, query, limit } => {
                                let t = Instant::now();
                                let snap = shared.read().map(|g| g.clone()).unwrap_or_default();
                                let hits = search(&snap, &query, limit);
                                let _ = reply_tx.send(Reply::Hits {
                                    id,
                                    hits,
                                    ms: t.elapsed().as_millis(),
                                });
                            }
                        }
                    }
                })
                .ok();
        }

        Self {
            tx,
            rx,
            status,
            generation: 0,
        }
    }

    pub fn request(&mut self, query: &str, limit: usize) -> u64 {
        self.generation += 1;
        let id = self.generation;
        let _ = self.tx.send(Cmd::Search {
            id,
            query: query.to_owned(),
            limit,
        });
        id
    }

    pub fn poll(&self, want: u64) -> Option<(Vec<Hit>, u128)> {
        let mut latest = None;
        while let Ok(r) = self.rx.try_recv() {
            let Reply::Hits { id, hits, ms } = r;
            if id == want {
                latest = Some((hits, ms));
            }
        }
        latest
    }

    pub fn status(&self) -> Status {
        self.status.lock().map(|s| s.clone()).unwrap_or_default()
    }
}

impl Drop for Service {
    fn drop(&mut self) {
        let _ = self.tx.send(Cmd::Stop);
    }
}

fn build_loop(
    roots: Vec<PathBuf>,
    max_entries: usize,
    excludes: Vec<String>,
    shared: Arc<RwLock<Arc<Snapshot>>>,
    status: Arc<Mutex<Status>>,
) {
    crate::util::low_priority();
    if roots.is_empty() {
        if let Ok(mut s) = status.lock() {
            s.building = false;
            s.error = Some("未配置索引位置，只搜当前文件夹".into());
        }
        return;
    }
    for root in roots {
        let t = Instant::now();
        if let Ok(mut s) = status.lock() {
            s.building = true;
            s.error = None;
        }
        // 缓存先顶上：打开窗口就能搜，不用等整盘扫完。
        if let Some(snap) = load_cache(&root) {
            if !snap.records.is_empty() {
                if let Ok(mut w) = shared.write() {
                    *w = Arc::new(snap);
                }
            }
        }
        let snap = scan(&root, max_entries, &excludes, &status);
        let n = snap.records.len();
        if let Ok(mut w) = shared.write() {
            *w = Arc::new(snap);
        }
        if n > 0 {
            if let Ok(snap) = shared.read() {
                save_cache(&root, &snap);
            }
        }
        if let Ok(mut s) = status.lock() {
            s.building = false;
            s.indexed = n;
            s.last_ms = t.elapsed().as_millis();
        }
    }
}

fn excluded(name: &str, excludes: &[String]) -> bool {
    excludes.iter().any(|x| x == name)
}

fn scan(
    root: &Path,
    max_entries: usize,
    excludes: &[String],
    status: &Arc<Mutex<Status>>,
) -> Snapshot {
    let mut records = Vec::new();
    let walker = WalkDir::new(root)
        .follow_links(false)
        .into_iter()
        .filter_entry(|e| {
            let name = e.file_name().to_string_lossy();
            if e.depth() == 0 {
                return true;
            }
            // 隐藏目录不扫：.git / .cache / node_modules 是时间黑洞。
            !name.starts_with('.') && !excluded(&name, excludes)
        });
    for entry in walker.flatten() {
        if records.len() >= max_entries {
            break;
        }
        let ft = entry.file_type();
        if ft.is_symlink() {
            continue;
        }
        let md = match entry.metadata() {
            Ok(m) => m,
            Err(_) => continue,
        };
        let path = entry.path().to_string_lossy().into_owned();
        let name = entry.file_name().to_string_lossy().to_lowercase();
        if name.is_empty() {
            continue;
        }
        records.push(Record {
            path: Arc::from(path),
            lower: name.into_boxed_str(),
            is_dir: md.is_dir(),
            mtime: md
                .modified()
                .ok()
                .and_then(|t| t.duration_since(SystemTime::UNIX_EPOCH).ok())
                .map(|d| d.as_secs())
                .unwrap_or(0),
            size: if md.is_dir() { 0 } else { md.len() },
        });
        if records.len() % 4096 == 0 {
            if let Ok(mut s) = status.lock() {
                s.indexed = records.len();
            }
            // 主动让出：扫描不该把前台拖到掉帧。
            std::thread::sleep(Duration::from_millis(2));
        }
    }
    let mut sorted: Vec<u32> = (0..records.len() as u32).collect();
    sorted.sort_unstable_by(|a, b| records[*a as usize].lower.cmp(&records[*b as usize].lower));
    Snapshot { records, sorted }
}

fn norm(q: &str) -> String {
    q.trim().to_lowercase()
}

/// 纯函数，方便单测。排序：前缀 > 词边界 > 子串 > 路径 > 模糊。
pub fn search(snap: &Snapshot, query: &str, limit: usize) -> Vec<Hit> {
    let q = norm(query);
    if q.is_empty() || snap.records.is_empty() {
        return Vec::new();
    }
    let mut out: Vec<Hit> = Vec::new();
    let mut seen: std::collections::HashSet<u32> = std::collections::HashSet::new();
    let now = SystemTime::now()
        .duration_since(SystemTime::UNIX_EPOCH)
        .map(|d| d.as_secs())
        .unwrap_or(0);

    // 1. 前缀：sorted 上二分。
    let start = snap
        .sorted
        .partition_point(|i| snap.records[*i as usize].lower.as_ref() < q.as_str());
    for &idx in snap.sorted[start..].iter() {
        let r = &snap.records[idx as usize];
        if !r.lower.starts_with(&q) {
            break;
        }
        if out.len() >= limit {
            break;
        }
        seen.insert(idx);
        out.push(hit(r, 820, Source::Name, now));
    }

    // 2. 子串 / 路径。一次线性扫，够快也够简单。
    if out.len() < limit {
        for (idx, r) in snap.records.iter().enumerate() {
            if seen.contains(&(idx as u32)) {
                continue;
            }
            let name_at = r.lower.find(&q);
            if let Some(pos) = name_at {
                let boundary = pos == 0
                    || r.lower[..pos]
                        .chars()
                        .last()
                        .map(|c| !c.is_alphanumeric())
                        .unwrap_or(true);
                let score = if boundary { 640 } else { 420 };
                out.push(hit(r, score, Source::Name, now));
            } else if r.path.to_lowercase().contains(&q) {
                out.push(hit(r, 240, Source::Path, now));
            } else {
                continue;
            }
            if out.len() >= limit {
                break;
            }
        }
    }

    // 3. 模糊：只在上面不够时补，避免每次按键都做 O(n·m)。
    if out.len() < limit && q.chars().count() >= 2 {
        for (idx, r) in snap.records.iter().enumerate() {
            if seen.contains(&(idx as u32)) || out.iter().any(|h| h.path == Path::new(&*r.path)) {
                continue;
            }
            if subsequence(&r.lower, &q) {
                out.push(hit(r, 90, Source::Name, now));
                if out.len() >= limit {
                    break;
                }
            }
        }
    }

    out.sort_by(|a, b| {
        b.score
            .cmp(&a.score)
            .then_with(|| a.name.to_lowercase().cmp(&b.name.to_lowercase()))
    });
    out
}

fn hit(r: &Record, base: u32, source: Source, now: u64) -> Hit {
    let path = PathBuf::from(&*r.path);
    let name = path
        .file_name()
        .map(|s| s.to_string_lossy().into_owned())
        .unwrap_or_else(|| r.path.to_string());
    let parent = path
        .parent()
        .map(|p| p.display().to_string())
        .unwrap_or_default();
    // 近 30 天改过的加一点分：同名的两个文件，人通常要新的那个。
    let days = now.saturating_sub(r.mtime) / 86_400;
    let recency = 30u32.saturating_sub(days.min(30) as u32);
    Hit {
        path,
        name,
        score: base + recency,
        source,
        parent,
    }
}

fn subsequence(hay: &str, needle: &str) -> bool {
    let mut it = hay.chars();
    needle.chars().all(|c| it.any(|h| h == c))
}

fn cache_path(root: &Path) -> Option<PathBuf> {
    let mut h = DefaultHasher::new();
    root.hash(&mut h);
    let dir = dirs::cache_dir()?.join("fmnr").join("index");
    Some(dir.join(format!("{:016x}.bin", h.finish())))
}

fn save_cache(root: &Path, snap: &Snapshot) {
    let Some(path) = cache_path(root) else { return };
    if let Some(dir) = path.parent() {
        let _ = std::fs::create_dir_all(dir);
    }
    let mut buf = Vec::with_capacity(snap.records.len() * 48);
    buf.extend_from_slice(b"FMIX2\0");
    for r in &snap.records {
        buf.push(r.is_dir as u8);
        buf.extend_from_slice(&(r.path.len() as u32).to_le_bytes());
        buf.extend_from_slice(r.path.as_bytes());
        buf.extend_from_slice(&(r.lower.len() as u32).to_le_bytes());
        buf.extend_from_slice(r.lower.as_bytes());
        buf.extend_from_slice(&r.mtime.to_le_bytes());
        buf.extend_from_slice(&r.size.to_le_bytes());
    }
    let tmp = path.with_extension("bin.tmp");
    if std::fs::write(&tmp, buf).is_ok() {
        let _ = std::fs::remove_file(&path);
        let _ = std::fs::rename(tmp, path);
    }
}

fn load_cache(root: &Path) -> Option<Snapshot> {
    let path = cache_path(root)?;
    let data = std::fs::read(path).ok()?;
    if data.len() < 8 || &data[..6] != b"FMIX2\0" {
        return None;
    }
    let mut p = 6;
    let mut records = Vec::new();
    let rd_u32 = |d: &[u8], p: &mut usize| -> Option<u32> {
        if *p + 4 > d.len() {
            return None;
        }
        let v = u32::from_le_bytes(d[*p..*p + 4].try_into().ok()?);
        *p += 4;
        Some(v)
    };
    let rd_u64 = |d: &[u8], p: &mut usize| -> Option<u64> {
        if *p + 8 > d.len() {
            return None;
        }
        let v = u64::from_le_bytes(d[*p..*p + 8].try_into().ok()?);
        *p += 8;
        Some(v)
    };
    while p < data.len() {
        let flags = *data.get(p)?;
        p += 1;
        let plen = rd_u32(&data, &mut p)? as usize;
        if p + plen > data.len() {
            return None;
        }
        let path = String::from_utf8_lossy(&data[p..p + plen]).into_owned();
        p += plen;
        let nlen = rd_u32(&data, &mut p)? as usize;
        if p + nlen > data.len() {
            return None;
        }
        let lower = String::from_utf8_lossy(&data[p..p + nlen]).into_owned();
        p += nlen;
        let mtime = rd_u64(&data, &mut p)?;
        let size = rd_u64(&data, &mut p)?;
        records.push(Record {
            path: Arc::from(path),
            lower: lower.into_boxed_str(),
            is_dir: flags & 1 == 1,
            mtime,
            size,
        });
    }
    let mut sorted: Vec<u32> = (0..records.len() as u32).collect();
    sorted.sort_unstable_by(|a, b| records[*a as usize].lower.cmp(&records[*b as usize].lower));
    Some(Snapshot { records, sorted })
}

#[cfg(test)]
mod tests {
    use super::*;

    fn snap(names: &[&str]) -> Snapshot {
        let mut records: Vec<Record> = names
            .iter()
            .map(|n| Record {
                path: Arc::from(format!("/tmp/{n}")),
                lower: n.to_lowercase().into_boxed_str(),
                is_dir: false,
                mtime: 0,
                size: 1,
            })
            .collect();
        let mut sorted: Vec<u32> = (0..records.len() as u32).collect();
        sorted.sort_unstable_by(|a, b| records[*a as usize].lower.cmp(&records[*b as usize].lower));
        Snapshot {
            records: std::mem::take(&mut records),
            sorted,
        }
    }

    #[test]
    fn prefix_beats_substring() {
        let s = snap(&["report.pdf", "my-report.txt", "xreport"]);
        let hits = search(&s, "report", 10);
        assert_eq!(hits[0].name, "report.pdf");
    }

    #[test]
    fn substring_and_fuzzy_both_find() {
        let s = snap(&["notes.md", "index.rs"]);
        assert_eq!(search(&s, "dex", 10)[0].name, "index.rs");
        assert_eq!(search(&s, "nts", 10)[0].name, "notes.md");
        assert!(!search(&s, "zzz", 10).iter().any(|h| h.name == "notes.md"));
    }

    #[test]
    fn limit_is_respected() {
        let s = snap(&["a1", "a2", "a3", "a4"]);
        assert_eq!(search(&s, "a", 2).len(), 2);
    }

    #[test]
    fn cache_roundtrip_keeps_names_and_flags() {
        let root = std::env::temp_dir().join(format!("fmnr-idx-{}", std::process::id()));
        let s = snap(&["Writer", "reader"]);
        save_cache(&root, &s);
        let back = load_cache(&root).unwrap();
        assert_eq!(back.records.len(), 2);
        assert_eq!(&*back.records[0].lower, "writer");
        let _ = std::fs::remove_file(cache_path(&root).unwrap());
    }
}
