# Android 第三方组件与许可证声明

本 Android 应用（包名 `com.novapilot.agent`，应用显示名「星控 Nova」，柯拉松（Corazon）制作）使用了以下开源组件。源码与许可证信息以各组件官方发布为准。

## Vosk Android（`com.alphacephei:vosk-android:0.3.75`）

- 用途：v1.8.3 起作为内置离线中文语音识别引擎（`core/VoskVoiceRecognizer.kt`）的运行时与 JNI 原生库（`libvosk.so`）。
- 许可证：Apache License 2.0。
- 项目主页：<https://github.com/alphacep/vosk-android>
- 随 APK 打包的 ABI：`arm64-v8a`、`armeabi-v7a`。

## Vosk 中文小模型（`vosk-model-small-cn-0.22`）

- 用途：内置离线中文声学/语言模型，压缩包拆为 `android/app/src/main/assets/vosk-model-small-cn-0.22.zip.001~.003` 三个分卷（各 14,632,918 字节，合计 43,898,754 字节，运行时拼接后解压约 68MB），首次使用解压到应用私有目录 `filesDir/vosk-model-small-cn-0.22`。
- 许可证：Apache License 2.0（模型页面：<https://alphacephei.com/vosk/models>）。
- 说明：小模型为轻量离线模型，中文识别准确率有限（尤其长指令与专有名词），不保证与云端语音识别同等效果。

## JNA（`net.java.dev.jna:jna:5.18.1`）

- 用途：Vosk Android 的传递依赖，用于加载 `libvosk.so`；APK 内包含 `libjnidispatch.so`。
- 许可证：Apache License 2.0 / LGPL 2.1（双许可，JNA 项目主页：<https://github.com/java-native-access/jna>）。

## 其他

- Kotlin、AndroidX / Jetpack Compose、Material Components 等依赖遵循各自 Apache License 2.0 许可证。
- 本项目自身代码以仓库根目录 `LICENSE` 为准；作者：柯拉松（Corazon）。