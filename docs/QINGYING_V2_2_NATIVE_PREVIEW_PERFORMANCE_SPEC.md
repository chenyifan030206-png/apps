# 清影 V2.2：高清预览、实时性能与蒙版/水印整改执行规格
审计基线：f29348d92f753b89b6f442f464c3e7e06383c619（development/qingying-v2.1-editor）。
本文件由产品/技术规划方制定，Codex负责实施，不重选技术栈，不改主分支。现有工程为 Kotlin/Compose + GLES3 + JNI/C++ + LibRaw。V2.1 规格仍适用，冲突处以本文件为准。

## 0. 已确认的代码证据
- EditorModel.kt:405–476 open() 复制源文件后生成长边 1400/2048 的 proxy；PhotoFile.kt withBitmap() setTargetSize；bridge.cpp RawFrame(proxy=true) half_size=1，make_proxy 再限 2048。导出则 RawFrame(false)/完整 Bitmap，故放大模糊不等于导出模糊。
- PhotoViewport.kt:53–95 CPU兼容预览长边1024；accepts允许交互旧参数在 crop/geometry/overlay 相等时显示，不能保证单调 revision；不要把所有历史输入排队。
- GpuPreview.kt:24–26 任意 masks、LUT、曲线、HSL、色轮、几何等会让整张图回退 CPU；onDrawFrame 仅从现有 proxy 生成屏幕级或2倍缓存，blit 放大，不能恢复细节；跨缩放阈值重新分配两张 FBO。
- bridge.cpp renderProfessional 每次复制 RGB/alpha/参数到 C++、构造 OutputImage、串行逐像素生成 IntArray，EditorModel.renderPreview 另建 Bitmap；LocalEdits.rendererPacket 包含整个蒙版数据，AI mask 不应每次滑动重新传输。
- LibraryScreen.kt:196–206 produceState 键仅 URI 和 edited 布尔值；EditorModel.thumbnail/readTransient/stagePhoto 缓存未命中会复制原档、解码1400、缩420再235、CPU修图并PNG编码。已有 LazyVerticalGrid 和磁盘缓存保留。
- LocalPanels.kt:52 显式控制 overlayMask；局部参数滑块 edit/finishEdit 未隐藏覆盖；PhotoViewport.kt:133 把 overlay index 送入渲染，local_edits.hpp 直接把红色混入预览结果。分离 mask coverage 与 UI overlay。
- Watermark.kt 已有 SonyWhite/SonyDark/SonySignature/LeicaWhite/LeicaBlack/Gallery，WatermarkWorkspace.kt 已有配置与预览，MainActivity.kt:141–145 更多菜单“水印预览”、导出对话框“添加水印”。EditorModel.open 每次把 enabled 置 false；水印状态及每图配置需确认产品行为；不要重复实现水印引擎。
- app/build.gradle 版本2.1.0-preview，SDK35/NDK28.2，Compose，双ABI，profileable Debug 开关；CMakeLists.txt -O2、libjpeg-turbo WITH_SIMD=OFF。普通JPEG预览使用Android ImageDecoder，不应把SIMD当作全部问题的解决办法。
- docs/V2_1_DIAGNOSIS.md：软件GLES模拟器最终长序列JPEG/ARW卡顿50.03%/51.85%，P95均44ms；聚焦ARW直接渲染P95 40ms、二次shader缓存61ms、blit53ms；非严格同状态对照，不能外推真机。原报告未完成100% tile和实际呈现时延验收。

## 1. 构建与基线（先做，不重写 UI）
保留 Debug；新增非debuggable、profileable benchmark buildType（同 release 优化，独立测试签名），正式 release 配 R8/资源压缩、keep JNI/模型规则，单独验证 arm64 和 x86_64、16KB ELF及ZIP对齐。补 Gradle Wrapper 8.11.1、锁定依赖与APK内 build SHA、版本号、ABI、构建类型；无正式签名不要声称生产发布。编译速度和运行速度分开报告。启用 arm64 libjpeg-turbo SIMD，x86_64 验证 NASM/兼容性；O2/O3/ThinLTO A/B，不用 fast-math；编解码质量、像素一致性与许可证检查。建立 Macrobenchmark FrameTimingMetric、Baseline Profile（启动/图库/打开/缩放/拖参），与无profile同配置对照。
冻结 baseline APK、源图、Edits JSON、设备/刷新率/温度/GPU driver/分辨率。保留已有 Perfetto 脚本，添加 qy.request/session/revision/input_ts、decode、tile、upload bytes、mask build、CPU compute、GL submit、GPU completion、present、GC、queue depth、cache hit、recompose。FrameTimeline 按 Compose 层和 GLSurfaceView 层区分；GPU timer query 扩展可用才用，fence 异步轮询，禁止逐帧 glFinish；若不能关联 present，明确 NOT_RUN，不能用 GL submit 当显示时延。

## 2. P0：高清原图与分块系统
新增 SourceSession (sourceFingerprint, sessionId, originalWidth/Height, orientation, workingColorSpace, decoderHandle)；保留 Proxy 仅用于 Fit、分析。记录真实尺寸（RAW 活动区、方向与导出一致），不以 proxy 尺寸冒充原图。NativeTileProvider / TileStore / TileScheduler / ViewportTransform 单独模块。
JPEG等：有 seekable 本地FD优先复用，非seekable才异步 staging；BitmapRegionDecoder 支持的格式按区读取，EXIF 方向映射至源坐标，校验 ICC/alpha/位深，不满足精度就走现有高精度原生解码缓存，不用 8-bit fallback 冒充高精度。RAW：先 half_size Fit，后台一次 full demosaic (RawFrame(false))，从同工作色域生成有真实原始坐标的可分页高精度 tile store，16位浮点仅经 HDR/负值/误差校准后使用，否则 FP32；不允许把半尺寸代理放大后缓存。保留原始文件，缓存含源指纹+开发版本+色彩配置，不包含当前编辑；完整解码可能较慢，状态明确“正在加载原图细节”，失败可重试。控制完整解码瞬时内存，超过预算可使用分段/磁盘中间数据与预检，不能假定 LibRaw 支持任意 RAW ROI 去马赛克。
Tile 核心 512×512（256/512/1024 A/B）；邻域 halo 由滤波器实际半径确定，多阶段累计；几何逆映射求源 ROI，非局部修复跨tile取样；颜色/亮度范围与蒙版均基于全图坐标和一致采样，防止拼缝。金字塔级 L=0原始，L>0 每级2倍下采样，按屏幕物理像素密度选 L，使一texel对应约一屏幕px；100% = 原图1px/屏幕1物理px。可见区域优先，邻边一圈及下一层低优先级；平移只请求新增tile。zoom方向/位置变化只改变ViewportState，不执行全图显影。用同一编辑revision的低层覆盖缺tile，高层就绪才替换，不显示空白、不在普通调参时降级；旧revision禁止覆盖新已呈现revision。若还在显示旧图需记录显示revision及年龄。双击回Fit，增加100%快捷按钮和当前百分比显示。
内存预算按 memoryClass/实测 GPU 分配动态限制；初始CPU tile cache 48–96 MiB、GPU 32–64 MiB、磁盘1GiB可配置，前台tile优先，onTrimMemory清理；同时1个完整RAW开发，最多2个解码worker，后台/切图取消，确保引用计数/释放GL资源。输出保留全分辨率原始导出，预览与导出共同使用相同色彩管线。

## 3. P0：把全量 CPU 兼容改为按阶段的 GPU 管线
替换 canUseGpuPreview 全局布尔开关为 stage capability + dependency graph。先迁移最常用：基础光色→曲线 LUT(1D 1024/4096, 与C++插值一致)→HSL/色轮/黑白→颜色LUT(3D或纹理查表)→几何逆变换→局部光色和 coverage mask texture。实际顺序必须以 encode.hpp OutputImage.pixel、professional.hpp、local_edits.hpp 为基准，不自行改排序。以CPU全尺寸导出为参考，线性浮点中间值和SDR显示值分别验证；不能用近似滤镜冒充导出。逐阶段 GPU 支持测试，未迁移的修复/邻域操作保持CPU，生成可重用中间tile，再在正确下游阶段接GPU；若上游变更则失效重算，不能错误重排。不得因空值/默认控件或一个蒙版将所有光色永久退出GPU。
渲染缓存按 source/session/tile/level/stage+dependency revision keyed，viewport/panel只合成。GPU 常驻源/中间纹理，预分配尺寸池，复用直接缓冲、glTexStorage2D/glTexSubImage2D、uniform/UBO；RGB32F vs RGBA16F/RGBA32F 依据扩展、负值及HDR数值对照决定，不能无依据换8位中间纹理。禁止每帧创建大 ByteBuffer、FloatArray、Bitmap、JNI整图复制。CPU fallback 引入 native handle 持有源图，复用缓冲/worker，分块并行并提供原子取消，不在每8行 JNI回调判断；线程数2–4 A/B，后台压低优先级。蒙版纹理按shapeRevision重算，调曝光只更新局部uniform。
调度 latest-wins：UI滑块数值即时更新；每vsync最多提交一次不可变参数快照。1个in-flight+1个replaceable pending，不无限提交GPU；新source/session取消旧任务，结果仅在session/viewport匹配且revision>=lastPresented时显示，最终提交要求等于最新revision。必要时保留旧清晰帧且报告lag，不等待松手才显示。每次手势一条历史，异步保存，直方图5–10Hz独立。
GpuPreview.onDrawFrame/prepare A/B：A=滑参单pass直接显示，B=缓存后glBlit，C=缓存纹理quad绘制可见ROI。静止/平移/面板优先复用已完成缓存；拖动光色默认测试单pass，设备选择以真实GPU对照为准。不要每次预先渲染original，打开时异步准备一次或长按按需；缩放跨阈值不一次性重分配整图FBO。降低带宽，正确使用scissor、只绘制可见区域，不用glReadPixels于常规帧；保留原对比与历史功能。
Compose：EditorModel 拆为 committed edits、interactive parameter state、viewport、panel、catalog flows；高频值延后到draw/layout、使用窄scope收集，稳定不可变数据类（不可假标注）；保留EditorWorkspace的面板隔离，避免高频读model.edits导致整个Studio/工具树重组，避免AndroidView update递归写状态；用recompose统计验证。面板滚动、缩放平移与图像处理独立，不把动画加速当根因修复。

## 4. P0：图库与相邻照片
LibraryCard produceState key 改为 source fingerprint/editRevision/size/renderer version；LazyVerticalGrid稳定key及contentType，保留滚动位置和筛选。内存byte LRU（初始24–48MiB）+磁盘LRU（初始256MiB）；可见优先、同key合并请求、取消出屏、预取相邻一屏；源文件不变而已编辑revision变化时更新准确缩略图。普通图直接按256/384/512目标尺寸解码；RAW可提取embedded JPEG仅图库，非编辑画布；无embedded才低成本开发。已有正确编辑缩略图优先展示，若暂时使用未编辑图须明确标识并后台更新。避免1400→420→235与完整源文件重复复制；JPEG/WebP缓存透明度/色彩正确，透明图无损。切图保留旧图直到新Fit ready，明确加载状态，预载邻近±1张Fit，不预开发全尺寸RAW；连续快速切图 latest-wins，防止 busy 阻塞全部导航及临时文件提前删除。

## 5. P0：蒙版交互（严格执行产品逻辑）
selectedMask、mask geometry/coverage、effect visibility、overlay visibility 四者独立。新增 OverlayPolicy {Auto,Always,Off} 默认 Auto，MaskInteraction {Selecting,EditingShape,Adjusting,Inspecting}。进入/选中蒙版或画笔、渐变、添加/减去、羽化及范围修改时显示红色覆盖；局部曝光/颜色/对比/不透明度效果参数开始变动之前隐藏覆盖，直到松手后继续隐藏；重新选中蒙版/编辑形状或点“显示覆盖”才恢复。Always为用户主动选项，可保持覆盖；Off永不显示；原图长按强制隐藏UI overlay。不可把隐藏覆盖等同于关闭效果/清空mask。EditSlider 增加 onGestureStart/End/Cancel 或局部调整入口，覆盖微调、双击复位、键盘/无障碍数值输入；参数变化前更新交互状态。取消恢复参数不丢mask，覆盖状态按交互策略处理。切换照片/工具/后台清理瞬时状态。
立即修复 PhotoViewport 计算 effectiveOverlayIndex，调参时 -1；随后把 local_edits.hpp 红色混合移至独立显示overlay pass，coverage纹理在同一坐标系叠加，mask opacity与overlay opacity独立，切换overlay不重算显影。导出、缩略图、对比、中间缓存均不含红色。验证蒙版内效果随参数变化、蒙版外不变、显示/隐藏不改变导出像素和历史；覆盖画笔/渐变/AI蒙版/亮度颜色范围/取消/撤销/横屏。

## 6. P1：水印（现有六套已实现，补入口、状态与视觉）
MainActivity/EditorWorkspace 增加常驻可发现入口：一级工具横滑“水印”，更多菜单保留“水印”，导出页独立开关与当前模板预览。不要默认打开或给所有照片添加。模板卡使用当前同一照片缩略图，横滑可切换；编辑画布支持可开关水印成品预览，不将水印烘入图像编辑。复用 Watermark.kt、WatermarkWorkspace.kt、PhotoFile.export、native encode；既有6套不要重造。WatermarkSpec 按照片URI持久化启用/配置，另有全局模板默认值，导出前确认、批量可选覆盖，关掉不丢配置；旧版迁移默认为无水印。用户实机APK内显示build SHA，确认与含水印commit一致。
模板规范（短边S归一化）：Sony极简白/深色底栏约.09–.13S，左右padding .035S，左相机+镜头、右拍摄参数，文字大小 .024–.038S；Sony签名图内右下 .035S边距，支持拖动和九宫格；Leica风格白/黑框 .025–.045S边框，底栏 .10–.15S，居中机型/摄影师与EXIF，原创极简排版，不内置未经许可商标图形或字体；Gallery保留。允许导入用户授权PNG、自定义字/色/字号/边距/不透明度/位置；缺字段省略，手动覆盖明确标记，Sony图不伪标Leica。Sony ILCE-7CM2映射 Sony α7C II，扩充型号映射但保留原始EXIF。EXIF缺失可选手输；GPS/序列号默认不输出，提供拍摄信息保留控制。
预览照片纹理与水印矢量布局分离，拖动只更新stamp位置/样式，不每次重算760px专业图并合成新Bitmap；使用同一归一化布局与字体度量，导出按最终裁剪/旋转像素计算，透明和边框、ICC颜色一致，严禁拉伸原图。导出末端合成，使用实际原图尺寸；保留全尺寸JPEG/PNG/TIFF，验证已有EXIF保留限制并补无EXIF/方图/竖图/批量/透明图；原档SHA不变。实现固定输出长边时需区分照片长边与含边框成品长边。

## 7. 验收顺序与硬指标
P0先完成基线/高清tile/渲染/图库/蒙版，再P1水印。每个阶段独立commit，可回滚，禁止仅以编译通过宣称性能达标。相同真机同照片同Edits/刷新率/热状态，至少5次重复；JPEG 7008×4672、A7C II ARW压缩/无压缩、包含蒙版曲线HSL/LUT的专业状态、EXIF旋转、透明PNG。软件模拟器仅回归，不能替代真机。图库冷/热缓存各100–500张上下滚动10s；邻图快速切换20次；pinch到100%、移动10次；基础/专业滑块各10s；面板升降、对比各10次；蒙版交互、水印导出与10分钟soak。测量报告按操作阶段、路径、冷/热缓存分组。
- 60Hz目标准时帧≥95%，用实际刷新率计算deadline，高刷新率另列；数值输入P95≤2刷新周期，实际基础JPEG present P95≤50ms、RAW≤80ms，专业局部调整目标≤100ms；最终revision JPEG≤150ms/RAW≤300ms（不含首次全RAW开发）；失败保留FAIL。
- 100%查看必须有L0原图真实采样，逐块比较同源全尺寸开发的裁剪（同参数、同色域）；记录tile source dimensions、LOD、显示物理像素与局部像素误差。禁止以锐化、超分、2048放大冒充原图；预热后高清tile首次显示P95目标≤300ms JPEG/≤500ms RAW，冷开发单独计时；普通参数拖动分辨率降级0次；缩放不得出现黑白闪烁；拼缝与色彩、方向逐图验证。
- GPU基础滑动无整图CPU复制/重复decode，无逐事件分配GPU纹理；面板操作图像开发/纹理重分配/Surface configure为0（窗口尺寸实际变化除外）；queue≤1 pending；每手势1历史；无旧revision回跳。
- GPU/CPU同色彩空间同采样对照，8bit显示通道绝对误差P99初始目标≤2/255（超出需逐算法定位，复杂效果额外看ROI/SSIM/色差，不能以单指标替代）；原档导出尺寸和SHA、16位输出、透明度、ICC均回归。
- 蒙版覆盖在调整首帧前消失、松手不自动回红；Always/Off、原图对比独立；水印6个模板通过预览/全分辨率/批量、真实EXIF与入口发现性测试。
- 内存：记录Java/native/PSS/GPU与导出峰值，10分钟连续操作无OOM/ANR、缓存预算与释放生效；不要用降低画质换达标。
最终提交：版本化APK(ARM64真机/模拟器)、commit SHA/sha256、架构图、基线对比表、Perfetto原始轨迹/SQL/每阶段CSV、真实设备录像、100%裁剪对比、蒙版和水印截图、回归测试、未达项。缺真机/实际present证据标 NOT_RUN/DEVICE_REQUIRED，不宣称完成。只在独立分支开发并开Draft PR，不合并。建议从本审计spec分支开始实现或将本文件cherry-pick到最新开发分支，保留其他修改。

## 8. 技术资料
- Android Compose 性能：https://developer.android.com/develop/ui/compose/performance
- 大图加载/区域解码：https://developer.android.com/topic/performance/graphics/load-bitmap.html ; https://developer.android.com/reference/android/graphics/BitmapRegionDecoder
- SSIV tile设计：https://github.com/davemorrissey/subsampling-scale-image-view
- darktable ROI / pixelpipe：https://docs.darktable.org/usermanual/5.8/en/darkroom/pixelpipe/the-pixelpipe-and-module-order/ ; https://github.com/darktable-org/darktable/blob/master/dev-doc/pixelpipe_architecture.md
- Arm mobile GPU：https://arm-software.github.io/magog/docs/03_mobile_gpus/03_tile_based_renderers/
- libjpeg-turbo SIMD：https://github.com/libjpeg-turbo/libjpeg-turbo/blob/main/simd/README.md
- Macrobenchmark：https://developer.android.com/topic/performance/benchmarking/macrobenchmark-overview ; https://developer.android.com/topic/performance/baselineprofiles/measure-baselineprofile
- Perfetto：https://perfetto.dev/docs/data-sources/frametimeline
- Lightroom mask：https://helpx.adobe.com/lightroom/mobile/masks-and-selective-adjustments/manage-masks-in-lightroom.html
- Lightroom watermark：https://helpx.adobe.com/lightroom/mobile/share-save-and-export/add-watermarks-to-photos.html
开源项目仅借鉴架构；引入代码前核实具体版本许可证和归属。
