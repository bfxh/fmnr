# fmnr-next / zhong

「终」的精简内核。三栏、白瓷底色、文件夹优先；搜索和 OCR 都让路给前台；
Windows 端可以直接 ssh 连远程 Linux 看文件，不需要在 Linux 上再装一个文件管理器。
预览自带编码兜底（GBK/UTF-16 自动读对、一键另存 UTF-8）和图片快转（转 PNG / 转 JPEG）。
手机中转站：同一 Wi-Fi 下 Android 手机与电脑免云直连，后量子混合加密、无损传文件/文字，
配对一次后自动重连，手机可只读看电脑文件；协议与用法见 [`docs/HUB.md`](../../docs/HUB.md)。

摄像头手势：张开手掌抓起当前选中的文件、握拳放到文件夹（默认复制）；只认手不认脸，
人脸区域在识别前逐像素抹除，不显示/保存/联网；没有摄像头自动停用，不影响鼠标。
说明与隐私细节见 [`docs/GESTURE.md`](../../docs/GESTURE.md)。启动时登记应用与电脑信息到
`device.json`（系统包、厂商、外壳适配键），「关于」里能看。

完整取舍见 [`docs/V2.md`](../../docs/V2.md)。

## 跑

```sh
cargo run -p fmnr-next -- ~/某个目录
```

二进制名是 `zhong`。它和旧 `fmnr-ui` 并存，不改旧入口。

## 快捷键

`Ctrl+T/W` 页签 · `Ctrl+F` 搜索 · `F2` 重命名 · `Delete` 删除 · `Ctrl+Shift+N` 新建 ·
`F5` 刷新 · `Backspace` 上一级 · `Esc` 清搜索 · `Enter` 打开。

只有一个页签时页签栏隐藏，`Ctrl+T` 之后才出现。

## 搜索与预览里的顺手工具

- 搜索：当前文件夹里的名字**输入即筛**（零等待）；全局索引 70ms 去抖后在后台补上并替换列表，
  OCR 命中最后合并。没有空白等待页，状态栏只在全盘那一步进行中时淡灰提示。
- 文本预览自动识别 UTF-8 / UTF-16 / GB18030（GBK）；非 UTF-8 时出现「另存为 UTF-8」，
  生成同目录 `名字.utf8.ext` 副本，原文件不动（上限 64 MB）。
- 图片预览在尺寸旁给「转 PNG / 转 JPEG」（源已是该格式就不显示）：后台线程转换，
  写同目录副本、重名 `-2`，先写 `.tmp` 再 rename；JPEG 质量 88、透明按白底合成，
  PNG 用 Fast/Sub 快压；上限 80 MB。远程页签不显示转换按钮。
- 目录预览右上角是「进入」，点了直接在当前页进去；二进制或读失败时正文给「用系统程序打开」。

## 远程 Linux（直连）

侧栏「远程」分组 →「＋ 连接 Linux…」填主机、用户、端口、目录（目录留空 = 主目录）。

- 走系统自带的 `ssh`：Windows 10+ 的 OpenSSH 客户端、Linux、macOS 都不用另装东西。
- 前提：这台机器已配好 SSH 密钥免密登录，并在终端 `ssh` 过一次接受主机指纹
  （`BatchMode=yes`，不会弹密码框）。
- 远程页签目前**只读**：浏览、返回/前进/面包屑、筛选当前目录、预览文本/图片、
  「打开」时取回到 `cache/fmnr/remote/` 后交给系统默认程序（单个文件上限 256 MB）。
  删除、重命名、复制粘贴、新建在远程页签不出现；OCR 与 Git 也不跑远程。
- 搜索框在远程页签只筛当前目录的名字，不触发本地索引与 OCR。
- 主机存在 `config.json` 的 `remote.hosts`；点同一主机一次 = 重连并回到入口目录。

## 手机中转站

侧栏底部「手机中转站」。程序启动即监听 TCP 47655 / UDP 发现 47654，不需要单独开服务。

- 手机安装 `android/zhong-hub.apk`（「终」，Android 8.0+；手机端是 iOS 26 液态玻璃文件管理器 + 中转站，华为小窗风格为通用悬浮窗实现）。
- 首次连接电脑端弹 6 位确认码，与手机一致点同意；之后自动连接不再确认。
- 选中本地文件点「发送选中的…到 手机」，或输入文字发送；手机发来的内容进入「最近」，
  文件默认存到 `下载/fmnr`。手机端「打开电脑文件」可只读浏览共享目录并取回打开。
- 手机端打开即「设备 + 搜索」文件管理器；长按照片/视频/任意文件可拖进玻璃悬浮小窗，离线也能先放中转站，连上自动续传；设置里有「立刻发电脑」与「悬浮窗」开关。
- 电脑端面板可对每台手机开关「可看电脑文件」、取消配对；设置里可改收件目录、共享目录、
  自动同意新手机（默认关）。修改会让在线手机自动重连生效。
- 传输是混合后量子握手（X25519 + ML-KEM-768 + Ed25519 身份签名 + AES-256-GCM 帧），
  文件分块并做 SHA-256 校验，字节无损。协议细节见 [`docs/HUB.md`](../../docs/HUB.md)。

中转站数据独立于 `config.json`：`~/.config/fmnr/hub.json`（Windows `%APPDATA%\fmnr\hub.json`）。

## 摄像头手势

设置 → 手势 里开关、调灵敏度（0.6–1.4）、选放下后「复制（默认）」或「移动」。

- 先在列表选中一个文件 → 张开手掌出现朱砂指针 → 指向文件夹（高亮描边）→ 握拳放下。
- 手离开画面/松开后指针与提示条立即消失；没放到文件夹上就取消，不会删文件。
- 不显示摄像头画面、不存任何帧、不联网；人脸区域在找手之前先清零，只提取手的轮廓与位置。
- 无摄像头/设备不可用：自动停用并在设置里写明，鼠标键盘照常工作。
- 电脑没摄像头时用手机：Android 主页「手机手势」，手机本地认手（人脸区域先清零、画面不显示不保存），
  通过已配对的中转站加密连接只发位置/状态标量，电脑端拖拽当前选中的本地文件；不要求打开电脑本机手势开关。
- 手机连上后上报厂商/系统包/外壳适配信息，显示在「手机中转站」的已配对手机行下（不含个人标识）。
- 详见 [`docs/GESTURE.md`](../../docs/GESTURE.md)。

## 配置

`~/.config/fmnr/config.json`（Windows 在 `%APPDATA%\fmnr\config.json`），首次保存设置时生成。

```json
{
  "version": 1,
  "preview_open": true,
  "index": {
    "enabled": true,
    "roots": ["/home/you/Documents"],
    "max_entries": 300000
  },
  "ocr": {
    "enabled": true,
    "langs": "chi_sim+eng",
    "max_file_mb": 20,
    "max_docs": 20000,
    "idle_ms": 900
  },
  "trash": {
    "default_rule": { "mode": "recycle", "auto_empty_percent": null, "min_age_days": 7 },
    "volumes": {}
  },
  "remote": {
    "hosts": [
      { "name": "开发机", "host": "192.168.1.20", "user": "me", "port": 22, "path": "" }
    ]
  },
  "gesture": { "enabled": false, "sensitivity": 1.0, "copy": true }
}
```

- 不配 `index.roots` 就只搜当前文件夹，不会偷偷扫整个主目录。
- OCR：Windows 用系统 OCR；Linux/macOS 需要 `tesseract` 和对应语言包。
- 回收站按卷规则；`auto_empty_percent` 为 `null` 时不自动清。
- `remote.hosts[].path` 留空就落到登录用户的主目录；`FMNR_SSH` 环境变量可替换 ssh 可执行文件（联调用）。

## 验证

```sh
cargo fmt --all --check
cargo clippy -p fmnr-next -p fmnr-gesture -p fmnr-hub --all-targets -- -D warnings
cargo test -p fmnr-next
cargo test -p fmnr-gesture
cargo test -p fmnr-hub
cargo check -p fmnr-gesture --target x86_64-pc-windows-gnu
cargo check -p fmnr-next --target x86_64-pc-windows-gnu --all-targets
```