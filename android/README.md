# 「终」Android 客户端 — 光流文件管理器 + 中转站

纯 Java、无 Gradle 工程，包名 `dev.fmnr.hub`，minSdk 26（Android 8.0），targetSdk 34。
与电脑端 `zhong` / `zhong-hub` 的 FMH1 协议字节级互通；用法和协议见仓库根 `docs/HUB.md`。

手机端 v0.4.0 是**「光流 / Flow」界面**：从浅色液态玻璃出发，但不再照抄任何系统文件管理器——
把设备、搜索和下载链接收进同一条命令胶囊，把复杂动作收进拖拽光环与控制台，
让「美观」和「功能路径」是同一个东西；**电脑端仍保持白瓷风格，不采用这套交互**。

## 文件

- `AndroidManifest.xml`、`res/`：界面主题、图标、前台服务与文件 ContentProvider。
- `java/dev/fmnr/hub/`：
  - `Glass.java`：光流视觉工具（雾白光场壁纸、连续玻璃文件板、命令胶囊、流转条、光环光点、电光渐变）；电脑端不使用；
  - `Storage.java`：本机文件管理核心（存储卷枚举、目录列表、广度优先快速搜索、类型识别、
    移动/复制/删除、打开/分享，经 `FileOpenProvider` 的 `local` URI 安全暴露存储根目录内文件）；
  - `FlowDownloads.java`：意图条里粘贴 `http(s)` 链接直接下载；先 Range 探测，服务器支持时拆 4 连接并行拉取，
    不支持或分段失败自动回退单线程；实时进度/速度回调给流转条与控制台，文件存到 `Download/终下载`；
  - `FlowConvert.java`：轻量快转——图片 → PNG / JPEG / WebP（透明图转 JPEG 自动垫白、限制 6400 万像素内控内存），
    文本 → UTF-8 / GBK（严格解码后再转码）；结果另存同目录，原文件不动；
  - `Crypto.java` 混合后量子握手（X25519 + ML-KEM-768 + Ed25519）与 AES-256-GCM 帧；
  - `HubConn.java` 加密连接、文字/文件收发、远端目录请求；
  - `HubService.java` 前台服务：自动重连、发送队列、离线暂存续传、收件保存、中转站列表与广播；
  - `HubOverlay.java` 液态玻璃悬浮小窗（`TYPE_APPLICATION_OVERLAY`）：收起是 68dp「终 · 拖入」圆泡，
    展开是最近条目卡片；接收跨应用拖入/分享，未配对、未连电脑也先放进中转站；
  - `MainActivity.java`：光流主界面。顶部一条命令胶囊（左设备胶囊、中搜索/链接输入、右搜索光球），
    下方连续玻璃文件板；底部悬浮流转条（连接状态、实时下载/待发状态、手势开关），点开是流转控制台
    （连接/电脑文件、正在流转、下载、后台手势与悬浮窗开关、设置）；长按文件拖出六目标光环；
  - `FolderPickerActivity.java`：移动/复制的玻璃文件夹选择页；
  - `RemoteActivity.java` / `ShareActivity.java`：只读浏览电脑文件、系统分享入口；
  - `GestureActivity.java`：前台横屏手势页（默认后置相机、可切前置；只画跟手小圆点，不显示相机画面）；
  - `GestureOverlayService.java`：后台手势前台服务（`foregroundServiceType="camera"`）：开启后切到其他应用仍继续用相机认手，
    顶部显示可拖动玻璃状态条（带 × 停止），只发标量手势事件；
  - `GestureCamera.java`：Camera2 `YUV_420_888` 小帧采集（约 16fps 上限，用完立即清零工作缓冲）；
  - `GestureVision.java` / `GestureTracker.java` / `Yuv.java`：纯 Java 单帧识别（先抹除人脸区域，只认手）、
    去抖状态机（张开→grab、移动→move、握拳→drop、手离开→hide）与 YUV 下采样；
  - `DeviceReg.java`：手机设备登记（厂商/型号/系统包/Android 版本/SDK/外壳适配键），连上电脑后上报并在电脑端显示；
  - `HubDiscovery.java` UDP 47654 发现；`HubFiles.java` 文件落地与缓存；`Prefs.java` 设置；`StageItem.java` 条目（含 `keep` 原文件引用标记）。
- `test/InteropTest.java`：JVM ↔ Rust 协议的互通测试（不依赖 Android 运行时）。
- `test/GestureLogicTest.java`：纯 JVM 合成帧测试（张开/握拳、脸区域清零、镜像、去抖、YUV 下采样）。
- `libs/`（需自行放入）：`bcprov-jdk18on-1.80.jar` 为 APK 运行时唯一第三方依赖，
  `json-20240303.jar` 只用于 JVM 测试。当前工作区副本的 `zhong-hub.apk` 已构建并签名。

## 构建（Windows PowerShell 7）

需要 JDK 17+、Android SDK（platforms，build-tools，platform-tools），以及 `libs/` 下的 BouncyCastle jar。
脚本自动找 SDK/JDK，用 aapt2 → javac → d8 → aapt add classes.dex → zipalign → apksigner（debug keystore）
产出 `zhong-hub.apk`（v0.4.0，versionCode 4）。

```powershell
pwsh android/build.ps1
```

## 光流界面（v0.4.0）怎么用

1. **一条命令胶囊**：打开就是文件列表，没有四页签。左胶囊选设备（手机存储 / 存储卡 / 全部设备 / 已配对电脑）；
   中间输入文件名即时筛选；**粘贴 `http(s)` 链接**，下方立刻出下载卡，点「下载」开始多线程下载，
   进度和速度直接显示在底部流转条，文件落到 `Download/终下载`。
2. **连续文件板**：玻璃大板承载所有行，发丝线分隔，不再一行一张卡片。点文件夹进入、点文件打开；
   行尾 `⋯` 是完整操作菜单。
3. **长按拖出光环**：长按文件，整屏变暗，下方亮起六个光点——
   **电脑（松手即传，离线自动进中转站）· 暂存（只进中转站）· 移动 · 转格式 · 分享 · 删除**；
   拖到光点松手即执行，不再层层点菜单。转格式支持图片 PNG/JPEG/WebP 和文本 UTF-8/GBK；
   不需要先开悬浮窗权限也能用（悬浮窗只用于接收其他 App 拖进来的文件）。
4. **流转条**：底部悬浮玻璃条，左边直接显示电脑连接状态（绿点已连 / 橙点等待 / 灰点未连），
   中间显示当前下载/待发进度，右边 ✋ 一键开/关后台手势；点条展开**流转控制台**。
5. **流转控制台**：连接电脑/电脑文件、正在流转、下载卡片（取消/打开/重试）、「＋ 文件」批量加入、
   后台手势与悬浮中转窗开关、免确认实时发送开关；右上「设置」进入取消配对、设备名、摄像头前后切换、
   隐私说明与本机登记。
6. **离线也能先放中转站**：未配对、电脑没开或不在同一 Wi-Fi 时，拖到「电脑」或「暂存」照常进队列；
   连上电脑后自动续发；本 App 拖入的是对原文件的引用（`StageItem.keep=true`），发送后不删原文件。
7. **悬浮窗与跨应用**：在流转控制台开启「悬浮中转窗」并允许「显示在其他应用上层」，出现「终 · 拖入」圆泡；
   在其他 App 里长按文件拖到圆泡，或从系统分享菜单选「终」，也会进入中转站。
8. **手势**：点流转条 ✋ 或控制台开关开启后台手势（相机权限），切到相册、桌面或其他应用也继续；
   点「前台手势页」进入横屏跟手页。张开手掌抓起，移动手指向目标文件夹，握拳放下（默认复制）。
   相机画面只在本机内存处理，不显示、不保存、不传电脑；只发标量手势事件。

## 华为/安卓兼容

华为 SuperHub 无公开第三方 API；这里用通用 Android 悬浮窗 + 跨应用拖拽 + 系统分享入口实现同等流程，
所有 Android 8.0+ 可用，华为/荣耀优先适配其悬浮窗与后台限制提示。
部分 ROM 需要在系统设置里允许「显示在其他应用上层」、关闭电池限制；跨应用拖拽是否投递到悬浮窗取决于 ROM，
分享面板入口始终可用。App 内光环拖拽不依赖悬浮窗权限。

## 状态

协议层 JVM 互通测试通过；`GestureLogicTest` 合成帧测试通过；APK v0.4.0 编译与 debug 签名通过；
尚未在真机/模拟器上运行界面、多线程下载、图片/文本转换、相机采集、后台手势与悬浮窗拖拽
（不同手机的相机方向/肤色阈值、各家 ROM 的悬浮窗与跨应用拖拽权限需真机再校；下载服务器 Range 兼容性需真实网络再验）。