# 清影 Photo Studio V2.1 验收记录

验收分支为 `development/qingying-v2.1-editor`，基线为 `7f16a26fe5baf94da44fa477b0e6bf2313aec681`。已测试 Android 15 x86_64 的 4 KB 和 16 KB 模拟器。性能追踪使用 4 KB 模拟器、1080 × 2400、60 Hz 和 SwiftShader GLES。未连接可用于 ADB 的物理手机。用户录像已复看。当前使用 `QingYing-JPEG.jpg` 代替录像中的 `L2060001.JPG`，RAW 为真实 Sony A7C II ARW。V2.0 正式规格未取得。

## 验收矩阵

PASS 只表示本行所述范围已获实测证据。耗时与内存待补项没有计为通过。

| 验收项 | 环境、证据与范围 | 状态 |
| --- | --- | --- |
| T01 稳定的源分辨率与 GPU 资源 | 4 KB 模拟器。ARW 智能自动后走 GLES，启动后源图只上传一次。已验证普通曝光、高光、阴影在同一源纹理上更新，专业 CPU 预览上限固定 1024。JPEG 兼容路径的画质像素对照和全规格时延仍待测。 | PASS |
| T01 UI deadline、图像呈现、松手时延 | 软件 GLES 追踪已采集。未获得编辑 revision 与实际 present 的一一关联，也未达到已测应用帧准时率目标。 | FAIL（应用帧）／NOT_RUN（呈现与松手时延） |
| T02 面板升降隔离 | 4 KB 模拟器 ARW。初轮窗口内 31 次面板输入、31 次 viewport 更新，CPU 图像计算、解码、纹理上传、Surface configure 均为 0。终版两张图各做 10 次面板升降，共记录 319 次面板回调，GPU 显影、输出纹理分配和 pipeline 创建也均为 0。竖屏和横屏均实际打开。 | PASS（所测布局路径） |
| T02 物理设备面板时限与误触覆盖 | 缺实机；尚缺触点到 present 的关联，未覆盖手势与滑块交叉的全部组合。 | NOT_RUN |
| T03 历史、切图、后台与最终导出 | 现有编辑/导出自动化通过，日志可见提交边界。快速切图、返回、后台恢复的完整手势序列和每次呈现值对比尚未完成。 | NOT_RUN（整项） |
| T04 长按与双击 | 4 KB 模拟器执行长按和双击并录制操作。16 KB 模拟器连续切换方向 10 次，其后执行 10 次长按及双击，曝光始终为 2.50 EV。EXIF、裁剪和缩放锚点的状态快照对照尚缺。 | PASS（已观察手势）／NOT_RUN（完整序列） |
| T05 六模板、EXIF 与原档 | 4 KB 和 16 KB 模拟器定向测试。六模板输出为独立 PNG，比较预览与导出尺寸，检查预览文字落在底栏。EXIF 旋转 JPEG 导出校正方向和尺寸，验证 JPEG/PNG 保留拍摄信息。关闭水印输出哈希一致。A7C II ARW 水印全像素 JPEG 导出、源图哈希一致。 | PASS |
| T05 SAF 批量导出 | 4 KB 模拟器用 Android 文件夹选择器导出一张 A7C II ARW 和一张 JPEG，得到 7008 × 5060、7008 × 5046 两个文件。完整拍摄信息差异与人工逐张覆盖尚未做自动断言。 | PASS（两图输出）／NOT_RUN（逐字段断言） |
| T05 固定长边与 TIFF EXIF 保留 | 当前提供全像素和按裁剪导出。固定长边、TIFF 保留 EXIF、无 EXIF 与方图的完整组合仍待验证或实现。 | NOT_RUN |
| T06 格式、编辑与库回归 | 4 KB 与 16 KB 模拟器完整 Android Instrumentation 各 23 项通过，覆盖原生格式、五个 A7C II ARW、蒙版、颜色、预设、相册排序和星级筛选等。水印预览修复后的定向用例又在两台各通过 2 项。 | PASS |
| T06 极限生命周期与内存 | 16 KB 模拟器完成 614 秒、10 轮切换照片、调整曝光和前后台恢复，采样时的 PSS 峰值 166.4 MiB。导出并发、GPU 内存和采样间瞬时峰值未测。 | PASS（采样范围）／NOT_RUN（导出及瞬时峰值） |
| T07 布局和触控 | 4 KB 模拟器摄得浏览、常规编辑、单参数、横屏及水印。在 16 KB 模拟器采集了 320/360/393/480 dp × 字体 1.0/1.3/1.5 的截图和界面节点。平板、全控件触控和所有系统 inset 组合仍缺。 | PASS（截图范围）／NOT_RUN（完整矩阵） |
| Lightroom 对照 | 未取得同设备、同输入、同热状态下的 Lightroom 实测。 | NOT_RUN |

## 交付目录

以下路径相对于仓库根目录。本地 `artifacts/v2.1` 含 APK、图片和原始追踪，按原有仓库规则保存在 Git 忽略的产物目录。

- 可安装构建 `artifacts/v2.1/QingYing-Photo-Studio-V2.1-debug.apk`。测试签名 V2、arm64-v8a/x86_64、APK 16 KB ZIP 对齐及全部原生 ELF LOAD 段对齐均验证。SHA-256 存在 `artifacts/v2.1/APK-SHA256.txt`。
- `docs/V2_1_DIAGNOSIS.md` 记录录像定位、源码根因和前后性能对照。`artifacts/v2.1/baseline`、`baseline-arw`、`render`、`layout`、`final`、`final-focused`、`final-focused-jpeg`、`gpu-cache-4k`、`gpu-blit`、`final-blit` 保留 Perfetto、FrameTimeline CSV、脚本输出和应用帧时序。
- `artifacts/v2.1/editor-replay-emulator.mp4` 为模拟器直接录屏。`editor-review.jpg` 和 `watermark-review.jpg` 为截图、预览和实际六模板输出的汇总。单张图和实际批量输出在同一目录。`layout-matrix-review.jpg` 汇总宽度和字体矩阵。
- 完整与定向测试日志 `instrumentation-4k-delivery.txt`、`instrumentation-16k-delivery.txt`、`watermark-instrumentation-4k-final.txt`、`watermark-instrumentation-16k-final.txt`。
- 水印以 Android 系统 sans-serif 排版，内置纯色、文字和原创几何元素。用户可导入自有透明 PNG。相机字段来源于原件 EXIF，无原件字段时省略对应段落。JPEG/PNG EXIF 保留采用拍摄字段白名单，GPS 和序列号不导出。全像素导出沿用原编码管线，输出为 SDR。
