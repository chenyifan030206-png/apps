# 清影 V2.1 诊断与测量

基线为 `7f16a26fe5baf94da44fa477b0e6bf2313aec681`，Android 15 x86_64 4 KB 模拟器，1080 × 2400、60 Hz。现有工程为 Kotlin、Compose、JNI C++、LibRaw 和 GLES。CalibRaw 上游核对至 `1ceae7f06bb84ad818fc36c9b2c423a9b42ce9f2`，实现为 Rust、egui、wgpu，许可证为 GPL-3.0-or-later。本分支沿用清影现有实现。设备列表当前只有模拟器。

构建使用 `:app:assembleDebug -PqingyingProfileable`。该开关生成非 debuggable、可 shell profiling 的 APK，并保留工程的测试签名。基线 SHA-256 为 `1184f0b343bbc80f0b5848fa36ae829254e5adeec1927cc70e445eecad40e39e`。

## 录像与基线

复看用户输入视频的 12 个时间点。样本名为 L2060001.JPG。约 0–1.5 秒阴影行被裁边，约 4–6 秒自动改变图像和参数，约 6.5 秒在长按期间显示修改前，约 7.5–10 秒白位和黑位附近出现裁切，约 11 秒面板上升时照片明显缩小。录像 720 × 1054，436 帧，容器报告的平均帧率约 34.6。该视频用于确认可见现象。

现有 7008 × 4672 的 `QingYing-JPEG.jpg` 用于模拟器替代测试。另使用真实 Sony A7C II 非压缩 ARW。首轮聚焦测量各执行一次，包含曝光、阴影、高光拖动各 2 秒、两次面板移动、两次长按和双击。每次打开后预热 5 秒。原始 Perfetto 轨迹、配置、`gfxinfo` 及 CSV 位于 `artifacts/v2.1/baseline` 和 `artifacts/v2.1/baseline-arw`。JPEG 目录第二段是打开 ARW 后未命中按钮的部分轨迹，完整 ARW 测量在独立目录。

| 基线指标 | JPEG | A7C II ARW |
| --- | ---: | ---: |
| 一次解码 | 266.88 ms | 311.11 ms |
| CPU 预览计算 P50 | 17.73 ms | 15.46 ms |
| CPU 预览计算 P95 | 89.93 ms | 73.86 ms |
| 参数回调 P95 | 0.052 ms | 0.047 ms |
| 持久化调用 P95 | 3.27 ms | 1.25 ms |
| `gfxinfo` 应用帧 P95 | 32 ms | 31 ms |

## 根因与改动依据

- 基线 `app/src/main/java/studio/qingying/raw/PhotoViewport.kt:53` 的 `rememberCpuPreview` 每次拖动切换到 352 或 256 像素源代理，提交后切回完整代理。两份基线分别观察到 282 和 323 次原生计算，整个聚焦窗口各只有一次解码。预览源层级切换解释了拖动与提交之间的细节变化。
- 基线 `app/src/main/cpp/bridge.cpp:302` 的 `renderProfessional` 走 CPU 逐像素计算，再由 `EditorModel.kt:907` 创建显示 Bitmap。基线自动调整写入专业色调参数后，`PhotoViewport.kt:110` 的分支选择 CPU 路径，导致完整预览的尾延迟高于参数回调。
- 基线 `MainActivity.kt:125` 将照片和工具放在同一个受权重约束的行或列内。`PanelHandle` 每个 delta 修改面板宽高，照片的测量约束随之改变。录像与布局代码共同确认这个依赖。GPU Surface 调整次数需用中性照片 GPU 会话单独核对。
- 基线 `EditorModel.kt:885` 在主线程序列化编辑状态并调用 SharedPreferences。基线样本的该调用 P95 明显低于专业渲染。换为提交后异步保存可避免大型蒙版或 LUT 增加主线程负担。

FrameTimeline 采集配置随原始轨迹保存。当前可比数据是应用帧和原生计算的耗时，图像 revision 到 SurfaceFlinger 实际呈现的关联尚待验证。[Perfetto FrameTimeline](https://perfetto.dev/docs/data-sources/frametimeline)

## 渲染阶段差异与已测边界

初轮 V2.1 渲染试验沿用图库中已有复杂编辑，JPEG 和 ARW 均触发 CPU 兼容路径。放大整张 CPU 输出的试验中，原生 P95 分别为 1058 ms 和 965 ms，因此兼容模式单独固定为 1024 像素上限。其空间分辨率在手势期间保持固定。常用白位、黑位、影调分区、压缩、饱和度及自然饱和度使用与现有原生算法对应的 GLES 实现。清空试验 ARW 的复杂处理，再应用智能自然，实际看到 1.32 EV，记录到 SwiftShader GLES，兼容路径提示消失。

同一试验中的相邻面板窗口产生 21 次 JPEG Surface 尺寸回调和 19 次 ARW Surface 尺寸回调。该组追踪作为界面阶段前对照。文件位于 `artifacts/v2.1/render`。本轮的 FrameTimeline SQL 查询未返回可归属到清影的实际帧行。

## 面板隔离后的复测

Sony A7C II ARW 上先应用智能自然，再使用同样的聚焦输入脚本。此次有 31 个面板拖动回调和 31 个相邻显示变换回调。拖动窗口内图像开发、源图上传及 Surface 尺寸回调均为 0。整次会话发生 1 次解码、1 次上传、1 次启动 Surface 尺寸回调。人工验证了竖屏浏览、编辑、单参数、返回列表和横屏。文件位于 `artifacts/v2.1/layout`。

此次 `gfxinfo` 应用帧 P95 为 48 ms，卡顿帧占 19.85%。该 ARW 会话走 GLES，基线 ARW 使用已有复杂调整的 CPU 路径，两次结果只作为各自路径的观察。FrameTimeline 能归属 542 条实际帧行，尚未将滑杆 revision 与实际呈现一一关联。
