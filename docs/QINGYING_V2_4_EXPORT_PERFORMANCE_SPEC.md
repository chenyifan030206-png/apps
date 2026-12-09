# 清影 V2.4：导出加速、导出后交互恢复与裁切入口整改
审计基线 b029c4505697be3b1eef48e2d9f58eaa929d3986，development/qingying-v2.3-render-crop，Draft PR #3；V2.3 报告记载交付 APK 源码 25d3d0793593dcb8aa98e0a95cc388d7eb94a272。用户实机反馈基本可用，但找不到裁剪、导出远慢于 LR、导出后调参延迟。保留现有产品与画质，不推倒重写，不扩展无关功能。Codex 负责执行、诊断、测试；本规格优先，V2.3 其他要求保留。先确认实际安装 SHA；用户反馈非量化基准。

## 1. 源码审计与本轮优先级
- P0 裁剪入口：EditorWorkspace.kt:175–218 只有 !editing 一级浏览工具栏显示 CROP_WORKSPACE_TOOL；编辑模式的二级栏和更多菜单没有独立裁切入口。MainActivity.kt:91–110 已有 CropWorkspace 分支，进入时提前 return 使原 EditorWorkspace 离开组合。CropWorkspace.kt:100–105 使用 CPU 2048 全图预览。无需重做裁切算法。
- P0 导出：EditorModel.kt:877–913，snapshot 后全局 busy=true，Dispatchers.IO 调 PhotoFile.export，临时文件→复制至 SAF URI；batch 916–980 串行逐张 staging，水印布局可能额外 preview(720)。PhotoFile.kt export 对普通图 withBitmap(null)；bridge.cpp:319 RawFrame(false) 每次重新 unpack/dcraw_process；210–215 OutputImage(frame,edits) 默认关闭已有64行采样缓存。encode.hpp write_jpeg/write_png/write_tiff 均串行逐像素显影并逐行编码；与 GLES 实时预览无复用。CMakeLists.txt ARM64 JPEG SIMD 已启用，O2/O3/LTO可选；LibRaw target 未显式设置 OpenMP。不可把 JPEG SIMD 当成整个导出提速。
- P0 导出后响应：EditorModel.update 在 busy 时直接忽略修改，PhotoViewport.tool 由 busy 改变，busy=false finally 已有。未发现导出函数显式修改 Edits、proxy 或 GPU 路径；不能认定某个永久状态错误或热降频就是根因。全尺寸Bitmap/RawFrame及编码临时资源、GC/native allocator/PSS、温控、等待任务、Surface 生命周期和 GPU backend 变化需要真机前后跟踪。导出期间 DetailTiles/缩略图/预览任务没有统一资源仲裁。
- P1 剩余性能：EditorViewportTiles.kt:112–130 以整个 edits 为 key 重建 loaded，缺块时回落至Fit；SourceTiles.kt:85–126 每tile创建region decoder或native重复mmap，CPU渲染→IntArray→Bitmap；PhotoViewport.kt:55–107 已有 native preview source handle，仍每帧新输出数组/Bitmap，coverageEdits 可能随无关光色改变触发重算；GpuPreview.kt:161–275 默认BLIT，prepareNeighborhood 重新计算整张代理，prepare按输出裁切尺寸分配 FBO；GpuProfessional.update 部分uniform随整个Edits更新；活跃蒙版及部分邻域仍CPU fallback。V2.3 报告：软件GLES曝光专测五次 BLIT/QUAD P95 中位34ms、DIRECT129ms，真机未验收，不能默认切 DIRECT。保持当前实机可用路线，只有同设备证据支持才改变默认。
- 本轮先交付入口修复、导出CPU提速、后恢复，再分阶段评估进一步优化；不得以模拟器测试替代真机。

## 2. 裁切入口与生命周期（小改动）
在 MainActivity 提取 openCropWorkspace()，完成当前滑块手势并捕获 source id、committed edits、editing/focused、recentTool、viewport 状态；顶部放固定可见的裁切IconButton（48dp触区、contentDescription=裁剪与旋转），优先级与导出一致，压缩低频文字/收进更多，避免窄屏挤出。一级工具原“裁剪”保留，更多菜单加“裁剪与旋转”；编辑/单参数/横屏均可直接访问，无需返回一级。所有入口同一 action，导出时允许进入的前提是快照式导出已与编辑解耦；否则明确disabled原因，不静默丢操作。完成一次历史，取消不修改；保留当前工具、光色、蒙版，必要时新裁切Fit。避免 CropWorkspace 早 return 导致 GLES 资源和高清会话销毁重建，先测 onDispose/surface callbacks；采用稳定的宿主+独立覆盖工作区，暂停隐藏预览绘制但保留有预算的源/GL资源，恢复一帧，无黑屏。若生命周期/内存限制需重建，明确预热并验证。现有裁切坐标与旧版迁移不随意改。测试 320/360/393/480dp、字体1.0/1.3/1.5、竖横屏、编辑/单参/蒙版/沉浸（退出沉浸即见）、TalkBack，三入口真正打开独立选框。

## 3. 导出分段诊断先行
固定同一真机、安装SHA、源图、Edits JSON、输出尺寸、JPEG质量/ICC/水印/元数据、相同本地目标与热状态，分别测7008x4672 JPEG及A7C II ARW，空编辑/普通光色/纹理+清晰度+去朦胧+拉直+蒙版，JPEG/PNG/TIFF各自统计，冷缓存与热缓存分组，至少5次随机交叉。记录用户点击确认到目标文件实际可读且校验通过，不含选择目录的人工时间；qy.export.total / source_open / raw_unpack / raw_develop / decode_bitmap / watermark_layout / base_prepare / strip_render / encoder / metadata / write / copy / close / cleanup，流水线并行时阶段耗时重叠不可直接相加。记录实际像素、字节、CPU线程、队列、缓存hit、Java/native/GPU内存峰值、温度/thermal headroom、GC、IO、错误/取消。LibRaw调用拆 trace；行循环只按strip聚合 trace，避免每像素 trace。LR对照需同尺寸/格式/质量尽量匹配、水印开关一致，LR私有算法不可认定相同；只比较用户完成时间，报告输出文件大小差异。真实手机无ADB则 DEVICE_REQUIRED，提供可导出本地诊断（无原图/路径/EXIF隐私），不要捏造性能数据。

## 4. P0 ExportEngine V2：先优化CPU，不改变算法质量
### 4.1 独立导出任务与源复用
ExportRequest 不可变快照：source lease、sourceFingerprint、Edits revision、裁切、目标ICC、质量、watermark spec及logo lease、EXIF政策、输出URI。原文件及staged文件在任务完成前引用计数pin，不能切图即删除。导出时不修改 model.edits、undo/redo、navigation、preview backend、tile cache、overlay、auto 状态。批量开始时为各图捕获Edits/配置，不能在中途读变化值。重复导出可复用原始全尺寸线性开发结果：SourceSession/NativeTileProvider 暴露经过校验的 FullSourceLease (MappedTileRaster或native解码句柄)，校验fingerprint、开发配置（half_size=0、WB、highlight、demosaic、色彩版本、方向、原图活动区）、尺寸、alpha/scene_referred、完整性；以现有fp32-v1缓存为候选，必要时版本化迁移。导出无需预先强制写一份500MiB缓存：冷导出按原路径一次开发并由共享句柄消费，已有缓存直接复用，比较磁盘与内存成本；禁止从代理或embedded JPEG导出。缓存全源不含编辑；可选有预算的显影结果缓存仅精确匹配全部依赖（几何、色域、采样、算法、尺寸等）且不影响交互时启用，不默认储存全尺寸成品。水印根据真实原图裁切输出尺寸求布局，batch不再单独解码720代理来求尺寸。
### 4.2 CPU计算优化次序
1. 以原串行实现作为 reference path；不删除。将 OutputImage 的不变量预计算：local_edits.hpp:149–162 source每像素重复cos/sin、zoom、宽高比相关项，构造时缓存常数；循环内仅变动u/v及透视/径向项，角度0且无透视/畸变/旋转的整数坐标快路径避免多余插值；90度/翻转可测试整数采样快路径。保持原像素中心、legacy CropSpec语义，不更改数学结果。BitmapFrame RGBA8888不透明sRGB/extended-sRGB范围内可用256项精确decode表替代每通道pow；RGBA_F16/透明premul/超范围保留正确原式。color.hpp tone exponent已预计算，进一步对exp2/pow、输出transfer开展精确/有界LUT或向量化A/B，8/16位分别误差验证；禁止-ffast-math和粗糙8bit LUT用于16bit输出。优先测真实瓶颈，不未经验证做近似。
2. 邻域缓存：导出当前OutputImage(frame,edits,false)，对基础显影结果的多次重复计算消除。采用只读基础显影tile/stripe+halo，halo由professional.hpp和local_edits.hpp的实际采样半径、几何逆映射、修复非局部采样决定；不能固定64行即覆盖所有场景。短期可对无几何、单线程且有邻域的case启用现有缓存作A/B，但不在多线程共享mutable samples_，逐worker独立或不可变共享cache。旋转/透视需正确source ROI；同一像素不得被按错误裁切UV或不同色彩状态缓存。普通无邻域路径不要不必要地分配缓存。局部蒙版 coverage对shape revision与所需色彩依赖缓存（亮度/颜色范围可能依赖输入显影），输出局部强度与形状分离。记录base_pixel调用数、命中率、单像素成本。
3. 有界并行计算：strip高度初始32/64行，A/B 16/32/64/128，CPU worker 1/2/3/4，按设备和前台交互调整。每worker持有独立 OutputImage/cache或线程安全不可变 processor/source，源访问必须审计：RawFrame只读、BitmapFrame JNI lock/unlock在所属线程执行，worker只访问有效像素指针，不跨线程使用JNIEnv；TIFF/其他Frame如有共享decoder/LRU需线程安全或先安全物化。全局最多1导出作业；有序ring buffer 2–4 strips，预留最早strip槽位，防止乱序完成导致死锁。单独编码消费者按y连续消费，jpeg_compress_struct/png_struct/TIFF不可跨worker并发操作；jpeg_write_scanlines支持多行传入，按实际返回行数推进；PNG保持滤波连续，TIFF按strip配置。错误/取消/longjmp必须唤醒队列、join所有worker，不能跨非平凡C++对象跳过析构。JNI异常统一传播，原子cancel flag在strip/row合理检查；LibRaw使用锁定版本支持的进度取消callback，不能假装Coroutine cancel会终止native。避免每次导出创建一堆长期存活线程；每任务完成保证worker idle/回收。
4. LibRaw cold-path：CMake提供可选OpenMP构建，核实锁定版本宏/NDK运行库、16KB和许可证；对1/2/4线程、同demosaic user_qual=3/相同RAW设置A/B，禁止降低去马赛克精度。若采用OpenMP避免与strip worker并行阶段嵌套、全局限制CPU预算。ARM64 NEON已经启用JPEG SIMD；进一步对O2/O3/ThinLTO及CPU热点NEON进行像素与时间测试，非本轮主要修复。
5. 编码：JPEG保留用户质量、采样/ICC，不默认降质量；比较实际encoder时间和文件大小，PNG compression/filter可给“快速无损/较小文件”明确选项（像素相同），TIFF保留16bit LZW及ICC，按真实编码瓶颈评估strip/压缩；不可用无损格式变有损提速。水印合成按受影响ROI处理，字体与真实EXIF保留，必要时预转换stamp色域。最终输出仍使用原精度。
### 4.3 文件输出
保留现有SAF自定义位置fallback。新增保存到本地相册 MediaStore IS_PENDING=1，openFileDescriptor（检查seek/read/write能力、fd所有权dup/close），JPEG/PNG使用安全fd/FILE编码入口，TIFF如需seek使用TIFFFdOpen等正确所有权/错误处理；EXIF需seekable/读写时按能力选择，不能丢EXIF/ICC；不支持直接写的云/SAF继续temp+copy。写完、flush/close及元数据完成、必要的解码/尺寸校验成功后才IS_PENDING=0；失败/取消删除本应用创建的不完整目标，不能删除既有用户文档。计时到文件可读。明确进度（解码/显影编码/保存），支持取消，失败可重试；单文件/批量的输出原档绝不覆盖。

## 5. P0 导出后卡顿专项：资源隔离与恢复
- 先诊断而非假设：每次导出前10s拖同一滑块→导出→完成后立即0–10s、10–30s、30–60s重复拖同一滑块，另测不导出的同等时间对照、冷却后、重开当前图但不重启App、重启App仅用于诊断；JPEG/ARW、轻编辑/专业编辑、100%与Fit各组，连续导出5次/取消/失败/切后台/返回。记录实际温控、CPU频率、主线程/GL线程、GC pause、PSS/native/GPU、I/O、活跃worker、pending jobs、EGL/Surface回调、GL renderer/backend、source upload、FrameKey/参数revision与实际present。比较导出前后是否走不同路径。温控仅有证据才归因，禁止为性能关闭系统温控、强行锁频。
- 将 busy 拆为 photoOpening / import / exportState / autoAnalyzing 等；update/undo/redo/工具手势只因确实互斥的照片操作而禁用。导出持有快照和lease后，当前照片允许继续编辑；导出期间显示独立非模态进度，第二导出默认禁用或排队一项，不丢用户输入。避免因 busy 改变 photoTool 造成 pointerInput 重启。导出不触发 preview/source/texture/crop/undo/auto reset。PhotoViewport的稳定宿主不因导出对话框替换；验证文件选择器回来后GL context是否重建、上传是否发生，若必须重建则异步预热而非同步阻塞。
- 专用 export executor 与编辑渲染、图库、tile、Dispatchers.Default区分；全局CPU/GPU/IO预算，交互期间降低导出并行度/暂停提交下一strip而不取消任务，后台缩略图/非可见tile/全尺寸预开发限速；不把所有工作挤到Dispatchers.IO。初始export worker 2–4，触控时1–2或按实测；Android线程优先级、ThermalStatus/Headroom按API可用性调整，GPU导出候选只允许短批次、实时预览优先。禁止无限线程、忙等、逐帧glFinish。
- 完成/失败/取消统一finally：等待native/编码worker完成、关闭fd/FILE/LibRaw/mmap、释放导出专属bitmap/stamp/strip池/引用、清理临时文件、释放资源仲裁，之后才更新Completed。当前编辑源、GPU纹理、已验证source cache保留；不得System.gc()、全量清缓存、强制重启编辑器掩盖问题。输出buffer/bitmap复用要防止UI仍引用时回收；Java/native allocator保留内存不自动等同泄漏，按5–10次趋势、实际分配/GC/帧延迟判断。
- 恢复门槛：导出完成后立即可操作；第一条有效编辑无丢失；后0–10s相对前10s相同操作实际图像present P95增幅≤10%或≤一个实际刷新周期（两项都列，取较严格作为目标）、准时率下降≤3个百分点；不出现额外整图decode/upload/Surface recreate（OS真实重建除外，报告）；native worker不再执行旧任务、队列0。若热降频证实，优化export预算，测速度/温度Pareto，不靠人为等待用户冷却作为解决方案。

## 6. P1 GPU全尺寸导出（CPU方案验收之后的候选）
复用GLES数学而非8bit Fit FBO。独立共享或独立EGL上下文，离屏高精度tile+halo，按原图坐标、ICC、alpha、几何与CPU OutputImage一致；PBO双/三缓冲、异步fence、按序读回进入有界encoder，禁止同步逐tile glReadPixels阻塞UI、禁止全图纹理/读回；FP16仅验证负值/HDR/误差后启用，16bit TIFF需真实16bit精度。未迁移的活跃蒙版、修复、全部专业效果不支持时使用优化CPU路径，不忽略效果。每个tile与CPU reference对照，无接缝；GPU工作分短批次，实时编辑优先。以同机速度、内存、热状态、能耗/交互对比选择，不假定GPU一定快；默认CPU优化版直到真实验收。

## 7. P1 剩余预览与图库性能（不回退已改善体验）
- 保持BLIT默认直至真实设备A/B支持新路线。GpuPreview.prepareNeighborhood只在基础参数依赖变化时更新；可视ROI、FP32/FP16对比、缓存uniform locations（baseProgram当前每次查找），按真实stage变更更新参数，不重复上传不变LUT/曲线。预分配FBO容量，裁切只改变有效范围，GL资源显式生命周期释放（不在每帧创建/销毁）。
- EditorViewportTiles: loaded remember(store,edits,retry) 仍每次调参清空；分离source tile和developed tile、保持上一个完整清晰FrameSet至新版本ready，同revision原子替换，禁止色带或降分辨率闪烁；持久region decoder/mmap lease，逐步GPU原始tile驻留，统一合成作为独立阶段。先完成输出buffer池和JNI减少；Bitmap复用需有所有权与显示完成证据。避免无关Edits触发coverage重算（形状及实际依赖键），隐藏红覆盖不重算。保留V2.3原有正确性。
- Native preview已一次复制source，后续避免每次创建IntArray和Bitmap，native输出池/双缓冲；区分preview/source/geometry/viewport revision，latest-wins 1inflight+1pending，普通参数不频繁cancel致饥饿，不允许旧帧回跳。GL fence完成与实际present分别计量；UI高频参数读取延后到draw/窄scope，图库LRU和预取不与导出争用。
- 逐项A/B：不要一次性合入所有改动，保留上一可用APK。活跃蒙版GPU及完整Fit/L0统一未完成仍列待办，但本轮优先用户反馈，不能把导出交付绑到整个GPU重写。

## 8. 验收与交付
P0顺序：裁切入口→导出基线分段计时→CPU不变量/缓存→有界并行与源复用→输出优化→导出后恢复（与资源隔离同步）→真机；P1 GPU/剩余预览按证据追加。每阶段独立commit和APK。真机同设备同条件至少5次，报告每次及P50/P95、冷/热分离；不把软件模拟器当物理设备。
- 性能初始工程目标（不是已测）：全尺寸JPEG/RAW→JPEG暖缓存端到端中位耗时较V2.3降低≥50%，冷缓存≥30%；同机LR对比初始目标≤1.3倍时间（相同输出条件尽量匹配，不同算法需说明）；复杂蒙版/PNG/TIFF单列，不以较低质量/尺寸换速度。先用基线验证目标可达性，未达FAIL，报告阶段占比、瓶颈和下一步，不擅自放宽门槛。用户可继续编辑的导出模式另测端到端时间及帧延迟，不与空闲最快导出混为一谈。
- 画质：优化CPU同设置reference像素一致（精确重构应bit-exact，近似单列），PNG 8bit P99≤1/255、16bit TIFF P99≤2/65535初始门槛并报告最大误差/色差、阴影/高光/宽色域、透明度；JPEG比较编码前像素与解码后质量，保持质量/采样与ICC；裁切ROI/蒙版/水印/EXIF与原档SHA回归。GPU候选初始8bit P99≤2/255且无可见边缘伪影，16bit若不达不启用。保持所有原始输出尺寸。
- 回归：裁切入口覆盖各模式、取消完成撤销、横竖屏；导出期间继续调参快照不串，连续导出/取消/失败/后台/切图/10min soak无崩溃/ANR/临时文件泄漏，原文件不损坏；复测导出后恢复指标。V2.3基线及真实手机的LR对照、操作脚本、Perfetto、分段CSV、内存温控、输出文件摘要/像素报告、APK build SHA及16KB ARM64/x86校验、未完成事项。缺真实设备则 DEVICE_REQUIRED，不能说性能达标。独立开发分支和Draft PR，未经授权不合并。

## 9. 技术来源
- LibRaw C++ API（取消回调与多线程）：https://www.libraw.org/docs/API-CXX.html ; https://www.libraw.org/node/2167
- Android MediaStore/fd/IS_PENDING：https://developer.android.com/training/data-storage/shared/media
- Android Thermal API：https://developer.android.com/games/optimize/adpf/thermal
- darktable full quality export pixelpipe：https://docs.darktable.org/usermanual/5.8/en/darkroom/pixelpipe/the-pixelpipe-and-module-order/ ; https://docs.darktable.org/usermanual/development/en/special-topics/mem-performance/
- Perfetto FrameTimeline：https://perfetto.dev/docs/data-sources/frametimeline
资料作为工程参考，不复制私有LR实现，开源引入先核查许可证。