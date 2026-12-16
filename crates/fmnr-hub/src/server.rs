//! 电脑端「中转站」服务：UDP 发现 + TCP 加密传输 + 配对/权限 + 远端文件访问。

use crate::crypto::*;
use crate::proto::*;
use crate::store::{PairedDevice, PhoneInfo, Store};
use serde_json::{json, Value};
use std::collections::HashMap;
use std::net::{TcpListener, TcpStream, UdpSocket};
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::mpsc::Sender;
use std::sync::{Arc, Mutex};
use std::thread;
use std::time::Duration;

#[derive(Debug, Clone)]
pub enum HubEvent {
    Listening {
        name: String,
        tcp_port: u16,
        discovery_port: u16,
    },
    Paired {
        device: PairedDevice,
    },
    Online {
        id: String,
        name: String,
    },
    Offline {
        id: String,
    },
    /// UI / CLI 需要弹确认：回复 true 同意配对，false 拒绝。
    PairPrompt {
        id: String,
        name: String,
        sas: String,
        reply: Sender<bool>,
    },
    IncomingText {
        from: String,
        text: String,
    },
    IncomingFile {
        from: String,
        name: String,
        path: PathBuf,
        size: u64,
    },
    IncomingFailed {
        from: String,
        err: String,
    },
    Sent {
        to: String,
        name: String,
        ok: bool,
        err: Option<String>,
    },
    /// 已配对手机通过加密连接发来的手势事件（只含状态与 0..1 位置，不含画面）。
    RemoteGesture {
        from: String,
        ev: String,
        x: f32,
        y: f32,
    },
    Error(String),
}

#[derive(Clone, Debug)]
pub struct ServerOpts {
    pub bind: String,
    pub tcp_port: u16,
    pub discovery_port: u16,
    pub config_path: Option<PathBuf>,
    pub enable_discovery: bool,
    /// 仅覆盖本次运行的设备名（不写入配置）。
    pub name_override: Option<String>,
    /// 本次运行自动同意配对（命令行 `--auto-pair`）。
    pub auto_accept_pair: bool,
}

impl Default for ServerOpts {
    fn default() -> Self {
        Self {
            bind: "0.0.0.0".into(),
            tcp_port: TCP_PORT,
            discovery_port: DISCOVERY_PORT,
            config_path: None,
            enable_discovery: true,
            name_override: None,
            auto_accept_pair: false,
        }
    }
}

struct Peer {
    conn: Arc<SecureConn>,
    name: String,
}

pub struct HubServer {
    stop: Arc<AtomicBool>,
    store: Arc<Mutex<Store>>,
    peers: Arc<Mutex<HashMap<String, Peer>>>,
    events: Sender<HubEvent>,
    pub tcp_port: u16,
    pub discovery_port: u16,
}

impl HubServer {
    pub fn start(opts: ServerOpts, events: Sender<HubEvent>) -> Result<Self, String> {
        let mut loaded = match &opts.config_path {
            Some(p) => Store::load_at(p.clone()),
            None => Store::load(),
        };
        if let Some(n) = &opts.name_override {
            loaded.file.device_name = n.clone();
        }
        if opts.auto_accept_pair {
            loaded.file.auto_accept_pair = true;
        }
        let store = Arc::new(Mutex::new(loaded));
        let listener = TcpListener::bind((opts.bind.as_str(), opts.tcp_port))
            .map_err(|e| format!("中转站端口 {} 被占用：{e}", opts.tcp_port))?;
        let tcp_port = listener
            .local_addr()
            .map(|a| a.port())
            .unwrap_or(opts.tcp_port);
        listener
            .set_nonblocking(true)
            .map_err(|e| format!("监听失败：{e}"))?;

        let stop = Arc::new(AtomicBool::new(false));
        let peers: Arc<Mutex<HashMap<String, Peer>>> = Arc::new(Mutex::new(HashMap::new()));

        // 发现服务：UDP 广播应答（失败不致命，仍可手动填 IP）。
        let discovery_port;
        if opts.enable_discovery {
            match UdpSocket::bind((opts.bind.as_str(), opts.discovery_port)) {
                Ok(sock) => {
                    discovery_port = sock
                        .local_addr()
                        .map(|a| a.port())
                        .unwrap_or(opts.discovery_port);
                    let _ = sock.set_read_timeout(Some(Duration::from_millis(200)));
                    let store_d = store.clone();
                    let stop_d = stop.clone();
                    let events_d = events.clone();
                    thread::Builder::new()
                        .name("fmnr-hub-discover".into())
                        .spawn(move || discovery_loop(sock, store_d, tcp_port, stop_d, events_d))
                        .ok();
                }
                Err(e) => {
                    let _ = events.send(HubEvent::Error(format!(
                        "局域网发现端口 {} 不可用（仍可用 IP 直连）：{e}",
                        opts.discovery_port
                    )));
                    discovery_port = 0;
                }
            }
        } else {
            discovery_port = 0;
        }

        // TCP 接收
        {
            let stop_a = stop.clone();
            let store_a = store.clone();
            let peers_a = peers.clone();
            let events_a = events.clone();
            thread::Builder::new()
                .name("fmnr-hub-accept".into())
                .spawn(move || {
                    while !stop_a.load(Ordering::Relaxed) {
                        match listener.accept() {
                            Ok((stream, _peer)) => {
                                if stream.set_nonblocking(false).is_err() {
                                    continue;
                                }
                                let _ = stream.set_nodelay(true);
                                let store_c = store_a.clone();
                                let peers_c = peers_a.clone();
                                let events_c = events_a.clone();
                                let stop_c = stop_a.clone();
                                thread::Builder::new()
                                    .name("fmnr-hub-conn".into())
                                    .spawn(move || {
                                        if let Err(e) = handle_conn(
                                            stream,
                                            store_c,
                                            peers_c.clone(),
                                            events_c.clone(),
                                            stop_c,
                                        ) {
                                            let _ = events_c.send(HubEvent::Error(e));
                                        }
                                    })
                                    .ok();
                            }
                            Err(e) if e.kind() == std::io::ErrorKind::WouldBlock => {
                                thread::sleep(Duration::from_millis(30));
                            }
                            Err(_) => thread::sleep(Duration::from_millis(80)),
                        }
                    }
                })
                .ok();
        }

        let name = store
            .lock()
            .map(|s| s.file.device_name.clone())
            .unwrap_or_default();
        let _ = events.send(HubEvent::Listening {
            name,
            tcp_port,
            discovery_port,
        });
        Ok(Self {
            stop,
            store,
            peers,
            events,
            tcp_port,
            discovery_port,
        })
    }

    pub fn store(&self) -> Arc<Mutex<Store>> {
        self.store.clone()
    }

    pub fn is_online(&self, device_id: &str) -> bool {
        self.peers
            .lock()
            .map(|p| p.contains_key(device_id))
            .unwrap_or(false)
    }

    /// 返回 (设备 id, 名称)
    pub fn online(&self) -> Vec<(String, String)> {
        self.peers
            .lock()
            .map(|p| {
                p.iter()
                    .map(|(id, x)| (id.clone(), x.name.clone()))
                    .collect()
            })
            .unwrap_or_default()
    }

    fn peer_conn(&self, device_id: &str) -> Result<Arc<SecureConn>, String> {
        self.peers
            .lock()
            .ok()
            .and_then(|p| p.get(device_id).map(|x| x.conn.clone()))
            .ok_or_else(|| "手机不在线".to_string())
    }

    /// 发文本到手机（同步发送，很小）。
    pub fn send_text(&self, device_id: &str, text: &str) -> Result<(), String> {
        let conn = self.peer_conn(device_id)?;
        conn.send_text(text).map(|_| ())
    }

    /// 发文件到手机：后台线程逐个发，结果走 HubEvent::Sent。
    pub fn send_files(&self, device_id: &str, paths: &[PathBuf]) -> Result<(), String> {
        let conn = self.peer_conn(device_id)?;
        let events = self.events.clone();
        let to = device_id.to_owned();
        let paths = paths.to_vec();
        thread::Builder::new()
            .name("fmnr-hub-send".into())
            .spawn(move || {
                for p in paths {
                    let name = p
                        .file_name()
                        .map(|s| s.to_string_lossy().into_owned())
                        .unwrap_or_else(|| "file".into());
                    match conn.send_file(&p) {
                        Ok(_) => {
                            let _ = events.send(HubEvent::Sent {
                                to: to.clone(),
                                name,
                                ok: true,
                                err: None,
                            });
                        }
                        Err(e) => {
                            let _ = events.send(HubEvent::Sent {
                                to: to.clone(),
                                name,
                                ok: false,
                                err: Some(e),
                            });
                        }
                    }
                }
            })
            .map_err(|e| format!("起发送线程失败：{e}"))?;
        Ok(())
    }

    /// 断开某台已连接设备的现有连接（撤销配对或改权限后立即生效）。
    pub fn kick(&self, device_id: &str) {
        let peer = self.peers.lock().ok().and_then(|mut p| p.remove(device_id));
        if let Some(p) = peer {
            p.conn.close();
        }
    }

    pub fn stop(&self) {
        self.stop.store(true, Ordering::Relaxed);
        if let Ok(mut p) = self.peers.lock() {
            p.clear();
        }
    }
}

impl Drop for HubServer {
    fn drop(&mut self) {
        self.stop();
    }
}

fn discovery_loop(
    sock: UdpSocket,
    store: Arc<Mutex<Store>>,
    tcp_port: u16,
    stop: Arc<AtomicBool>,
    events: Sender<HubEvent>,
) {
    let mut buf = [0u8; 512];
    while !stop.load(Ordering::Relaxed) {
        match sock.recv_from(&mut buf) {
            Ok((n, peer)) => {
                if n >= DISCOVER_MAGIC.len() && &buf[..DISCOVER_MAGIC.len()] == DISCOVER_MAGIC {
                    let reply = match store.lock() {
                        Ok(s) => json!({
                            "fmnr": "FMH1",
                            "version": VERSION,
                            "name": s.file.device_name,
                            "device_id": s.device_id(),
                            "pubkey": hex(&s.identity.public()),
                            "tcp_port": tcp_port,
                        })
                        .to_string(),
                        Err(_) => continue,
                    };
                    let _ = sock.send_to(reply.as_bytes(), peer);
                }
            }
            Err(e)
                if e.kind() == std::io::ErrorKind::WouldBlock
                    || e.kind() == std::io::ErrorKind::TimedOut =>
            {
                continue;
            }
            Err(e) => {
                let _ = events.send(HubEvent::Error(format!("发现服务出错：{e}")));
                thread::sleep(Duration::from_millis(200));
            }
        }
    }
}

fn read_remote_allowed(store: &Arc<Mutex<Store>>, id: &str, pubkey: &[u8; 32]) -> (bool, bool) {
    match store.lock() {
        Ok(s) => match s.is_trusted(id, pubkey) {
            Some(p) => (true, p.remote_files),
            None => (false, false),
        },
        Err(_) => (false, false),
    }
}

fn handle_conn(
    mut stream: TcpStream,
    store: Arc<Mutex<Store>>,
    peers: Arc<Mutex<HashMap<String, Peer>>>,
    events: Sender<HubEvent>,
    stop: Arc<AtomicBool>,
) -> Result<(), String> {
    let (kind, hello) = hs_read(&mut stream)?;
    if kind != HS_HELLO {
        return Err("握手第一步不对".into());
    }
    let (sh, device_name, auto_accept) = {
        let st = store.lock().map_err(|_| "配置锁坏了".to_string())?;
        let sh = ServerHello::respond(&st.identity, &st.file.device_name, &hello)?;
        (sh, st.file.device_name.clone(), st.file.auto_accept_pair)
    };
    let _ = device_name;
    hs_write(&mut stream, HS_HELLO_ACK, sh.ack_bytes())?;

    let (kind, sig_body) = hs_read(&mut stream)?;
    if kind != HS_CLIENT_AUTH {
        return Err("客户端没有提交身份签名".into());
    }
    let sig: [u8; 64] = sig_body
        .as_slice()
        .try_into()
        .map_err(|_| "签名长度不对".to_string())?;
    if !sh.verify_client_auth(&sig) {
        return Err("手机端身份签名验证失败".into());
    }
    let client_id = device_id_of(&sh.client_identity);
    let client_name = sh.client_name.clone();
    let (server_known, _remote_allowed) =
        read_remote_allowed(&store, &client_id, &sh.client_identity);

    hs_write(&mut stream, HS_PAIR_STATE, &[u8::from(server_known)])?;
    let (kind, _) = hs_read(&mut stream)?;
    match kind {
        HS_PAIR_DECLINE => return Ok(()),
        HS_CLIENT_READY => {
            if !server_known {
                return Err("陌生设备跳过了配对".into());
            }
            hs_write(&mut stream, HS_PAIR_RESULT, &[1])?;
        }
        HS_PAIR_ACCEPT => {
            // 服务端已信任这台手机（只是手机重装/换机没存电脑公钥）时不用再弹一次确认。
            let allow = if server_known || auto_accept {
                true
            } else {
                let (tx, rx) = std::sync::mpsc::channel();
                let _ = events.send(HubEvent::PairPrompt {
                    id: client_id.clone(),
                    name: client_name.clone(),
                    sas: sh.keys.sas.clone(),
                    reply: tx,
                });
                rx.recv_timeout(Duration::from_secs(120))
                    .unwrap_or_default()
            };
            if !allow {
                let _ = hs_write(&mut stream, HS_PAIR_RESULT, &[0]);
                return Ok(());
            }
            {
                let mut st = store.lock().map_err(|_| "配置锁坏了".to_string())?;
                st.add_or_update_paired(&client_id, &sh.client_identity, &client_name, true);
                if let Some(p) = st.find_paired(&client_id) {
                    let _ = events.send(HubEvent::Paired { device: p.clone() });
                }
            }
            hs_write(&mut stream, HS_PAIR_RESULT, &[1])?;
        }
        _ => return Err("配对回复不认识".into()),
    }

    let conn = Arc::new(SecureConn::new(stream, FrameCipher::server(&sh.keys))?);
    let (trusted, remote_files) = read_remote_allowed(&store, &client_id, &sh.client_identity);
    if !trusted {
        let _ = conn.send_ctrl(&json!({"t":"err","msg":"电脑已取消这台设备的授权"}));
        return Ok(());
    }
    if let Ok(mut p) = peers.lock() {
        p.insert(
            client_id.clone(),
            Peer {
                conn: conn.clone(),
                name: client_name.clone(),
            },
        );
    }
    let _ = events.send(HubEvent::Online {
        id: client_id.clone(),
        name: client_name.clone(),
    });

    let recv_dir = store
        .lock()
        .map(|s| s.recv_dir())
        .unwrap_or_else(|_| std::env::temp_dir().join("fmnr-inbox"));
    let share_root = store
        .lock()
        .map(|s| s.share_root())
        .unwrap_or_else(|_| std::env::temp_dir());
    let mut rx = RxFiles::new(recv_dir);

    let result: Result<(), String> = (|| {
        loop {
            if stop.load(Ordering::Relaxed) {
                break;
            }
            let inc = match conn.recv() {
                Ok(v) => v,
                Err(e) => {
                    if e == "连接已断开" {
                        break;
                    }
                    return Err(e);
                }
            };
            match inc {
                Incoming::Chunk { id, seq, fin, data } => {
                    if !rx.knows(id) {
                        continue;
                    }
                    if let Err(e) = rx.chunk(id, seq, fin, &data) {
                        rx.abort(id);
                        let _ = conn.send_ack(id, false, None, Some(&e));
                        let _ = events.send(HubEvent::IncomingFailed {
                            from: client_name.clone(),
                            err: e,
                        });
                    }
                }
                Incoming::Ctrl(v) => match v["t"].as_str().unwrap_or("") {
                    "ping" => {
                        let _ = conn.send_ctrl(&json!({"t":"pong"}));
                    }
                    "text" => {
                        let id = v["id"].as_u64().unwrap_or(0);
                        let text = v["text"].as_str().unwrap_or("").to_owned();
                        let _ = conn.send_ack(id, true, None, None);
                        let _ = events.send(HubEvent::IncomingText {
                            from: client_name.clone(),
                            text,
                        });
                    }
                    "file_begin" => {
                        let id = v["id"].as_u64().unwrap_or(0);
                        let name = v["name"].as_str().unwrap_or("file");
                        let size = v["size"].as_u64().unwrap_or(0);
                        if let Err(e) = rx.begin(id, name, size) {
                            let _ = conn.send_ack(id, false, None, Some(&e));
                            let _ = events.send(HubEvent::IncomingFailed {
                                from: client_name.clone(),
                                err: e,
                            });
                        }
                    }
                    "file_done" => {
                        let id = v["id"].as_u64().unwrap_or(0);
                        let sha = v["sha256"].as_str().unwrap_or("");
                        match rx.done(id, sha) {
                            Ok(done) => {
                                let _ = conn.send_ack(id, true, Some(&done.name), None);
                                let _ = events.send(HubEvent::IncomingFile {
                                    from: client_name.clone(),
                                    name: done.name,
                                    path: done.path,
                                    size: done.size,
                                });
                            }
                            Err(e) => {
                                let _ = conn.send_ack(id, false, None, Some(&e));
                                let _ = events.send(HubEvent::IncomingFailed {
                                    from: client_name.clone(),
                                    err: e,
                                });
                            }
                        }
                    }
                    "fs_list" => {
                        let req = v["req"].as_u64().unwrap_or(0);
                        let path = v["path"].as_str().unwrap_or("/");
                        if !remote_files {
                            let _ = conn.send_ctrl(
                                &json!({"t":"err","req":req,"msg":"电脑没有开放手机访问文件"}),
                            );
                        } else {
                            match list_shared(&share_root, path) {
                                Ok((vp, entries)) => {
                                    let items: Vec<Value> = entries
                                        .iter()
                                        .map(|e| {
                                            json!({"name":e.name,"dir":e.dir,"size":e.size,"mtime":e.mtime})
                                        })
                                        .collect();
                                    let _ = conn.send_ctrl(&json!({
                                        "t":"fs_list_res","req":req,"path":vp,"entries":items
                                    }));
                                }
                                Err(e) => {
                                    let _ = conn.send_ctrl(&json!({"t":"err","req":req,"msg":e}));
                                }
                            }
                        }
                    }
                    "fs_get" => {
                        let req = v["req"].as_u64().unwrap_or(0);
                        let path = v["path"].as_str().unwrap_or("");
                        if !remote_files {
                            let _ = conn.send_ctrl(
                                &json!({"t":"err","req":req,"msg":"电脑没有开放手机访问文件"}),
                            );
                        } else {
                            match resolve_shared(&share_root, path) {
                                Ok(real) if real.is_file() => {
                                    let name = real
                                        .file_name()
                                        .map(|s| s.to_string_lossy().into_owned())
                                        .unwrap_or_else(|| "file".into());
                                    if let Err(e) = conn.send_file_stream(&real, &name, Some(req)) {
                                        let _ =
                                            conn.send_ctrl(&json!({"t":"err","req":req,"msg":e}));
                                    }
                                }
                                Ok(_) => {
                                    let _ = conn.send_ctrl(&json!({"t":"err","req":req,"msg":"这是文件夹，不能直接下载"}));
                                }
                                Err(e) => {
                                    let _ = conn.send_ctrl(&json!({"t":"err","req":req,"msg":e}));
                                }
                            }
                        }
                    }
                    "device" => {
                        let info = v.get("info").map(PhoneInfo::from_value).unwrap_or_default();
                        if let Ok(mut st) = store.lock() {
                            st.set_phone_info(&client_id, info);
                        }
                    }
                    "gesture" => {
                        let ev = v["ev"].as_str().unwrap_or("");
                        if matches!(ev, "hover" | "grab" | "move" | "drop" | "hide") {
                            let x = v["x"].as_f64().unwrap_or(0.5).clamp(0.0, 1.0) as f32;
                            let y = v["y"].as_f64().unwrap_or(0.5).clamp(0.0, 1.0) as f32;
                            let _ = events.send(HubEvent::RemoteGesture {
                                from: client_name.clone(),
                                ev: ev.to_owned(),
                                x,
                                y,
                            });
                        }
                    }
                    "ack" => { /* 发送端的确认，暂不展示 */ }
                    _ => {}
                },
            }
        }
        Ok(())
    })();

    if let Ok(mut p) = peers.lock() {
        p.remove(&client_id);
    }
    let _ = events.send(HubEvent::Offline { id: client_id });
    result
}

/// 发 UDP 广播找同一局域网里的电脑，收集一段时间内的应答。
pub fn discover(timeout: Duration) -> Vec<Value> {
    let mut out = Vec::new();
    let Ok(sock) = UdpSocket::bind("0.0.0.0:0") else {
        return out;
    };
    let _ = sock.set_broadcast(true);
    let _ = sock.set_read_timeout(Some(Duration::from_millis(250)));
    let mut msg = DISCOVER_MAGIC.to_vec();
    msg.extend_from_slice(&[VERSION as u8]);
    // 广播地址 + 回环（本机自测）
    let _ = sock.send_to(&msg, ("255.255.255.255", DISCOVERY_PORT));
    let _ = sock.send_to(&msg, ("127.0.0.1", DISCOVERY_PORT));
    let start = std::time::Instant::now();
    let mut buf = [0u8; 1024];
    while start.elapsed() < timeout {
        match sock.recv_from(&mut buf) {
            Ok((n, from)) => {
                if let Ok(v) = serde_json::from_slice::<Value>(&buf[..n]) {
                    if v["fmnr"] == "FMH1" {
                        let mut v = v;
                        v["addr"] = json!(from.ip().to_string());
                        if !out.iter().any(|x: &Value| x["device_id"] == v["device_id"]) {
                            out.push(v);
                        }
                    }
                }
            }
            Err(e)
                if e.kind() == std::io::ErrorKind::WouldBlock
                    || e.kind() == std::io::ErrorKind::TimedOut => {}
            Err(_) => break,
        }
    }
    out
}
