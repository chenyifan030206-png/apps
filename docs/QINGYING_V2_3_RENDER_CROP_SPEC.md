# 清影 V2.3 实时渲染止损、裁切正确性及真机性能专项
基线：b3412ec84ff083b37c6ac4f25b16c027391ef920，development/qingying-v2.2-native-preview。V2.2报告中的最终APK源码为e6fe16fa08adb97d7369ae150ad25175d6ce5ce5；先核对实机安装SHA。用户反馈同一手机 Lightroom 流畅而清影严重卡顿；新增102.697s、720×1054实机录屏。只执行本规格，不增加无关功能，不换技术栈。V2.2其余规范继续有效；本规格优先。现有原图、编辑、蒙版、水印、导出不可丢失。

## A. 证据与验收失败
- 录像按3s抽帧及87–102s每秒复核：大部分常规/专业编辑右上角显示“兼容预览”；23–28s纹理45、清晰度、去朦胧38；28–34s拉直约3.48°画面变化；之后曝光等仍兼容。87–89s右边界.92→.99，90s画面范围变化；约93–98s右边界.70，右侧持续竖向异色区域，底部/建筑亮度突变；约99–102s右边界.54，出现不一致内容。录像只能确认画面表现，不能算真实App FPS、GPU耗时，不能确认异常是否进入导出。需重现并逐层验证。
- docs/V2_2_IMPLEMENTATION_AND_TEST_REPORT.md：同类软件GLES模拟器，JPEG P95 36→40ms，卡顿6.65→10.23%；ARW P95 53→65ms，卡顿24.16→35.49%。初始Edits及宿主负载未完全冻结，不能直接作严格因果比较。真实present、五次真机重复、A/B/C、邻域/活跃蒙版GPU、CPU句柄均未完成。禁止将编译或合成像素测试当作性能PASS。
- 当前Kotlin/Compose/GLES3/JNI/C++/LibRaw。已有benchmark、R8、Profile、NEON；不要再次把编译配置作为主要解决方案。

## B. P0 第一修复：裁切残影、错位与图像版本一致性
源码：PhotoViewport.kt:145–199在!displayOnGpu时仍保留AndroidView(GpuPreview)并submit lastGpuEdits，CPU Canvas仅drawImage于当前缩放矩形，无整个画布不透明清除；旧GL内容可能在缩窄的CPU图边缘透出。PhotoViewport.kt:319–325又无条件叠加独立DetailTiles（按缩放激活）；其放置基于原始尺寸和当前Edits，CPU底图基于bitmap真实尺寸，手势bounds基于proxy几何，三套坐标不一致。EditorViewportTiles.kt loaded按edits重建，produceState会因useRegionDecoder变化切换session，LaunchedEffect逐块publish，存在新旧版本混合窗口。上述为源码确认的缺陷条件，录像色带根因须用禁用各层A/B复现验证，勿声称已确认唯一根因。
1. 紧急止损：同一时刻一个可见图像所有者（GPU/CPU/统一compositor之一）。CPU路径隐藏旧GL层且全画布绘制不透明中性背景，或保证不透明合成层覆盖整个viewport；避免移除/重建GL Surface造成闪烁，按实际层级验证。切换backend保留上一完整帧直到新完整帧ready，原子切换；不能显示旧GL边缘、新CPU中心。仅在诊断开关中可单独显示各层、不同版本边框与颜色，发布版关闭。
2. FrameKey = sourceSessionId + editRevision + geometryRevision + compareMode + colorSpace + viewportEpoch + quality/LOD。FrameSet包含全图base、同revision可视tiles、同一空间变换。新FrameSet在共同viewport内覆盖完整后切换；移动视口允许同版本base覆盖缺tile，但不得拼接不同revision/geometry/compare。用户拖动期间保持上一张完整清晰帧，准备新帧后整体swap；绝不能留下色带或让低质量旧帧覆盖新帧。对GPU点运算优先同一次draw处理所有可见tile；重型CPU允许降低更新频率，不降低清晰度。明确显示revision和滞后时间，最终必须精确收敛。
3. 截图断言：用高对比彩条/棋盘/坐标图、真实建筑JPEG复现右边界.99→.70→.54、左.16、拉直3.48°，GPU/CPU/高清、原图对比、横竖屏分别测试；检查ROI外背景、残影、颜色、接缝及最终导出；诊断日志记录真实backend/active stage/每层FrameKey/像素rect。对照先单关DetailTiles，再隐藏GL，再统一坐标；保留证据确认各因素贡献。对用户视频仅标可见现象。若导出未复现，不声称源图损坏。
4. 单一 ViewportTransform：以正向原图完整尺寸（非代理）为规范，使用 double/float矩阵与连续坐标，输出像素中心约定一致；base/tiles/遮罩/手势/裁切/导出都由同一数学规范导出，低分辨率仅为采样层。记录EXIF 1–8、90°turn、flip、angle、perspective、radial的组合顺序。Kotlin Geometry.sourcePoint/nativeCrop、GLES geometry sampling、C++ OutputImage/custom_crop/local_.source 当前分别实现，须用共享测试向量验证；不在三处各自修补。旧版本照片按旧公式映射迁移，保留 legacy rendering 直到验证等价，非破坏性。禁止 clamp 到边缘像素掩盖越界；透明/黑边仅在允许留白模式显示。
5. 100%标签区分按钮与实际比例；画布实际原图像素比例由同一transform计算。进入裁切工具临时Fit完整图、退出恢复原viewport或按新裁切重新Fit，不能将旧zoom误用于新的crop rect。

## C. P0 第二修复：先恢复低延迟、再重构专业/高清
### C1. 诊断先行
按同一物理设备、相同文件、版本SHA、屏幕刷新率、热状态、电源/性能模式和相同Edits状态固定基线；先测空Edits、Auto、Texture/Clarity/Dehaze组合、Mask、Crop、100%分别的拖动。使用release-like benchmark非debuggable。Perfetto FrameTimeline、sched、freq、SurfaceFlinger、HWUI/Compose与GL线程、GC、I/O；新增用户触点/slider数值/请求revision/GPU提交/异步fence观察/实际present；不能将GL调用耗时或fence观察间隔当作显示延迟。记录每帧 stage、source session、tile cache hit、uploads bytes、JNI bytes、队列深度、recomposition/measure次数。屏幕录制会影响测量，正式trace与录像分别执行。无物理手机则只做回归，DEVICE_REQUIRED；不得以模拟器PASS结束专项。
### C2. 优先止损与调度
- PhotoViewport.kt:55–97 CPU兼容1024，accepts允许旧互动结果发布；replace为RenderCoordinator，sourceSession固定，参数值同步更新，Choreographer/vsync合并，最多1inflight+1覆盖pending。每次任务不可变快照，过期/切图取消；有稳定revision的最终帧才publish。避免每次拖动取消重启导致饥饿；只在几何/source改变时强取消，普通参数可展示单调递增的完整中间帧。松手立即提交最终状态。实际GPU未完成前限制提交，零超时fence轮询，不glFinish。UI可60/90/120Hz响应，重型效果独立可控刷新率，不用固定100ms debounce掩盖慢。
- GpuPreview.kt:174–212当前始终develop FBO→blit；先实现 A=直接shader绘制可视rect、B=现有FBO+blit、C=缓存texture quad（相同像素、参数、分辨率）。同设备五次随机交叉比较，取每操作最优；常规拖参默认候选A，视图变换使用现有缓存；不重复开发中性层；FBO按容量分配而非crop每像素重建，crop draft只改变UV/scissor/变换。
- CPU路径立即消除JNI每次RGB整图拷贝：native SourceHandle持有不可变源数据；预分配输出/direct buffer，双缓冲，Bitmap只在需要时更新；取消用native atomic flag；OutputImage构造缓存不变部分，线程安全分块并行，合理2–4线程实测，不能让全后台worker抢占UI。CPU仍需可见ROI、缓存和正确导出，不是假装GPU。
### C3. 移除全局canUseGpuPreview门槛
GpuPreview.kt:21–31 gpuControls不含Texture/Clarity/Dehaze/Sharpen/Denoise/Vignette/Grain/SoftLight等，活跃mask仍整图CPU。录像存在Texture=.45、Dehaze=.38，普通曝光也被拖入兼容。先按现有professional.hpp:97–190、encode.hpp OutputImage、local_edits.hpp建立依赖图：基础光色→几何采样与专业邻域→tone/color→柔光/光晕等→褪色/暗角/颗粒→gamut/cube→local→output，具体依赖、采样来源以源码为准；不可随意重排。现有average的邻域以max(w,h)/1400决定半径，Dehaze也依赖average(12,12)，绝非纯点运算。
- 阶段1 GPU点运算：Vignette、Fade、Grain（全图UV与确定性seed，GPU整数hash精确匹配）及相关参数；不生效的辅助参数不触发CPU回退。先通过现有合成及真实照片CPU parity。
- 阶段2 GPU邻域：Texture、Clarity、Dehaze先行（用户录像直接用到），随后Sharpen/Denoise/ChromaNoise/SoftFocus/Bloom/Halation/SoftLight。严格迁移现有算法：average四方向tap+中心、radius scaling、luma权重、顺序与边界；可用base texture的邻域tap和已缓存的必要中间结果，FP16仅验证后用，其他FP32，禁止将CPU效果替换成不同算法。Preview与导出采样半径按原图/LOD一致，halo足够，验证跨tile接缝。先优化常见组合（Texture+Dehaze+EV+Straighten），必要时GPU多pass，避免一个巨型shader常开所有阶段。
- 阶段3 活跃mask：覆盖率作为源坐标纹理缓存，shapeRevision而不是曝光revision；局部参数用uniform/纹理，顺序、混合、修复采样与CPU一致。独立红色覆盖保持V2.2逻辑。修复等暂留必要CPU stage并缓存正确输入，后续GPU阶段仍执行；上游变化使依赖失效时必须正确重算，不可为了速度重排。
- 遵循darktable pixelpipe ROI/模块依赖缓存思路。使用阶段cache key（source,LOD,ROI,stage dependency hash,geometry/色域）；不是全Edits哈希作唯一缓存。GPU/CPU数值对比以现有正确CPU导出为参考，同源同采样同色域，8bit P99绝对差初始目标≤2/255；复杂效果单独量化，不容忍边缘伪影或参数失效。
### C4. 统一高清Fit与原图tile（不再CPU Bitmap层叠）
EditorViewportTiles.kt loaded = remember(store,edits,retry) 和 LaunchedEffect(store,edits,areas,retry) 每编辑变更重建，SourceTiles.kt render() 对每tile重做全部CPU显影→IntArray→Bitmap；JPEG每tile创建decoder，cacheFile每tile native重新open/mmap；tile scheduler串行publish。SourceSession.open读整个文件hash；useRegionDecoder与Edits绑定，改变裁切/效果触发provider重开/全图缓存。原图7008×4672 RGBA32F约499.6MiB。
- source/provider只由source fingerprint+解码版本/ICC/方向决定；原图指纹在首次staging时一次计算，后续复用；保持decoder/FD/mmap句柄直到session关闭，缓存引用pinning、取消安全、onTrimMemory。JPEG普通区域与全图高精度路径按源能力决定，几何仅改变ROI映射，不因为滑块切换provider；首次确需全图开发排后台并保持已有帧，避免同步切换。RAW full-size开发在空闲/用户请求时后台进行，取消可感知、缓存IO节流；GPU/CPU预算按真机。FP16磁盘缓存仅全色域/HDR/负值/误差通过后采用，否则FP32。
- L0原图及2倍金字塔层，以屏幕物理像素选择LOD，512tile初始、256/1024对比。缓存原始线性tile（不依赖Edits），GPU texture atlas/array或尺寸池驻留；光色改变仅更新uniform、所有可见tile同revision在一次合成中显示。ROI包括逆几何映射和邻域halo。不同LOD同revision无缝替换，视口移动优先中心、邻边预取；按帧预算上传1–N块，不在UI线程上传大bitmap。使用单一GL compositor绘制base+tile+mask，Compose只画UI手柄；不要持续两套图像底层。CPU必要stage也按相同FrameSet原子合成。
- 适屏不激活无意义L0任务；重型full develop/图库缩略图后台worker优先级低，拖参/裁切时暂停或限速；不允许多个完整RAW开发同时争资源。图库内存LRU与磁盘cache保留，预取相邻一屏/±1图，取消出屏请求，验证同一照片改动后缩略图revision更新。快速切图不堵塞导航。
### C5. Compose与UI
Studio/EditorWorkspace/PhotoViewport/DetailTiles不应共同读取高频整个Edits；CommittedEdits、TransientParams、Viewport、CropDraft、Catalog分离，最小scope、draw/graphicsLayer延后读，stable key与真正不可变数据。滑块局部数值及时更新，历史提交每手势一次，保存异步；参数面板不因照片每帧更新重组。避免onSizeChanged→状态→layout循环；面板拖动仅更新clip/placement、不得重配Surface。对比记录Compose重组与layout时间；不要盲目改Compose为别框架。

## D. P0 裁切工具产品设计（替换GeometryPanel的边界滑块）
Adobe Lightroom移动端：拖动角/边柄调整选框、框内调整照片位置、比例预设、拉直/翻转/旋转。参考 https://helpx.adobe.com/ph_en/lightroom/mobile/crop-and-transform/crop-photos.html 与 https://helpx.adobe.com/lightroom/mobile/crop-and-transform/straighten-flip-and-rotate-photos.html 。清影采用直接选框，用户不需操作左/右/上/下数值。
- 一级工具“裁剪”打开独立 CropWorkspace，全照片（包含已裁去区域）Fit到画布、已编辑色彩保留；画布外暗背景，选框内清晰，外部35–50%中性黑遮罩，白色1–2dp框、四角L柄+四边中点柄，触摸命中半径24dp（不需视觉占满），3×3网格在操作时出现，可切换/隐藏。顶部取消、裁切、完成✓；底部一行比例（自由、原始、1:1、3:2、4:3、4:5、9:16、16:9）、锁比例、横竖互换、拉直（-45°～45°）、左右90°旋转、水平/垂直翻转、重置。透视/畸变放单独几何页，不挤占裁切主界面。删除四个边界slider，保留高级数值可选弹窗而非主操作。横屏左图右控件，选框与旋转不跳变。
- 交互：按角/边柄调整框，固定对侧锚点；自由比例独立轴；锁比例按原图实际像素坐标约束、角拖按投影长度、边拖保持垂直方向中心，达到可用边界时限制整个框而非分别clamp四边；框内拖动移动照片与框的相对位置（可定义为移动选框等价，保持一致），双指以手势中心缩放照片在框内，旋转时网格显示，双击回Fit不重置裁切。触控顺序角柄>边柄>框内拖动>双指导航；多指开始取消单指冲突，不切图、不触发原图长按；系统返回取消未提交draft。最小框边32原图px、屏幕可用命中范围，极小图适当处理。重置恢复完整图及几何默认值，不动光色和蒙版。
- CropDraft由原图正向坐标与变换矩阵组成，不直接修改model.edits。onEnter保存committed与viewport；onDrag只改局部draft state、裁切框绘制和GPU UV/矩阵，禁止每像素renderProfessional、tile cache invalidation、source重开、FBO resize、写历史。必要时后台先准备一次未裁切已显影base；拖框只移动遮罩和框；拉直仅GPU矩阵更新，显示未裁切内容，不混用已裁切CPU图。完成一次性生成新Edits、触发最终全管线并作为1条undo；取消恢复原Edits/viewport，重新打开裁切可恢复全图编辑框；导出只使用committed。
- 坐标：定义 full oriented source S、旋转/翻转/拉直后编辑平面 G、屏幕 V；统一 T_G←S、T_V←G 及逆映射，CropRect在G的连续像素坐标，输出尺寸由rect取整一次确定。默认约束裁切到有效图像域；拉直时将照片按最小覆盖比例扩展或限制框在旋转多边形内；透视/畸变使用逆变换与有效区域检查，不能简单用矩形clamp填重复像素。固定比例指最终输出宽/高，90°旋转后正确更新宽高/比例。输出每个像素中心经统一逆映射采样；GPU预览、CPU/ROI、水印尺寸、蒙版source坐标与全尺寸导出共享。原版本Geometry中先centered_crop再custom_crop再rotate，不能直接用新rect解释旧参数；引入versioned CropSpec v2与legacy适配器，旧Edits保留原行为直到用户重新裁切并明确迁移。优先用统一C++参考数学和Kotlin/GLES测试向量，不重复写三套不同规则。
- Lightroom式交互以用户需求为准；不宣称复制其私有渲染引擎。可参考darktable crop overlay/ROI结构；开源库仅借鉴手柄命中/约束，不直接使用会产生破坏性裁切bitmap的组件。

## E. 性能与裁切验收门槛
1. 每阶段独立commit和可回退APK；P0顺序B显示修复→D裁切交互→C2调度/单pass对照→C3专业GPU→C4高清统一→C5 UI→真机。若发现先后依赖可调整但须报告，不能把D延后至所有GPU迁移完成。停止继续增加AI、预设等功能。
2. 同一手机同图同效果，基线V2.2 vs V2.3 vs Lightroom相同交互（LR算法/参数不可视为数值等价，只比较用户操作呈现节奏），固定刷新率/热状态，各≥5次，随机顺序；JPEG/真实A7C II ARW，空Edits、Auto、Texture+Dehaze+EV、活跃mask、旋转+crop、100%。图库冷/热滚动、切图、pinch、平移、参数10s、裁切拖动10s、拉直、面板、长按对比。手机无ADB请用户安装基准APK，提供可导出性能诊断日志与简洁测试按钮；未取得真机实际present标DEVICE_REQUIRED，不宣称性能达标。
3. 目标：各关键操作按设备实际刷新周期准时帧≥95%，60Hz P95≤16.7ms目标（报告FrameTimeline deadline与应用/GPU耗时分开），滑块数值P95≤2刷新周期；实际图像变化present P95 JPEG≤50ms、RAW≤80ms、专业≤100ms，冷RAW开发另计，松手最终revision≤150/300ms。单独比较LR实测差距，不承诺相同FPS。若任一关键门槛失败，报告FAIL、具体瓶颈与下阶段修复，不提交“已全部完成”。
4. 裁切拖柄/框内拖动期间decode、JNI整图拷贝、source reopen、tile显影、FBO重分配、历史写入均0；拉直只矩阵与必要GPU绘制。遮罩、框和画面一致，无残影；取消/完成/撤销/重做/恢复正确。组合测试自由与8种比例、竖横图、EXIF1–8、旋转0/90/180/270、角度±3.48/±45、翻转、透视、既有mask、水印。源坐标彩条/标记棋盘随机至少1000组，框选择与导出同位置误差≤1源像素（明确像素中心），锁比误差≤1输出像素；边界及极小框无异常。预览Fit和100%对应原图全尺寸导出ROI（同参数采样），P99≤2/255目标，验证crop外中性背景及无混合revision，原图SHA不变。
5. 记录每个backend和tile session切换计数，拖参普通光色不得因Texture/Clarity/Dehaze活跃而回整图CPU（目标迁移完成后）；可视tiles无整图重复解码、无分辨率降级、无新旧帧混合；复用源数据。保持原有导出/EXIF/RAW/蒙版红色隐藏/水印等回归、10min soak、Java/native/PSS/GPU/IO峰值、16KB、ARM64。交付真机apk和原始perfetto/CSV/设备信息、前后录像、裁切测试截图与实际导出对照、错误复现报告、各阶段commit、未达标项。独立开发分支，Draft PR，不合并。
## F. 资料
- Adobe crop：https://helpx.adobe.com/ph_en/lightroom/mobile/crop-and-transform/crop-photos.html
- Adobe geometry：https://helpx.adobe.com/uk/lightroom/mobile/crop-and-transform/fix-geometric-perspective-in-lightroom-on-mobile.html
- Compose phases：https://developer.android.com/develop/ui/compose/performance/phases
- GPU profiling：https://developer.android.com/topic/performance/rendering/profile-gpu
- Perfetto：https://perfetto.dev/docs/data-sources/frametimeline
- darktable ROI/cache：https://github.com/darktable-org/darktable/blob/master/dev-doc/pixelpipe_architecture.md
- Android frame pacing：https://source.android.com/docs/core/graphics/frame-pacing （游戏库不是强制移植；先测GLSurfaceView/Choreographer现有路径）
