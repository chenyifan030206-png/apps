# 清影 RAW Studio

Android RAW 后期研究工程。研究分支为 `research/android-raw`。正式发行许可证待定。

## 当前 Android 工作流

使用系统文件选择器打开 Sony ARW。相机白平衡作为起点，可调整 EV、对比度、阴影、高光、相对暖冷和色调。编辑支持居中比例裁剪、原图对比、会话内撤销与重做。重开应用后恢复上次文件与参数。导出 JPEG 时重新读取完整传感器数据，选择「原始」裁剪比例即可保留解码后的原始有效尺寸。

## 构建

需要 JDK 17、Gradle 8.11.1、Android SDK 35、NDK 28.2.13676358 和 SDK CMake 3.22.1。用 PowerShell 下载锁定的原生依赖并构建。

```powershell
./scripts/fetch-deps.ps1
gradle :app:assembleDebug :app:assembleDebugAndroidTest
```

设置 `ANDROID_HOME`，或在本地 `local.properties` 指向 Android SDK。如果 Windows CMake 无法解析中文项目路径，可通过 ASCII 路径的目录联接运行 Gradle。APK 输出到 `app/build/outputs/apk/debug/`。可用 `-PrawDependencies=<目录>` 指定同时包含 LibRaw 和 libjpeg-turbo 的 checkout 目录。

## 验收材料

本地交付目录 `artifacts/` 含 Debug APK、真实界面截图、7008 × 4672 样片与测试日志。校验 APK 签名及 16 KB 包内对齐可运行 `./scripts/verify-apk.ps1 -Apk <apk>`。

- [技术调查](docs/RESEARCH.md)
- [架构](docs/ARCHITECTURE.md)
- [色彩管线](docs/COLOR_PIPELINE.md)
- [RAW 兼容矩阵](docs/RAW_COMPATIBILITY.md)
- [性能](docs/PERFORMANCE.md)
- [测试报告](docs/TEST_REPORT.md)
- [第三方许可证](docs/THIRD_PARTY_LICENSES.md)
- [路线图](docs/ROADMAP.md)
