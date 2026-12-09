# 清影 V3.0：实时交互引擎实验与迁移执行规格
基线 a1a1164b6142273207bd2b9fba6e066cb5a9665b（Draft PR #4，APK源码 bdba7225c194bef82e781e8492d0dc1685f6dd67）。用户反馈 V2.4 仍频繁卡顿、与同机 Lightroom 差距大。保留 V2.4 CPU 全精度导出、裁切、蒙版、水印、相册、历史及兼容性，冻结其可回退 APK；只在独立分支实验实时引擎。以下为既定设计，Codex实施验证，不另选产品路线。不得先全量迁移 Vulkan、重写 Compose、引入 AI 超分或以降低原图分辨率掩盖问题。

## 0 证据、问题与实验原则
- V2_4_EXPORT_PERFORMANCE_REPORT.md：4KB SwiftShader，JPEG→JPEG 5748→2992ms，ARW→JPEG 5561→3295ms；每组5次，EV+.27/P3/q95/无水印，非随机交叉，默认重复开发、OS页缓存未清；复杂组合单次 JPEG→JPEG 63.67→17.10s，ARW→JPEG44.41→13.21s；A7CII样片与串行参考输出误差0。保留。恢复测试前后均58帧、gfxinfo P95 300ms、卡顿100%，各59次滑块更新/显影，无额外解码上传Surface配置。此为未达标证据，不是物理GPU呈现时延。实体机尚未测。
- GpuPreview.kt 161–274 fence仅Trace.isEnabled时插入，未完成也继续渲染；当前提交revision是追踪计数非真实输入revision。59次请求59次显影并不意味着59次已按时呈现。需真正限流与可关联呈现测量。
- GpuPreview.kt 337–395 prepare每Edits变化全适屏显影；gradeColor 555起逐像素Lab转换、atan、8个HSL区域、4色轮等；transformedBase 约598起几何时重复4次developBase，prepareNeighborhood又生成基础显影FP32纹理；applyDetail中最多4组4向邻域读取（texture 2、clarity 1、dehaze 1）；GpuProfessional.kt gradeCube 每像素8次texelFetch，curve两点手动插值。颜色处理可编译为小型函数表，细节邻域可共享中间特征。不要假设这些必定是用户真机最大耗时。
- PhotoViewport.kt 123–191读取完整Edits，AndroidView.update驱动submit；EditorModel.update每手势改变完整Edits；EditorViewportTiles.kt 112–137 loaded按edits重建，即使保留上一完整帧，仍CPU重算可视tiles；canUseGpuPreview活跃mask等整图CPU回退。V2.4复用decoder/mmap、直接写Bitmap已有，不重复造轮子。
- V2.3模拟器DIRECT曝光中位P95 129ms，BLIT/QUAD 34ms。V3不据模拟器选手机默认。真机缺失不能用模拟器PASS代替。
- 最终目标不是只降低单帧计算时间，而是降低用户触点到实际正确图像呈现延迟、减少长尾和错帧。保留原图100%细节；不人为降低屏幕物理分辨率来通过。

## 1. 先建设可证伪的 RenderLab（阶段A）
在现有APK内独立诊断入口（profileable release-like，按build SHA/flag锁定），同一真实照片/Edits和预录入的参数轨迹，记录输入事件、UI数值、请求版本、GPU submit、GPU execute、swap、latch、actual present与frame id；CPU/GPU/SurfaceFlinger时间分开。至少如下实验逐项对照（不进入正式用户模式）：
A0 V2.4原样；A1 只更新UI滑块、固定照片纹理（不重新显影）；A2 固定UI，以相同时间戳直接向渲染线程送参数；A3 仅纹理quad/平移缩放与正常Surface提交；A4 基础曝光单shader（非专业效果，不与完整画质等价，仅定位）；A5 完整原Shader且静态LUT/复杂色彩；A6 LUT编译后同色彩；A7 邻域缓存/精度/融合A/B；A8 100%及活跃mask；A9 导出期间及刚完成。固定输入轨迹（真实触点另测），同物理手机/刷新率/输出有效像素尺寸/热状态/相同release构建，各5次随机交叉；对照相同条件LR，记录LR是否原始/Smart Preview、HDR、操作、实际屏幕录像，无法视为算法数值一致。
Perfetto sched/freq/HWUI/Compose/BufferQueue/SurfaceFlinger，AGI或GPU厂商工具看ALU/texture/bandwidth/occupancy（仅支持设备），GL timer query异步且disjoint无效样本剔除；不要用CPU GL调用时间当GPU耗时。Android FrameTimeline对SurfaceView覆盖有限，不能用gfxinfo代表照片图层。独立EGL宿主可用EGL_ANDROID_get_frame_timestamps（检查扩展、启用timestamps、getNextFrameId在swap前关联输入revision、异步查询render complete/latch/display present，unsupported/pending/invalid明确记录）；时间基准核对。Perfetto图层关联或外部高速相机拍手指+屏幕作为交叉验证。LR无内部trace时只比较外部可测量项。无真机则保留DEVICE_REQUIRED，交付一键诊断 APK/导出匿名CSV（无原照片、原路径、EXIF），不宣称实现性能目标。报告P50/P95/P99、最大停顿、实际画面更新间隔和版本年龄，重复画面/空帧不算有效新帧。60Hz预算16.67ms只是参考，按实际vsync deadline计算。

## 2. 方案B：deadline驱动的专用渲染线程（优先，真正新架构）
新增独立 RealtimeRenderEngine，界面保留Compose。参数手势直接写固定容量、不可变最新参数槽（AtomicReference<RenderSnapshot>，revision、session、geometry、viewport、inputTimestamp）；UI局部State只负责当前数值，正式Edits在手势结束一次性提交历史/异步保存。非拖动操作（预设、Undo、Redo、数字输入、蒙版、原图对比）也走同一个版本流。拒绝旧会话和乱序提交；取消恢复手势前的参数但给新revision，最终值不可丢。
优先以独立SurfaceView + HandlerThread/EGL14（或NDK EGL）做实验宿主，保留V2.4 GLSurfaceView feature flag对照。GLSurfaceView自动swap不易精确控制；不能只在onDrawFrame提前return仍swap空帧。单一图像所有者，稳定Surface生命周期，Compose只绘制工具/遮罩，不另画CPU/Tile图像层。EGL线程独占GL对象、稳定纹理池、surfaceCreated/Changed/Destroyed/后台/上下文丢失正确同步与回收；原图、导出任务生命周期独立。初期仅支持Fit基础/色彩/邻域，未支持状态仍整体切回V2.4 backend（原子切换，保留完整上一帧），功能迁移后取消fallback。
Choreographer每vsync读取最新slot，不逐事件requestRender。API33+使用preferred frame timeline deadline/expected present作为预算；老版本按实际刷新率估计。只在dirty/viewport变更/动画时工作；提交前预测阶段耗时，赶不上deadline不重复提交旧帧；每次完成后最新参数直接接替。实际GPU执行中最多1个重显影＋1个可覆盖pending，控制与追踪开关无关；用GLsync零等待查询、必要glFlush确保进度，禁止glFinish/忙轮询。GPU fence是完成非present，BufferQueue另外限制swap积压/分析eglSwapBuffers阻塞，保持低延迟多缓冲，帧id对应snapshot；不机械强制单buffer。若单inflight影响吞吐，测试2但只有实测延迟改善才启用。松手保证最终revision，过期帧不得覆盖已呈现新帧。
伪代码：onInput(snapshot) { latest.set(snapshot); requestVsyncOnce() }; onVsync(t) { if(!dirty) return; if(!budgetOrFenceReady) { scheduleNextVsync(); return }; s=latest.get(); plan=graph.plan(s); renderCompleteFrame(plan); insertFence(); swapWithFrameId(s.revision); if(latest!=s) scheduleNextVsync() }; asyncPollPresentation() 独立收集，不阻塞渲染。所有GL调用仅渲染线程。UI不卡不能靠停更图像来达标。
裁切、面板、pan/zoom仅更新显示矩阵/clip/scissor，使用已显影纹理/原始tile，不重新开发。长按原图走独立neutral缓存，既有红蒙版UI状态分离。禁止用front-buffer直接整屏修图（Android官方提醒整屏更新/平移缩放存在撕裂风险）；可选仅小面积画笔/手柄实验，不作为主方案。

## 3. 方案C：编译复杂色彩函数为实时查找表（最有价值的计算量变革）
GPU Gems 3D LUT 与Halide算法/调度分离的思路。保持CPU参考C++公式及导出不变。区分纯点运算与空间/邻域依赖。
- C1 亮度映射：当前baseDevelop包含 Y、exp2(shadow/highlight)、pow(contrast)，每像素计算。曝光/WB矩阵保留FP32精确；只对后续确定性亮度映射函数 f(Y;contrast,shadows,highlights,sceneReferred) 建1D浮点 LUT（1024/4096/8192，线性或log/shaper取样，覆盖有效动态范围，Y≤阈值及越域按原式）。gamut和alpha仍正确执行，非色度函数不可直接塞进1D。仅依赖变化时重建；曝光/WB变动不重建该f（仅矩阵/输入改变）。先测精确恒等快路径（零contrast/shadows/highlights等不盲跳tone map），输出gamma表候选。误差按暗部/高光/负值/超范围验证。
- C2 颜色函数编译：在既定处理顺序中识别从gradeLevels/gradeColor到合法纯点运算的连续段 F(R,G,B;θ)。不能把空间暗角、邻域、修复、蒙版空间覆盖、依赖坐标的颗粒塞入全局LUT；LUT域超范围或窄色域变换不可裁剪掩盖，保留解析路径或带验证的shaper。若LUT与暗角/其他阶段之间不能交换，则只融合其前方纯点段，后续独立执行。用原GPU公式生成3D格点（17³/33³/65³候选；不直接训练神经网络），使用GPU 2D atlas或GLES3.1 compute/逐层FBO A/B，CPU SIMD生成作为对照；33³=35937 vs 200万显示像素，计算次数不等于速度；RG(B)A16F需范围及精度验证。硬件线性插值按格式/设备支持验证，FP32线性filter需相应支持；否则手动插值/解析。正确中心坐标 (x*(N-1)+0.5)/N 与atlas边界，防串层；曲线尖锐变化、极端HSL/点颜色、LUT域和肤色保护加密度或回退。已有导入Cube可做硬件插值对照，保持现有sRGB编码及域、混合强度、数值次序。
- LUT key仅当前段真实依赖的参数+色域+算法版本；EV/白平衡/阴影或裁切/视口不变更后段色彩参数时复用表（如果段输入域改变，则按约定正确处理）。HSL拖动需更新小LUT，预算内实时生成；至少双缓冲，最新参数版本匹配后才能替换，不能显示旧HSL表冒充新参数。若生成成本超过原Shader，按操作选择解析；不要将每帧全LUT CPU计算或读回当优化。17³只可在误差通过后用，不能拖时低质、松手色彩跳变。测试gradient/ramp/色卡/肤色/饱和色/高光/RAW HDR/透明图，报告P99和max ΔE00、RGB绝对误差、可见色带。初始门槛8bit RGB P99≤2/255，ΔE00 P95≤1、P99≤2（同时报告max/失败区域，不以均值掩盖极端），未通过则解析fallback。最终CPU输出保持bit exact参考；近似预览必须与精确收敛无明显跳变。

## 4. 方案D：以图像特征和依赖图替代每次整图重算
新增 RenderGraph/StageKey/TexturePool。分开 Source decode、base develop、geometry sample、neighborhood feature、detail amount、color function、finishing、local mask coverage/effect、display compose。实际顺序依professional.hpp/encode.hpp，不能假设模块可交换。依据输入revision和参数依赖局部失效；只对ROI及必要halo计算；点操作可融合pass，重用次数高的邻域结果才物化。
- D1 exact：当前prepareNeighborhood生成基础FP32纹理，但transformedBase又从源重复developBase。对于已构建且相同基础参数的缓存，按照原插值/alpha/坐标/LOD规则复用（验证是否原路径采样顺序等价，不能先插值再非线性当等价）。几何sin/cos、scale等CPU预计算；对基础缓存读取比较RGBA32F vs RGBA16F（两倍理论存储差，实际带宽测量），高精度坐标、负值/HDR/色域敏感运算保留FP32。缓存纹理预分配，移动视口不因1px改变重建；预热shader变体，不在手势中首次编译。
- D2 exact neighborhood：当前texture 2个四向采样、clarity 1个、dehaze 1个。按实际依赖拆分可缓存的原始/基础亮度、邻域采样与权重；现有后续filter的center value可能受前一强度变化影响，必须将其列入依赖或重算，不能把所有band当固定。可缓存不依赖当前detail amount的tap、加权和、归一化分母等中间量，经CPU/GLES一致性验证后使用。只在收益超过写读中间纹理成本时物化，融合可重复的读取；邻域radius以原始尺寸/LOD约定一致，不把proxy半径直接迁移到L0。对全图FP32 FBO、ROI、16F、单/多pass做实际GPU A/B；Arm TBR指导减少不必要pass与外存带宽，非盲目单pass。
- D3 exploratory：受Fast Local Laplacian、HDRnet/transform recipe启发，试验多尺度亮度特征（高频/中频/低频分量）、低分辨率局部变换系数+原图细节应用。仅研究特定昂贵滤波器的交互近似，禁止把低分辨率输出直接放大、锐化或AI超分冒充原图。先不训练模型、不改现有产品算法；与精确渲染比对边缘光晕、纹理、暗部噪声、ΔE/局部误差与松手差异，未过门槛不启用。导出仍用V2.4原算法。
- D4 Fit/L0同一图像引擎：V2.4 source provider/lease/区域decoder/mmap复用保留；原始线性tile在CPU/GPU独立LRU，key不含Edits；按可视区域+halo上传GPU atlas/texture array/尺寸池，Fit与L0均在同一GL compositor、同一FrameKey/坐标/色域；放大为原图像素1:1，保持清晰度、不重新生成CPU Bitmap全套；CPU必需阶段输出tile中间数据，再由同一GPU合成。缺tile使用同revision较低LOD，不能混合旧参数；跨revision整体更新，已有高清可用时普通参数拖动不降级。设总CPU/GPU预算、引用pin、LRU、onTrimMemory与每帧上传预算，禁止每帧磁盘mmap、解码及JNI全图拷贝。优化相邻预载/图库限速，仅可视优先。
- D5 活跃mask：移除全局canUseGpuPreview，普通局部光色、渐变、画笔、AI coverage由缓存源坐标texture驱动。形状revision和颜色/亮度范围实际依赖分别缓存；局部强度只改uniform/参数，保持层顺序、blend/羽化、原图对比、红色覆盖隐藏规则。重型修复/尚不支持的操作按正确图依赖保留CPU stage，不能丢效果、重排算法或伪造GPU支持。每阶段功能与导出一致才迁移。
- D6 Compose UI仅本地slider状态(draw及数值)、稳定工具列表和快照提交。使用Compose tracing定位真实重组范围；原图手势、参数事件、图像状态与export progress分离，避免整体重组/测量。不可为了提升流畅度删除无障碍、原图对比、裁切等功能。

## 5. 方案E：CPU AOT优化、热预算与可选后端
Halide AOT arm64 Android 微基准（与现有C++/NEON对照）：只迁移baseDevelop+四向neighbor采样+输出transfer的小核，先验证数值；schedule独立试tiling 32/64/128、vectorize、compute_at缓存、parallel worker 1–4，报告实际吞吐、内存、APK增量、初始化、16KB、许可证；仅实测有收益才用于CPU fallback/导出；不强制引入全量Halide或OpenCL（手机厂商驱动支持不一致）。保留V2.4精确导出参考。GPU全尺寸导出不是实时优化前置条件，后续可独立试验PBO多缓冲，必须让预览优先。
资源仲裁 ResourceGovernor：前台触控最高优先，export worker初始2、可降1或暂停下一strip，编码/IO队列有界；全尺寸RAW开发、tile预载/图库后台受限，用户互动时不并发抢内存带宽。交互结束使用滞回恢复，避免频繁暂停；连续10min测温度/频率/功耗（若可得），ADPF PerformanceHintManager API31+按真实线程组与目标工作时长使用，thermal status/headroom可用才读，避免busy loop/强行锁频。完成导出前释放专属资源，不清空编辑缓存/强制GC。
Vulkan/AGSL均为可选研究非默认：vkdt DAG值得借鉴但Android移植未完成；GLES3.0/3.1可实现主要方案。只有在新GLES引擎真机仍有已证实的驱动提交/带宽瓶颈时，做同一小核 Vulkan compute+合成 PoC，对照同精度、同分辨率、同输入、同GPU，至少5次及10min持续，考虑兼容、同步、维护成本；不无证据重写全部。AGSL可试简单点滤镜同UI合成，不能替代完整RAW/复杂图管线。所有第三方项目仅借鉴思想，复用代码先核许可和具体版本。

## 6. 阶段交付和停止规则（避免反复开发却没有真机结论）
A诊断APK+冻结基线→B真实帧调度最小引擎→C LUT色彩/亮度试验→D邻域/高清/蒙版分阶段→E CPU/热预算。A与B最先交付最小可用同机测试包；不要等待整套功能全迁移才测。每阶段独立commit/feature flag，默认仍V2.4直至功能和真实设备验收。A/B证明改善才合并至实验引擎，负收益回退，报告原因。不得只给设计文档或编译通过。若没有实体机，用模拟器验证确定性/功能和计数，交付真机测试包和操作脚本，状态DEVICE_REQUIRED；不宣称性能通过。
指标：固定60Hz先以UI准时帧≥95%、基础和专业高频编辑有效新图≥50帧/s（持续10秒且参数确实变化；另列有效更新间隔P95≤33.4ms）、图像input-to-present P95≤50ms JPEG/80ms RAW/100ms专业，100%同源清晰度与色彩一致。UI/照片层分别统计；90/120Hz另测，不能只以FPS代替响应。长尾>100ms的无响应区间次数较V2.4下降≥80%，初始目标P95改善≥50%且达到绝对指标，二者都报告；LR相同设备外部延迟和掉帧率差距单独报告，争取P95≤1.25倍（不是宣称LR真实参数）。前后台、导出、切图、连拖、缩放、裁切、蒙版、原图对比、10min持续，JPEG/ARW、空/自动/纹理清晰度去朦胧/曲线HSL/活跃蒙版组合，冷/热、Fit/100%。无错帧、无撕裂、无低清降级、无参数丢失，保持原图SHA、导出分辨率/ICC/16bit及V2.4像素参考回归；导出期间实际交互、结束后0–10/10–30/30–60s；独立进度和取消继续有效。
交付：实验/稳定双APK、build SHA、设备/刷新率/热状态、RenderLab A0–A9矩阵和原始trace/CSV、每个stage耗时/有效图像FPS/版本年龄/实际present证据、LUT误差图/全尺寸ROI、与LR实机录像、内存/温控/后台任务、失败项和回退开关。原V2.4保持未合并；独立开发分支Draft PR。若实测V3无收益，不继续扩大迁移范围；保留有效小改进，按真实瓶颈重新定位。

## 7. 调研依据（公开资料，非LR私有实现）
- Android Choreographer https://developer.android.com/ndk/reference/group/choreographer ; https://developer.android.com/reference/android/view/Choreographer.FrameData
- Frame pacing https://developer.android.com/games/sdk/frame-pacing ; BufferQueue https://source.android.com/docs/core/graphics/arch-bq-gralloc ; EGL timestamps https://registry.khronos.org/EGL/extensions/ANDROID/EGL_ANDROID_get_frame_timestamps.txt
- Perfetto https://github.com/google/perfetto/blob/main/docs/data-sources/frametimeline.md ; AGI https://developer.android.com/agi ; Compose https://developer.android.com/develop/ui/compose/performance/phases
- Android front buffer（小区域非整屏） https://developer.android.com/develop/ui/views/touch-and-input/stylus-input/advanced-stylus-features
- Arm TBR https://arm-software.github.io/magog/docs/03_mobile_gpus/03_tile_based_renderers/ ; Vulkan https://docs.vulkan.org/guide/latest/tile_based_rendering_best_practices.html
- Halide paper https://dspace.mit.edu/entities/publication/121e12b2-928b-4e8f-a78a-79f44d11cc6b ; Arm Android AOT https://learn.arm.com/learning-paths/mobile-graphics-and-gaming/android_halide/
- vkdt https://github.com/hanatos/vkdt/blob/master/src/pipe/readme.md ; darktable https://github.com/darktable-org/darktable/blob/master/dev-doc/pixelpipe_architecture.md ; MotionCam historical open source https://github.com/f0enix/motioncam
- LUT https://developer.nvidia.com/gpugems/gpugems2/part-iii-high-quality-rendering/chapter-24-using-lookup-tables-accelerate-color ; HDRnet https://research.google/pubs/deep-bilateral-learning-for-real-time-image-enhancement/ ; Fast Local Laplacian https://imagine.enpc.fr/~aubrym/projects/llf/index.html
- Adobe Classic smart preview https://helpx.adobe.com/ie/lightroom-classic/desktop/process-and-develop-photos/develop-module-options.html ; mobile https://helpx.adobe.com/au/lightroom/mobile/get-started/manage-cloud-storage-and-sync.html
- ADPF https://source.android.com/docs/core/perf/performance-hint-api
