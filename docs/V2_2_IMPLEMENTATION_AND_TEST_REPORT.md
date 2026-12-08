# 清影 V2.2 实施与验收

规格提交为 f72f347，审计基线为 f29348d。开发分支为 development/qingying-v2.2-native-preview，草稿 PR #2。本轮 ADB 只检测到模拟器，物理设备条目标为 DEVICE_REQUIRED。

## 构建与证据

- 保留 Debug，增加与 release 同 R8 及资源压缩配置的独立 benchmark 包。APK 中显示源码 SHA、版本、构建类型和运行 ABI。签名为独立测试密钥。
- Gradle Wrapper 固定 8.11.1 和发行包摘要。arm64 libjpeg-turbo 启用 SIMD，x86_64 保留 NASM 开关。应用及 LibRaw 提供 O2、O3、ThinLTO 开关，同设备像素与速度对照待测。
- 双 ABI APK 的 16 KB ZIP 与 ELF LOAD 对齐已验证。模拟器安装的 V2.1 Debug APK 与上一轮 SHA 一致。基线 APK、样本摘要和包信息保存在本地 artifacts/v2.2/baseline。物理手机的安装版本无法核对。
- 16 KB 模拟器冷启动 Macrobenchmark 遇到 FTRACE_STATUS_PARTIAL_PAGE_READ。4 KB 模拟器无 Profile 编译模式冷启动重复 5 次，首次显示中位数 780.2 ms，范围 758.8–900.9 ms。全套有无 Profile 对照待测。16 KB 模拟器通过启动、进入图库、打开 ARW 和拖曝光生成 1,314 条应用 ART 规则，优化 APK 已检查含编译后的 Profile。参考 [Android Macrobenchmark](https://developer.android.com/topic/performance/benchmarking/macrobenchmark-overview) 和 [Baseline Profiles](https://developer.android.com/topic/performance/baselineprofiles/create-baselineprofile)。

## 预览和导出

```mermaid
flowchart LR
    S[原始文件] --> F[Fit 代理] --> G[GLES 适屏预览] --> V[编辑画布]
    S --> J[JPEG 区域解码] --> T[可见 L0 分块] --> V
    S --> R[RAW 全尺寸开发与 FP32 缓存] --> T
    M[独立蒙版覆盖率] --> V
    S --> E[全尺寸导出]
    W[水印版式] --> E
```

- SourceSession 保存源内容指纹和正向原图尺寸。NativeTileProvider 对普通 sRGB JPEG 解码实际区域，对 RAW 建立经去马赛克的 FP32 磁盘缓存。ViewportTransform 以屏幕物理像素定义 100%，TileScheduler 优先读取可见的 512 像素分块，TileStore 限制内存用量。
- 曲线使用与 CPU 相同的插值节点，HSL、色轮、点色、黑白、LUT 与几何走 GLES。无可见效果的蒙版不会阻止 GLES。活跃蒙版、修复和邻域效果仍走 CPU 兼容路径。图库使用 256 像素目标解码、编辑修订键和 24 MiB 内存缓存。
- 红色覆盖来自独立画布，Auto 局部调参前隐藏，保持到重新选择或显式开启。Always、Off 和原图对比独立于局部效果。覆盖不写入导出。
- 水印增加一级工具入口、照片级启用和配置、批量覆盖选项。工作区分别绘制照片与印记，沿用六套模板和全尺寸导出。Sony ILCE-7CM2 显示为 Sony α7C II。

## 验收状态

| 项目 | 结果 | 状态 |
| --- | --- | --- |
| 原图 ROI | 1600 × 1000 JPEG 和 7008 × 4672 A7C II ARW 与同参数全尺寸 PNG 裁剪比较，P99 通道差均为 0。7008 × 4672 JPEG 实际区域解码的同位置对照 P99 为 1/255。ARW 界面可见 100% 原图。 | PASS（模拟器样本） |
| GLES 与 CPU | 曲线、HSL、色轮、立方 LUT、黑白及组合旋转、翻转、透视样本 P99 通道差为 0。 | PASS（合成样本） |
| 蒙版 | 径向效果、蒙版外像素、旋转和修复回归已测。覆盖模式全手势、横屏及首帧时延仍待验收。 | 部分验收 |
| 六模板全尺寸水印 | 对 7008 × 4672 JPEG 检查每套模板的输出尺寸与源 SHA。A7C II ARW 带框全尺寸另有回归。 | PASS（所测样本） |
| 高清扩展 | 多层金字塔、相邻分块预取、EXIF 旋转 JPEG 的区域坐标路径、seekable FD 快路径、多样本拼缝报告待补。 | 未完成 |
| 实时管线 | GPU 活跃蒙版、修复和邻域阶段、CPU 句柄、图库邻图预取及原生实时路径 A/B/C 待补。 | 未完成 |
| 真机性能 | 真机五次对照、呈现时延、真实设备录像及实际流畅度门槛需要实体 Android 设备。 | DEVICE_REQUIRED |

本地 artifacts/v2.2 保存构建校验、测试日志、像素对照、截图和 APK。生产签名与完整 V2.2 验收尚未交付。

## 软件 GLES 性能观测

下表为同一 4 KB SwiftShader 模拟器、同名样本及聚焦操作脚本的各一次观测。A7C II ARW 走 GLES，JPEG 样本含历史专业编辑并走 CPU 兼容路径。两轮编辑初始状态及宿主负载未完全冻结，数值用于定位，真机验收要求仍为同设备同输入五次对照。

| 样本 | V2.1 应用帧 P95 | V2.2 应用帧 P95 | V2.1 卡顿帧 | V2.2 卡顿帧 |
| --- | ---: | ---: | ---: | ---: |
| A7C II ARW | 53 ms | 65 ms | 24.16% | 35.49% |
| JPEG | 36 ms | 40 ms | 6.65% | 10.23% |

本轮两张照片共记录 59 次面板回调，窗口内未观察到显影、源纹理上传、纹理分配或 Surface 重配。GLES trace 采样使用零超时 fence 轮询。后续绘制回调观察到 fence 信号分别为 ARW 235 次、JPEG 54 次，间隔包含等待下次回调，尚无对应的 SurfaceFlinger present。原始记录、提取 SQL 和 CSV 位于 artifacts/v2.2/perfetto。

16 KB 模拟器的较早 V2.2 验证包完成 614.5 秒、10 轮交替开图、调参及前后台恢复，保持同一进程。采样 PSS 峰值 175.6 MiB，RSS 峰值 281.1 MiB。采样间瞬时峰值、同时导出、GPU 独立内存及真机稳定性待测。

最终 APK 的源码提交为 e6fe16fa08adb97d7369ae150ad25175d6ce5ce5。4 KB 模拟器在较早的 0ec7925 候选上完成 27 项回归。最终候选在 16 KB 模拟器通过分块、GPU 对照、蒙版和水印定向回归，大 JPEG 附加对照在 4 KB 模拟器通过。最终候选的操作录像和截图覆盖启动、100% ARW 平移、调节局部曝光后隐藏覆盖、显式恢复覆盖及进入水印工作区。
