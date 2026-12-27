# 手机中转站与局域网传输（FMH1）

> 目标：电脑和手机在同一个 Wi-Fi 下，**直接互传文字和文件、直接看对方文件**；
> 不装服务、不登录账号、不过云端。第一次核对 6 位确认码，之后自动连。
> 传输用混合后量子加密，逐字节无损（SHA-256 校验）。
> 手机优先华为小窗习惯，但所有 Android 8.0+ 都能用。

## 1. 使用方式

### 电脑端（`zhong`）

1. 正常启动 `zhong`。中转站随程序启动，监听 TCP `47655`、UDP 发现 `47654`；
   不需要点「开始」，关掉窗口即停止。
2. 侧栏底部「手机中转站」打开面板：
   - **已配对手机**：名称、在线/离线、`可看电脑文件` 勾选、`取消配对`。
   - **发到手机**：在文件列表选中一个本地文件 → 点「发送选中的…到 手机」；
     或输入一句话 → 「发文字」。手机在线即可发。
   - **最近**：手机发来的文字/文件（含保存路径）与发送结果，保留最近 12 条。
   - **设置**（折叠）：收件目录、手机可看的电脑目录、是否自动同意新手机配对。
3. 手机第一次来连接时，屏幕中央弹出 **6 位确认码**；与手机屏幕上的一致才点同意。
   同意后写入 `hub.json`，以后这台手机直接连接，不再弹窗。

电脑端配置文件：`~/.config/fmnr/hub.json`（Windows：`%APPDATA%\fmnr\hub.json`）。
手机收到的文件默认存到「下载/fmnr」（Linux 为 `~/Downloads/fmnr`），可在面板设置里改。
手机能看到的电脑目录默认是当前用户主目录，只读；改成具体文件夹更稳妥。

### 手机端（Android 8.0+，包名 `dev.fmnr.hub`，名「终」）

APK 在仓库 `android/zhong-hub.apk`（当前 v0.4.0，测试用 debug 签名）。
手机界面是原创「光流 / Flow」文件管理器（从浅色液态玻璃出发，但布局与交互不照抄任何系统；
电脑端仍保持白瓷风格，不用苹果那套交互）。

- **一条命令胶囊**：顶部左边是设备胶囊（本机「手机存储」/ 存储卡 / 全部设备 / 已配对电脑），
  中间直接输入文件名即时搜索，右边是搜索光球；**粘贴 `http(s)` 链接**时，中间条变成「下载链接」意图——
  下方弹下载卡，点击后 `FlowDownloads` 先 Range 探测，支持则 4 连接并行下载，不支持/分段失败回退单线程；
  进度与速度实时显示在底部流转条和流转控制台的下载卡片里，文件落到 `Download/终下载`。
- **连续玻璃文件板**：没有四页签。大玻璃板承载所有文件行，发丝线分隔；点文件夹进入、点文件交给系统打开。
  首次需授予「所有文件访问权限」。搜索在后台线程做，支持所有存储卷，大小写不敏感。
- **长按光环拖拽**：长按文件，屏幕变暗，下方亮起六个目标光点：
  **电脑（松手即传；没连电脑自动进中转站）· 暂存（只进中转站）· 移动 · 转格式 · 分享 · 删除**；
  拖到光点松手即执行，不需要先开悬浮窗。转格式由 `FlowConvert` 完成：图片 → PNG/JPEG/WebP，
  文本 → UTF-8/GBK，结果另存同目录，原文件不动。行尾 `⋯` 仍保留完整菜单（含复制到…、重命名等）。
- **流转条 + 流转控制台**：底部悬浮玻璃条，左显示电脑连接状态，中间显示实时下载/待发状态，
  右边 ✋ 一键开/关后台手势；点条升起流转控制台：连接电脑/电脑文件、正在流转队列、下载卡片（取消/打开/重试）、
  「＋ 文件」批量加入、后台手势与悬浮中转窗开关、免确认实时发送开关；右上「设置」进入取消配对、
  设备名、前后摄像头切换、隐私说明与本机登记。
- **离线也能先放中转站**：未配对、电脑没开或不在同一 Wi-Fi 时，文件照常进入中转站（`待发`），
  连上电脑后发送队列自动续发；本 App 文件管理器拖入/放入的是对原文件的引用（`StageItem.keep=true`），
  不复制缓存，发送后不删原文件。
- **悬浮小窗（华为 SuperHub 风格）**：在控制台开启并授予「显示在其他应用上层」。收起是 68dp 玻璃圆泡
  「终 · 拖入」，点开是 288dp 玻璃小卡片；接收跨应用拖入/分享（`content://`、`EXTRA_STREAM`、`file://`、文字）。
- **打开电脑文件**：控制台点「电脑文件」只读浏览电脑共享目录；配对一次后自动重连，设置里可取消配对。
- **手机手势（前台 / 后台）**：点流转条 ✋ 或控制台开关开启「后台手势」并允许相机，切到相册、桌面、
  其他应用都继续用摄像头认手，屏幕顶部有可拖动玻璃状态条（× 停止）；也可进入前台横屏手势页。
  手机只在本机识别张开手掌（抓起）/握拳（放下），人脸区先逐像素清零、画面不显示不保存；
  只经现有加密连接发 `gesture` 标量事件，让电脑端拖拽当前选中的本地文件。用法见 `docs/GESTURE.md`。
- **设备登记**：手机应用私有目录写 `device.json`（厂商/型号/系统包/Android 版本/SDK/外壳适配键），
  连接后上报电脑端并显示在已配对手机摘要行里，用于外壳适配；不含个人标识。

### 华为/其他安卓兼容说明

华为 SuperHub 没有公开的第三方接入 API，因此这里做的是**通用 Android 等价实现**：
`TYPE_APPLICATION_OVERLAY` 悬浮窗 + 跨应用 `DragEvent/ClipData` 接收 + 系统分享入口。
华为/荣耀和小米、OPPO、vivo 等 Android 8.0+ 设备都可安装；部分 ROM 需要手动允许
「后台运行 / 自启动」以及「显示在其他应用上层」，跨应用拖拽行为取决于 ROM 是否把
拖拽事件投递给悬浮窗——即使拖拽被系统拦截，系统分享面板入口始终可用。
实际真机（华为优先）尚未验证，见第 5 节。

## 2. 传输内容与体验边界

- **文字**：电脑 ↔ 手机双向；手机端收到文字会进中转站并提示，电脑端进「最近」。
- **文件**：电脑选中文件发手机；手机分享/拖入文件发电脑；字节原样传输，
  发送端分块、接收端逐块写 `.fmnr-<id>.part`，结束后核对总长度与 SHA-256，再改名落盘；
  重名自动加 `-2`、`-3`，不会覆盖已有文件。
- **双向互连**：手机端在线即保持一条加密长连接（断开 1.5s 退避重连）；
  电脑端 `HubServer` 常驻监听。手机只要电脑开着且 `zhong` 在跑就能看电脑文件。
- **设置可调/撤销**：配对列表存在各自配置里；电脑端每台手机可单独关「可看电脑文件」、
  取消配对；手机端也可主动取消。改动会让该连接断开并自动重连使新权限生效。
- **新增手机不弹窗**（可选）：电脑端设置「新手机自动同意配对」默认关闭；
  打开后只建议在完全信任的局域网使用。
- **不做**：云中转、跨公网打洞、账号体系、文件版本历史。只做局域网直连。

## 3. FMH1 协议摘要

实现位于 `crates/fmnr-hub/`（Rust，二进制 `zhong-hub`），Android 端 `android/java/dev/fmnr/hub/`
用 BouncyCastle 做了**字节级一致**的 Java 实现，同一协议互通。

### 3.1 发现

- UDP `47654` 收到 `FMH1-DISCOVER` 时回 JSON：
  `{fmnr:"FMH1", version:1, name, device_id, pubkey, tcp_port}`。
- 手机向广播地址、`127.0.0.1` 及本机各网卡广播地址发发现包，超时 1.5s 收集应答。

### 3.2 握手（混合后量子 KEM）

握手帧前有 4 字节大端长度（含 1 字节类型）。常数：`MAGIC=b"FMH1"`、`VERSION=1`、
Ed25519 签名 64 字节、名称上限 64、ML-KEM-768 公钥 1184 / 密文 1088、X25519 公钥 32。

1. **HELLO (1)**：`version u16 | client_random[32] | x25519_pub[32] | mlkem_ek[1184] | ed_pub[32] | name_len u16 | name`
2. **HELLO_ACK (2)**：`server_random[32] | x25519_pub[32] | mlkem_ct[1088] | ed_pub[32] | name_len u16 | name | sig[64]`
   - 服务器共享秘密 = X25519(client, server) ‖ ML-KEM-768 encapsulate(ek) 的共享秘密。
   - `transcript = SHA256("FMH1-transcript" ‖ hello ‖ ack_no_sig ‖ "FMH1-ack")`。
   - 服务器用 Ed25519 身份私钥签 `"FMH1-server-auth" ‖ transcript`。
3. **CLIENT_AUTH (3)**：客户端验签后，用自己的 Ed25519 私钥签 `"FMH1-client-auth" ‖ transcript` 发回。
4. **PAIR_STATE (4)**：服务器告诉客户端 `server_known`（这台设备公钥是否已在已配对列表）。
   - 双方都认识（`server_known && client_known`）→ 客户端发 **CLIENT_READY (8)**，
     服务器回 **PAIR_RESULT(1)**，免确认重连。
   - 否则客户端弹 6 位确认码（`SAS`）询问用户，同意发 **PAIR_ACCEPT (5)**，拒绝发 **PAIR_DECLINE (6)**。
     服务器若信任该设备或开了自动同意则直接同意；否则弹自己的确认码（120 秒超时拒绝），
     同意后用 `add_or_update_paired` 落库并回 **PAIR_RESULT(1)**（拒绝回 0）。
   - 标识设备用 Ed25519 公钥派生的 `device_id`（账号体系不参与）。

密钥派生：`HKDF-SHA256(salt=transcript, ikm=x_ss‖pq_ss)`，
`info` 分别为 `"fmnr-hub v1 c2s"`、`"s2c"`、`"auth"`、`"sas"`；
方向密钥各 32 字节（AES-256-GCM），SAS 取 HKDF 输出 4 字节大端 `% 1_000_000` 格式化为 6 位。

### 3.3 加密帧

握手后双向各用一把 AES-256-GCM 密钥；nonce 为 12 字节：前 4 字节为 0，后 8 字节是本方向
逐帧递增的大端计数器（严格不复用）；AAD 固定 `"FMH1"`。帧格式：

```
u32 BE 密文长度（含 16 字节 GCM tag）
密文
```

明文：`type u8 = 0x01 | JSON 控制消息`；或
`type u8 = 0x02 | file_id u64 BE | seq u32 BE | fin u8 | data（≤128 KiB）`。
文件按 128 KiB 分块；接收端校验块序号连续、总字节与 SHA-256。

### 3.4 控制消息（JSON）

所有控制消息都带 `t` 字段：

- `text`：文字消息（`id`/`text`），接收方处理后回 `ack`（`id`/`ok`）。
- 文件流：`file_begin`（`id`/`name`/`size`/`mime`）→ 数据帧 → `file_done`（`id`/`sha256`）；
  接收方核对后回 `ack`（成功时带 `saved`，失败带 `err`）。电脑 → 手机与手机 → 电脑对称。
- `fs_list` / `fs_get`（带 `req` 与 `path`）：手机看/取电脑文件，仅当该配对记录
  `remote_files=true` 才允许，否则回 `err`；电脑分别回 `fs_list_res` 或用 `req` 号作为文件流 id 发文件。
  路径解析做了规范化与符号链接越界防护（`sanitize_file_name`、`resolve_shared`、`virtual_path`）。
- `gesture`：手机 → 电脑的手势事件，`{t:"gesture", ev:"hover"|"grab"|"move"|"drop"|"hide", x:0..1, y:0..1}`；
  不含画面，不回 `ack` 以保低延迟。服务端校验事件名、收拢 x/y 到 `[0,1]` 后发 `HubEvent::RemoteGesture`；
  `zhong` 中转站面板转成 `fmnr_gesture::GestureEvent` 交给手势 UI（不依赖电脑本机手势开关）；
  手机离线时自动补一个 `hide` 收起点/拖拽。
- `device`：手机 → 电脑的设备登记，`{t:"device", info:{manufacturer, brand, model, device, product,
  hardware, android, sdk, package, display, shell, adapter, app_version}}`；每项截断 80 字符，存 `hub.json`
  的 `paired[].phone`，重复上报只在内容变化时写盘。
- 其他：`ping`/`pong` 保活，连接建立/撤销时的 `err` 提示等。

### 3.5 端口与配置

| 项 | 值 |
|---|---|
| TCP | 47655（可 `--port` 覆盖） |
| UDP 发现 | 47654 |
| 电脑端身份/配置 | `hub.json`：`identity_secret`、`device_name`、`auto_accept_pair`、`recv_dir`、`share_root`、`paired[]`（含可选 `phone` 设备登记） |
| 手机端 | `SharedPreferences` 存身份种子、已配对电脑、设置与中转站列表 |
| 环境变量 | `FMNR_HUB_CONFIG_DIR` 或 `--config` 覆盖配置目录 |

## 4. 代码结构

- `crates/fmnr-hub/`：`crypto.rs`（FMH1 握手/派生/帧加密）、`proto.rs`（SecureConn、
  文件分块收发、路径安全）、`store.rs`（配对与配置）、`server.rs`（监听、发现、事件、连接管理）、
  `client.rs`（CLI 客户端与自测）、`main.rs`（`zhong-hub serve|discover|send|ls|get`）、
  `tests/flow.rs`（7 个单测 + 端到端集成测试）。
- `crates/fmnr-next/src/hub_ui.rs`：`zhong` 里的手机中转站面板与配对确认窗口。
- `android/`：纯 Java 无 Gradle 工程；`build.ps1` 用 Android SDK 的 aapt2/javac/d8/zipalign/apksigner
  直接产出 `zhong-hub.apk`，唯一运行时第三方依赖是 BouncyCastle（ML-KEM/Ed25519/X25519）。
  - `Crypto.java` 握手与帧加密；`HubConn.java` 连接与收发；`HubService.java` 前台服务与队列；
    `HubOverlay.java` 悬浮小窗；`MainActivity.java` 光流主界面（命令胶囊、连续文件板、流转条、
    流转控制台、光环拖拽菜单）/ `RemoteActivity.java` / `ShareActivity.java` 界面；
    `FlowDownloads.java` 链接多线程下载（Range 4 连接、单流回退）；`FlowConvert.java` 图片/文本快转；
    `Glass.java` 光流视觉工具；`HubFiles.java` 收发文件落地与缓存；`FileOpenProvider.java` 只读 ContentProvider；
    `HubDiscovery.java` UDP 发现；`Prefs.java` 设置；`StageItem.java` 中转站条目。
  - `GestureVision.java` / `GestureTracker.java` / `Yuv.java` / `GestureCamera.java` / `GestureActivity.java`：
    手机摄像头手势识别、去抖状态机、YUV 下采样、Camera2 小帧采集与横屏白色手势页；
    `DeviceReg.java`：手机设备登记（厂商/系统包/外壳适配键）。
  - `test/InteropTest.java`：JVM ↔ Rust `zhong-hub` 协议互通测试（配对、文字、文件、看文件、重连）；
    `test/GestureLogicTest.java`：纯 JVM 合成帧测试（只认手不认脸、张开/握拳分类、去抖、YUV 下采样）。

构建：

```sh
cargo build --release -p fmnr-next -p fmnr-hub
# Android（Windows PowerShell 7）：
pwsh android/build.ps1
```

## 5. 已验证与未验证

已验证：

- `fmnr-hub`：`cargo fmt --check`、`clippy -D warnings`、单测 + 集成测试全过；
  release 二进制约 894 KB。
- `zhong`：接入中转站 UI 后 `clippy -D warnings`、40 个单测通过、release 构建通过；
  在 Linux 虚拟显示下实测电脑端面板、配对确认弹窗、同意配对、手机文字/文件落入
  `~/Downloads/fmnr`、免确认重连、权限开关切换与 toast 均正常。
- Java ↔ Rust JVM 互通测试 `ALL_OK`：首次配对 SAS 双端一致、中文与 emoji 文字、
  262,921 字节中文名文件分块与 SHA-256、`fs_list`/`fs_get`、断线重连不弹确认。
- Android APK v0.4.0 编译、d8、zipalign、apksigner 签名通过（1,884,707 字节）；`aapt` 确认声明
  `CAMERA`、`MANAGE_EXTERNAL_STORAGE`、`READ/WRITE_EXTERNAL_STORAGE`、`FOREGROUND_SERVICE_CAMERA`、
  `SYSTEM_ALERT_WINDOW` 等权限，`camera`/`camera.any` 均为非必需特性（无摄像头设备仍可装）。
- `fmnr-hub` 集成测试 `phone_gesture_and_device_info` 通过：`device` 登记写入 `paired[].phone` 并生成摘要，
  `gesture` 只转发标量、越界坐标收拢、未知事件被忽略。
- `GestureLogicTest` 在 Windows JVM 上通过（合成帧测试见 `docs/GESTURE.md`）。

未验证（如实说明）：

- 没有真机/模拟器环境，Android App 的界面（光流文件板、命令胶囊、光环拖拽、流转条与控制台）、
  多线程下载（Range 并行与单流回退）、图片/文本转换、前台服务保活、MediaStore 保存、
  BouncyCastle 在 Android 运行时的表现、悬浮窗跨应用拖拽均只经过编译与协议层 JVM 测试，
  未在华为或其他真机上跑过。安装后若遇到 ROM 限制，优先检查「所有文件访问」、悬浮窗权限、电池优化白名单。
- 手机摄像头手势只经过合成帧 JVM 测试与 APK 编译，未在真机上跑相机采集；不同手机相机朝向、
  横屏坐标映射和肤色光照阈值可能需要在真机上继续微调。
- APK 当前是 debug 签名，正式长期使用前建议换成固定 release 签名。
- 未做跨公网传输；只在同一局域网使用。

## 6. 后续（本轮明确不做）

标签、扩展/插件、MCP、白板、3D 展示等不随本轮加入；先把传输和文件管理主路径保持简单。