//! 主界面：一屏三块（位置 / 列表 / 预览），没有第二层导航。
//!
//! 这里刻意不做「上帝对象」：窗口状态在 `App`，绘制拆到 `views`，
//! 文件动作在 `actions`，对话框在 `dialogs`。

use crate::index::{self, Source};
use crate::model::{
    self, format_size, format_time, sort_entries, Config, Entry, RemoteHost, SortKey,
};
use crate::ocr;
use crate::preview::{self, Content, Preview};
use crate::remote;
use crate::{fsx, theme, trash_policy};
use eframe::egui::{self, Align2, FontId, Rect, Sense, Stroke, Vec2};

/// 远程页签的视图状态：一台主机 + 一条 POSIX 路径 + 自己的历史。
#[derive(Clone)]
pub struct RemoteView {
    pub host: RemoteHost,
    pub path: String,
    pub history: Vec<String>,
    pub hist_pos: usize,
    pub loading: bool,
}

pub struct Tab {
    pub path: std::path::PathBuf,
    pub entries: Vec<Entry>,
    pub visible: Vec<usize>,
    pub sel: Option<usize>,
    pub scroll: f32,
    pub sort: SortKey,
    pub desc: bool,
    pub query: String,
    pub history: Vec<std::path::PathBuf>,
    pub hist_pos: usize,
    pub error: Option<String>,
    pub last_query: String,
    pub results: Option<Vec<SearchRow>>,
    pub search_id: u64,
    pub search_at: f64,
    pub ocr_merged_for: String,
    pub remote: Option<RemoteView>,
}

#[derive(Clone)]
pub struct SettingsDraft {
    pub root: std::path::PathBuf,
    pub default_mode: crate::model::DeleteMode,
    pub auto: bool,
    pub threshold: u8,
    pub days: u32,
    pub gesture_enabled: bool,
    pub gesture_sensitivity: f32,
    pub gesture_copy: bool,
    pub saved: bool,
    pub cancelled: bool,
}

impl SettingsDraft {
    pub fn from(cfg: &Config, root: &std::path::Path) -> Self {
        let rule = cfg.rule_for(root);
        Self {
            root: root.to_path_buf(),
            default_mode: rule.mode,
            auto: rule.auto_empty_percent.is_some(),
            threshold: rule.auto_empty_percent.unwrap_or(90),
            days: rule.min_age_days,
            gesture_enabled: cfg.gesture.enabled,
            gesture_sensitivity: cfg.gesture.sensitivity,
            gesture_copy: cfg.gesture.copy,
            saved: false,
            cancelled: false,
        }
    }
}

pub struct SearchRow {
    pub entry: Entry,
    pub source: Source,
    pub parent: String,
}

impl Tab {
    pub fn new(path: std::path::PathBuf, cfg: &Config) -> Self {
        let mut t = Self {
            path,
            entries: Vec::new(),
            visible: Vec::new(),
            sel: None,
            scroll: 0.0,
            sort: SortKey::Name,
            desc: false,
            query: String::new(),
            history: Vec::new(),
            hist_pos: 0,
            error: None,
            last_query: String::new(),
            results: None,
            search_id: 0,
            search_at: 0.0,
            ocr_merged_for: String::new(),
            remote: None,
        };
        t.reload(cfg);
        t
    }

    pub fn reload(&mut self, cfg: &Config) {
        match fsx::list_dir(&self.path, cfg.show_hidden) {
            Ok(mut v) => {
                sort_entries(&mut v, self.sort, self.desc);
                self.entries = v;
                self.error = None;
            }
            Err(e) => {
                self.entries.clear();
                self.error = Some(format!("打不开：{e}"));
            }
        }
        self.refilter();
        if self.sel.map(|i| i >= self.visible.len()).unwrap_or(false) {
            self.sel = None;
        }
    }

    pub fn refilter(&mut self) {
        let q = self.query.trim().to_lowercase();
        self.visible.clear();
        if q.is_empty() {
            self.visible.extend(0..self.entries.len());
        } else {
            for (i, e) in self.entries.iter().enumerate() {
                if e.key.contains(&q) {
                    self.visible.push(i);
                }
            }
        }
        self.sel = None;
        self.scroll = 0.0;
        self.last_query = self.query.clone();
    }

    pub fn resort(&mut self, key: SortKey) {
        if self.sort == key {
            self.desc = !self.desc;
        } else {
            self.sort = key;
            self.desc = false;
        }
        sort_entries(&mut self.entries, self.sort, self.desc);
        self.refilter();
    }

    pub fn selected(&self) -> Option<&Entry> {
        self.sel
            .and_then(|i| self.visible.get(i))
            .and_then(|i| self.entries.get(*i))
    }

    pub fn is_remote(&self) -> bool {
        self.remote.is_some()
    }

    /// 页签上的一小段名字：本地取目录名，远程取路径最后一段（没有就用主机名）。
    pub fn title(&self) -> String {
        if let Some(r) = &self.remote {
            let p = r.path.trim_end_matches('/');
            return match p.rsplit('/').next() {
                Some(s) if !s.is_empty() => s.to_owned(),
                _ => r.host.label().to_owned(),
            };
        }
        self.path
            .file_name()
            .map(|s| s.to_string_lossy().into_owned())
            .unwrap_or_else(|| {
                #[cfg(windows)]
                {
                    self.path.display().to_string()
                }
                #[cfg(not(windows))]
                {
                    "/".to_owned()
                }
            })
    }
}

pub struct App {
    pub cfg: Config,
    pub tabs: Vec<Tab>,
    pub active: usize,
    pub volumes: Vec<fsx::VolumeInfo>,
    pub places: Vec<(&'static str, std::path::PathBuf)>,
    pub preview: Preview,
    pub preview_open: bool,
    preview_tx: std::sync::mpsc::Sender<PreviewJob>,
    preview_rx: std::sync::mpsc::Receiver<(String, Preview)>,
    preview_want: Option<String>,
    remote_tx: std::sync::mpsc::Sender<RemoteReq>,
    remote_rx: std::sync::mpsc::Receiver<RemoteDone>,
    remote_busy: usize,
    task_tx: std::sync::mpsc::Sender<FsTask>,
    task_rx: std::sync::mpsc::Receiver<FsDone>,
    task_busy: usize,
    task_note: Option<String>,
    pub cjk: Option<String>,
    pub toast: Option<(String, f64)>,
    pub clipboard: Vec<std::path::PathBuf>,
    pub clipboard_cut: bool,
    pub dialog: Option<crate::dialogs::Dialog>,
    pub focus_search: bool,
    pub show_about: bool,
    pub show_hub: bool,
    pub hub: crate::hub_ui::HubUi,
    pub gesture: crate::gesture_ui::GestureUi,
    pub gesture_targets: Vec<crate::gesture_ui::DropTarget>,
    pub device: crate::device::DeviceFile,
    pub trash_cfg: std::sync::Arc<std::sync::RwLock<crate::model::TrashConfig>>,
    pub show_settings: bool,
    pub settings: SettingsDraft,
    pub index: Option<index::Service>,
    pub ocr: Option<ocr::Service>,
    pub trash_status: std::sync::Arc<std::sync::Mutex<Option<String>>>,
    pub last_search_ms: u128,
    pub update_rx: Option<std::sync::mpsc::Receiver<Result<Option<crate::update::Update>, String>>>,
    pub update_msg: Option<(String, Option<String>)>,
}

impl App {
    pub fn new(cjk: Option<String>, start: Option<std::path::PathBuf>) -> Self {
        let cfg = Config::load();
        let home = model::home();
        let start = start.filter(|p| p.is_dir()).unwrap_or_else(|| home.clone());
        let mut places = vec![("主目录", home.clone())];
        if let Some(p) = dirs::desktop_dir() {
            places.push(("桌面", p));
        }
        if let Some(p) = dirs::download_dir() {
            places.push(("下载", p));
        }
        if let Some(p) = dirs::document_dir() {
            places.push(("文档", p));
        }
        let index = if cfg.index.enabled {
            let mut roots: Vec<std::path::PathBuf> = cfg
                .index
                .roots
                .iter()
                .map(std::path::PathBuf::from)
                .collect();
            // 常用目录都没配时，索引启动目录：从项目里打开就搜这个项目，
            // 从主目录/根打开就不扫（那会变成全盘扫描）。
            if roots.is_empty() && start != home && start.parent().is_some() {
                roots.push(start.clone());
            }
            Some(index::Service::start(
                roots,
                cfg.index.max_entries,
                cfg.index.excludes.clone(),
            ))
        } else {
            None
        };
        let ocr = if cfg.ocr.enabled {
            Some(ocr::Service::start(
                &cfg.ocr.langs,
                cfg.ocr.max_docs,
                cfg.ocr.max_file_mb,
                cfg.ocr.idle_ms,
            ))
        } else {
            None
        };
        let trash_cfg = std::sync::Arc::new(std::sync::RwLock::new(cfg.trash.clone()));
        let trash_status = trash_policy::spawn_janitor(trash_cfg.clone());
        let settings0 = SettingsDraft::from(&cfg, &model::volume_root(&model::home()));
        let tab = Tab::new(start, &cfg);
        let preview_open = cfg.preview_open;
        let (preview_tx, jobs) = std::sync::mpsc::channel::<PreviewJob>();
        let (done_tx, preview_rx) = std::sync::mpsc::channel::<(String, Preview)>();
        std::thread::Builder::new()
            .name("fmnr-preview".into())
            .spawn(move || {
                crate::util::low_priority();
                while let Ok(mut job) = jobs.recv() {
                    // 只做最新的一次：按住方向键连翻时，不为中间帧读盘。
                    while let Ok(new) = jobs.try_recv() {
                        job = new;
                    }
                    let (key, p) = match job {
                        PreviewJob::Local(p, hidden) => (local_key(&p), preview::load(&p, hidden)),
                        PreviewJob::Remote {
                            host,
                            path,
                            name,
                            is_dir,
                            size,
                            show_hidden,
                        } => {
                            let key = remote_key(&host, &path);
                            let p = preview::load_remote(
                                &host,
                                &path,
                                &name,
                                is_dir,
                                size,
                                show_hidden,
                            );
                            (key, p)
                        }
                    };
                    let _ = done_tx.send((key, p));
                }
            })
            .ok();
        let (remote_tx, remote_jobs) = std::sync::mpsc::channel::<RemoteReq>();
        let (remote_done_tx, remote_rx) = std::sync::mpsc::channel::<RemoteDone>();
        std::thread::Builder::new()
            .name("fmnr-remote".into())
            .spawn(move || {
                crate::util::low_priority();
                while let Ok(req) = remote_jobs.recv() {
                    let _ = remote_done_tx.send(run_remote_req(req));
                }
            })
            .ok();
        let (task_tx, task_jobs) = std::sync::mpsc::channel::<FsTask>();
        let (task_done_tx, task_rx) = std::sync::mpsc::channel::<FsDone>();
        std::thread::Builder::new()
            .name("fmnr-fs".into())
            .spawn(move || {
                crate::util::low_priority();
                while let Ok(job) = task_jobs.recv() {
                    let _ = task_done_tx.send(run_fs_task(job));
                }
            })
            .ok();
        let mut app = Self {
            cfg,
            tabs: vec![tab],
            active: 0,
            volumes: fsx::volumes(),
            places,
            preview: Preview::default(),
            preview_open,
            preview_tx,
            preview_rx,
            preview_want: None,
            remote_tx,
            remote_rx,
            remote_busy: 0,
            task_tx,
            task_rx,
            task_busy: 0,
            task_note: None,
            cjk,
            toast: None,
            clipboard: Vec::new(),
            clipboard_cut: false,
            dialog: None,
            focus_search: false,
            show_about: false,
            show_hub: false,
            hub: crate::hub_ui::HubUi::start(),
            gesture: crate::gesture_ui::GestureUi::default(),
            gesture_targets: Vec::new(),
            device: crate::device::ensure_registered(),
            trash_cfg,
            show_settings: false,
            settings: settings0,
            index,
            ocr,
            trash_status,
            last_search_ms: 0,
            update_rx: None,
            update_msg: None,
        };
        app.refresh_preview();
        app
    }

    pub fn tab(&self) -> &Tab {
        &self.tabs[self.active]
    }

    pub fn tab_mut(&mut self) -> &mut Tab {
        &mut self.tabs[self.active]
    }

    pub fn navigate(&mut self, path: std::path::PathBuf) {
        let cfg = self.cfg.clone();
        let t = self.tab_mut();
        if t.remote.is_none() && t.path == path {
            return;
        }
        if t.remote.take().is_some() {
            // 从远程切回本地：本地历史从这一步重新开始。
            t.history.clear();
            t.history.push(path.clone());
            t.hist_pos = 0;
        } else {
            t.history.truncate(t.hist_pos + 1);
            t.history.push(t.path.clone());
            t.hist_pos = t.history.len() - 1;
        }
        t.path = path;
        t.query.clear();
        t.results = None;
        t.search_id = 0;
        t.ocr_merged_for.clear();
        t.reload(&cfg);
        self.refresh_preview();
        self.enqueue_images();
    }

    pub fn go_back(&mut self) {
        let cfg = self.cfg.clone();
        let t = self.tab_mut();
        if t.hist_pos == 0 {
            return;
        }
        if t.remote.is_some() {
            return;
        }
        t.hist_pos -= 1;
        let p = t.history[t.hist_pos].clone();
        t.path = p;
        t.query.clear();
        t.results = None;
        t.search_id = 0;
        t.ocr_merged_for.clear();
        t.reload(&cfg);
        self.refresh_preview();
        self.enqueue_images();
    }

    pub fn go_forward(&mut self) {
        let cfg = self.cfg.clone();
        let t = self.tab_mut();
        if t.hist_pos + 1 >= t.history.len() {
            return;
        }
        if t.remote.is_some() {
            return;
        }
        t.hist_pos += 1;
        let p = t.history[t.hist_pos].clone();
        t.path = p;
        t.query.clear();
        t.results = None;
        t.search_id = 0;
        t.ocr_merged_for.clear();
        t.reload(&cfg);
        self.refresh_preview();
        self.enqueue_images();
    }

    /// 每帧一次：去抖、发查询、收结果、补 OCR。搜索永远不占 UI 线程。
    fn tick_search(&mut self, ctx: &egui::Context) {
        let now = ctx.input(|i| i.time);
        if self.tabs[self.active].is_remote() {
            // 远程只筛当前目录的名字，不扫全局索引，更不跑 OCR。
            let changed = {
                let t = &mut self.tabs[self.active];
                if t.query != t.last_query || t.results.is_some() {
                    t.results = None;
                    t.refilter();
                    true
                } else {
                    false
                }
            };
            if changed {
                self.refresh_preview();
            }
            return;
        }
        let q = self.tabs[self.active].query.trim().to_owned();
        if q.is_empty() {
            let t = &mut self.tabs[self.active];
            if t.results.is_some() {
                t.results = None;
                t.search_id = 0;
                t.refilter();
            }
            return;
        }
        {
            let t = &mut self.tabs[self.active];
            if t.query != t.last_query {
                // 第一步：当前文件夹里的名字立刻筛出来，纯内存，零等待。
                t.refilter();
                // 第二步：全局索引稍后补上（70ms 去抖，够快又不每敲一下都扫盘）。
                t.search_at = now + 0.07;
                t.last_query = t.query.clone();
                t.results = None;
                t.search_id = 0;
                t.ocr_merged_for.clear();
            }
        }
        let need = {
            let t = &self.tabs[self.active];
            t.search_id == 0 && now >= t.search_at
        };
        if need {
            if let Some(idx) = &mut self.index {
                let id = idx.request(&q, 200);
                self.tabs[self.active].search_id = id;
            } else {
                self.tabs[self.active].search_id = u64::MAX;
            }
        }
        let id = self.tabs[self.active].search_id;
        if id != 0 && id != u64::MAX {
            let mut got = None;
            if let Some(idx) = &self.index {
                if let Some((hits, ms)) = idx.poll(id) {
                    got = Some((hits, ms));
                }
            }
            if let Some((hits, ms)) = got {
                let mut rows = Vec::new();
                for h in hits {
                    if let Ok(e) = Entry::new(h.path.clone()) {
                        rows.push(SearchRow {
                            entry: e,
                            source: h.source,
                            parent: h.parent,
                        });
                    }
                }
                let t = &mut self.tabs[self.active];
                t.results = Some(rows);
                t.sel = None;
                self.last_search_ms = ms;
            }
        }
        // 名称结果不多时，补一轮「图片里的文字」。OCR 文本在内存里，扫一遍很便宜；
        // 没识别过的图不会在这里触发识别，所以不会卡输入。
        let need_ocr = {
            let t = &self.tabs[self.active];
            t.results.is_some()
                && t.results.as_ref().map(|r| r.len() < 30).unwrap_or(false)
                && t.ocr_merged_for != q
                && q.chars().count() >= 2
        };
        if need_ocr {
            if let Some(svc) = &self.ocr {
                let extra = svc.search(&q, 20);
                let rows = self.tabs[self.active].results.get_or_insert_with(Vec::new);
                for (p, snippet) in extra {
                    if rows.iter().any(|r| r.entry.path == p) {
                        continue;
                    }
                    if let Ok(e) = Entry::new(p) {
                        rows.push(SearchRow {
                            entry: e,
                            source: Source::Content,
                            parent: snippet,
                        });
                    }
                }
                self.tabs[self.active].ocr_merged_for = q;
            }
        }
    }

    fn enqueue_images(&self) {
        let Some(o) = &self.ocr else { return };
        let t = &self.tabs[self.active];
        if t.is_remote() {
            return;
        }
        for e in t.entries.iter().filter(|e| e.is_image()).take(16) {
            o.enqueue(&e.path);
        }
    }

    pub fn refresh_view(&mut self) {
        self.volumes = fsx::volumes();
        if let Some(r) = self.tab().remote.clone() {
            self.request_remote(r.host, r.path, false);
            return;
        }
        let cfg = self.cfg.clone();
        self.tab_mut().reload(&cfg);
        self.enqueue_images();
    }

    pub fn refresh_preview(&mut self) {
        if let Some(r) = self.tab().remote.clone() {
            match self.tab().selected().cloned() {
                Some(e) => self.remote_preview(&r.host, &e),
                None => {
                    if self.preview_open && !r.loading && !r.path.is_empty() {
                        // 远程目录摘要：只数一下条目数。
                        let key = remote_key(&r.host, &r.path);
                        if self.preview_want.as_deref() != Some(key.as_str()) {
                            self.preview_want = Some(key);
                            self.preview =
                                Preview::loading(std::path::PathBuf::from(&r.path), true);
                            self.remote_busy += 1;
                            let _ = self.preview_tx.send(PreviewJob::Remote {
                                host: r.host,
                                path: r.path,
                                name: String::new(),
                                is_dir: true,
                                size: 0,
                                show_hidden: self.cfg.show_hidden,
                            });
                        }
                    } else {
                        self.preview_want = None;
                        self.preview = Preview::default();
                    }
                }
            }
            return;
        }
        let selected = self.tab().selected().map(|e| (e.path.clone(), e.is_dir));
        match selected {
            Some((p, is_dir)) => self.request_preview(p, is_dir),
            None => {
                if self.preview_open {
                    // 没选中时给目录本身一个摘要。
                    let p = self.tab().path.clone();
                    self.request_preview(p, true);
                } else {
                    self.preview_want = None;
                    self.preview = Preview::default();
                }
            }
        }
    }

    fn request_preview(&mut self, path: std::path::PathBuf, is_dir: bool) {
        let key = local_key(&path);
        if self.preview_want.as_deref() == Some(key.as_str()) {
            return;
        }
        self.preview_want = Some(key);
        self.preview = Preview::loading(path.clone(), is_dir);
        let _ = self
            .preview_tx
            .send(PreviewJob::Local(path, self.cfg.show_hidden));
    }

    /// 远程条目预览：先占位，后台线程走 ssh 取内容（有上限，不会整块拉大文件）。
    fn remote_preview(&mut self, host: &RemoteHost, e: &Entry) {
        let path = e.path.to_string_lossy().into_owned();
        let key = remote_key(host, &path);
        if self.preview_want.as_deref() == Some(key.as_str()) {
            return;
        }
        self.preview_want = Some(key);
        self.preview = Preview::loading(e.path.clone(), e.is_dir);
        self.remote_busy += 1;
        let _ = self.preview_tx.send(PreviewJob::Remote {
            host: host.clone(),
            path,
            name: e.name.clone(),
            is_dir: e.is_dir,
            size: e.size,
            show_hidden: self.cfg.show_hidden,
        });
    }

    fn tick_preview(&mut self, ctx: &egui::Context) {
        let mut latest = None;
        while let Ok(done) = self.preview_rx.try_recv() {
            latest = Some(done);
        }
        if let Some((k, p)) = latest {
            if self.preview_want.as_deref() == Some(k.as_str()) {
                self.preview = p;
                preview::ensure_texture(ctx, &mut self.preview);
            }
        }
    }

    /// 侧栏点了一台主机：连过去（同一台主机再点一次 = 重连并回到入口目录）。
    pub fn open_remote_host(&mut self, host: RemoteHost) {
        let path = if host.path.trim().is_empty() {
            String::new()
        } else {
            remote::normalize(&host.path)
        };
        self.request_remote(host, path, true);
    }

    fn request_remote(&mut self, host: RemoteHost, path: String, push_history: bool) {
        let t = self.tab_mut();
        t.query.clear();
        t.results = None;
        t.search_id = 0;
        t.sel = None;
        t.error = None;
        t.entries.clear();
        t.visible.clear();
        t.last_query.clear();
        t.ocr_merged_for.clear();
        let view = match t.remote.take() {
            Some(mut r) if r.host.same_as(&host) => {
                if push_history && r.path != path {
                    r.history.truncate(r.hist_pos + 1);
                    r.history.push(path.clone());
                    r.hist_pos = r.history.len() - 1;
                }
                r.host = host.clone();
                r.path = path.clone();
                r.loading = true;
                r
            }
            _ => RemoteView {
                host: host.clone(),
                path: path.clone(),
                history: vec![path.clone()],
                hist_pos: 0,
                loading: true,
            },
        };
        t.remote = Some(view);
        self.remote_busy += 1;
        let _ = self.remote_tx.send(RemoteReq::List { host, path });
        self.preview_want = None;
        self.preview = Preview::default();
    }

    /// 在当前远程页签里切到另一个目录（相对面包屑/双击/返回），历史由 `request_remote` 管。
    pub fn navigate_remote(&mut self, path: String) {
        let Some(host) = self.tab().remote.as_ref().map(|r| r.host.clone()) else {
            return;
        };
        let path = remote::normalize(&path);
        if self
            .tab()
            .remote
            .as_ref()
            .map(|r| r.path == path && !r.loading)
            .unwrap_or(false)
        {
            return;
        }
        self.request_remote(host, path, true);
    }

    fn remote_step(&mut self, back: bool) {
        let Some(r) = self.tab().remote.clone() else {
            return;
        };
        let pos = if back {
            match r.hist_pos.checked_sub(1) {
                Some(p) => p,
                None => return,
            }
        } else {
            if r.hist_pos + 1 >= r.history.len() {
                return;
            }
            r.hist_pos + 1
        };
        let Some(path) = r.history.get(pos).cloned() else {
            return;
        };
        if let Some(v) = self.tab_mut().remote.as_mut() {
            v.hist_pos = pos;
        }
        self.request_remote(r.host, path, false);
    }

    fn open_remote(&mut self, host: &RemoteHost, path: String, name: &str) {
        self.toast(format!("从 {} 取回 {}…", host.label(), name));
        self.remote_busy += 1;
        let _ = self.remote_tx.send(RemoteReq::Open {
            host: host.clone(),
            path,
            name: name.to_owned(),
        });
    }

    fn tick_remote(&mut self) {
        let mut changed = false;
        while let Ok(done) = self.remote_rx.try_recv() {
            self.remote_busy = self.remote_busy.saturating_sub(1);
            match done {
                RemoteDone::Listed {
                    host,
                    requested,
                    resolved,
                    result,
                } => {
                    let show_hidden = self.cfg.show_hidden;
                    for t in self.tabs.iter_mut() {
                        let Some(r) = &mut t.remote else { continue };
                        if !r.loading || !r.host.same_as(&host) || r.path != requested {
                            continue;
                        }
                        r.loading = false;
                        if !resolved.is_empty() && r.path != resolved {
                            r.path = resolved.clone();
                            if let Some(h) = r.history.get_mut(r.hist_pos) {
                                *h = resolved.clone();
                            }
                        }
                        match &result {
                            Ok(v) => {
                                let mut v = v.clone();
                                if !show_hidden {
                                    v.retain(|e| !e.name.starts_with('.'));
                                }
                                sort_entries(&mut v, t.sort, t.desc);
                                t.entries = v;
                                t.error = None;
                            }
                            Err(e) => {
                                t.entries.clear();
                                t.error = Some(e.clone());
                            }
                        }
                        t.refilter();
                        changed = true;
                    }
                }
                RemoteDone::Opened { msg } => self.toast(msg),
            }
        }
        if changed {
            self.refresh_preview();
        }
    }

    pub fn toast(&mut self, msg: impl Into<String>) {
        self.toast = Some((msg.into(), -1.0));
    }

    pub fn open_entry(&mut self, entry: &Entry) {
        if let Some(r) = self.tab().remote.clone() {
            let path = entry.path.to_string_lossy().into_owned();
            if entry.is_dir {
                self.navigate_remote(path);
            } else if self.preview_open {
                self.remote_preview(&r.host, entry);
            } else if entry.is_image() || entry.is_text() {
                self.preview_open = true;
                self.remote_preview(&r.host, entry);
            } else {
                self.open_remote(&r.host, path, &entry.name);
            }
            return;
        }
        if entry.is_image() {
            if let Some(o) = &self.ocr {
                o.enqueue(&entry.path);
            }
        }
        if entry.is_dir {
            self.navigate(entry.path.clone());
        } else if self.preview_open {
            self.request_preview(entry.path.clone(), false);
        } else if entry.is_image() || entry.is_text() {
            self.preview_open = true;
            self.request_preview(entry.path.clone(), false);
        } else if let Err(e) = fsx::open_path(&entry.path) {
            self.toast(e);
        }
    }

    pub fn new_tab(&mut self) {
        if let Some(r) = self.tab().remote.clone() {
            let cfg = self.cfg.clone();
            let mut t = Tab::new(model::home(), &cfg);
            t.remote = Some(RemoteView {
                host: r.host.clone(),
                path: r.path.clone(),
                history: vec![r.path.clone()],
                hist_pos: 0,
                loading: true,
            });
            self.tabs.push(t);
            self.active = self.tabs.len() - 1;
            self.remote_busy += 1;
            let _ = self.remote_tx.send(RemoteReq::List {
                host: r.host,
                path: r.path,
            });
            self.preview_want = None;
            self.preview = Preview::default();
            return;
        }
        let path = self.tab().path.clone();
        self.tabs.push(Tab::new(path, &self.cfg));
        self.active = self.tabs.len() - 1;
        self.refresh_preview();
    }

    pub fn close_tab(&mut self, i: usize) {
        if self.tabs.len() == 1 {
            return;
        }
        self.tabs.remove(i);
        if self.active >= self.tabs.len() {
            self.active = self.tabs.len() - 1;
        }
        self.refresh_preview();
    }

    fn handle_keys(&mut self, ctx: &egui::Context) {
        if ctx.memory(|m| m.focused().is_some()) {
            return;
        }
        let (cmd, shift, keys) = ctx.input(|i| {
            (
                i.modifiers.command || i.modifiers.ctrl,
                i.modifiers.shift,
                i.events.clone(),
            )
        });
        let pressed = |k: egui::Key| {
            keys.iter()
                .any(|e| matches!(e, egui::Event::Key { key, pressed: true, .. } if *key == k))
        };
        // 有些平台把 Ctrl+C/X/V 直接翻成剪贴板事件，不再给 Key::C。
        let copy_evt = keys.iter().any(|e| matches!(e, egui::Event::Copy));
        let cut_evt = keys.iter().any(|e| matches!(e, egui::Event::Cut));
        let paste_evt = keys.iter().any(|e| matches!(e, egui::Event::Paste(_)));
        // 远程页签只读：写操作（复制/剪切/粘贴/改名/删除/新建）一律不接。
        let is_remote = self.tab().is_remote();
        if cmd && pressed(egui::Key::T) {
            self.new_tab();
        }
        if cmd && pressed(egui::Key::W) {
            let i = self.active;
            self.close_tab(i);
        }
        if cmd && pressed(egui::Key::F) {
            self.focus_search = true;
        }
        if !is_remote && (copy_evt || (cmd && pressed(egui::Key::C))) {
            if let Some(e) = self.tab().selected() {
                self.clipboard = vec![e.path.clone()];
                self.clipboard_cut = false;
            }
        }
        if !is_remote && (cut_evt || (cmd && pressed(egui::Key::X))) {
            if let Some(e) = self.tab().selected() {
                self.clipboard = vec![e.path.clone()];
                self.clipboard_cut = true;
            }
        }
        if !is_remote && (paste_evt || (cmd && pressed(egui::Key::V))) {
            self.paste();
        }
        if pressed(egui::Key::Enter) {
            let sel = self.tab().selected().cloned();
            if let Some(e) = sel {
                self.open_entry(&e);
            }
        }
        if !is_remote && pressed(egui::Key::F2) {
            if let Some(e) = self.tab().selected().cloned() {
                self.dialog = Some(crate::dialogs::Dialog::Rename {
                    path: e.path,
                    text: e.name,
                });
            }
        }
        if !is_remote && cmd && shift && pressed(egui::Key::N) {
            self.dialog = Some(crate::dialogs::Dialog::NewFolder {
                parent: self.tab().path.clone(),
                text: "新建文件夹".into(),
            });
        }
        if !is_remote && pressed(egui::Key::Delete) {
            if let Some(e) = self.tab().selected().cloned() {
                let root = model::volume_root(&self.tab().path);
                let mode = self.cfg.rule_for(&root).mode;
                if mode == crate::model::DeleteMode::Permanent {
                    self.dialog = Some(crate::dialogs::Dialog::ConfirmDelete {
                        paths: vec![e.path],
                    });
                } else {
                    self.do_delete(vec![e.path], mode);
                }
            }
        }
        if pressed(egui::Key::Escape) && !self.tab().query.is_empty() {
            let t = self.tab_mut();
            t.query.clear();
            t.refilter();
        }
        if pressed(egui::Key::Backspace) {
            if let Some(r) = self.tab().remote.clone() {
                if let Some(parent) = remote::parent(&r.path) {
                    self.navigate_remote(parent);
                }
            } else {
                let p = self.tab().path.clone();
                if let Some(parent) = fsx::parent_of(&p) {
                    self.navigate(parent);
                }
            }
        }
        if pressed(egui::Key::ArrowDown) {
            let t = self.tab_mut();
            let n = t.visible.len();
            if n > 0 {
                t.sel = Some(match t.sel {
                    None => 0,
                    Some(i) => (i + 1).min(n - 1),
                });
            }
            self.refresh_preview();
        }
        if pressed(egui::Key::ArrowUp) {
            let t = self.tab_mut();
            t.sel = t.sel.map(|i| i.saturating_sub(1));
            self.refresh_preview();
        }
        if pressed(egui::Key::F5) {
            self.refresh_view();
        }
    }

    fn paste(&mut self) {
        if self.clipboard.is_empty() {
            return;
        }
        let dest = self.tab().path.clone();
        let paths = std::mem::take(&mut self.clipboard);
        let job = if self.clipboard_cut {
            self.clipboard_cut = false;
            FsTask::Move(paths, dest)
        } else {
            FsTask::Copy(paths, dest)
        };
        self.queue_fs(
            job,
            if self.clipboard_cut {
                "移动中…"
            } else {
                "复制中…"
            },
        );
    }

    fn queue_fs(&mut self, job: FsTask, note: &str) {
        match self.task_tx.send(job) {
            Ok(()) => {
                self.task_busy += 1;
                self.task_note = Some(note.to_owned());
            }
            Err(_) => self.toast("后台任务线程没起来"),
        }
    }

    fn tick_fs(&mut self) {
        while let Ok(done) = self.task_rx.try_recv() {
            self.task_busy = self.task_busy.saturating_sub(1);
            if self.task_busy == 0 {
                self.task_note = None;
            }
            self.toast(done.msg);
            if done.reload {
                self.refresh_view();
            }
        }
    }

    fn draw_tabs(&mut self, ui: &mut egui::Ui) {
        let mut close: Option<usize> = None;
        ui.horizontal(|ui| {
            ui.add_space(8.0);
            for i in 0..self.tabs.len() {
                let active = i == self.active;
                let name = self.tabs[i].title();
                let (rect, resp) =
                    ui.allocate_exact_size(Vec2::new(150.0, theme::TAB_H - 4.0), Sense::click());
                if ui.is_rect_visible(rect) {
                    if active {
                        ui.painter().rect_filled(rect, 5.0, theme::SURFACE);
                        ui.painter().hline(
                            rect.x_range(),
                            rect.bottom(),
                            Stroke::new(2.0_f32, theme::ACCENT),
                        );
                    } else if resp.hovered() {
                        ui.painter().rect_filled(rect, 5.0, theme::HOVER);
                    }
                    ui.painter().text(
                        rect.left_center() + Vec2::new(10.0, 0.0),
                        Align2::LEFT_CENTER,
                        crate::util::ellipsis(&name, 12),
                        FontId::proportional(12.5),
                        if active { theme::INK } else { theme::MUTED },
                    );
                    // 关闭按钮只在当前页签上画，避免一排叉。
                    if active && self.tabs.len() > 1 {
                        let x = Rect::from_center_size(
                            rect.right_center() - Vec2::new(12.0, 0.0),
                            Vec2::splat(16.0),
                        );
                        ui.painter().text(
                            x.center(),
                            Align2::CENTER_CENTER,
                            "×",
                            FontId::proportional(14.0),
                            theme::MUTED,
                        );
                        if ui
                            .interact(x, ui.id().with(("close", i)), Sense::click())
                            .clicked()
                        {
                            close = Some(i);
                        }
                    }
                }
                if resp.clicked() {
                    self.active = i;
                    self.refresh_preview();
                }
            }
            if ui
                .add(egui::Button::new("＋").frame(false))
                .on_hover_text("新页签 (Ctrl+T)")
                .clicked()
            {
                self.new_tab();
            }
        });
        if let Some(i) = close {
            self.close_tab(i);
        }
    }

    fn draw_bar(&mut self, ui: &mut egui::Ui) {
        #[derive(Clone)]
        enum Crumb {
            Local(std::path::PathBuf),
            Remote(String),
        }
        ui.horizontal_centered(|ui| {
            let (hist_pos, hist_len) = match &self.tab().remote {
                Some(r) => (r.hist_pos, r.history.len()),
                None => (self.tab().hist_pos, self.tab().history.len()),
            };
            let back = ui.add_enabled(
                hist_pos > 0,
                egui::Button::new(egui::RichText::new("←").size(13.0)).frame(false),
            );
            if back.clicked() {
                if self.tab().is_remote() {
                    self.remote_step(true);
                } else {
                    self.go_back();
                }
            }
            let fwd = ui.add_enabled(
                hist_pos + 1 < hist_len,
                egui::Button::new(egui::RichText::new("→").size(13.0)).frame(false),
            );
            if fwd.clicked() {
                if self.tab().is_remote() {
                    self.remote_step(false);
                } else {
                    self.go_forward();
                }
            }
            ui.add_space(6.0);
            // 面包屑：每段可点，最后一段是当前位置。
            let crumbs: Vec<(String, Crumb)> = match &self.tab().remote {
                Some(r) => remote::crumbs(&r.host, &r.path)
                    .into_iter()
                    .map(|(l, p)| (l, Crumb::Remote(p)))
                    .collect(),
                None => fsx::breadcrumb(&self.tab().path.clone())
                    .into_iter()
                    .map(|(l, p)| (l, Crumb::Local(p)))
                    .collect(),
            };
            let mut go: Option<Crumb> = None;
            let avail = (ui.available_width() - 250.0).max(120.0);
            let mut used = 0.0;
            for (i, (label, target)) in crumbs.iter().enumerate() {
                let last = i + 1 == crumbs.len();
                let text = crate::util::ellipsis(label, if last { 22 } else { 10 });
                let w = text.chars().count() as f32 * 7.0 + 8.0;
                if used + w > avail {
                    break;
                }
                used += w;
                let r = ui.add(
                    egui::Label::new(
                        egui::RichText::new(text)
                            .size(if last { 14.0 } else { 13.0 })
                            .color(if last { theme::INK } else { theme::MUTED }),
                    )
                    .sense(Sense::click()),
                );
                if r.clicked() {
                    go = Some(target.clone());
                }
                if !last && !(i == 0 && label == "/") {
                    ui.label(egui::RichText::new("/").color(theme::FAINT).size(12.0));
                }
            }
            if let Some(c) = go {
                match c {
                    Crumb::Local(p) => self.navigate(p),
                    Crumb::Remote(p) => self.navigate_remote(p),
                }
            }

            ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                let is_remote = self.tab().is_remote();
                let search = egui::TextEdit::singleline(&mut self.tab_mut().query)
                    .hint_text(if is_remote {
                        "筛选当前目录  Ctrl+F"
                    } else {
                        "搜索  Ctrl+F"
                    })
                    .frame(false)
                    .desired_width(184.0)
                    .margin(Vec2::new(8.0, 6.0));
                let resp = egui::Frame::new()
                    .fill(theme::HOVER)
                    .corner_radius(8.0)
                    .show(ui, |ui| ui.add(search))
                    .inner;
                if self.focus_search {
                    resp.request_focus();
                    self.focus_search = false;
                }
                if resp.changed() {
                    // 过滤交给 tick_search：当前目录立刻筛，全盘索引 70ms 去抖后在后台补。
                    self.refresh_preview();
                }
                let parent = self.tab().path.clone();
                if is_remote {
                    ui.menu_button("＋", |ui| {
                        if ui.button("刷新").clicked() {
                            self.refresh_view();
                            ui.close_menu();
                        }
                        ui.label(
                            egui::RichText::new("远程只读")
                                .size(10.5)
                                .color(theme::FAINT),
                        );
                    })
                    .response
                    .on_hover_text("刷新");
                } else {
                    ui.menu_button("＋", |ui| {
                        if ui.button("新建文件夹").clicked() {
                            self.dialog = Some(crate::dialogs::Dialog::NewFolder {
                                parent: parent.clone(),
                                text: "新建文件夹".into(),
                            });
                            ui.close_menu();
                        }
                        if ui.button("粘贴").clicked() {
                            self.paste();
                            ui.close_menu();
                        }
                        if ui.button("刷新").clicked() {
                            self.refresh_view();
                            ui.close_menu();
                        }
                    })
                    .response
                    .on_hover_text("新建 / 粘贴 / 刷新");
                }
            });
        });
    }

    fn draw_sidebar(&mut self, ui: &mut egui::Ui) {
        let mut go: Option<std::path::PathBuf> = None;
        let mut connect: Option<RemoteHost> = None;
        let mut add_host = false;
        let active_path = self.tab().path.clone();
        let remote_tab = self.tab().is_remote();
        let active_host = self.tab().remote.as_ref().map(|r| r.host.clone());
        ui.add_space(12.0);
        section(ui, "位置");
        for (label, path) in &self.places {
            if place_row(ui, label, !remote_tab && active_path == *path) {
                go = Some(path.clone());
            }
        }
        ui.add_space(14.0);
        section(ui, "远程");
        let hosts = self.cfg.remote.hosts.clone();
        for h in &hosts {
            let active = active_host.as_ref().map(|a| a.same_as(h)).unwrap_or(false);
            if host_row(ui, h, active) {
                connect = Some(h.clone());
            }
        }
        if place_row(ui, "＋ 连接 Linux…", false) {
            add_host = true;
        }
        ui.add_space(14.0);
        section(ui, "磁盘");
        for v in &self.volumes {
            let resp = volume_row(ui, v, !remote_tab && active_path.starts_with(&v.root));
            if resp.clicked() {
                go = Some(v.root.clone());
            }
        }
        ui.with_layout(egui::Layout::bottom_up(egui::Align::LEFT), |ui| {
            ui.add_space(10.0);
            if self.cjk.is_none() {
                ui.label(
                    egui::RichText::new("缺中文字体：界面会显示方块")
                        .size(11.0)
                        .color(theme::FAINT),
                );
                ui.add_space(2.0);
            }
            // bottom_up：先加的在最下面——「关于」贴底，「设置」在它上面。
            if ui
                .add(
                    egui::Label::new(
                        egui::RichText::new("关于「终」")
                            .size(11.5)
                            .color(theme::MUTED),
                    )
                    .sense(Sense::click()),
                )
                .clicked()
            {
                self.show_about = true;
            }
            if ui
                .add(
                    egui::Label::new(egui::RichText::new("设置").size(11.5).color(theme::MUTED))
                        .sense(Sense::click()),
                )
                .clicked()
            {
                let root = if remote_tab {
                    model::volume_root(&model::home())
                } else {
                    model::volume_root(&active_path)
                };
                self.settings = SettingsDraft::from(&self.cfg, &root);
                self.show_settings = true;
            }
            let hub_online = self.hub.online.len();
            let hub_label = if hub_online > 0 {
                format!("手机中转站 · {hub_online} 在线")
            } else {
                "手机中转站".to_owned()
            };
            let hub_color = if hub_online > 0 {
                theme::ACCENT
            } else {
                theme::MUTED
            };
            if ui
                .add(
                    egui::Label::new(egui::RichText::new(hub_label).size(11.5).color(hub_color))
                        .sense(Sense::click()),
                )
                .clicked()
            {
                self.show_hub = true;
            }
        });
        if add_host {
            let user = std::env::var("USER")
                .or_else(|_| std::env::var("USERNAME"))
                .unwrap_or_default();
            self.dialog = Some(crate::dialogs::Dialog::AddHost {
                name: String::new(),
                host: String::new(),
                user,
                port: "22".into(),
                path: String::new(),
            });
        }
        if let Some(h) = connect {
            self.open_remote_host(h);
        }
        if let Some(p) = go {
            self.navigate(p);
        }
    }

    fn draw_list(&mut self, ui: &mut egui::Ui) {
        let active = self.active;
        let searching =
            !self.tabs[active].query.trim().is_empty() && !self.tabs[active].is_remote();
        if let Some(e) = self.tabs[active].error.clone() {
            ui.add_space(24.0);
            let mut retry = false;
            ui.horizontal(|ui| {
                ui.add_space(16.0);
                ui.label(egui::RichText::new(e).size(12.5).color(theme::ACCENT));
                if self.tabs[active].is_remote()
                    && ui.add(egui::Button::new("重试").frame(false)).clicked()
                {
                    retry = true;
                }
            });
            if retry {
                self.refresh_view();
            }
            return;
        }
        let remote_loading = self.tabs[active]
            .remote
            .as_ref()
            .map(|r| r.loading)
            .unwrap_or(false);
        if remote_loading {
            ui.add_space(24.0);
            ui.horizontal(|ui| {
                ui.add_space(16.0);
                ui.label(
                    egui::RichText::new("连接中…")
                        .size(12.0)
                        .color(theme::MUTED),
                );
            });
            return;
        }
        let width = ui.available_width();
        let (rect, head_resp) =
            ui.allocate_exact_size(Vec2::new(width, theme::HEADER_H), Sense::click());
        let p = ui.painter();
        let arrow = |k: SortKey| {
            if self.tabs[active].sort == k {
                if self.tabs[active].desc {
                    " ↓"
                } else {
                    " ↑"
                }
            } else {
                ""
            }
        };
        p.text(
            rect.left_center() + Vec2::new(30.0, 0.0),
            Align2::LEFT_CENTER,
            format!("名称{}", arrow(SortKey::Name)),
            FontId::proportional(11.5),
            theme::FAINT,
        );
        p.text(
            rect.right_center() - Vec2::new(150.0, 0.0),
            Align2::RIGHT_CENTER,
            format!("修改时间{}", arrow(SortKey::Modified)),
            FontId::proportional(11.5),
            theme::FAINT,
        );
        p.text(
            rect.right_center() - Vec2::new(16.0, 0.0),
            Align2::RIGHT_CENTER,
            format!("大小{}", arrow(SortKey::Size)),
            FontId::proportional(11.5),
            theme::FAINT,
        );
        theme::hairline(ui, rect.x_range(), rect.bottom());
        if head_resp.clicked() {
            if let Some(pos) = head_resp.interact_pointer_pos() {
                let key = if pos.x > rect.right() - 120.0 {
                    SortKey::Size
                } else if pos.x > rect.right() - 260.0 {
                    SortKey::Modified
                } else {
                    SortKey::Name
                };
                self.tabs[active].resort(key);
            }
        }

        // 全局结果没回来之前，先显示当前文件夹的即时过滤结果；绝不出现空白等待页。
        let use_results = searching && self.tabs[active].results.is_some();

        let mut clicked: Option<usize> = None;
        let mut dbl: Option<Entry> = None;
        let mut menu: Option<Act> = None;
        let mut g_targets: Vec<crate::gesture_ui::DropTarget> = Vec::new();
        {
            let tab = &self.tabs[active];
            let remote_tab = tab.is_remote();
            egui::ScrollArea::vertical()
                .auto_shrink([false, false])
                .show_rows(
                    ui,
                    theme::ROW_H,
                    if use_results {
                        tab.results.as_ref().map(|r| r.len()).unwrap_or(0)
                    } else {
                        tab.visible.len()
                    },
                    |ui, range| {
                        for row in range {
                            let (e, parent, source) = if use_results {
                                let Some(r) = tab.results.as_ref().and_then(|v| v.get(row)) else {
                                    continue;
                                };
                                (&r.entry, Some(r.parent.as_str()), Some(r.source))
                            } else {
                                let Some(e) =
                                    tab.visible.get(row).and_then(|i| tab.entries.get(*i))
                                else {
                                    continue;
                                };
                                (e, None, None)
                            };
                            let selected = tab.sel == Some(row);
                            let resp = paint_row(ui, row, e, selected, parent, source);
                            if !remote_tab && !use_results && e.is_dir {
                                g_targets.push(crate::gesture_ui::DropTarget {
                                    rect: resp.rect,
                                    path: e.path.clone(),
                                    name: e.name.clone(),
                                });
                            }
                            if resp.clicked() {
                                clicked = Some(row);
                            }
                            if resp.double_clicked() {
                                dbl = Some(e.clone());
                            }
                            let entry = e.clone();
                            let path = entry.path.clone();
                            resp.context_menu(|ui| {
                                if ui.button("打开").clicked() {
                                    menu = Some(Act::Open(entry.clone()));
                                    ui.close_menu();
                                }
                                if !remote_tab {
                                    if ui.button("在文件管理器中显示").clicked() {
                                        menu = Some(Act::Reveal(path.clone()));
                                        ui.close_menu();
                                    }
                                    ui.separator();
                                    if ui.button("重命名").clicked() {
                                        menu = Some(Act::Rename(path.clone()));
                                        ui.close_menu();
                                    }
                                    if ui.button("复制").clicked() {
                                        menu = Some(Act::Copy(vec![path.clone()]));
                                        ui.close_menu();
                                    }
                                    if ui.button("剪切").clicked() {
                                        menu = Some(Act::Cut(vec![path.clone()]));
                                        ui.close_menu();
                                    }
                                    if ui.button("删除").clicked() {
                                        menu = Some(Act::Delete(vec![path.clone()]));
                                        ui.close_menu();
                                    }
                                }
                                ui.separator();
                                if ui.button("复制路径").clicked() {
                                    ui.ctx().copy_text(path.display().to_string());
                                    ui.close_menu();
                                }
                            });
                        }
                    },
                );
        }
        self.gesture_targets = g_targets;
        if let Some(row) = clicked {
            self.tabs[active].sel = Some(row);
            let entry = if use_results {
                self.tabs[active]
                    .results
                    .as_ref()
                    .and_then(|r| r.get(row))
                    .map(|r| r.entry.clone())
            } else {
                self.tabs[active]
                    .visible
                    .get(row)
                    .and_then(|i| self.tabs[active].entries.get(*i))
                    .cloned()
            };
            if let Some(e) = entry {
                if self.tabs[active].is_remote() {
                    let host = self.tabs[active].remote.as_ref().map(|r| r.host.clone());
                    if let Some(h) = host {
                        self.remote_preview(&h, &e);
                    }
                } else {
                    self.load_preview(&e.path);
                }
            }
        }
        if let Some(e) = dbl {
            self.open_entry(&e);
        }
        if let Some(a) = menu {
            self.apply(a);
        }
    }

    fn load_preview(&mut self, p: &std::path::Path) {
        if p.is_file() && ocr::is_image(p) {
            if let Some(o) = &self.ocr {
                o.enqueue(p);
            }
        }
        let key = local_key(p);
        if self.preview_want.as_deref() == Some(key.as_str()) {
            return;
        }
        self.request_preview(p.to_path_buf(), p.is_dir());
    }

    /// 预览头部「打开」和正文里的兜底按钮都走这里：本地交系统程序，远程取回后打开。
    fn open_preview_target(&mut self) {
        let remote_host = self.tab().remote.as_ref().map(|r| r.host.clone());
        if let Some(p) = self.preview.path.clone() {
            match remote_host {
                Some(h) => {
                    let path = p.to_string_lossy().into_owned();
                    let name = p
                        .file_name()
                        .map(|s| s.to_string_lossy().into_owned())
                        .unwrap_or_else(|| "file".into());
                    self.open_remote(&h, path, &name);
                }
                None => {
                    if let Err(e) = fsx::open_path(&p) {
                        self.toast(e);
                    }
                }
            }
        }
    }

    fn draw_preview(&mut self, ui: &mut egui::Ui) {
        ui.add_space(8.0);
        let is_dir = self.preview.is_dir;
        let cur_path = self.preview.path.clone();
        let remote_now = self
            .tab()
            .remote
            .as_ref()
            .map(|r| (r.host.clone(), r.path.clone()));
        // 预览的正好是当前打开的文件夹时，不必再给一个「进入」。
        let self_listing = match (&cur_path, &remote_now) {
            (Some(p), Some((_, rp))) => p.to_string_lossy() == rp.as_str(),
            (Some(p), None) => *p == self.tab().path,
            _ => false,
        };
        ui.horizontal(|ui| {
            ui.add_space(12.0);
            let title = cur_path
                .as_ref()
                .and_then(|p| p.file_name())
                .map(|s| s.to_string_lossy().into_owned())
                .unwrap_or_else(|| "预览".into());
            ui.label(
                egui::RichText::new(crate::util::ellipsis(&title, 28))
                    .size(13.0)
                    .strong(),
            );
            ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                ui.add_space(12.0);
                if let Some(p) = &cur_path {
                    if !self_listing {
                        let label = if is_dir { "进入" } else { "打开" };
                        if ui.add(egui::Button::new(label).frame(false)).clicked() {
                            if is_dir {
                                // 目录不再丢给系统文件管理器，直接在当前页进去。
                                match &remote_now {
                                    Some(_) => {
                                        self.navigate_remote(p.to_string_lossy().into_owned())
                                    }
                                    None => self.navigate(p.clone()),
                                }
                            } else {
                                self.open_preview_target();
                            }
                        }
                    }
                }
            });
        });
        if let Some(p) = &self.preview.path {
            let ext = p
                .extension()
                .and_then(|e| e.to_str())
                .unwrap_or("")
                .to_ascii_lowercase();
            let meta = match &self.preview.origin {
                Some(origin) => format!(
                    "{} · {}",
                    crate::util::kind_label(self.preview.is_dir, &ext),
                    origin
                ),
                None => format!(
                    "{} · 修改于 {}",
                    crate::util::kind_label(self.preview.is_dir, &ext),
                    model::human_ago(self.preview.mtime)
                ),
            };
            ui.horizontal(|ui| {
                ui.add_space(12.0);
                ui.label(egui::RichText::new(meta).size(10.5).color(theme::FAINT));
            });
        }
        ui.add_space(6.0);
        theme::hairline(ui, ui.max_rect().x_range(), ui.cursor().top());
        ui.add_space(6.0);
        let mut want_ocr: Option<std::path::PathBuf> = None;
        let mut want_open = false;
        let mut want_utf8: Option<std::path::PathBuf> = None;
        let mut want_convert: Option<(std::path::PathBuf, crate::convert::ImageOut)> = None;
        let local_only = self.preview.origin.is_none();
        let preview_path = cur_path.clone();
        let ext_lower = preview_path
            .as_ref()
            .and_then(|p| p.extension())
            .and_then(|e| e.to_str())
            .unwrap_or("")
            .to_ascii_lowercase();
        egui::ScrollArea::vertical()
            .auto_shrink([false, false])
            .show(ui, |ui| {
                ui.add_space(2.0);
                // 正文留 12px 内边距，和标题对齐；也让右对齐的按钮不再贴边被裁。
                egui::Frame::new()
                    .inner_margin(egui::Margin::symmetric(12, 0))
                    .show(ui, |ui| {
                        match &self.preview.content {
                            Content::Loading => {
                                hint(ui, "读取中…");
                            }
                            Content::Empty => {
                                hint(
                            ui,
                            "选中一个文件，这里直接看。\n双击文件默认也是预览，不会丢给系统。",
                        );
                            }
                            Content::Dir { items } => {
                                hint(ui, &format!("文件夹 · {items} 项"));
                            }
                            Content::Text {
                                text,
                                truncated,
                                encoding,
                            } => {
                                // 不是 UTF-8 就直说是什么编码，本地的还能一键存一份 UTF-8。
                                if *encoding != "UTF-8" {
                                    ui.horizontal(|ui| {
                                        ui.label(
                                            egui::RichText::new(format!(
                                                "编码 {encoding} · 已自动读对"
                                            ))
                                            .size(10.5)
                                            .color(theme::FAINT),
                                        );
                                        if local_only {
                                            ui.with_layout(
                                                egui::Layout::right_to_left(egui::Align::Center),
                                                |ui| {
                                                    if let Some(p) = &preview_path {
                                                        if ui
                                                            .add(
                                                                egui::Button::new("另存为 UTF-8")
                                                                    .frame(false),
                                                            )
                                                            .clicked()
                                                        {
                                                            want_utf8 = Some(p.clone());
                                                        }
                                                    }
                                                },
                                            );
                                        }
                                    });
                                    ui.add_space(2.0);
                                }
                                let mut body = text.clone();
                                if *truncated {
                                    body.push_str("\n\n…（只显示前 512 KB）");
                                }
                                ui.add(
                                    egui::Label::new(
                                        egui::RichText::new(body)
                                            .monospace()
                                            .size(12.0)
                                            .color(theme::INK),
                                    )
                                    .wrap_mode(egui::TextWrapMode::Wrap)
                                    .selectable(true),
                                );
                            }
                            Content::Image { w, h, .. } => {
                                if let Some(tex) = &self.preview.texture {
                                    let avail = ui.available_width();
                                    let scale = (avail / *w as f32).min(1.0);
                                    ui.add(
                                        egui::Image::new((
                                            tex.id(),
                                            Vec2::new(*w as f32 * scale, *h as f32 * scale),
                                        ))
                                        .corner_radius(4.0),
                                    );
                                    ui.add_space(6.0);
                                    ui.horizontal(|ui| {
                                        ui.label(
                                            egui::RichText::new(format!("{w} × {h}"))
                                                .size(11.0)
                                                .color(theme::FAINT),
                                        );
                                        // 只在本机、且目标格式不是当前格式时给按钮；点了后台转，界面不等。
                                        if local_only {
                                            ui.with_layout(
                                                egui::Layout::right_to_left(egui::Align::Center),
                                                |ui| {
                                                    if let Some(p) = &preview_path {
                                                        let can_jpg = ext_lower != "jpg"
                                                            && ext_lower != "jpeg";
                                                        let can_png = ext_lower != "png";
                                                        if can_jpg
                                                            && ui
                                                                .add(
                                                                    egui::Button::new("转 JPEG")
                                                                        .frame(false),
                                                                )
                                                                .clicked()
                                                        {
                                                            want_convert = Some((
                                                                p.clone(),
                                                                crate::convert::ImageOut::Jpeg,
                                                            ));
                                                        }
                                                        if can_png
                                                            && ui
                                                                .add(
                                                                    egui::Button::new("转 PNG")
                                                                        .frame(false),
                                                                )
                                                                .clicked()
                                                        {
                                                            want_convert = Some((
                                                                p.clone(),
                                                                crate::convert::ImageOut::Png,
                                                            ));
                                                        }
                                                    }
                                                },
                                            );
                                        }
                                    });
                                }
                                if self.preview.origin.is_none() {
                                    if let (Some(p), Some(o)) = (&self.preview.path, &self.ocr) {
                                        ui.add_space(12.0);
                                        theme::hairline(
                                            ui,
                                            ui.max_rect().x_range(),
                                            ui.cursor().top(),
                                        );
                                        ui.add_space(8.0);
                                        ui.horizontal(|ui| {
                                            ui.label(
                                                egui::RichText::new("图内文字")
                                                    .size(10.5)
                                                    .color(theme::FAINT),
                                            );
                                            ui.with_layout(
                                                egui::Layout::right_to_left(egui::Align::Center),
                                                |ui| {
                                                    if let Some(t) = o.text_for(p) {
                                                        if !t.is_empty()
                                                            && ui
                                                                .add(
                                                                    egui::Button::new("复制")
                                                                        .frame(false),
                                                                )
                                                                .clicked()
                                                        {
                                                            ui.ctx().copy_text(t);
                                                        }
                                                    }
                                                },
                                            );
                                        });
                                        ui.add_space(2.0);
                                        match o.text_for(p) {
                                            Some(t) if !t.is_empty() => {
                                                ui.add(
                                                    egui::Label::new(
                                                        egui::RichText::new(t)
                                                            .size(11.5)
                                                            .color(theme::INK),
                                                    )
                                                    .wrap_mode(egui::TextWrapMode::Wrap)
                                                    .selectable(true),
                                                );
                                            }
                                            Some(_) | None => {
                                                if o.engine().available() {
                                                    if ui
                                                        .add(
                                                            egui::Button::new("识别这张图")
                                                                .frame(false),
                                                        )
                                                        .clicked()
                                                    {
                                                        want_ocr = Some(p.clone());
                                                    }
                                                    ui.label(
                                                        egui::RichText::new(
                                                            "空闲时识别，不抢前台。",
                                                        )
                                                        .size(10.5)
                                                        .color(theme::FAINT),
                                                    );
                                                } else {
                                                    ui.label(
                                                        egui::RichText::new(o.engine().label())
                                                            .size(10.5)
                                                            .color(theme::FAINT),
                                                    );
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                            Content::Binary { size } => {
                                hint(
                                    ui,
                                    &format!(
                                        "二进制文件 · {}\n不硬解，交给系统程序：",
                                        format_size(*size)
                                    ),
                                );
                                if ui
                                    .add(egui::Button::new("用系统程序打开").frame(false))
                                    .clicked()
                                {
                                    want_open = true;
                                }
                            }
                            Content::Error(e) => {
                                hint(ui, e);
                                if preview_path.is_some()
                                    && ui
                                        .add(egui::Button::new("用系统程序打开").frame(false))
                                        .clicked()
                                {
                                    want_open = true;
                                }
                            }
                        }
                        if let Some(g) = &self.preview.git {
                            ui.add_space(12.0);
                            theme::hairline(ui, ui.max_rect().x_range(), ui.cursor().top());
                            ui.add_space(8.0);
                            ui.horizontal(|ui| {
                                ui.label(egui::RichText::new("GIT").size(10.5).color(theme::FAINT));
                                let repo = g
                                    .root
                                    .file_name()
                                    .map(|s| s.to_string_lossy().into_owned())
                                    .unwrap_or_default();
                                ui.label(
                                    egui::RichText::new(format!("{repo} · {}", g.branch))
                                        .size(11.5)
                                        .color(theme::MUTED)
                                        .monospace(),
                                );
                            });
                            ui.add_space(2.0);
                            if let Some(c) = g.status {
                                ui.label(
                                    egui::RichText::new(format!("此文件：{}", git_word(c)))
                                        .size(11.5)
                                        .color(theme::ACCENT),
                                );
                            }
                            ui.label(
                                egui::RichText::new(format!(
                                    "工作区 {} 处改动{}",
                                    g.dirty,
                                    if g.ahead + g.behind > 0 {
                                        format!(" · ↑{} ↓{}", g.ahead, g.behind)
                                    } else {
                                        String::new()
                                    }
                                ))
                                .size(11.5)
                                .color(theme::MUTED),
                            );
                        }
                    });
            });
        if let Some(p) = want_ocr {
            if let Some(o) = &self.ocr {
                o.enqueue(&p);
                self.toast("已排队识别图内文字");
            }
        }
        if want_open {
            self.open_preview_target();
        }
        if let Some(p) = want_utf8 {
            self.queue_fs(FsTask::TextToUtf8(p), "另存 UTF-8 中…");
        }
        if let Some((p, out)) = want_convert {
            self.queue_fs(
                FsTask::ConvertImage(p, out),
                &format!("转 {} 中…", out.label()),
            );
        }
    }

    fn selected_local_file(&self) -> Option<std::path::PathBuf> {
        let t = self.tab();
        if t.is_remote() {
            return None;
        }
        let e = t.selected()?;
        if e.is_dir {
            None
        } else {
            Some(e.path.clone())
        }
    }

    fn draw_settings(&mut self, ctx: &egui::Context) {
        if !self.show_settings {
            return;
        }
        let mut d = self.settings.clone();
        let gesture_status = self.gesture.status_text(&crate::model::GestureConfig {
            enabled: d.gesture_enabled,
            sensitivity: d.gesture_sensitivity,
            copy: d.gesture_copy,
        });
        let mut open = true;
        egui::Window::new("设置")
            .collapsible(false)
            .resizable(false)
            .default_width(430.0)
            .anchor(Align2::CENTER_CENTER, Vec2::ZERO)
            .show(ctx, |ui| {
                ui.label(
                    egui::RichText::new(format!("当前卷：{}", d.root.display()))
                        .size(11.0)
                        .color(theme::MUTED),
                );
                ui.add_space(8.0);
                ui.label(egui::RichText::new("删除").size(12.0).strong());
                ui.horizontal(|ui| {
                    ui.selectable_value(
                        &mut d.default_mode,
                        crate::model::DeleteMode::Recycle,
                        "进回收站",
                    );
                    ui.selectable_value(
                        &mut d.default_mode,
                        crate::model::DeleteMode::Permanent,
                        "直接删除",
                    );
                });
                ui.label(
                    egui::RichText::new("直接删除不进回收站，删了就恢复不了。")
                        .size(10.5)
                        .color(theme::FAINT),
                );
                ui.add_space(10.0);
                theme::hairline(ui, ui.max_rect().x_range(), ui.cursor().top());
                ui.add_space(8.0);
                ui.checkbox(&mut d.auto, "回收站太大时自动清理这个盘");
                ui.add_enabled_ui(d.auto, |ui| {
                    ui.horizontal(|ui| {
                        ui.label("占用超过");
                        ui.add(egui::Slider::new(&mut d.threshold, 50..=98).suffix("%"));
                    });
                    ui.horizontal(|ui| {
                        ui.label("只清");
                        ui.add(
                            egui::DragValue::new(&mut d.days)
                                .range(1..=180)
                                .suffix(" 天前"),
                        );
                        ui.label("的条目");
                    });
                });
                ui.label(
                    egui::RichText::new("只清这个卷、这个天数之前的条目；默认关闭。")
                        .size(10.5)
                        .color(theme::FAINT),
                );
                ui.add_space(10.0);
                theme::hairline(ui, ui.max_rect().x_range(), ui.cursor().top());
                ui.add_space(8.0);
                ui.label(egui::RichText::new("手势").size(12.0).strong());
                ui.checkbox(
                    &mut d.gesture_enabled,
                    "开启摄像头手势（张开手掌拖拽 / 握拳放下）",
                );
                ui.add_enabled_ui(d.gesture_enabled, |ui| {
                    ui.horizontal(|ui| {
                        ui.label("灵敏度");
                        ui.add(
                            egui::Slider::new(&mut d.gesture_sensitivity, 0.6..=1.4)
                                .fixed_decimals(1),
                        );
                    });
                    ui.horizontal(|ui| {
                        ui.label("放下后");
                        ui.selectable_value(&mut d.gesture_copy, true, "复制（默认，原文件不动）");
                        ui.selectable_value(&mut d.gesture_copy, false, "移动");
                    });
                });
                ui.label(
                    egui::RichText::new(gesture_status)
                        .size(10.5)
                        .color(theme::MUTED),
                );
                ui.label(
                    egui::RichText::new(
                        "只在本机处理，只认手掌不认人：人脸区域先抹除，画面不显示、不保存、不联网。没有摄像头会自动停用，不影响鼠标操作。",
                    )
                    .size(10.0)
                    .color(theme::FAINT),
                );
                ui.add_space(12.0);
                if let Some(p) = Config::path() {
                    ui.label(
                        egui::RichText::new(format!("配置文件：{}", p.display()))
                            .size(10.0)
                            .color(theme::FAINT),
                    );
                }
                ui.add_space(6.0);
                ui.horizontal(|ui| {
                    if ui.button("取消").clicked() {
                        d.cancelled = true;
                        open = false;
                    }
                    if ui.button("保存").clicked() {
                        d.saved = true;
                        open = false;
                    }
                });
            });
        if d.cancelled {
            self.settings = SettingsDraft::from(&self.cfg, &d.root);
            return;
        }
        if d.saved {
            let rule = crate::model::VolumeRule {
                mode: d.default_mode,
                auto_empty_percent: d.auto.then_some(d.threshold),
                min_age_days: d.days,
            };
            self.cfg.trash.default_rule.mode = d.default_mode;
            self.cfg
                .trash
                .volumes
                .insert(d.root.display().to_string(), rule);
            self.cfg.gesture.enabled = d.gesture_enabled;
            self.cfg.gesture.sensitivity = d.gesture_sensitivity.clamp(0.6, 1.4);
            self.cfg.gesture.copy = d.gesture_copy;
            let _ = self.cfg.save();
            if let Ok(mut w) = self.trash_cfg.write() {
                *w = self.cfg.trash.clone();
            }
            self.toast("设置已保存");
        }
        self.settings = d;
        self.show_settings = open;
    }

    fn draw_status(&mut self, ui: &mut egui::Ui) {
        let t = self.tab();
        let is_remote = t.is_remote();
        let searching = !t.query.trim().is_empty();
        let total = if !is_remote && searching {
            t.results
                .as_ref()
                .map(|r| r.len())
                .unwrap_or(t.visible.len())
        } else {
            t.visible.len()
        };
        let remote_target = t.remote.as_ref().map(|r| r.host.target());
        let sel = t
            .sel
            .and_then(|i| t.visible.get(i))
            .and_then(|i| t.entries.get(*i));
        let index_status = self.index.as_ref().map(|s| s.status());
        let ocr_status = self.ocr.as_ref().map(|o| o.status());
        // 全盘索引那一步真的在跑（不是去抖中，也不是没有索引服务）。
        let global_pending = !is_remote
            && searching
            && t.results.is_none()
            && t.search_id != 0
            && t.search_id != u64::MAX;
        ui.horizontal_centered(|ui| {
            ui.add_space(10.0);
            ui.label(
                egui::RichText::new(format!("{total} 项"))
                    .size(11.0)
                    .color(theme::MUTED),
            );
            if let Some(target) = &remote_target {
                ui.label(egui::RichText::new("·").size(11.0).color(theme::FAINT));
                ui.label(
                    egui::RichText::new(format!("远程 {target}"))
                        .size(11.0)
                        .color(theme::MUTED),
                );
            }
            // 空闲时什么都不说；只有真在干活、或者搜索被索引配置挡住时才露一句。
            if let Some(st) = &index_status {
                if st.building {
                    ui.label(egui::RichText::new("·").size(11.0).color(theme::FAINT));
                    ui.label(
                        egui::RichText::new(format!("索引 {}…", st.indexed))
                            .size(10.5)
                            .color(theme::FAINT),
                    );
                } else if global_pending {
                    // 当前目录已经能筛了，这里只是告诉你全盘那一步还在路上。
                    ui.label(egui::RichText::new("·").size(11.0).color(theme::FAINT));
                    ui.label(
                        egui::RichText::new("全盘搜索中…")
                            .size(10.5)
                            .color(theme::FAINT),
                    );
                } else if !is_remote && searching && st.indexed == 0 {
                    if let Some(e) = &st.error {
                        ui.label(egui::RichText::new("·").size(11.0).color(theme::FAINT));
                        ui.label(
                            egui::RichText::new(crate::util::ellipsis(e, 30))
                                .size(10.5)
                                .color(theme::FAINT),
                        );
                    }
                }
            }
            if let Some(st) = &ocr_status {
                if st.queued > 0 || st.running {
                    ui.label(egui::RichText::new("·").size(11.0).color(theme::FAINT));
                    ui.label(
                        egui::RichText::new(format!("OCR 待 {}", st.queued))
                            .size(10.5)
                            .color(theme::FAINT),
                    );
                }
            }
            if let Some(note) = &self.task_note {
                ui.label(egui::RichText::new("·").size(11.0).color(theme::FAINT));
                ui.label(egui::RichText::new(note).size(10.5).color(theme::ACCENT));
            }
            if let Ok(m) = self.trash_status.lock() {
                if let Some(msg) = m.as_ref() {
                    ui.label(egui::RichText::new("·").size(11.0).color(theme::FAINT));
                    ui.label(
                        egui::RichText::new(crate::util::ellipsis(msg, 34))
                            .size(10.5)
                            .color(theme::FAINT),
                    );
                }
            }
            if let Some(e) = sel {
                ui.label(egui::RichText::new("·").size(11.0).color(theme::FAINT));
                ui.label(
                    egui::RichText::new(format!("已选 {}", crate::util::ellipsis(&e.name, 20)))
                        .size(11.0)
                        .color(theme::MUTED),
                );
                if !e.is_dir {
                    ui.label(
                        egui::RichText::new(format_size(e.size))
                            .size(11.0)
                            .color(theme::MUTED),
                    );
                }
            }
            ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                ui.add_space(10.0);
                if let Some((msg, t0)) = &self.toast {
                    let age = ui.input(|i| i.time) - *t0;
                    if age < 4.0 {
                        ui.label(egui::RichText::new(msg).size(11.5).color(theme::ACCENT));
                    }
                }
            });
        });
    }

    fn apply(&mut self, a: Act) {
        match a {
            Act::Open(e) => self.open_entry(&e),
            Act::Reveal(p) => {
                if let Some(parent) = fsx::parent_of(&p) {
                    self.navigate(parent);
                }
            }
            Act::Rename(p) => {
                let name = p
                    .file_name()
                    .map(|s| s.to_string_lossy().into_owned())
                    .unwrap_or_default();
                self.dialog = Some(crate::dialogs::Dialog::Rename {
                    path: p,
                    text: name,
                });
            }
            Act::Delete(paths) => {
                let root = model::volume_root(&self.tab().path);
                let mode = self.cfg.rule_for(&root).mode;
                if mode == crate::model::DeleteMode::Permanent {
                    self.dialog = Some(crate::dialogs::Dialog::ConfirmDelete { paths });
                } else {
                    self.do_delete(paths, mode);
                }
            }
            Act::Copy(paths) => {
                self.clipboard = paths;
                self.clipboard_cut = false;
            }
            Act::Cut(paths) => {
                self.clipboard = paths;
                self.clipboard_cut = true;
            }
        }
    }

    pub fn do_delete(&mut self, paths: Vec<std::path::PathBuf>, mode: crate::model::DeleteMode) {
        let note = if mode == crate::model::DeleteMode::Recycle {
            "送入回收站…"
        } else {
            "删除中…"
        };
        self.queue_fs(FsTask::Delete(paths, mode), note);
    }
}

enum Act {
    Open(Entry),
    Reveal(std::path::PathBuf),
    Rename(std::path::PathBuf),
    Delete(Vec<std::path::PathBuf>),
    Copy(Vec<std::path::PathBuf>),
    Cut(Vec<std::path::PathBuf>),
}

fn paint_row(
    ui: &mut egui::Ui,
    _row: usize,
    e: &Entry,
    selected: bool,
    parent: Option<&str>,
    source: Option<Source>,
) -> egui::Response {
    let (rect, resp) = ui.allocate_exact_size(
        Vec2::new(ui.available_width(), theme::ROW_H),
        Sense::click(),
    );
    if !ui.is_rect_visible(rect) {
        return resp;
    }
    if selected {
        ui.painter().rect_filled(rect, 0.0, theme::SELECTED);
        ui.painter().rect_filled(
            Rect::from_min_size(rect.left_top(), Vec2::new(2.0, rect.height())),
            0.0,
            theme::ACCENT,
        );
    } else if resp.hovered() {
        ui.painter().rect_filled(rect, 0.0, theme::HOVER);
    }
    draw_icon(ui, rect.left_center() + Vec2::new(16.0, 0.0), e);
    let name_rect = Rect::from_min_max(
        rect.left_top() + Vec2::new(30.0, 0.0),
        rect.right_bottom() - Vec2::new(170.0, 0.0),
    );
    let max_chars = ((name_rect.width() / 7.2).max(4.0)) as usize;
    let name = crate::util::ellipsis(&e.name, max_chars);
    ui.painter().with_clip_rect(rect).text(
        name_rect.left_center(),
        Align2::LEFT_CENTER,
        &name,
        FontId::proportional(13.5),
        theme::INK,
    );
    let mut cursor = name_rect.left() + name.chars().count() as f32 * 7.2 + 10.0;
    if source == Some(Source::Content) {
        let chip = Rect::from_min_size(
            egui::pos2(cursor, rect.center().y - 7.0),
            Vec2::new(16.0, 14.0),
        );
        ui.painter().rect_filled(chip, 3.0, theme::ACCENT_SOFT);
        ui.painter().text(
            chip.center(),
            Align2::CENTER_CENTER,
            "图",
            FontId::proportional(9.0),
            theme::ACCENT,
        );
        cursor += 20.0;
    }
    if let Some(p) = parent {
        if cursor < name_rect.right() {
            let rest = ((name_rect.right() - cursor) / 6.2).max(2.0) as usize;
            let p = crate::util::ellipsis(p, rest.min(38));
            ui.painter().with_clip_rect(name_rect).text(
                egui::pos2(cursor, rect.center().y),
                Align2::LEFT_CENTER,
                format!("· {p}"),
                FontId::proportional(11.0),
                theme::FAINT,
            );
        }
    }
    ui.painter().text(
        rect.right_center() - Vec2::new(150.0, 0.0),
        Align2::RIGHT_CENTER,
        format_time(e.modified),
        FontId::proportional(11.5),
        theme::MUTED,
    );
    if !e.is_dir {
        ui.painter().text(
            rect.right_center() - Vec2::new(16.0, 0.0),
            Align2::RIGHT_CENTER,
            format_size(e.size),
            FontId::proportional(11.5),
            theme::MUTED,
        );
    }
    resp
}

impl eframe::App for App {
    fn update(&mut self, ctx: &egui::Context, _frame: &mut eframe::Frame) {
        self.handle_keys(ctx);
        self.tick_preview(ctx);
        self.tick_fs();
        self.tick_remote();
        self.tick_search(ctx);
        let active_input = ctx.input(|i| {
            i.events.iter().any(|e| {
                matches!(
                    e,
                    egui::Event::Key { .. }
                        | egui::Event::Text(_)
                        | egui::Event::PointerButton { .. }
                        | egui::Event::MouseWheel { .. }
                )
            })
        });
        if active_input {
            if let Some(o) = &self.ocr {
                o.note_input();
            }
        }
        if let Some(o) = &self.ocr {
            o.set_paused(!ctx.input(|i| i.focused));
        }
        if let Some((_, t0)) = &mut self.toast {
            if *t0 < 0.0 {
                *t0 = ctx.input(|i| i.time);
            }
        }

        // 后台线程不会自己叫醒 GUI：只要还有活，就让下一帧再来收结果。
        let ocr_busy = self
            .ocr
            .as_ref()
            .map(|o| {
                let st = o.status();
                st.queued > 0 || st.running
            })
            .unwrap_or(false);
        let index_busy = self
            .index
            .as_ref()
            .map(|i| i.status().building)
            .unwrap_or(false);
        let toast_active = self
            .toast
            .as_ref()
            .map(|(_, t0)| *t0 < 0.0 || ctx.input(|i| i.time) - *t0 < 4.5)
            .unwrap_or(false);
        if matches!(self.preview.content, Content::Loading)
            || self.task_busy > 0
            || self.remote_busy > 0
            || ocr_busy
            || toast_active
        {
            ctx.request_repaint_after(std::time::Duration::from_millis(160));
        } else if index_busy {
            // 索引可能跑几分钟：一秒一帧就够更新状态，不抢前台。
            ctx.request_repaint_after(std::time::Duration::from_millis(900));
        }
        // 中转站随时可能收到手机连接/配对请求：低频唤醒，不能等用户点一下才刷新。
        if self.hub.running {
            ctx.request_repaint_after(std::time::Duration::from_millis(200));
        }

        // 只有一个页签时不占一行：页签栏在 Ctrl+T 之后才出现。
        if self.tabs.len() > 1 {
            egui::TopBottomPanel::top("tabs")
                .exact_height(theme::TAB_H)
                .frame(egui::Frame::default().fill(theme::PANEL))
                .show(ctx, |ui| self.draw_tabs(ui));
        }

        egui::TopBottomPanel::top("bar")
            .exact_height(theme::BAR_H)
            .frame(
                egui::Frame::default()
                    .fill(theme::CANVAS)
                    .inner_margin(egui::Margin::symmetric(8, 2)),
            )
            .show(ctx, |ui| self.draw_bar(ui));

        egui::TopBottomPanel::bottom("status")
            .exact_height(24.0)
            .frame(egui::Frame::default().fill(theme::PANEL))
            .show(ctx, |ui| self.draw_status(ui));

        if self.preview_open {
            egui::SidePanel::right("preview")
                .exact_width(theme::PREVIEW_W)
                .resizable(false)
                .frame(egui::Frame::default().fill(theme::SURFACE))
                .show(ctx, |ui| self.draw_preview(ui));
        }

        egui::SidePanel::left("side")
            .exact_width(theme::SIDEBAR_W)
            .resizable(false)
            .frame(
                egui::Frame::default()
                    .fill(theme::PANEL)
                    .inner_margin(egui::Margin::symmetric(8, 0)),
            )
            .show(ctx, |ui| self.draw_sidebar(ui));

        egui::CentralPanel::default()
            .frame(egui::Frame::default().fill(theme::CANVAS))
            .show(ctx, |ui| self.draw_list(ui));

        preview::ensure_texture(ctx, &mut self.preview);
        self.draw_settings(ctx);
        let selected_file = self.selected_local_file();
        if let Some(msg) = self.hub.draw(ctx, &mut self.show_hub, selected_file) {
            self.toast(msg);
        }
        let got_update = self.update_rx.as_ref().and_then(|r| r.try_recv().ok());
        if let Some(res) = got_update {
            self.update_rx = None;
            self.update_msg = Some(match res {
                Ok(Some(u)) => (
                    format!(
                        "有新版本 {}：{}",
                        u.version,
                        u.notes.lines().next().unwrap_or("")
                    ),
                    Some(u.url),
                ),
                Ok(None) => ("已是最新版本。".into(), None),
                Err(e) => (e, None),
            });
        }
        if let Some(mut d) = self.dialog.take() {
            match d.show(ctx) {
                Some(crate::dialogs::Done::Cancel) => {}
                Some(crate::dialogs::Done::Rename(p, n)) => {
                    let dest = p.with_file_name(&n);
                    match std::fs::rename(&p, &dest) {
                        Ok(()) => {
                            let cfg = self.cfg.clone();
                            self.tab_mut().reload(&cfg);
                            self.toast(format!("已重命名为 {n}"));
                        }
                        Err(e) => self.toast(format!("重命名失败：{e}")),
                    }
                }
                Some(crate::dialogs::Done::NewFolder(parent, n)) => {
                    let dest = parent.join(&n);
                    match std::fs::create_dir(&dest) {
                        Ok(()) => {
                            let cfg = self.cfg.clone();
                            self.tab_mut().reload(&cfg);
                            self.toast(format!("已新建 {n}"));
                        }
                        Err(e) => self.toast(format!("新建失败：{e}")),
                    }
                }
                Some(crate::dialogs::Done::Delete(paths)) => {
                    self.do_delete(paths, crate::model::DeleteMode::Permanent)
                }
                Some(crate::dialogs::Done::AddHost(h)) => {
                    if let Some(old) = self.cfg.remote.hosts.iter_mut().find(|x| x.same_as(&h)) {
                        *old = h.clone();
                    } else {
                        self.cfg.remote.hosts.push(h.clone());
                    }
                    let _ = self.cfg.save();
                    self.open_remote_host(h);
                }
                None => self.dialog = Some(d),
            }
        }
        if self.show_about {
            egui::Window::new("关于「终」")
                .collapsible(false)
                .resizable(false)
                .anchor(Align2::CENTER_CENTER, Vec2::ZERO)
                .show(ctx, |ui| {
                    ui.set_width(360.0);
                    ui.label("终 · 一个尽量简单的文件管理器");
                    ui.label(
                        egui::RichText::new("文件夹优先，搜索加速；预览不弹窗。")
                            .size(12.0)
                            .color(theme::MUTED),
                    );
                    ui.add_space(6.0);
                    ui.label(
                        egui::RichText::new(format!("版本 {}", env!("CARGO_PKG_VERSION")))
                            .size(11.0)
                            .color(theme::FAINT),
                    );
                    ui.label(
                        egui::RichText::new(format!("设备：{}", self.device.summary()))
                            .size(10.5)
                            .color(theme::FAINT),
                    );
                    if let Some(o) = &self.ocr {
                        ui.label(
                            egui::RichText::new(format!("OCR：{}", o.engine().label()))
                                .size(10.5)
                                .color(theme::FAINT),
                        );
                    }
                    if let Some(i) = &self.index {
                        let st = i.status();
                        ui.label(
                            egui::RichText::new(format!("索引：{} 项", st.indexed))
                                .size(10.5)
                                .color(theme::FAINT),
                        );
                    }
                    ui.add_space(8.0);
                    ui.horizontal(|ui| {
                        if ui.button("检查更新").clicked() {
                            let (tx, rx) = std::sync::mpsc::channel();
                            std::thread::spawn(move || {
                                let _ = tx.send(crate::update::check());
                            });
                            self.update_rx = Some(rx);
                            self.update_msg = Some(("检查中…".into(), None));
                        }
                        if ui.button("关闭").clicked() {
                            self.show_about = false;
                        }
                    });
                    if let Some((msg, url)) = &self.update_msg {
                        ui.add_space(4.0);
                        ui.label(egui::RichText::new(msg).size(10.5).color(theme::MUTED));
                        if let Some(u) = url {
                            if ui
                                .add(egui::Button::new("打开下载页").frame(false))
                                .clicked()
                            {
                                ui.ctx().copy_text(u.clone());
                                let _ = fsx::open_path(std::path::Path::new(u));
                            }
                        }
                    }
                });
        }
        let selected = self.selected_local_file();
        let gest_cfg = self.cfg.gesture.clone();
        let remote_events = self.hub.take_gesture_events();
        let remote_changed = if remote_events.is_empty() {
            false
        } else {
            let targets = &self.gesture_targets;
            let g = &mut self.gesture;
            g.apply_remote(ctx, &gest_cfg, selected.clone(), targets, remote_events)
        };
        let changed = {
            let targets = &self.gesture_targets;
            let g = &mut self.gesture;
            let ch = g.tick(ctx, &gest_cfg, selected, targets);
            g.draw(ctx, targets);
            ch || remote_changed
        };
        if changed {
            let cfg = self.cfg.clone();
            self.tab_mut().reload(&cfg);
            self.refresh_preview();
            self.enqueue_images();
        }
        if let Some(msg) = self.gesture.take_notice() {
            self.toast(msg);
        }
    }
}

fn section(ui: &mut egui::Ui, text: &str) {
    ui.add_space(4.0);
    ui.label(egui::RichText::new(text).size(10.5).color(theme::FAINT));
    ui.add_space(2.0);
}

fn place_row(ui: &mut egui::Ui, label: &str, active: bool) -> bool {
    let (rect, resp) =
        ui.allocate_exact_size(Vec2::new(ui.available_width(), 28.0), Sense::click());
    if ui.is_rect_visible(rect) {
        if active {
            ui.painter().rect_filled(rect, 5.0, theme::SELECTED);
        } else if resp.hovered() {
            ui.painter().rect_filled(rect, 5.0, theme::HOVER);
        }
        ui.painter().text(
            rect.left_center() + Vec2::new(8.0, 0.0),
            Align2::LEFT_CENTER,
            label,
            FontId::proportional(13.0),
            if active { theme::INK } else { theme::MUTED },
        );
    }
    resp.clicked()
}

fn volume_row(ui: &mut egui::Ui, v: &fsx::VolumeInfo, active: bool) -> egui::Response {
    let (rect, resp) =
        ui.allocate_exact_size(Vec2::new(ui.available_width(), 40.0), Sense::click());
    if ui.is_rect_visible(rect) {
        if active {
            ui.painter().rect_filled(rect, 5.0, theme::SELECTED);
        } else if resp.hovered() {
            ui.painter().rect_filled(rect, 5.0, theme::HOVER);
        }
        let p = ui.painter();
        p.text(
            rect.left_top() + Vec2::new(8.0, 8.0),
            Align2::LEFT_TOP,
            crate::util::ellipsis(&v.label, 12),
            FontId::proportional(12.5),
            theme::INK,
        );
        p.text(
            rect.right_top() + Vec2::new(-8.0, 8.0),
            Align2::RIGHT_TOP,
            format!("{}%", v.used_percent()),
            FontId::proportional(10.5),
            theme::FAINT,
        );
        let bar = Rect::from_min_size(
            rect.left_bottom() + Vec2::new(8.0, -14.0),
            Vec2::new(rect.width() - 16.0, 3.0),
        );
        p.rect_filled(bar, 1.5, theme::HAIRLINE);
        let used = bar.width() * v.used_percent() as f32 / 100.0;
        p.rect_filled(
            Rect::from_min_size(bar.min, Vec2::new(used, 3.0)),
            1.5,
            if v.used_percent() >= 90 {
                theme::ACCENT
            } else {
                theme::FAINT
            },
        );
    }
    resp
}

fn draw_icon(ui: &egui::Ui, c: egui::Pos2, e: &Entry) {
    let p = ui.painter();
    if e.is_dir {
        let r = Rect::from_center_size(c + Vec2::new(0.0, 1.0), Vec2::new(14.0, 11.0));
        p.rect_filled(r, 2.0, theme::ICON_DIR);
        p.rect_filled(
            Rect::from_min_size(r.left_top() + Vec2::new(1.0, -2.5), Vec2::new(6.0, 3.0)),
            1.0,
            theme::ICON_DIR,
        );
    } else {
        let r = Rect::from_center_size(c + Vec2::new(0.0, 0.5), Vec2::new(11.0, 13.0));
        p.rect_filled(r, 1.5, theme::ICON_FILE);
        p.text(
            r.center() + Vec2::new(0.0, 0.5),
            Align2::CENTER_CENTER,
            crate::util::ext_badge(e.ext()),
            FontId::proportional(6.5),
            preview::tint_for_ext(e.ext()),
        );
    }
}

fn host_row(ui: &mut egui::Ui, h: &RemoteHost, active: bool) -> bool {
    let (rect, resp) =
        ui.allocate_exact_size(Vec2::new(ui.available_width(), 38.0), Sense::click());
    if ui.is_rect_visible(rect) {
        if active {
            ui.painter().rect_filled(rect, 5.0, theme::SELECTED);
        } else if resp.hovered() {
            ui.painter().rect_filled(rect, 5.0, theme::HOVER);
        }
        let p = ui.painter();
        p.text(
            rect.left_top() + Vec2::new(8.0, 6.0),
            Align2::LEFT_TOP,
            crate::util::ellipsis(h.label(), 12),
            FontId::proportional(13.0),
            if active { theme::INK } else { theme::MUTED },
        );
        let sub = if h.port == 22 || h.port == 0 {
            h.target()
        } else {
            format!("{}:{}", h.target(), h.port)
        };
        p.text(
            rect.left_top() + Vec2::new(8.0, 22.0),
            Align2::LEFT_TOP,
            crate::util::ellipsis(&sub, 24),
            FontId::proportional(10.0),
            theme::FAINT,
        );
    }
    resp.clicked()
}

fn hint(ui: &mut egui::Ui, text: &str) {
    ui.add_space(10.0);
    ui.label(egui::RichText::new(text).size(12.0).color(theme::MUTED));
}

fn git_word(c: char) -> &'static str {
    match c {
        'M' => "已修改",
        'A' => "已新增",
        'D' => "已删除",
        '?' => "未跟踪",
        'R' => "已重命名",
        _ => "有改动",
    }
}

fn local_key(p: &std::path::Path) -> String {
    format!("l:{}", p.display())
}

fn remote_key(host: &RemoteHost, path: &str) -> String {
    format!("r:{}@{}:{}{}", host.user, host.host, host.port, path)
}

enum PreviewJob {
    Local(std::path::PathBuf, bool),
    Remote {
        host: RemoteHost,
        path: String,
        name: String,
        is_dir: bool,
        size: u64,
        show_hidden: bool,
    },
}

enum RemoteReq {
    List {
        host: RemoteHost,
        path: String,
    },
    Open {
        host: RemoteHost,
        path: String,
        name: String,
    },
}

enum RemoteDone {
    Listed {
        host: RemoteHost,
        requested: String,
        resolved: String,
        result: Result<Vec<Entry>, String>,
    },
    Opened {
        msg: String,
    },
}

/// 后台线程里跑一次远程请求：全部走系统 ssh，UI 线程不碰网络。
fn run_remote_req(req: RemoteReq) -> RemoteDone {
    match req {
        RemoteReq::List { host, path } => {
            let resolved = if path.trim().is_empty() {
                remote::initial_dir(&host)
            } else {
                Ok(remote::normalize(&path))
            };
            match resolved {
                Ok(resolved) => {
                    let result = remote::list(&host, &resolved);
                    RemoteDone::Listed {
                        host,
                        requested: path,
                        resolved,
                        result,
                    }
                }
                Err(e) => RemoteDone::Listed {
                    host,
                    requested: path,
                    resolved: String::new(),
                    result: Err(e),
                },
            }
        }
        RemoteReq::Open { host, path, name } => {
            let dest = remote::cache_file(&host, &path, &name);
            let msg = match remote::download(&host, &path, &dest, remote::OPEN_CAP) {
                Ok(_) => match fsx::open_path(&dest) {
                    Ok(()) => format!("已取回 {name} 并打开"),
                    Err(e) => e,
                },
                Err(e) => e,
            };
            RemoteDone::Opened { msg }
        }
    }
}

enum FsTask {
    Copy(Vec<std::path::PathBuf>, std::path::PathBuf),
    Move(Vec<std::path::PathBuf>, std::path::PathBuf),
    Delete(Vec<std::path::PathBuf>, crate::model::DeleteMode),
    /// 文本另存 UTF-8 副本（源文件不动）。
    TextToUtf8(std::path::PathBuf),
    /// 图片转 PNG / JPEG 副本（源文件不动）。
    ConvertImage(std::path::PathBuf, crate::convert::ImageOut),
}

struct FsDone {
    msg: String,
    reload: bool,
}

fn run_fs_task(job: FsTask) -> FsDone {
    // 转换类：单个文件、成功就刷新列表并报一句结果；失败原样把原因说出来。
    match job {
        FsTask::TextToUtf8(src) => match crate::convert::save_utf8_copy(&src) {
            Ok(dest) => {
                let name = dest
                    .file_name()
                    .map(|s| s.to_string_lossy().into_owned())
                    .unwrap_or_default();
                FsDone {
                    msg: format!("已另存为 {name}"),
                    reload: true,
                }
            }
            Err(e) => FsDone {
                msg: e,
                reload: false,
            },
        },
        FsTask::ConvertImage(src, out) => match crate::convert::convert_image(&src, out) {
            Ok(dest) => {
                let name = dest
                    .file_name()
                    .map(|s| s.to_string_lossy().into_owned())
                    .unwrap_or_default();
                FsDone {
                    msg: format!("已生成 {name}"),
                    reload: true,
                }
            }
            Err(e) => FsDone {
                msg: e,
                reload: false,
            },
        },
        other => run_fs_bulk(other),
    }
}

fn run_fs_bulk(job: FsTask) -> FsDone {
    let mut done = 0usize;
    let mut errs: Vec<String> = Vec::new();
    let verb = match &job {
        FsTask::Copy(..) => "复制",
        FsTask::Move(..) => "移动",
        FsTask::Delete(..) => "删除",
        FsTask::TextToUtf8(..) | FsTask::ConvertImage(..) => "处理",
    };
    match job {
        FsTask::Copy(paths, dest) => {
            for src in paths {
                match fsx::copy_path(&src, &dest) {
                    Ok(_) => done += 1,
                    Err(e) => errs.push(e),
                }
            }
        }
        FsTask::Move(paths, dest) => {
            for src in paths {
                match fsx::move_path(&src, &dest) {
                    Ok(_) => done += 1,
                    Err(e) => errs.push(e),
                }
            }
        }
        FsTask::Delete(paths, mode) => match fsx::delete_paths(&paths, mode) {
            Ok(n) => done = n,
            Err(e) => errs.push(e),
        },
        FsTask::TextToUtf8(..) | FsTask::ConvertImage(..) => {}
    }
    let msg = if errs.is_empty() {
        format!("{verb}完成：{done} 项")
    } else {
        format!("{verb}了 {done} 项；{}", errs.join("；"))
    };
    FsDone { msg, reload: true }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn copy_and_delete_run_as_tasks() {
        let root = std::env::temp_dir().join(format!("fmnr-fs-{}", std::process::id()));
        let dest = root.join("dest");
        std::fs::create_dir_all(&dest).unwrap();
        std::fs::write(root.join("a.txt"), b"hello").unwrap();

        let done = run_fs_task(FsTask::Copy(vec![root.join("a.txt")], dest.clone()));
        assert!(done.reload);
        assert!(dest.join("a.txt").exists());

        let done = run_fs_task(FsTask::Delete(
            vec![dest.join("a.txt")],
            crate::model::DeleteMode::Permanent,
        ));
        assert!(done.reload);
        assert!(!dest.join("a.txt").exists());

        let _ = std::fs::remove_dir_all(root);
    }
}
