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


## V2.1 聚焦及长序列复测

聚焦复测在同一 4 KB 模拟器、相同 JPEG 和 ARW 上执行原 2 秒脚本。JPEG 保留既有专业调整，进入 CPU 兼容路径。ARW 执行智能自动后使用 GLES。两版均使用 profileable APK。不同路径和不同初始参数影响比较，表中保留实测结果。

| 样本 | 基线应用帧 P50 / P95 / P99 | V2.1 应用帧 P50 / P95 / P99 | 基线 / V2.1 卡顿帧 |
| --- | --- | --- | --- |
| JPEG | 22 / 32 / 36 ms | 25 / 36 / 42 ms | 4.37% / 6.65% |
| A7C II ARW | 22 / 31 / 36 ms | 28 / 40 / 48 ms | 4.57% / 11.38% |

- JPEG 的 CPU 计算记录由 282 次降到 33 次，单次计算 P95 由 89.93 ms 上升至 373.91 ms。V2.1 在固定 1024 像素预览上工作，基线在手势中使用 352/256 像素。原始滑杆 PNG 与 trace 之外，尚缺与屏幕实际呈现的细节对照。
- ARW 聚焦运行只上传一次 2048 × 1365 源图，上载 11.95 ms，之后无 CPU 专业预览计算。GLES 命令提交 P95 为 0.045 ms。此耗时只覆盖发出绘制调用，GPU 执行和实际 present 待关联。
- 两个聚焦运行中均采到 33 次面板 delta。图像解码、源纹理上传、CPU 专业计算、Surface configure 和历史提交在这些窗口内均为 0。该中间版本在绘制时仍执行 GLES 片元着色。下述终版将本步骤从视口变换中拆出。
- 两种样本的另一次长序列执行每类滑杆累计约 10 秒、10 次面板动作及 10 次长按。JPEG 1473 帧、卡顿 49.49%、P95 29 ms；ARW 1439 帧、卡顿 51.70%、P95 32 ms。该次 32 MB Perfetto 环形缓冲覆盖较晚阶段，仍保留 `gfxinfo` 全操作区间。此后聚焦脚本扩至 128 MB，长序列的 GPU 实际呈现和完整原始帧轨迹仍无法据此判定。
- `artifacts/v2.1/final-focused-jpeg`、`final-focused` 为聚焦记录，`final` 为长序列记录。原生函数耗时、应用帧分位数与输入到实际呈现对应不同计量范围。

应用帧准时率尚未达到规格阈值。未完成的渲染验收包括真机时延、五次匹配重复、输入到呈现关联、GPU 完成事件、专业预览响应和 100% 放大区域 tile/mipmap。需在真机上核实软件模拟器结果与 Android GPU 驱动的差异。


## 缓存已显影 GPU 画面

`GpuPreview.kt` 的 `PreviewRenderer.onDrawFrame` 和 `prepare` 将调色与显示分成两个阶段。中性画面和调整后画面使用独立的预分配 framebuffer 与纹理，基于整块 Surface 的最大 Fit 尺寸准备。长按对比选择同一裁剪下的中性缓存。变换只改变 framebuffer 读取位置及最终显示矩形，调整参数才使对应已显影缓存失效。传入的高精度源纹理、原生导出与 ICC 管线沿用原实现。

先测了以第二个着色器取样的试验版本。4 KB 模拟器 ARW 应用帧 P50/P95/P99 为 38/61/69 ms，卡顿 30.91%，35 次面板回调窗口内显影为 0。最终改用 GLES `glBlitFramebuffer`，在相同 2 秒聚焦脚本中为 32/53/65 ms，卡顿 24.16%。该结果优于第二个着色器试验，但高于同设备此前直接调色路径的 28/40/48 ms 和 11.38%。最终版本需要真机确认两种路径的表现差异。

终版聚焦窗口中，33 次面板回调没有触发显影、源纹理上传、输出纹理分配、pipeline 创建、CPU 计算或 Surface 配置。整次会话创建一个 pipeline、分配两张输出纹理、上传一次高精度源图。GPU 调色命令提交 P95 2.23 ms，缓存到显示的命令提交 P95 0.068 ms。GPU 执行完成与实际呈现尚未与 revision 关联。原始文件位于 `artifacts/v2.1/gpu-cache-4k` 和 `artifacts/v2.1/gpu-blit`。


## 最终缓存版本长序列与内存

128 MB 环形缓冲捕获最终版本的 JPEG 和 A7C II ARW 长序列。JPEG 专业编辑走 CPU 兼容路径，应用帧 P50/P95/P99 为 27/44/61 ms，卡顿帧占 50.03%。ARW 走 GLES，分位数为 27/44/57 ms，卡顿帧占 51.85%。两组分别记录 155、164 次面板增量，面板区间内 GPU 显影、CPU 计算、解码、源纹理上传、纹理分配和 Surface 重配均为 0。原始追踪和 CSV 在 `artifacts/v2.1/final-blit`。测试各执行一次，FrameTimeline 未能建立到实际呈现的逐帧关联。

16 KB 模拟器的 profileable 构建交替打开、调整并前后台切换 JPEG 与真实 A7C II ARW，共采样 614.2 秒。同一进程连续完成 10 轮，已打开照片后的采样 PSS 为 133.8–166.4 MiB，RSS 峰值为 275.5 MiB，最后一次 PSS 为 138.4 MiB。样本包含每轮返回图库后的进程内存，未涵盖导出峰值、GPU 独立内存或采样间瞬时峰值。原始数据在 `artifacts/v2.1/soak-final`。
