# CaptionLite · 小译字幕

轻量级 Android 实时字幕翻译：**本机离线语音识别 + 免费在线翻译 + 悬浮字幕**。

这是一个独立的第三方实现，用公开 Android API 复刻“看视频时把音频实时翻译成字幕”的体验，不接入 vivo 私有服务。

- GitHub 仓库：<https://github.com/meteor-lux/CaptionLite>
- Releases（APK 下载）：<https://github.com/meteor-lux/CaptionLite/releases>

- 包名：`com.yg.captionlite`
- 版本：0.2.0
- minSdk：24（Android 7.0）
- targetSdk：34
- ABI：`arm64-v8a`
- APK 约 132 MB（内置中、英、日三个 Vosk small 模型）

## 功能

- 声音来源：
  - 麦克风（外放 / 现场说话）；
  - 系统声音内录（Android 10+，`MediaProjection` + `AudioPlaybackCaptureConfiguration`）。
- 识别方向：中文语音 → 英文，English speech → 中文，日本語 → 中文（简体）。
- 识别引擎：Vosk 本机离线模型（中 / 英 / 日），不上传音频。
- 翻译：MyMemory 免费公开接口，无 API Key。
- 字幕：屏幕底部悬浮窗，同时显示原文和译文，做触摸透传。
- 前台服务常驻通知，带「停止」按钮。

## 下载

- 最新 APK：<https://github.com/meteor-lux/CaptionLite/releases>
- v0.2.0：<https://github.com/meteor-lux/CaptionLite/releases/tag/v0.2.0>
- 直接下载 APK：<https://github.com/meteor-lux/CaptionLite/releases/download/v0.2.0/CaptionLite-0.2.0.apk>
- 校验文件：<https://github.com/meteor-lux/CaptionLite/releases/download/v0.2.0/CaptionLite-0.2.0.apk.sha256>

v0.2.0 APK SHA-256：`e6cc55e775d33adeb7e755d0b4845fd249f163c6e37312eef4df6a5ac24119c3`

## 使用

1. 安装 APK（允许未知来源安装）。
2. 打开「小译字幕」→「开启悬浮窗权限」→ 允许“显示在其他应用上层”。
3. 授予录音权限（通知权限可选）。
4. 选择声音来源和翻译方向，点「开始字幕」。
5. 系统声音模式会弹系统录屏授权；允许后开始。
6. 在 App 里点「停止字幕」，或点通知栏的「停止」。

首次启动会把内置模型解压到 `filesDir/vosk-cn`、`filesDir/vosk-en` 或 `filesDir/vosk-ja`，需要几秒。

## 已知限制

- 系统内录需要 Android 10+。DRM、`FLAG_SECURE`、显式关闭捕获的 App/音频，内录结果是静音，切麦克风模式即可。
- Vosk small 模型用于离线轻量识别，口音、专有名词准确率一般。
- 日语译文走 MyMemory 的 zh-TW 结果并在本机用 Android ICU 转简体（Android 10+）；旧系统上可能保留繁体。免费翻译对个别常见短句可能不够自然。
- 翻译依赖 MyMemory 匿名免费额度（约每日千词），需要联网；额度用尽时译文显示“（翻译暂不可用）”，原文仍显示。
- 悬浮字幕位于屏幕底部，不拦截触摸。
- 本 App 处理音频字幕翻译，不含屏幕画面 OCR / 图文翻译。

## 构建

### 工具（Ubuntu 24.04 示例）

```bash
sudo apt-get update
sudo apt-get install -y \
  openjdk-17-jdk-headless aapt apksigner zipalign zip unzip python3
```

### 下载依赖

```bash
./setup.sh
```

会下载（约 230 MB）：

- Android 34 平台 `android.jar`
- R8/D8
- Vosk Android 0.3.47 AAR
- JNA 5.13.0 AAR
- Vosk small 中文、英文、日语模型

`dl/`、`libs/`、`sdk/`、`assets/*.zip` 已被 `.gitignore` 忽略。

### 编译 APK

```bash
./build.sh
```

产物：`CaptionLite-0.2.0.apk`，同时输出 `build/apk.sha256`。

首次构建会生成 `keystore.jks` 用于签名（已忽略，不上传）。公开分发时请换成自己的正式签名。

> Release 里的 APK 使用维护者本地的构建签名。自行构建的 APK 会使用另一把密钥，覆盖安装前需要先卸载旧版。

## 目录

```text
AndroidManifest.xml
build.sh                      编译、打包、对齐、签名
setup.sh                      下载构建依赖
scripts/fetch_deps.py         依赖下载器（支持分片并行）
src/com/yg/captionlite/
  MainActivity.java           权限与启动界面
  CaptionService.java         采集、识别、翻译、悬浮字幕
  Translator.java             MyMemory 免费翻译客户端
res/
  values/strings.xml          App 名称
  drawable/ic_launcher.xml    图标
assets/（构建时生成，不提交）
  model-cn.zip
  model-en.zip
  model-ja.zip
```

## 实现说明

```text
onStartCommand
  → startForeground(mediaProjection 或 microphone 类型)
  → [系统声音] MediaProjectionManager.getMediaProjection()
  → registerCallback() → createVirtualDisplay()
  → worker 线程：
      ensureModel() 解压 assets/model-*.zip 到 filesDir/vosk-*
      new Model(path) / new Recognizer(model, 16000)
      AudioRecord.read()
        - 麦克风：16 kHz
        - 系统声音：优先 48 kHz / 44.1 kHz，再重采样到 16 kHz
      recognizer.acceptWaveForm()
      final text → Translator.translate()
  → WindowManager.addView(TYPE_APPLICATION_OVERLAY) 更新原文/译文
```

关键点：

- 系统内录：`MediaProjection` + `AudioPlaybackCaptureConfiguration` + `AudioRecord`。
- 麦克风：`AudioRecord` + `MediaRecorder.AudioSource.MIC`。
- 悬浮字幕：`TYPE_APPLICATION_OVERLAY` + `FLAG_NOT_FOCUSABLE | FLAG_NOT_TOUCHABLE`。
- 前台服务：Android 14+ 按 `mediaProjection` / `microphone` 类型申请权限。
- ASR：Vosk JNI（`libvosk.so`）+ JNA（`libjnidispatch.so`），纯离线。
- 翻译：`https://api.mymemory.translated.net/get`（GET，无 Key）。
- 最小权限：录音、悬浮窗、前台服务、通知、网络。

## 第三方组件

见 [NOTICE.md](NOTICE.md)。Vosk、JNA 等组件只在构建时下载，不在本仓库中。
