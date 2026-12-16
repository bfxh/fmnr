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
  - `GestureActivity.java`：横屏白瓷「手机手势」页（默认后置相机、可切前置；只画跟手小圆点，不显示相机画面）；
  - `GestureCamera.java`：Camera2 `YUV_420_888` 小帧采集（约 16fps 上限，用完立即清零工作缓冲）；
  - `GestureVision.java` / `GestureTracker.java` / `Yuv.java`：纯 Java 单帧识别（先抹除人脸区域，只认手）、
    去抖状态机（张开→grab、移动→move、握拳→drop、手离开→hide）与 YUV 下采样；
  - `DeviceReg.java`：手机设备登记（厂商/型号/系统包/Android 版本/SDK/外壳适配键），连上电脑后会上报并在电脑端显示；
  - `HubDiscovery.java` UDP 47654 发现；`HubFiles.java` 文件落地与缓存；`Prefs.java` 设置；`StageItem.java` 条目。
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

## 华为/安卓兼容

华为 SuperHub 无公开第三方 API；这里用通用 Android 悬浮窗 + 跨应用拖拽 + 系统分享入口实现同等流程，
所有 Android 8.0+ 可用，华为/荣耀优先适配其悬浮窗与后台限制提示。
部分 ROM 需要在系统设置里允许「显示在其他应用上层」、关闭电池限制；跨应用拖拽是否投递到悬浮窗取决于 ROM，
分享面板入口始终可用。

## 手机手势用法

1. 手机与电脑同一 Wi-Fi，App 点「连接电脑」并配对（之后自动连）。
2. 电脑 `zhong` 里选中一个本地文件。
3. 手机主页点「手机手势」，允许相机权限；横放手机让摄像头看到手和电脑屏幕（默认后置，可切前置）。
4. 张开手掌抓起，移动手指向目标文件夹，握拳放下（默认复制），手离开后电脑端指针自动消失。

相机画面只在本机内存里处理，不显示、不保存、不传电脑；只在找手之前先把脸形区域清零。
手势事件走已有 FMH1 加密连接（只发几个标量），不需要电脑有摄像头。

## 状态

协议层 JVM 互通测试通过；`GestureLogicTest` 合成帧测试通过；APK v0.2.0 编译与 debug 签名通过；
尚未在真机/模拟器上运行界面、相机采集与悬浮窗（不同手机的相机方向/肤色阈值需真机再校）。
