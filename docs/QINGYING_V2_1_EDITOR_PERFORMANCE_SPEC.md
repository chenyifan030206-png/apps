# 清影 V2.1 — 实机编辑器整改执行规格
日期：2026-12-08。状态：待实现。本文优先于 V2.0 中与编辑器布局、预览降级和面板拖动冲突的要求；不改变其余已实现功能。Codex 负责执行、源码定位、测试与交付，不重新决定产品结构。禁止用动画掩盖卡顿、用低清缩略图冒充实时编辑、以占位控件冒充实现。

## 0. 录像证据及范围
输入视频 02981994563dbf7d850d2ce2835a9e14.mp4，720×1054，约12.78秒；已抽样每0.5秒。0–1.5秒：阴影行上部裁切，底部历史操作和自动状态常驻；1.5–4.5秒：阴影/高光调节，数值变化；4.5–6秒：自动操作后画面和数值变化；6–7秒：长按出现修改前；7–10秒：滚动参数时白位/黑位部分裁切；10–12.8秒：面板升降伴随大幅照片缩放。测试素材是 L2060001.JPG，非 RAW。模糊和卡顿是用户报告的症状，录屏压缩、可变帧率及缺乏设备跟踪意味着不能从录像精确测得输入延迟或断言内部根因。保留已实现的原图对比、自动调节、图库及所有 V2 功能。

## 1. 阶段与边界
P0-A：基线追踪及路径定位；P0-B：渲染调度、GPU 资源和画质修复；P0-C：布局、面板与手势；P1：水印；P2：回归与实机验收。P0 未过不得将 P1 的完成当作整体完成。建立独立分支，记录当前 SHA、构建命令、真实 UI 技术栈、设备型号/刷新率、后端及资源限制。已有 CalibRaw 上游是 Rust/egui/wgpu，当前 fork 可能有变化，先核对 Cargo.lock、Gradle、JNI、渲染入口，不强制迁移 Compose，不升级依赖大版本。若有 Android 原生 Compose 外壳，才使用对应优化。不要覆盖用户未提交改动；不要自动合并主分支。

## 2. 性能基线：先定位再改动
- 用 release 或 profileable 非调试构建。同一设备、图片、参数范围、刷新率、温度及缓存状态。原照片若本地不存在，选择同分辨率同类型 JPEG 并明确不是原图；额外 A7C II ARW 实物文件（不同压缩模式以拥有的样本为准）。不要从录屏反向生成测试原图。
- 操作脚本：进入照片后预热5秒；连续阴影/高光/曝光左右拖动各5秒；快速反向；上下滚动参数；面板连续升降10次；长按原图10次；双击回中；横屏切换；切换照片；导出。每项至少5次，记录全部和中位数，保留异常。基线与修复后使用相同流程。
- 用 Perfetto FrameTimeline（支持时）、SurfaceFlinger、CPU scheduling、GPU completion、内存与 GC；native Rust 用 tracing + Android ATrace/JNI 适配真实路径；GPU timestamps 仅在 adapter 支持时启用并异步读取。不要在热路径同步等待计时结果。NativeActivity/surface 若 Macrobenchmark 无法完整计帧，保留 Perfetto 原始轨迹及自定义 present 记录，不声称 Android UI 指标覆盖全部 native surface。
- 加入轻量采样追踪事件：input_event, ui_frame, slider_update, state_revision, render_enqueue, render_start, stage_decode, stage_upload, stage_compute, stage_readback, gpu_submit, gpu_done, frame_present/actual_present, panel_drag, viewport_update, surface_configure, history_commit, persist_edit, histogram_update。每条含 monotonic 时间、photo_id（匿名）、session_epoch、revision、quality tier、texture 宽高、pending count。区分 GPU submit 与实际显示；若无法关联实际 present，单独标记代理时延，不冒称端到端。
- 计数器：decode_count、source_upload_count、texture_alloc_count、pipeline_create_count、bindgroup_create_count、surface_reconfigure_count、stale_drop_count、max_pending、readback_bytes、IO writes、peak RSS/native heap/GPU 可测内存。保存 baseline/after CSV、trace、APK SHA。
- 优先排查：滑动时是否每次重解码/重采样；CPU Bitmap→GPU→CPU→GPU 往返；同步 JNI/IO/device.poll wait；拖动中每帧换纹理/降采样；整棵 UI 重建或 egui 多 pass；面板高度进入渲染缓存 key；每次变化重新算直方图、持久化和撤销；GPU 队列积压。上述是待验证假设，必须提交源码路径:行号、trace和改动依据。

## 3. 渲染架构（强制）
### 3.1 状态拆分
保留现有实际数据模型，语义分为 PhotoSession（photoId/epoch、源纹理、orientation/profile）、EditCommitted（持久化参数）、EditDraft（拖动中的参数与递增 revision）、Viewport（缩放/平移/面板可用矩形）、UiState（工具选择、面板、列表滚动）、ExportSpec（水印/尺寸/质量）。Viewport/UI 不得触发图像开发重算。原图比较只改变显示源，不修改参数。一次拖动只创建一个事务，commit 后异步保存，cancel 回滚；应用退出/切图必须正确 flush 或持久化事务，不能静默丢失。

### 3.2 资源和依赖缓存
按源文件身份/解码配置/profile/工作色彩空间缓存高精度源图，EXIF方向处理一次；按阶段依赖缓存 RAW开发、全局光色、局部/细节、输出显示。色温若位于 RAW 上游则只使其下游失效；高光/阴影等只使实际依赖阶段失效；不要误复用不相容缓存。曝光、高光、阴影、对比度等优先在常驻 GPU 纹理上使用现有 shader、uniform 更新与必要计算 pass；不重建 shader pipeline 或每次 load_texture；不要新增近似 shader 导致与导出不一致。wgpu queue.write_buffer 与预分配 ring/dynamic offset（遵守 alignment 和 in-flight 生命周期），复用 bind group、pipeline、sampler、ping-pong texture。UI与图像若同设备，优先 egui_wgpu 原生 texture 注册/更新或 paint callback 直接采样 GPU output，避免 readback→Bitmap→upload；仅在架构不能共享时提供可测兼容路径，不在 UI 等 GPU fence。需遵守当前 wgpu 版本和纹理格式/usage 要求，不照搬最新 API。

### 3.3 最新值优先调度
输入每次立即更新滑块和数值；按 display tick 合并 EditDraft，绝不对视觉预览使用拖完才触发的长 debounce。渲染队列至多 1 个运行任务＋1 个可覆盖 pending（后台导出另行低优先级调度，不阻塞编辑）；运行中的 GPU work 通常不能取消，允许完成但过期结果不能覆盖新版本。结果附带 photo_id, epoch, revision, tier, viewport generation（仅视口相关任务）。当用户连续拖动，允许展示同会话下比已显示 revision 更新的中间结果，避免因每帧都落后最新输入而永远没有新图；不得回退 revision、不得跨照片、不得用旧草稿覆盖提交后的最终结果；同 revision 仅允许质量升级。松手提交最新 revision，最终结果必须呈现。优先直接 GPU 按帧更新；异步重操作使用上述 mailbox。伪代码：
```
on_drag(v): draft=update(v); rev+=1; ui_request_repaint(); latest.replace(snapshot)
on_tick(): if !busy && latest.exists(): dispatch(latest.take())
on_result(r): if same_session && r.rev>=displayed_rev && compatible(r) && !quality_regression(r): publish(r)
              busy=false; wake_render_loop_if_pending()
on_end(): commit_one_transaction(); request_final_quality(latest_revision); persist_async()
```
交互期禁止全量同步磁盘写、直方图 readback、EXIF 再解析、重新解码、GPU pipeline 编译。直方图节流5–10Hz异步，松手补最终统计。重型降噪/AI 蒙版/导出不与轻量光色拖动争抢关键路径；明确取消/暂停策略。若 GPU 不支持必要功能，兼容模式可使用低成本固定预览但在进入编辑器时明确提示，不每次拖动先糊再清。

### 3.4 消除模糊闪烁（本轮覆盖 V2.0 的激进降分辨率设计）
进入编辑器预先建立屏幕物理像素级预览纹理：Fit 时目标尺寸至少等于照片实际显示像素范围（考虑 devicePixelRatio/pixels_per_point 和方向），以 GPU 内存预算限制；通常无需整张 33MP 图作为每帧预览。预览容量按当前方向下可能最大的画布尺寸预留，面板升降不改变纹理尺寸。普通光色拖动前、中、后保持同一尺寸/采样器/源层级，不能主动换成512px分析缩略图，也不能临时显示原始 JPEG thumbnail、黑屏或渐隐旧图。渲染到后备纹理，完成后原子替换，保留上一张有效帧直到新帧就绪。Fit/缩放只用 GPU sampler 采样，避免每次双线性反复缩放 CPU 图。100%查看使用区域 tile/mipmap，按缩放阈值滞回和手势结束触发；新 tile 就绪后替换，不能把高分辨率退回低分辨率。若重型操作确实超预算，优先降更新频率而非频繁降空间分辨率；最终全分辨率导出保持原算法。验证预览的采样方式、色彩空间、曲线与导出一致；JPEG桥梁细线/文字/边缘用固定参数回归并记录纹理尺寸和截图，避免把高光/纹理本身改变当成模糊。

## 4. Lightroom 交互重构（清影自己的实现，不照搬品牌外观）
依据 Adobe 2026-06-05 手势文档和 workspace：长按图像前后对比、双击滑块复位、滑块旁微调、上滑打开最近编辑工具、下滑关闭、编辑与评分分离。实际 LR GPU 调度未知，不宣称其内部算法。以下尺寸为设计规范，dp 或 egui 对应逻辑单位，通过 density/pixels_per_point 适配，不按录像像素硬编码。

### 4.1 三种竖屏状态
A 浏览/编辑入口：顶栏 48–56dp，返回、撤销/重做（紧凑图标或合并历史菜单）、导出、更多；文件名/RAW类型/星级归入信息或选片模式，不常驻挤占。底部一级工具栏 56dp：自动、预设、裁剪、编辑、蒙版、更多；无永久状态条。照片点击隐藏工具/查看纯图，保留返回手势与恢复入口。
B 编辑：点编辑进入二级分类 光线/色彩/效果/细节/光学（曲线、HSL在对应分类）；二级栏替代一级栏，不叠加两整排；返回/关闭工具可见。光线六项：曝光、对比度、高光、阴影、白色、黑色。面板顶部拖动把手 24dp 命中区，分类 48dp，参数行 48–56dp；数字右对齐、名称左对齐、细轨道2–3dp，零点明显，拇指圆点约12–16dp，整体命中至少48dp。文字中性，金色仅选中/当前操作。常规面板保证至少3个完整参数（正常手机可用高度），不足时切为单参数模式或全展开；展开尽量显示6项，滚动区独立裁剪；不可有顶/底半行被固定工具条覆盖。列表边缘自然滚出可以，但停止位置不遮挡控件。固定底部仅一个返回/分类栏，删除撤销/重做/重置常驻横条，组复位在工具菜单，自动已应用状态短时 toast 或小标记，绝不占额外一行。
C 单参数沉浸：从参数行点击名称/专用按钮进入，或在拖动时只高亮正在调整项（默认拖动不改变布局）；单参数标尺位于照片下方，底部显示当前工具的参数切换，点击返回恢复列表与原滚动位置。曝光显示 EV（0.05 粗调、0.01精调）；其余光线/色彩归一化参数可映射为 -100~100（必须核对当前单位和范围，不盲乘100）；精确输入、双击滑块拇指复位、点击两侧微调、零点轻触觉反馈（越过时一次）；禁止长按参数误触整图对比。
自动：独立一次性操作，不是默认选中的编辑页；打开照片恢复已有参数与最近工具（新照片默认中性设置）；应用自动后可查看实际变更、撤销及继续手动编辑，保持上版算法和修复，不在本轮重写 AutoTone。

### 4.2 底部面板拖动（重点）
设可用内容高度 H（扣除状态/导航 inset 与顶栏），收起态仅工具栏，常规高度约 35–45%H（满足至少3行与分类栏），展开约 55–65%H（不压缩画布至不可用；极小窗口单参数/全屏面板）。预计算锚点，旋转后重算。手指拖动只更新 panel_offset 与画布 display rect，保持 surface/backing texture 固定，不在每个 delta 重算开发、不写 edit state。egui：每帧 UI 仍会执行布局，隔离绘制成本；缓存文本布局、图标、静态数据，使用固定区域/clip rect/独立 ScrollArea，避免不必要的 request_discard、多次 layout pass 和 texture 更新。可用 painter/局部绘制的 panel 平移，不每帧销毁组件；如现有实现为 Compose 才用 placement/draw 阶段读状态、graphicsLayer translationY、稳定参数与嵌套滚动。拖动时基于起始尺寸计算照片目标矩形并用 GPU transform 连续插值（Fit 允许连续适配；用户放大态保持图像中心及相对缩放，不强制回 Fit），不得每帧解码或 surface.configure。手指释放根据距离/速度选最近锚点，180–240ms critically damped 或无过冲短动画；立即反向可打断。系统减少动画设置下直接吸附。动画不是遮掩渲染问题的手段。
手势 ownership：PointerDown 命中 handle→panel drag；命中 slider→水平拖动，超过 touch slop 后锁方向；参数列表垂直滚动独立，列表到顶且继续下拉才将剩余 delta 交给面板；画布命中→照片手势。统一 pointer_id 和 cancel，避免双重消费；面板拖动时禁止滑块/原图手势。双指优先 zoom/pan，单指长按原图保持同一 transform；原图纹理预先缓存；抬起/cancel/失焦立即退出对比。双击画布回中 Fit，保留裁剪和编辑。

### 4.3 横屏
左侧画布、右侧工具参数区，右栏宽度默认约320dp（范围 280–420dp 并受屏宽约束），底部不重复竖屏工具条；窄横屏时可折叠右栏。拖分隔线复用 panel offset/viewport transform，手势释放才提交布局偏好。屏幕旋转保留 photo/session/edit/history/tool/scroll/zoom anchor；仅实际 surface 尺寸改变才重配 surface，一次事件合并，不能每次面板移动配置。安全区、字体缩放、手势导航和小屏全覆盖；对320/360/393/480dp宽、横屏、平板做截图验收。

## 5. 水印（P1，独立输出层）
入口：导出→添加水印（默认关闭，记忆用户预设而非自动盖章）→选择预设/自定义→全屏预览→应用；在编辑更多菜单可预览水印但不常驻工具栏。支持批量，每张用自己的元数据；每张可手工覆盖。水印独立于 EditState 的色彩开发，不烧进原始文件，不受曝光/曲线/锐化调整，不影响无水印导出。三类：图内文字、图内自定义透明PNG、外边框信息条。模板用原生文本排版，不截图 UI。
内置 6 套（品牌文字使用普通可授权字体，非官方联名；官方 logo/字体需另外核验权利，不默认分发）：
- Sony Alpha 极简白：白色底栏、左 Sony A7C II（真实机型动态替换）、右焦距/光圈/快门/ISO，左第二行镜头可选；黑灰文字，橙色细线可选。
- Sony Alpha 深色：深灰底栏、白字、橙色细分隔；同上布局。
- Sony 拍摄签名：右下图内两行文字，第一行相机型号，第二行参数，默认75%不透明度；无边框。
- Leica 风格白框：四周留白，底部中间摄影者/真实机型，上下分层信息，左侧可选小红色几何点（不复刻官方圆标或签名字体）；与官方无关联。
- Leica 风格黑框：黑白摄影风格，黑边框，米白文字，底栏以照片参数和摄影者为主。
- 清影 Gallery：通用无品牌简约白框或图内版权，自定义签名。
真实 EXIF 是默认数据源：Make, Model, LensModel, FocalLength, FNumber, ExposureTime, PhotographicSensitivity/ISO, DateTimeOriginal。读取原文件元数据缓存；Rust existing metadata/RAW reader 优先，Android ExifInterface 作兼容，支持的 RAW 类型实测。Sony ILCE-7CM2 可映射 Sony A7C II；未知型号保留原值，不能按模板假定相机。曝光时间小于1秒优先保留原分数或合理化简（1/250 s），大于等于1秒显示秒；f/2.8、35 mm、ISO 400。数据缺失隐藏相应段落和分隔符，允许手工输入并标记为覆盖，不伪造。不默认显示 GPS、序列号和精确拍摄时间，元数据剥离与可见水印分别处理。Sony照片选徕卡模板时保留真实Sony型号或用户明确改成非设备的摄影签名，不自动宣称 Leica 拍摄。

### 5.1 布局算法
WatermarkSpec：enabled, template_id/version, mode, anchor(9点), offset_x/y(normalized), font_id,size_ratio,color,opacity,shadow,rotation,margin_ratio,border_ratio,footer_ratio,background,fields[],custom_text,logo_asset_id,logo_scale,overrides。模板JSON版本化，资源以授权清单管理。默认无边框叠加文字字体大小 = short_edge×0.025，margin = short_edge×0.025；图内限制在安全区域。外框 B=round(0.025×min(W,H))，footer F=max(round(0.09×min(W,H)), text_block_height+2B)，初始白条模板 B=0、F约0.08×短边（按文字测量增加）。输出尺寸 (W+2B,H+2B+F)，原图 (B,B) 处，无拉伸；用户选择固定输出长边时先求最终框尺寸并等比缩放整张结果，明确UI中输出尺寸含边框。长文本两行/自适应字体/省略，不能与右列重叠；以文本 shaping 的测量结果计算左右槽位，中文/英文混排、缺字 fallback；使用可分发字体，记录许可证。九宫格锚点支持自由拖动、对齐吸附、比例缩放和旋转；透明PNG按 alpha 合成，不能拉伸，限制解码尺寸，用户资源本地保存。图像缩放、裁剪、旋转后重新以最终画布坐标布局。预览与导出同一布局函数（归一化坐标），先图像开发/裁剪/目标色彩转换，再在输出合适工作空间合成水印和边框，再编码；正确处理 sRGB/ICC/HDR（HDR若不支持明确限制为SDR导出，不暗中变色）。全分辨率按 tile/scanline 或现有导出管线合成，避免额外多张巨型位图。输出 JPEG/PNG 与当前导出支持格式，保留或删除EXIF依用户设置，修正 orientation/dimensions；新文件命名冲突处理，不改原文件。预览/导出不重复添加水印。

## 6. 测试验收矩阵（目标不是实测结果）
以目标设备当前刷新周期 T=1000/Hz ms 为基准；同时报告60Hz绝对参考。目标：普通JPEG Fit 光色拖动 UI帧准时率≥95%，参数反馈 p95≤2T，图像输入到实际呈现 p95≤50ms（若无法关联 actual present，报告代理指标而非伪造通过）；RAW Fit 目标≤80ms，仍需稳定清晰；释放后普通光色最终画面≤150ms，RAW≤300ms（重型工具另列）；面板拖动 UI准时率≥95%，无>100ms的可见冻结；不以60fps平均值替代p95/p99与jank。低端设备若未达标，列阻塞与实测，不调低阈值冒称通过。对同一设备与前版 LR 可选独立实测，保持相同照片、Fit、操作、温控、刷新率；报告 Lightroom 版本、输入脚本、外部高速录像/帧轨迹限制；不能声称已经达到LR流畅度，除非完成可比实测。native surface需验证FrameTimeline是否覆盖。
- T01：曝光、高光、阴影来回拖动10秒，数值连续、图像无倒退、无明显糊清切换；热路径 decode/源图上传/pipeline 创建均0（预热后），pending≤1，纹理尺寸不降级。
- T02：面板升降10次，纯布局手势图像开发请求/源上传/纹理重分配/surface.configure 均0；滑块不误触；无剪切遮挡，Fit画布连续变化。
- T03：快速拖动＋切图＋返回＋后台恢复，旧结果不串图；一次拖动一次历史，最终值与导出一致。
- T04：长按对比10次，恢复状态正确；双击回中不改裁剪、EXIF和编辑值；旋转10次状态保留。
- T05：JPEG、A7C II ARW、EXIF旋转、无EXIF、长文本、横/竖/方图、不同导出尺寸，六套模板均实际输出，预览布局一致、无裁切/拉伸、批量每图参数不同；水印关闭与原导出像素结果一致（比较解码后或同配置确定性编码）；原文件哈希不变。
- T06：相册、星级、筛选、自动调整、已有蒙版/曲线/历史回归；内存稳定，连续切图/编辑/导出无崩溃，记录峰值和10分钟稳态变化。
- T07：布局截图和可访问性：320/360/393/480dp、横屏/平板、字体1.0/1.3/1.5，控件目标48dp、底栏避开系统 inset；无固定区域遮挡。所有测试注明真机/模拟器/单元；没有设备明确 NOT_RUN，不标通过。

## 7. 交付
按阶段独立commit：baseline trace → render scheduler/cache → editor layout/gesture → watermark → regression。提交 docs/V2_1_DIAGNOSIS.md（录像现象、根因和源码行号、baseline/after）、docs/V2_1_TEST_REPORT.md（表格逐项 PASS/FAIL/NOT_RUN，原始CSV/trace位置）、APK+SHA256、截图（竖/横/单参数/六水印）、与原录像同操作顺序的新录像。记录未达目标、兼容路径、资源许可。若本地 GitHub remote 指向清影且有权限，推独立分支并创建 Draft PR；不得向无关仓库提交，不合并主分支。完成后由作者实际体验审核。

## 8. 已核对的资料（用途，非代码无条件复用）
- Adobe 移动端手势：https://helpx.adobe.com/lightroom/mobile/get-started/gesture-controls-in-lightroom-for-mobile.html
- Adobe 编辑工作区：https://helpx.adobe.com/lightroom/mobile/get-started/workspace-overview.html
- Adobe 2023 界面重构说明：https://blog.adobe.com/en/publish/2023/07/26/adobe-photoshop-lightroom-has-new-mobile-interface-make-editing-even-easier-on-go
- Adobe 光线面板：https://helpx.adobe.com/lightroom/mobile/adjust-light-and-color/adjust-light-in-photos.html
- Adobe 水印：https://helpx.adobe.com/lightroom/mobile/share-save-and-export/add-watermarks-to-photos.html
- CalibRaw 上游：https://github.com/Duecki1/CalibRaw （核对 fork/commit/许可证，避免大规模同步覆盖已有修改）
- egui renderer：https://github.com/emilk/egui/blob/main/crates/egui-wgpu/src/renderer.rs ; https://docs.rs/egui/latest/egui/struct.Context.html
- wgpu Queue：https://docs.rs/wgpu/latest/wgpu/struct.Queue.html
- Android slow rendering：https://developer.android.com/topic/performance/issues/render ; https://developer.android.com/studio/profile/jank-detection
- Perfetto：https://github.com/google/perfetto/blob/main/docs/data-sources/frametimeline.md
- Macrobenchmark：https://developer.android.com/topic/performance/benchmarking/macrobenchmark-metrics
- EXIF：https://developer.android.com/reference/androidx/exifinterface/media/ExifInterface
- 水印项目： https://github.com/shiraijikuu/camera-watermark （机型映射、批量和模板）；https://github.com/go-farther-and-farther/photo_watermark （信息条、边框）；https://github.com/EllarDomme/HUAWEI_P9_Leica_Watermark_Tool （模板交互参考）。逐项核验代码、字体、图片和商标权利，不直接捆绑未授权资产。
