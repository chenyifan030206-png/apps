# 功能对照与验收

状态使用 NOT_STARTED、IN_PROGRESS、IMPLEMENTED、TESTED、BLOCKED。TESTED 仅用于已经在普通照片及 RAW 上产生像素变化并通过原尺寸导出的功能。设备性能与界面验收单独记录。

| Lightroom 对应模块 | 状态 | 清影算法和界面 | 普通照片 / RAW | 预览及输出测试 | 性能和限制 |
| --- | --- | --- | --- | --- | --- |
| 光线 | TESTED | 线性曝光 −5 至 +5 EV，基础对比、阴影、高光和不同亮度门控的白色、黑色 | 两类 | 专业管线 PNG 对照及控件响应 | 未测真机帧率 |
| 影调范围、曲线 | TESTED | 五通道分段线性、四区参数曲线、压缩、直方图、触控增删改 | 两类 | 曲线参与完整专业管线输出，状态往返 | 单项设备操作待验收 |
| 色彩混合、黑白、点颜色 | IMPLEMENTED | 八色平滑窗口、OKLab、黑白权重，点颜色范围和反选 | 两类 | HSL 参与组合导出 | 颜色与白平衡取样已接入；逐工具验收待补 |
| 色彩分级 | TESTED | 四个 OKLab 色轮、三向界面、混合和平衡、肤色及亮部保护 | 两类 | 与完整管线一起验证输出 | 真机拖动响应未测 |
| 纹理、清晰度、去朦胧 | TESTED | 多尺度边缘感知、独立中尺度亮度带和有效暗分量雾幕估计 | 两类 | 各工具代理变化及组合导出 | 极限参数与实景矩阵不足 |
| 效果与颗粒 | TESTED | 暗角、程序噪声、软光、Bloom、Halation、褪色和柔焦 | 两类 | 颗粒确定性及组合导出 | 逐效果极限和跨分辨率标定待测 |
| 细节 | TESTED | 边缘加权局部锐化、亮度和色度分支独立 | 两类 | 锐化和降噪各自变更及组合导出 | 100%查看、RAW域AI降噪未实现 |
| 自动 | IMPLEMENTED | 六个统计策略、可编辑参数、强度与分组接受 | 两类 | 合成明暗输入响应和持久化测试 | 主体及天空模型待验证 |
| 预设与历史快照 | IMPLEMENTED | 60 项预设、实时缩略图、自定义预设、分组应用、三维 LUT、部分 XMP、持久版本 | 两类 | JPEG 和 DNG 分别校验 60 项缩小图；配方交换用例通过 | 预设逐个原尺寸导出、用户界面往返待测 |
| 手动蒙版 | IMPLEMENTED | 几何、范围、画笔、多边形，图层合成与局部控制，原图坐标 | 两类 | JPEG/DNG 检查范围外保持、可见性、旋转坐标和持久化 | 边缘感知细化和逐工具验收待补 |
| AI 人像区域 | IMPLEMENTED | MediaPipe 人物及人像背景、头发、身体与面部皮肤、衣物，离线推理与覆盖层持久化 | 两类共用输入代理 | 普通人像 JPEG 检查人物、发丝与面部皮肤的差异、局部合成和重开状态 | 实拍 RAW 人像、真机边缘验收待补 |
| AI 通用主体、物体、天空与五官 | NOT_STARTED | 候选分析见 AI 模型评估 | — | — | 需要对应识别类别与检验样本 |
| 仿制、手动修复 | IMPLEMENTED | 原图坐标采样、半径、羽化、透明度与低频偏色补偿 | 两类 | JPEG 自由裁剪与仿制导出 | AI 消除、人像自动局部处理、深度估计待实现 |
| 手动几何 | IMPLEMENTED | 自由及固定比例裁剪、拉直、旋转、翻转、水平和垂直透视、径向畸变 | 两类 | 旋转与蒙版对齐；JPEG 自由裁剪输出 | 引导线、Lensfun、横向色差和镜头暗角配置待接入 |
| 参考图、摄影意图及组图匹配 | IMPLEMENTED | 独立照片统计生成可编辑的曝光、白平衡、曲线、HSL、色轮；参考图并排预览 | 两类 | 来源亮度、参数往返和照片自适应计算测试 | 组图系统选择器与连续使用待验收 |
| sRGB、Display P3、Adobe RGB 输出 | IMPLEMENTED | 目标工作转换、编码传递函数与嵌入 ICC | 两类 | JPEG、PNG、TIFF 各覆盖两种新增配置 | 专业调整在 SDR 显示参照色域执行；视效和色差未做真机验收 |
| HDR 编辑、显示与导出 | BLOCKED | 场景输入可走 SDR 高光压缩 | 两类 | 既有 Radiance HDR 解码回归 | Ultra HDR 处理、兼容显示和真机 HDR 测量待完成 |
| GPU、多级预览和导出 | IN_PROGRESS | 基础调整保持现有 GLES，专业调整在共用 CPU 路径执行 | 两类 | Research APK 路径已通 | 专业 GPU、纹理缓存和真机 P95 待测 |

技术参考包括 [Adobe 光线工具](https://helpx.adobe.com/lightroom/mobile/adjust-light-and-color/adjust-light-in-photos.html)、[darktable 影调均衡器](https://docs.darktable.org/usermanual/development/en/module-reference/processing-modules/tone-equalizer/)、[色彩均衡器](https://docs.darktable.org/usermanual/development/en/module-reference/processing-modules/color-equalizer/) 和 [色彩平衡 RGB](https://docs.darktable.org/usermanual/development/en/module-reference/processing-modules/color-balance-rgb/)。
