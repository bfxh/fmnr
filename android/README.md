# 「终 · 中转站」Android 客户端

纯 Java、无 Gradle 工程，包名 `dev.fmnr.hub`，minSdk 26（Android 8.0），targetSdk 34。
与电脑端 `zhong` / `zhong-hub` 的 FMH1 协议字节级互通；用法和协议见仓库根 `docs/HUB.md`。

## 文件

- `AndroidManifest.xml`、`res/`：界面主题（白瓷底）、图标、前台服务与文件 ContentProvider。
- `java/dev/fmnr/hub/`：
  - `Crypto.java` 混合后量子握手（X25519 + ML-KEM-768 + Ed25519）与 AES-256-GCM 帧；
  - `HubConn.java` 加密连接、文字/文件收发、远端目录请求；
  - `HubService.java` 前台服务：自动重连、发送队列、收件保存、中转站列表与广播；
  - `HubOverlay.java` 可拖动悬浮小窗（`TYPE_APPLICATION_OVERLAY`），接收跨应用拖入和重发；
  - `MainActivity.java` / `RemoteActivity.java` / `ShareActivity.java`：连接、只读浏览电脑文件、系统分享入口；
  - `HubDiscovery.java` UDP 47654 发现；`HubFiles.java` 文件落地与缓存；`Prefs.java` 设置；`StageItem.java` 条目。
- `test/InteropTest.java`：JVM ↔ Rust 协议的互通测试（不依赖 Android 运行时）。
- `libs/`（需自行放入）：`bcprov-jdk18on-1.80.jar` 为 APK 运行时唯一第三方依赖，
  `json-20240303.jar` 只用于 JVM 测试。当前工作区副本的 `zhong-hub.apk` 已构建并签名。

## 构建（Windows PowerShell 7）

需要 JDK 17+、Android SDK（platforms `android-36`，build-tools 35/36，platform-tools），
以及 `libs/` 下的 BouncyCastle jar。脚本自动找 SDK/JDK，用 aapt2 → javac → d8 →
aapt add classes.dex → zipalign → apksigner（debug keystore）产出 `zhong-hub.apk`。

```powershell
pwsh android/build.ps1
```

## 华为/安卓兼容

华为 SuperHub 无公开第三方 API；这里用通用 Android 悬浮窗 + 跨应用拖拽 + 系统分享入口实现同等流程，
所有 Android 8.0+ 可用，华为/荣耀优先适配其悬浮窗与后台限制提示。
部分 ROM 需要在系统设置里允许「显示在其他应用上层」、关闭电池限制；跨应用拖拽是否投递到悬浮窗取决于 ROM，
分享面板入口始终可用。

## 状态

协议层 JVM 互通测试通过；APK 编译与 debug 签名通过；尚未在真机/模拟器上运行界面与悬浮窗。
