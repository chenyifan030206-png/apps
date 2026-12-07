# Phase 0 开源底座调查

2026-12-07 实际以浅克隆取得下表源码。固定提交用于复查。许可证来自该 checkout 的许可证及必要时 README，具体文件和模型仍需按实际使用复核。

| 项目 | 实际 Git 提交 | 许可证与依赖 | 研究用途 |
| --- | --- | --- | --- |
| [CalibRaw](https://github.com/Duecki1/CalibRaw) | `1ceae7f06bb84ad818fc36c9b2c423a9b42ce9f2` | GPL-3.0-or-later。Rust、egui/eframe、winit、wgpu、LibRaw、Rawler、Lensfun、ONNX Runtime | Android 底座候选。维护独立上游 checkout |
| [darktable](https://github.com/darktable-org/darktable) | `2c052b2688142f11a49de8c5a159cde58e443f6f` | GPL-3。C、GTK、OpenCL、RawSpeed、Little CMS | 研究像素管线和色彩处理定义 |
| [darktable 文档](https://darktable-org.github.io/dtdocs/en/) | `9b1682296d728ead01106b6386450277bf8ba1bf` | GPL-3。Hugo 构建站点 | 查阅模块语义、Sidecar 与输出色域 |
| [RawTherapee](https://github.com/RawTherapee/RawTherapee) | `ed85e6628fdc7a7ef305cb8c32c7075f70111abf` | GPL-3。C++、GTKmm、Little CMS 等 | 原始显影、色彩和处理顺序对照 |
| [ART](https://github.com/artraweditor/ART) | `ec05f66d8b4235dc430a255fceef4a6ae92633a0` | GPL-3-or-later。RawTherapee 分支，C++、GTKmm 等 | 局部编辑、遮罩和处理配置对照 |
| [LibRaw](https://github.com/LibRaw/LibRaw) | `b94e53da2e0a0a9ea9f5d0b003f1b72a298520c3` | LGPL-2.1 或 CDDL-1.0。C++。可选原始解码和色彩组件 | 已在独立版用于真实传感器解码 |
| [Little CMS](https://github.com/mm2/Little-CMS) | `5fc56f3e989041e2e6d31cc6110839aa888ada5b` | MIT。C | 后续 ICC profile 转换和校验 |
| [Lensfun](https://github.com/lensfun/lensfun) | `ae7230e47705d2f970df946171b544125c739642` | 库 LGPL-3，工具和数据资产适用各自条款。C++、GLib、XML 数据库 | 镜头匹配和手动修正的候选 |
| [wgpu](https://github.com/gfx-rs/wgpu) | `45dcc65b44627df79c67ccfa1abdc1374d4a7ceb` | MIT 或 Apache-2.0。Rust、Naga、Vulkan 等后端 | 后续 Vulkan/WGSL 及生命周期验证 |
| [MediaPipe samples](https://github.com/google-ai-edge/mediapipe-samples) | `249022c4bdbd3f4dbbf5502462c973f3fa0f85a6` | Apache-2.0。各示例依赖对应 Tasks 运行时 | 评估交互式分割，权重需单查 |
| [LiteRT](https://github.com/google-ai-edge/LiteRT) | `0d9f874124fef0df57d0536b5e6472b5ab504983` | Apache-2.0。运行时和硬件委托 | 候选端侧推理运行时 |
| [HDRNet](https://github.com/google/hdrnet) | `e9a5bf59a232ee7562d02a6cf4dc5cef6191b6c6` | Apache-2.0。TensorFlow、训练数据和模型各自核查 | 后续学习式全局优化研究 |
| [libjpeg-turbo](https://github.com/libjpeg-turbo/libjpeg-turbo) | `7723f50f3f66b9da74376e6d8badb6162464212c` | IJG、Modified BSD、zlib 相关条款。C/CMake | 已用于逐行 JPEG 导出 |

[RAW 样本库](https://raw.pixls.us/) 是文件目录，以样本编号和 SHA-256 锁定，见 [兼容矩阵](RAW_COMPATIBILITY.md)。公开目录带有逐文件许可。

## CalibRaw 源码阅读记录

| 模块 | 源码核对 |
| --- | --- |
| `calibraw-core` | `pipeline/raw_loader.rs` 中专有 RAW 优先 LibRaw，Rawler 作为回退。嵌入缩略图、传感器缩减视图与完整场景线性图像有独立入口。Sidecar schema 和迁移入口见 `sidecar.rs`、`migrations/` |
| `calibraw-gpu` | `device.rs` 负责设备和能力。 `pipeline/gpu/`、`pipeline/export/` 和 `shaders/` 分别提供 GPU 管线、导出分块与 WGSL 核心。Tile 所需的空间上下文及 GPU/CPU 误差需要单独测量 |
| `calibraw-ai` | `Cargo.toml` 与 `src/models/`、`src/runtime/` 指向 ONNX Runtime、BiRefNet、SAM 2.1 和 RAW 降噪。Android ONNX 与 CMake 一起编译。模型代码、权重和下载路径应逐项验收 |
| `calibraw-ui` | Android target 使用 eframe 的 `android-native-activity` 与 wgpu。图片工作流、应用状态和画布输入由既有 UI 处理 |
| `calibraw-ffi` | `android.rs` 及 Android 子模块提供文件库、回调、导出和 Sidecar 等 JNI 路径。可独立验证桥接，但切换 Compose 还需要重新界定 Surface 和 GPU 所有权 |
| `android` | `CalibRawActivity.java` 为 NativeActivity，协调 Rust 生命周期、Surface 帧率和 IME。Gradle 只接受 ARM64，源构建固定 Java 17、Rust 1.95.0、SDK 36、NDK r28c、CMake 3.22.1 与 ONNX Runtime CMake 4.1.2 |

Phase 0 上游 APK 状态及阻塞项见 [测试报告](TEST_REPORT.md)。本研究另行构建了 Compose 试验版本，以验证 Android 端 RAW 输入和原尺寸输出。两个 APK 的运行结果各自记录。

## 其他源码核对

- darktable 的 `src/iop/colorbalancergb.c` 以工作空间为基础构造色域 LUT。RawTherapee 的 `rtengine/rawimagesource.cc` 处理传感器缩放、黑白电平和去马赛克，`rtengine/camconst.json` 提供相机数据。ART 的 `src/engine/` 有局部对比度与引导滤波实现。这些仅作为技术参考。
- Little CMS 的 `src/cmsxform.c` 提供转换和越界检查。Lensfun 的 `libs/lensfun/database.cpp` 与 `modifier.cpp` 分开处理镜头匹配和图像校正。wgpu 的 Vulkan 后端位于 `wgpu-hal/src/vulkan/`，`wgpu/src/api/surface.rs` 区分 Surface 超时与丢失。
- MediaPipe Android 分割示例提供模型下载及验证任务。LiteRT 的 `litert/c/` 提供 C 接口和能力检测。HDRNet 的 `hdrnet/models.py` 结合低分辨率系数预测和双边网格采样。研究 APK 尚未运行这些库的模型或功能。

Linux 环境可用 `scripts/build-calibraw-baseline.sh` 重试固定提交的 Debug 构建。该脚本使用预装的 Linux Android SDK、GNU 构建工具和 JDK，并沿用上游许可声明生成及 16 KB 检查。
