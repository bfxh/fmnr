# 「终」Android 客户端 — 手机文件管理器 + 中转站

纯 Java、无 Gradle 工程，包名 `dev.fmnr.hub`，minSdk 26（Android 8.0），targetSdk 34。
与电脑端 `zhong` / `zhong-hub` 的 FMH1 协议字节级互通；用法和协议见仓库根 `docs/HUB.md`。
手机界面照 iOS 26 液态玻璃风格（浅色渐变壁纸 + 半透明白玻璃面板/胶囊/悬浮底栏），
**电脑端不采用这套风格**。

## 文件

- `AndroidManifest.xml`、`res/`：界面主题、图标、前台服务与文件 ContentProvider。
- `java/dev/fmnr/hub/`：
  - `Glass.java`：手机端液态玻璃视觉工具（壁纸、玻璃卡片/胶囊/底栏、点击水波）；电脑端不使用；
  - `Storage.java`：本机文件管理核心（存储卷枚举、目录列表、广度优先快速搜索、类型识别、
    移动/复制/删除、打开/分享，经 `FileOpenProvider` 的 `local` URI 安全暴露存储根目录内文件）；
  - `Crypto.java` 混合后量子握手（X25519 + ML-KEM-768 + Ed25519）与 AES-256-GCM 帧；
  - `HubConn.java` 加密连接、文字/文件收发、远端目录请求；
  - `HubService.java` 前台服务：自动重连、发送队列、离线暂存续传、收件保存、中转站列表与广播；
  - `HubOverlay.java` 液态玻璃悬浮小窗（`TYPE_APPLICATION_OVERLAY`）：收起是 68dp「终 · 拖入」圆泡，
    展开是最近条目卡片；接收跨应用拖入/分享，未配对、未连电脑也先放进中转站；
  - `MainActivity.java`：iOS 26 风格主界面。打开直接是「设备选择 + 搜索框」，下方浏览文件；
    长按文件可直接拖到悬浮小窗（悬浮窗未开启时弹操作菜单），行尾 `⋯` 打开菜单：
    放入中转站 / 分享 / 移动到… / 复制到… / 重命名 / 删除；底部玻璃导航：文件 / 中转 / 手势 / 设置；
  - `FolderPickerActivity.java`：移动/复制的玻璃文件夹选择页；
  - `RemoteActivity.java` / `ShareActivity.java`：只读浏览电脑文件、系统分享入口；
  - `GestureActivity.java`：前台横屏手势页（默认后置相机、可切前置；只画跟手小圆点，不显示相机画面）；
  - `GestureOverlayService.java`：后台手势前台服务（`foregroundServiceType="camera"`）：
    开启后切到其他应用仍继续用相机认手，顶部显示可拖动玻璃状态条（带 × 停止），只发标量手势事件；
  - `GestureCamera.java`：Camera2 `YUV_420_888` 小帧采集（约 16fps 上限，用完立即清零工作缓冲）；
  - `GestureVision.java` / `GestureTracker.java` / `Yuv.java`：纯 Java 单帧识别（先抹除人脸区域，只认手）、
    去抖状态机（张开→grab、移动→move、握拳→drop、手离开→hide）与 YUV 下采样；
  - `DeviceReg.java`：手机设备登记（厂商/型号/系统包/Android 版本/SDK/外壳适配键），连上电脑后会上报并在电脑端显示；
  - `HubDiscovery.java` UDP 47654 发现；`HubFiles.java` 文件落地与缓存；`Prefs.java` 设置；`StageItem.java` 条目（含 `keep` 原文件引用标记）。
- `test/InteropTest.java`：JVM ↔ Rust 协议的互通测试（不依赖 Android 运行时）。
- `test/GestureLogicTest.java`：纯 JVM 合成帧测试（张开/握拳、脸区域清零、镜像、去抖、YUV 下采样）。
- `libs/`（需自行放入）：`bcprov-jdk18on-1.80.jar` 为 APK 运行时唯一第三方依赖，
  `json-20240303.jar` 只用于 JVM 测试。当前工作区副本的 `zhong-hub.apk` 已构建并签名。

## 构建（Windows PowerShell 7）

需要 JDK 17+、Android SDK（platforms `android-36`，build-tools 35/36，platform-tools），
以及 `libs/` 下的 BouncyCastle jar。脚本自动找 SDK/JDK，用 aapt2 → javac → d8 →
aapt add classes.dex → zipalign → apksigner（debug keystore）产出 `zhong-hub.apk`。

```powershell
pwsh android/build.ps1
```

## 手机文件管理器 + 中转站用法

1. 打开「终」：顶部左边是设备选择（手机存储 / 存储卡 / 全部设备 / 已配对电脑），右边是搜索框；
   第一次需要允许「所有文件访问权限」，之后启动即完整文件列表。
2. 点文件夹进入，点文件用系统默认应用打开；行尾 `⋯` 或长按（悬浮窗未开时）打开操作菜单：
   放入中转站、分享、移动到…、复制到…、重命名、删除。所有照片、视频、文档、APK 等类型通用。
3. 文件页顶部点「开启」授予「显示在其他应用上层」，悬浮小窗「终 · 拖入」出现：
   - 在本 App 里长按照片/视频/文件，直接拖到小窗上松手 → 放入中转站；
   - 在其他 App 里长按文件拖到小窗，或从分享菜单选「终」→ 放入中转站；
   - 电脑没开、甚至还没配对也能先放进中转站；连上电脑后自动发送（设置里可关闭「立刻发电脑」只暂存）。
4. 底部「中转」查看队列：离线时显示「离线暂存 · 连上电脑自动发」，点条目可重发/重试；
   点「＋ 文件」可从系统文件选择器批量加入。长按条目拖到悬浮小窗可重发。
5. 底部「设置」：连接电脑/重新连接、打开电脑文件、取消配对、立刻发送开关、悬浮窗开关、设备名、本机登记信息。

## 华为/安卓兼容

华为 SuperHub 无公开第三方 API；这里用通用 Android 悬浮窗 + 跨应用拖拽 + 系统分享入口实现同等流程，
所有 Android 8.0+ 可用，华为/荣耀优先适配其悬浮窗与后台限制提示。
部分 ROM 需要在系统设置里允许「显示在其他应用上层」、关闭电池限制；跨应用拖拽是否投递到悬浮窗取决于 ROM，
分享面板入口始终可用。

## 手机手势用法（前台 / 后台）

1. 手机与电脑同一 Wi-Fi，在底部「中转」或「设置」点「连接电脑」并配对（之后自动连）。
2. 电脑 `zhong` 里选中一个本地文件。
3. 底部「手势」：
   - 开启「后台手势」并允许相机权限，之后切到相册、桌面或其他任何应用都继续用摄像头认手，
     顶部出现玻璃状态条（可拖动，点 × 停止）；
   - 或打开「前台手势页」，横屏显示跟手小圆点，适合先把手机横放好；
   - 默认后置相机，可一键切前置。
4. 张开手掌抓起，移动手指向目标文件夹，握拳放下（默认复制），手离开后电脑端指针自动消失。

相机画面只在本机内存里处理，不显示、不保存、不传电脑；只在找手之前先把脸形区域清零。
手势事件走已有 FMH1 加密连接（只发几个标量），不需要电脑有摄像头。

## 状态

协议层 JVM 互通测试通过；`GestureLogicTest` 合成帧测试通过；APK v0.3.0 编译与 debug 签名通过；
尚未在真机/模拟器上运行界面、相机采集、后台手势与悬浮窗拖拽（不同手机的相机方向/肤色阈值、
各家 ROM 的悬浮窗与跨应用拖拽权限需真机再校）。
