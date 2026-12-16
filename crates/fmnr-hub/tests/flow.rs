//! 端到端：配对 → 文本/文件 → 免确认重连 → 远端列目录/取文件 → 电脑主动发文件 → 撤销与拒绝。

use fmnr_hub::client::{connect, PeerBook};
use fmnr_hub::crypto::Identity;
use fmnr_hub::proto::{Incoming, RxFiles, CHUNK_MAX};
use fmnr_hub::server::{HubEvent, HubServer, ServerOpts};
use fmnr_hub::store::Store;
use std::path::{Path, PathBuf};
use std::sync::mpsc::{Receiver, Sender};
use std::time::{Duration, Instant};

fn wait_event<F: Fn(&HubEvent) -> bool>(rx: &Receiver<HubEvent>, pred: F, secs: u64) -> HubEvent {
    let deadline = Instant::now() + Duration::from_secs(secs);
    loop {
        let left = deadline.saturating_duration_since(Instant::now());
        match rx.recv_timeout(left) {
            Ok(e) => {
                if pred(&e) {
                    return e;
                }
            }
            Err(_) => panic!("等事件超时"),
        }
    }
}

fn start_server(root: &Path, tx: Sender<HubEvent>, auto_accept: bool) -> HubServer {
    let share = root.join("share");
    let recv = root.join("recv");
    std::fs::create_dir_all(share.join("sub")).unwrap();
    std::fs::create_dir_all(&recv).unwrap();
    std::fs::write(share.join("hello.txt"), b"from pc").unwrap();
    let cfg = root.join("cfg/hub.json");
    let mut st = Store::load_at(cfg.clone());
    st.file.device_name = "测试电脑".into();
    st.file.auto_accept_pair = auto_accept;
    st.file.recv_dir = Some(recv.to_string_lossy().into_owned());
    st.file.share_root = Some(share.to_string_lossy().into_owned());
    st.save().unwrap();
    let opts = ServerOpts {
        bind: "127.0.0.1".into(),
        tcp_port: 0,
        discovery_port: 0,
        config_path: Some(cfg),
        enable_discovery: false,
        name_override: None,
        auto_accept_pair: false,
    };
    HubServer::start(opts, tx).unwrap()
}

fn recv_payload_to(
    rx: &Receiver<HubEvent>,
    from: &str,
    expect_name: &str,
    secs: u64,
) -> (PathBuf, u64) {
    match wait_event(
        rx,
        |e| matches!(e, HubEvent::IncomingFile { from: f, name, .. } if f == from && name == expect_name),
        secs,
    ) {
        HubEvent::IncomingFile { path, size, .. } => (path, size),
        _ => unreachable!(),
    }
}

#[test]
fn full_hub_flow() {
    let root = std::env::temp_dir().join(format!("fmnr-hub-flow-{}", std::process::id()));
    let _ = std::fs::remove_dir_all(&root);
    std::fs::create_dir_all(&root).unwrap();
    let (tx, rx) = std::sync::mpsc::channel();
    let server = start_server(&root, tx, true);
    assert!(server.tcp_port > 0);
    let port = server.tcp_port;

    let phone = Identity::generate();
    let phone_id = phone.device_id();
    let book_path = root.join("phone/peers.json");
    let mut book = PeerBook::load(&book_path);
    let mut prompts: Vec<(String, String)> = Vec::new();
    let mut on_pair = |name: &str, sas: &str, _id: &str| {
        prompts.push((name.to_owned(), sas.to_owned()));
        true
    };
    let c1 = connect(
        "127.0.0.1",
        port,
        &phone,
        "华为测试机",
        &mut book,
        Some(&book_path),
        &mut on_pair,
    )
    .unwrap();
    assert!(c1.paired_now);
    assert_eq!(c1.server_name, "测试电脑");
    assert_eq!(prompts.len(), 1);
    assert_eq!(prompts[0].1, c1.sas);
    assert_eq!(c1.sas.len(), 6);
    assert!(c1.sas.chars().all(|c| c.is_ascii_digit()));
    // 电脑侧也存下了这台手机
    wait_event(
        &rx,
        |e| matches!(e, HubEvent::Online { id, .. } if *id == phone_id),
        5,
    );
    {
        let st = server.store();
        let st = st.lock().unwrap();
        let p = st.find_paired(&phone_id).expect("电脑应已记住手机");
        assert_eq!(p.name, "华为测试机");
        assert!(p.remote_files);
    }
    assert!(server.is_online(&phone_id));

    // 文字
    c1.conn.send_text("你好，电脑").unwrap();
    match wait_event(&rx, |e| matches!(e, HubEvent::IncomingText { .. }), 5) {
        HubEvent::IncomingText { from, text } => {
            assert_eq!(from, "华为测试机");
            assert_eq!(text, "你好，电脑");
        }
        _ => unreachable!(),
    }

    // 文件（多块 + 非整块尾巴 + 中文名）
    let payload: Vec<u8> = (0..(CHUNK_MAX * 2 + 777))
        .map(|i| (i * 31 + 17) as u8)
        .collect();
    let src = root.join("src/照片 数据.bin");
    std::fs::create_dir_all(src.parent().unwrap()).unwrap();
    std::fs::write(&src, &payload).unwrap();
    c1.conn.send_file(&src).unwrap();
    let (saved, size) = recv_payload_to(&rx, "华为测试机", "照片 数据.bin", 10);
    assert_eq!(size as usize, payload.len());
    assert_eq!(std::fs::read(&saved).unwrap(), payload);
    assert!(saved.starts_with(root.join("recv")));

    // 空文件也要能传
    let empty = root.join("src/empty.txt");
    std::fs::write(&empty, b"").unwrap();
    c1.conn.send_file(&empty).unwrap();
    let (saved_empty, size_empty) = recv_payload_to(&rx, "华为测试机", "empty.txt", 10);
    assert_eq!(size_empty, 0);
    assert!(saved_empty.exists());

    // 断开重连：不再要求确认
    drop(c1);
    wait_event(
        &rx,
        |e| matches!(e, HubEvent::Offline { id } if *id == phone_id),
        5,
    );
    let mut c2_on_pair =
        |_n: &str, _s: &str, _i: &str| -> bool { panic!("已配对设备不应再弹确认") };
    let c2 = connect(
        "127.0.0.1",
        port,
        &phone,
        "华为测试机",
        &mut book,
        Some(&book_path),
        &mut c2_on_pair,
    )
    .unwrap();
    assert!(!c2.paired_now);
    wait_event(
        &rx,
        |e| matches!(e, HubEvent::Online { id, .. } if *id == phone_id),
        5,
    );
    c2.conn.send_text("第二次").unwrap();
    match wait_event(&rx, |e| matches!(e, HubEvent::IncomingText { .. }), 5) {
        HubEvent::IncomingText { text, .. } => assert_eq!(text, "第二次"),
        _ => unreachable!(),
    }

    // 手机看电脑文件（只读、锁在共享目录）
    let entries = c2.fs_list("/").unwrap();
    let names: Vec<String> = entries
        .iter()
        .map(|e| e["name"].as_str().unwrap_or("").to_owned())
        .collect();
    assert_eq!(names, vec!["sub".to_string(), "hello.txt".to_string()]);
    assert!(c2.fs_list("/../cfg").is_err());
    let out = root.join("phone/downloads");
    let got = c2.fs_get("/hello.txt", &out).unwrap();
    assert_eq!(std::fs::read(&got).unwrap(), b"from pc");
    // 同名再取一次 → -2
    let got2 = c2.fs_get("/hello.txt", &out).unwrap();
    assert_ne!(got, got2);

    // 电脑主动发文字 + 文件给手机
    server.send_text(&phone_id, "回你一句").unwrap();
    let pc_file = root.join("pc-send/大的.bin");
    std::fs::create_dir_all(pc_file.parent().unwrap()).unwrap();
    let payload2: Vec<u8> = (0..(CHUNK_MAX * 3 + 5)).map(|i| (i * 13) as u8).collect();
    std::fs::write(&pc_file, &payload2).unwrap();
    server
        .send_files(&phone_id, std::slice::from_ref(&pc_file))
        .unwrap();

    let mut rx_files = RxFiles::new(root.join("phone/recv-from-pc"));
    let mut got_file: Option<PathBuf> = None;
    let mut got_text: Option<String> = None;
    let deadline = Instant::now() + Duration::from_secs(15);
    while (got_file.is_none() || got_text.is_none()) && Instant::now() < deadline {
        match c2.conn.recv().unwrap() {
            Incoming::Ctrl(v) => match v["t"].as_str().unwrap_or("") {
                "text" => {
                    got_text = Some(v["text"].as_str().unwrap_or("").to_owned());
                    c2.conn
                        .send_ack(v["id"].as_u64().unwrap_or(0), true, None, None)
                        .unwrap();
                }
                "file_begin" => {
                    rx_files
                        .begin(
                            v["id"].as_u64().unwrap(),
                            v["name"].as_str().unwrap(),
                            v["size"].as_u64().unwrap(),
                        )
                        .unwrap();
                }
                "file_done" => {
                    let id = v["id"].as_u64().unwrap();
                    let done = rx_files.done(id, v["sha256"].as_str().unwrap()).unwrap();
                    c2.conn.send_ack(id, true, Some(&done.name), None).unwrap();
                    got_file = Some(done.path);
                }
                _ => {}
            },
            Incoming::Chunk { id, seq, fin, data } => {
                rx_files.chunk(id, seq, fin, &data).unwrap();
            }
        }
    }
    assert_eq!(got_text.as_deref(), Some("回你一句"));
    let got_file = got_file.expect("应收到电脑发来的文件");
    assert_eq!(std::fs::read(got_file).unwrap(), payload2);
    wait_event(&rx, |e| matches!(e, HubEvent::Sent { ok: true, .. }), 5);

    // 撤销配对：电脑忘掉这台手机，同一手机再来会重新走配对（这里自动同意）
    {
        let st = server.store();
        let mut st = st.lock().unwrap();
        assert!(st.revoke(&phone_id));
        assert!(st.find_paired(&phone_id).is_none());
    }
    drop(c2);
    wait_event(&rx, |e| matches!(e, HubEvent::Offline { .. }), 5);
    let mut reprompt = 0;
    let mut on_pair_again = |_n: &str, _s: &str, _i: &str| {
        reprompt += 1;
        true
    };
    let c3 = connect(
        "127.0.0.1",
        port,
        &phone,
        "华为测试机",
        &mut book,
        Some(&book_path),
        &mut on_pair_again,
    )
    .unwrap();
    assert!(c3.paired_now);
    assert_eq!(reprompt, 1);
    drop(c3);
    server.stop();

    // 陌生设备：电脑端手动拒绝 → 手机连不上（无需手机端再弹一次）
    let root2 = root.join("second");
    let (tx2, rx2) = std::sync::mpsc::channel();
    let server2 = start_server(&root2, tx2, false);
    let port2 = server2.tcp_port;
    let responder = std::thread::spawn(move || {
        let deadline = Instant::now() + Duration::from_secs(8);
        while Instant::now() < deadline {
            match rx2.recv_timeout(Duration::from_millis(500)) {
                Ok(HubEvent::PairPrompt { reply, sas, .. }) => {
                    assert_eq!(sas.len(), 6);
                    let _ = reply.send(false);
                    return true;
                }
                Ok(_) => {}
                Err(_) => {}
            }
        }
        false
    });
    let stranger = Identity::generate();
    let mut book2 = PeerBook::default();
    let mut accept_any = |_n: &str, _s: &str, _i: &str| true;
    let res = connect(
        "127.0.0.1",
        port2,
        &stranger,
        "陌生手机",
        &mut book2,
        None,
        &mut accept_any,
    );
    assert!(res.is_err(), "电脑拒绝后连接应失败");
    assert!(responder.join().unwrap(), "电脑端应弹出过配对确认");
    server2.stop();

    let _ = std::fs::remove_dir_all(&root);
}

#[test]
fn phone_gesture_and_device_info() {
    let root = std::env::temp_dir().join(format!("fmnr-hub-gest-{}", std::process::id()));
    let _ = std::fs::remove_dir_all(&root);
    std::fs::create_dir_all(&root).unwrap();
    let (tx, rx) = std::sync::mpsc::channel();
    let server = start_server(&root, tx, true);
    let port = server.tcp_port;

    let phone = Identity::generate();
    let phone_id = phone.device_id();
    let book_path = root.join("phone/peers.json");
    let mut book = PeerBook::load(&book_path);
    let mut on_pair = |_n: &str, _s: &str, _i: &str| true;
    let c1 = connect(
        "127.0.0.1",
        port,
        &phone,
        "华为 Mate",
        &mut book,
        Some(&book_path),
        &mut on_pair,
    )
    .unwrap();
    wait_event(
        &rx,
        |e| matches!(e, HubEvent::Online { id, .. } if *id == phone_id),
        5,
    );

    // 手机登记：厂商、系统包、外壳适配键
    c1.conn
        .send_ctrl(&serde_json::json!({
            "t": "device",
            "info": {
                "manufacturer": "HUAWEI",
                "brand": "HUAWEI",
                "model": "ALN-AL00",
                "android": "12",
                "sdk": 31,
                "package": "HUAWEI ALN-AL00 4.2.0",
                "display": "ALN-AL00 4.2.0.168",
                "adapter": "huawei-android31",
                "evil": "x\n\ny"
            }
        }))
        .unwrap();
    let mut got = None;
    for _ in 0..100 {
        {
            let st = server.store();
            let st = st.lock().unwrap();
            if let Some(p) = st.find_paired(&phone_id) {
                if let Some(info) = &p.phone {
                    got = Some(info.summary());
                    assert_eq!(info.manufacturer, "HUAWEI");
                    assert_eq!(info.sdk, "31");
                    assert_eq!(info.adapter, "huawei-android31");
                }
            }
        }
        if got.is_some() {
            break;
        }
        std::thread::sleep(Duration::from_millis(20));
    }
    let summary = got.expect("手机登记应写入配对记录");
    assert!(summary.contains("HUAWEI ALN-AL00"));
    assert!(summary.contains("Android 12 (SDK 31)"));
    assert!(summary.contains("huawei-android31"));

    // 手机手势：只转发状态与位置标量；越界坐标会被收拢
    c1.conn
        .send_ctrl(&serde_json::json!({"t":"gesture","ev":"grab","x":-1.0,"y":2.5}))
        .unwrap();
    match wait_event(&rx, |e| matches!(e, HubEvent::RemoteGesture { .. }), 5) {
        HubEvent::RemoteGesture { from, ev, x, y } => {
            assert_eq!(from, "华为 Mate");
            assert_eq!(ev, "grab");
            assert_eq!((x, y), (0.0, 1.0));
        }
        _ => unreachable!(),
    }
    c1.conn
        .send_ctrl(&serde_json::json!({"t":"gesture","ev":"explode","x":0.5,"y":0.5}))
        .unwrap();
    c1.conn
        .send_ctrl(&serde_json::json!({"t":"gesture","ev":"drop","x":0.25,"y":0.75}))
        .unwrap();
    match wait_event(
        &rx,
        |e| matches!(e, HubEvent::RemoteGesture { ev, .. } if ev == "drop"),
        5,
    ) {
        HubEvent::RemoteGesture { ev, x, y, .. } => {
            assert_eq!(ev, "drop");
            assert!((x - 0.25).abs() < 1e-6 && (y - 0.75).abs() < 1e-6);
        }
        _ => unreachable!(),
    }
    drop(c1);
    let _ = std::fs::remove_dir_all(&root);
}
