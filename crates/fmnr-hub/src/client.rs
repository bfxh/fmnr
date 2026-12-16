//! 客户端（命令行 / 测试 / 第二台电脑）：连接电脑端「中转站」。

use crate::crypto::*;
use crate::proto::*;
use serde::{Deserialize, Serialize};
use serde_json::Value;
use std::collections::HashMap;
use std::net::{SocketAddr, TcpStream, ToSocketAddrs};
use std::path::{Path, PathBuf};
use std::time::Duration;

#[derive(Serialize, Deserialize, Clone, Debug)]
pub struct PeerRec {
    pub pubkey: String,
    pub name: String,
}

#[derive(Serialize, Deserialize, Default, Clone, Debug)]
pub struct PeerBook {
    #[serde(default)]
    pub peers: HashMap<String, PeerRec>,
}

impl PeerBook {
    pub fn load(path: &Path) -> Self {
        std::fs::read(path)
            .ok()
            .and_then(|b| serde_json::from_slice(&b).ok())
            .unwrap_or_default()
    }

    pub fn save(&self, path: &Path) -> Result<(), String> {
        if let Some(dir) = path.parent() {
            let _ = std::fs::create_dir_all(dir);
        }
        let tmp = path.with_extension("json.tmp");
        let data = serde_json::to_vec_pretty(self).map_err(|e| e.to_string())?;
        std::fs::write(&tmp, data).map_err(|e| format!("写配对记录失败：{e}"))?;
        std::fs::rename(&tmp, path).map_err(|e| format!("写配对记录失败：{e}"))
    }

    pub fn is_paired(&self, id: &str, pubkey: &[u8; 32]) -> bool {
        self.peers
            .get(id)
            .map(|p| p.pubkey.eq_ignore_ascii_case(&hex(pubkey)))
            .unwrap_or(false)
    }
}

pub struct HubClient {
    pub conn: SecureConn,
    pub server_id: String,
    pub server_name: String,
    pub sas: String,
    pub paired_now: bool,
}

fn resolve(addr: &str, port: u16) -> Result<SocketAddr, String> {
    let host = addr.trim().trim_start_matches('[').trim_end_matches(']');
    let addrs: Vec<SocketAddr> = (host, port)
        .to_socket_addrs()
        .map_err(|e| format!("地址解析失败：{e}"))?
        .collect();
    addrs
        .into_iter()
        .next()
        .ok_or_else(|| "地址解析为空".to_string())
}

/// 用 `identity` 连接 `addr:port` 的电脑端中转站。
/// 首次连接会调用 `on_pair(电脑名, 6位确认码, 电脑设备ID)`，返回 true 才继续并记入 `book`。
pub fn connect(
    addr: &str,
    port: u16,
    identity: &Identity,
    device_name: &str,
    book: &mut PeerBook,
    book_path: Option<&Path>,
    on_pair: &mut dyn FnMut(&str, &str, &str) -> bool,
) -> Result<HubClient, String> {
    let sa = resolve(addr, port)?;
    let mut stream = TcpStream::connect_timeout(&sa, Duration::from_secs(4))
        .map_err(|e| format!("连不上 {addr}:{port}：{e}"))?;
    let _ = stream.set_nodelay(true);
    let _ = stream.set_read_timeout(Some(Duration::from_secs(15)));
    let _ = stream.set_write_timeout(Some(Duration::from_secs(15)));

    let (hs, hello) = ClientHandshake::start(identity, device_name);
    hs_write(&mut stream, HS_HELLO, &hello)?;
    let (kind, ack) = hs_read(&mut stream)?;
    if kind != HS_HELLO_ACK {
        return Err("对方不是 fmnr 中转站".into());
    }
    let fin = hs.finish(&ack)?;
    let server_pub_hex = hex(&fin.server_identity);
    let server_id = device_id_of(&fin.server_identity);
    let sas = fin.keys.sas.clone();
    let server_name = fin.server_name.clone();

    let sig = client_auth_signature(identity, &fin.transcript);
    hs_write(&mut stream, HS_CLIENT_AUTH, &sig)?;

    let (kind, state) = hs_read(&mut stream)?;
    if kind != HS_PAIR_STATE || state.is_empty() {
        return Err("握手状态异常".into());
    }
    let server_known = state[0] != 0;
    let client_known = book.is_paired(&server_id, &fin.server_identity);

    let mut paired_now = false;
    if server_known && client_known {
        hs_write(&mut stream, HS_CLIENT_READY, &[])?;
        let (k, r) = hs_read(&mut stream)?;
        if k != HS_PAIR_RESULT || r.first() != Some(&1) {
            return Err("对方未就绪".into());
        }
        // 名字可能改过，顺手更新
        if let Some(p) = book.peers.get_mut(&server_id) {
            if p.name != server_name {
                p.name = server_name.clone();
                if let Some(path) = book_path {
                    let _ = book.save(path);
                }
            }
        }
    } else {
        if !on_pair(&server_name, &sas, &server_id) {
            let _ = hs_write(&mut stream, HS_PAIR_DECLINE, &[]);
            return Err("已取消配对".into());
        }
        hs_write(&mut stream, HS_PAIR_ACCEPT, &[])?;
        let (k, r) = hs_read(&mut stream)?;
        if k != HS_PAIR_RESULT || r.first() != Some(&1) {
            return Err("对方拒绝了配对（确认码不一致或超过时间）".into());
        }
        book.peers.insert(
            server_id.clone(),
            PeerRec {
                pubkey: server_pub_hex,
                name: server_name.clone(),
            },
        );
        if let Some(path) = book_path {
            book.save(path)?;
        }
        paired_now = true;
    }

    // 进入加密阶段：取消读写超时，长传输不中断。
    let _ = stream.set_read_timeout(None);
    let _ = stream.set_write_timeout(None);
    let conn = SecureConn::new(stream, FrameCipher::client(&fin.keys))?;
    Ok(HubClient {
        conn,
        server_id,
        server_name,
        sas,
        paired_now,
    })
}

/// 一次请求-应答（等待指定 req 的响应；其他推送暂时忽略——仅命令行/测试使用）。
impl HubClient {
    pub fn fs_list(&self, vpath: &str) -> Result<Vec<Value>, String> {
        let req = self.conn.next_id();
        self.conn
            .send_ctrl(&serde_json::json!({"t":"fs_list","req":req,"path":vpath}))?;
        let deadline = std::time::Instant::now() + Duration::from_secs(10);
        loop {
            if std::time::Instant::now() > deadline {
                return Err("等电脑回应超时".into());
            }
            match self.conn.recv()? {
                Incoming::Ctrl(v) => {
                    if v["req"].as_u64() == Some(req) {
                        match v["t"].as_str().unwrap_or("") {
                            "fs_list_res" => {
                                return Ok(v["entries"].as_array().cloned().unwrap_or_default());
                            }
                            "err" => {
                                return Err(v["msg"].as_str().unwrap_or("远端出错").to_string());
                            }
                            _ => {}
                        }
                    }
                }
                Incoming::Chunk { .. } => {}
            }
        }
    }

    /// 从电脑取回一个文件到 `save_dir`，返回落盘路径。
    pub fn fs_get(&self, vpath: &str, save_dir: &Path) -> Result<PathBuf, String> {
        let req = self.conn.next_id();
        self.conn
            .send_ctrl(&serde_json::json!({"t":"fs_get","req":req,"path":vpath}))?;
        let mut rx = RxFiles::new(save_dir.to_path_buf());
        let deadline = std::time::Instant::now() + Duration::from_secs(600);
        let mut active = false;
        loop {
            if std::time::Instant::now() > deadline {
                return Err("等电脑发文件超时".into());
            }
            match self.conn.recv()? {
                Incoming::Ctrl(v) => match v["t"].as_str().unwrap_or("") {
                    "file_begin" if v["id"].as_u64() == Some(req) => {
                        rx.begin(
                            req,
                            v["name"].as_str().unwrap_or("file"),
                            v["size"].as_u64().unwrap_or(0),
                        )?;
                        active = true;
                    }
                    "file_done" if v["id"].as_u64() == Some(req) => {
                        let done = rx.done(req, v["sha256"].as_str().unwrap_or(""))?;
                        let _ = self.conn.send_ack(req, true, Some(&done.name), None);
                        return Ok(done.path);
                    }
                    "err" if v["req"].as_u64() == Some(req) => {
                        return Err(v["msg"].as_str().unwrap_or("远端出错").to_string());
                    }
                    _ => {}
                },
                Incoming::Chunk { id, seq, fin, data } if active && id == req => {
                    rx.chunk(req, seq, fin, &data)?;
                }
                Incoming::Chunk { .. } => {}
            }
        }
    }
}
