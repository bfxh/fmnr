//! `zhong-hub` 命令行：电脑端中转站服务 / 第二台电脑收发 / 排查工具。

use fmnr_hub::client::{connect, HubClient, PeerBook};
use fmnr_hub::proto::{Incoming, TCP_PORT};
use fmnr_hub::server::discover;
use fmnr_hub::server::{HubEvent, HubServer, ServerOpts};
use fmnr_hub::store::{config_dir, Store};
use std::io::{BufRead, Write};
use std::path::PathBuf;
use std::time::Duration;

fn usage() -> ! {
    eprintln!(
        "zhong-hub —— fmnr 手机中转站（后量子加密局域网传输）

用法:
  zhong-hub serve [--name 名字] [--port 47655] [--auto-pair] [--no-discovery] [--config 路径]
      电脑端常驻：接收手机发来的文件/文字，允许已配对手机浏览共享目录。
  zhong-hub discover
      局域网广播找电脑。
  zhong-hub send [--name 名字] [--yes] [--port 47655] [--text 文字] <地址> [文件...]
      连接电脑发送文字/文件（第二台电脑或自测）。--yes 自动确认首次配对。
  zhong-hub ls [--port 47655] <地址> [远端路径]
  zhong-hub get [--port 47655] [--out 目录] <地址> <远端路径>
"
    );
    std::process::exit(2)
}

fn arg_value(args: &[String], i: &mut usize, flag: &str) -> String {
    *i += 1;
    if *i >= args.len() {
        eprintln!("{flag} 后面缺少参数");
        std::process::exit(2);
    }
    args[*i].clone()
}

fn main() {
    let args: Vec<String> = std::env::args().skip(1).collect();
    if args.is_empty() {
        usage();
    }
    let cmd = args[0].as_str();
    let rest = &args[1..];
    let result = match cmd {
        "serve" => cmd_serve(rest),
        "discover" => cmd_discover(),
        "send" => cmd_send(rest),
        "ls" => cmd_ls(rest),
        "get" => cmd_get(rest),
        "help" | "-h" | "--help" => usage(),
        other => {
            eprintln!("不认识的命令：{other}");
            usage();
        }
    };
    if let Err(e) = result {
        eprintln!("出错：{e}");
        std::process::exit(1);
    }
}

fn cmd_serve(args: &[String]) -> Result<(), String> {
    let mut opts = ServerOpts::default();
    let mut i = 0;
    while i < args.len() {
        match args[i].as_str() {
            "--name" => opts.name_override = Some(arg_value(args, &mut i, "--name")),
            "--port" => {
                opts.tcp_port = arg_value(args, &mut i, "--port")
                    .parse()
                    .map_err(|_| "--port 不是数字")?
            }
            "--auto-pair" => opts.auto_accept_pair = true,
            "--no-discovery" => opts.enable_discovery = false,
            "--config" => {
                opts.config_path = Some(PathBuf::from(arg_value(args, &mut i, "--config")))
            }
            other => return Err(format!("多余参数：{other}")),
        }
        i += 1;
    }
    let (tx, rx) = std::sync::mpsc::channel();
    let server = HubServer::start(opts, tx)?;
    println!(
        "中转站在线 · 端口 {} · 发现端口 {}",
        server.tcp_port, server.discovery_port
    );
    println!("手机与电脑在同一 Wi-Fi 下即可被发现；Ctrl+C 退出。");
    let stdin = std::io::stdin();
    loop {
        let Ok(ev) = rx.recv_timeout(Duration::from_millis(250)) else {
            continue;
        };
        match ev {
            HubEvent::Listening {
                name,
                tcp_port,
                discovery_port,
            } => println!("设备名：{name}，TCP {tcp_port}，UDP 发现 {discovery_port}"),
            HubEvent::PairPrompt {
                id,
                name,
                sas,
                reply,
            } => {
                println!("\n【配对请求】{name}（{id}）");
                println!("  手机屏幕上应显示确认码：{sas}");
                print!("  确认码一致并同意配对？[y/N] ");
                let _ = std::io::stdout().flush();
                let mut line = String::new();
                let _ = stdin.lock().read_line(&mut line);
                let ok = matches!(line.trim().to_ascii_lowercase().as_str(), "y" | "yes");
                let _ = reply.send(ok);
            }
            HubEvent::Paired { device } => {
                println!("已配对并记住：{}（{}）", device.name, device.id)
            }
            HubEvent::Online { id, name } => println!("手机上线：{name}（{id}）"),
            HubEvent::Offline { id } => println!("手机离线：{id}"),
            HubEvent::IncomingText { from, text } => println!("[{from}] 文字：{text}"),
            HubEvent::IncomingFile {
                from,
                name,
                path,
                size,
            } => println!(
                "[{from}] 收到文件 {name}（{size} 字节）→ {}",
                path.display()
            ),
            HubEvent::IncomingFailed { from, err } => println!("[{from}] 接收失败：{err}"),
            HubEvent::Sent { to, name, ok, err } => {
                if ok {
                    println!("已发给 {to}：{name}");
                } else {
                    println!("发给 {to} 失败（{name}）：{}", err.unwrap_or_default());
                }
            }
            HubEvent::RemoteGesture { from, ev, x, y } => {
                println!("[{from}] 手机手势：{ev} ({x:.2}, {y:.2})");
            }
            HubEvent::Error(e) => eprintln!("提示：{e}"),
        }
    }
}

fn cmd_discover() -> Result<(), String> {
    let list = discover(Duration::from_millis(1500));
    if list.is_empty() {
        println!("没找到电脑（确认在同一 Wi-Fi、电脑端中转站已启动）。");
    }
    for v in list {
        println!(
            "{}  {}  {}:{}",
            v["name"].as_str().unwrap_or("?"),
            v["addr"].as_str().unwrap_or("?"),
            v["addr"].as_str().unwrap_or("?"),
            v["tcp_port"].as_u64().unwrap_or(TCP_PORT as u64)
        );
    }
    Ok(())
}

struct ClientArgs {
    name: Option<String>,
    yes: bool,
    port: u16,
    out: PathBuf,
    text: Option<String>,
    addr: String,
    rest: Vec<String>,
}

fn parse_client_args(args: &[String]) -> Result<ClientArgs, String> {
    let mut name = None;
    let mut yes = false;
    let mut port = TCP_PORT;
    let mut out = std::env::current_dir().unwrap_or_else(|_| PathBuf::from("."));
    let mut text = None;
    let mut pos: Vec<String> = Vec::new();
    let mut i = 0;
    while i < args.len() {
        match args[i].as_str() {
            "--name" => name = Some(arg_value(args, &mut i, "--name")),
            "--yes" | "-y" => yes = true,
            "--port" => {
                port = arg_value(args, &mut i, "--port")
                    .parse()
                    .map_err(|_| "--port 不是数字")?
            }
            "--out" => out = PathBuf::from(arg_value(args, &mut i, "--out")),
            "--text" => text = Some(arg_value(args, &mut i, "--text")),
            s if s.starts_with("--") => return Err(format!("多余参数：{s}")),
            s => pos.push(s.to_owned()),
        }
        i += 1;
    }
    if pos.is_empty() {
        return Err("缺少电脑地址".into());
    }
    let addr = pos.remove(0);
    Ok(ClientArgs {
        name,
        yes,
        port,
        out,
        text,
        addr,
        rest: pos,
    })
}

fn client_connect(a: &ClientArgs) -> Result<HubClient, String> {
    let store = Store::load();
    let device_name = a
        .name
        .clone()
        .unwrap_or_else(|| format!("{}（终端）", store.file.device_name));
    let book_path = config_dir().join("peers.json");
    let mut book = PeerBook::load(&book_path);
    let mut on_pair = |server_name: &str, sas: &str, _id: &str| -> bool {
        if a.yes {
            return true;
        }
        println!("首次连接「{server_name}」，确认码：{sas}");
        print!("电脑端应显示同样的确认码。同意配对？[y/N] ");
        let _ = std::io::stdout().flush();
        let mut line = String::new();
        let _ = std::io::stdin().read_line(&mut line);
        matches!(line.trim().to_ascii_lowercase().as_str(), "y" | "yes")
    };
    connect(
        &a.addr,
        a.port,
        &store.identity,
        &device_name,
        &mut book,
        Some(&book_path),
        &mut on_pair,
    )
}

fn cmd_send(args: &[String]) -> Result<(), String> {
    let a = parse_client_args(args)?;
    let client = client_connect(&a)?;
    if client.paired_now {
        println!(
            "配对成功（确认码 {}），已记住「{}」",
            client.sas, client.server_name
        );
    }
    let mut ids: Vec<(u64, String)> = Vec::new();
    if let Some(t) = &a.text {
        let id = client.conn.send_text(t)?;
        ids.push((id, format!("文字（{} 字）", t.chars().count())));
    }
    for f in &a.rest {
        let p = std::fs::canonicalize(f).map_err(|e| format!("找不到 {f}：{e}"))?;
        let name = p
            .file_name()
            .map(|s| s.to_string_lossy().into_owned())
            .unwrap_or_else(|| "file".into());
        let id = client.conn.send_file(&p)?;
        ids.push((id, name));
    }
    // 等对方 ack，确认真的落盘了。
    let deadline = std::time::Instant::now() + Duration::from_secs(300);
    while !ids.is_empty() {
        if std::time::Instant::now() > deadline {
            return Err("等对方确认超时".into());
        }
        match client.conn.recv()? {
            Incoming::Ctrl(v) => {
                if v["t"] == "ack" {
                    let id = v["id"].as_u64().unwrap_or(0);
                    if let Some(pos) = ids.iter().position(|(x, _)| *x == id) {
                        let (_, name) = ids.remove(pos);
                        if v["ok"] == true {
                            let saved = v["saved"].as_str().unwrap_or(&name);
                            println!("已送达：{name}（对方保存为 {saved}）");
                        } else {
                            println!("对方拒收 {name}：{}", v["err"].as_str().unwrap_or("?"));
                        }
                    }
                } else if v["t"] == "text" {
                    println!(
                        "[{}] 发来文字：{}",
                        client.server_name,
                        v["text"].as_str().unwrap_or("")
                    );
                }
            }
            Incoming::Chunk { .. } => {}
        }
    }
    Ok(())
}

fn cmd_ls(args: &[String]) -> Result<(), String> {
    let a = parse_client_args(args)?;
    let client = client_connect(&a)?;
    let vpath = a.rest.first().cloned().unwrap_or_else(|| "/".into());
    let entries = client.fs_list(&vpath)?;
    println!("{vpath}");
    for e in entries {
        let dir = e["dir"] == true;
        let size = e["size"].as_u64().unwrap_or(0);
        let name = e["name"].as_str().unwrap_or("?");
        if dir {
            println!("  {name}/");
        } else {
            println!("  {name}  ({size} 字节)");
        }
    }
    Ok(())
}

fn cmd_get(args: &[String]) -> Result<(), String> {
    let a = parse_client_args(args)?;
    let vpath = a
        .rest
        .first()
        .cloned()
        .ok_or_else(|| "用法：zhong-hub get [--out 目录] <地址> <远端路径>".to_string())?;
    let client = client_connect(&a)?;
    std::fs::create_dir_all(&a.out).map_err(|e| format!("建目录失败：{e}"))?;
    let path = client.fs_get(&vpath, &a.out)?;
    println!("已取回到 {}", path.display());
    Ok(())
}
