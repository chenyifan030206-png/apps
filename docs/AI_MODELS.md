# 离线模型评估

当前应用提供手动蒙版、范围蒙版、自动调色、手动修复与仿制。自动调色使用照片统计。APK 内置 Google MediaPipe 256 × 256 多类自拍分割模型，在 CPU 上离线运行。

| 所需能力 | 候选与工程边界 | 状态 |
| --- | --- | --- |
| 人像与人体部位 | MediaPipe 多类自拍分割可区分头发、身体皮肤、面部皮肤、衣物等训练标签。眼睛、牙齿、眉毛、唇需要专门的人脸解析模型与独立的标注验收。 | 已接入 MediaPipe Tasks Vision 0.10.29。人物、人像背景、头发、身体皮肤、面部皮肤及衣物具有单独入口。4 KB 与 16 KB 模拟器通过人物／头发／面部皮肤的输出、局部像素修改与持久化测试。眼、眉、唇与牙齿仍需相应模型，真机边缘验收待完成。 |
| 主体、天空、物体与背景 | 点击选区可评估 Interactive Segmenter。语义天空、自动主体与背景需要对应模型与失败样本，不能复用自拍标签。 | 未集成与验证。 |
| AI 消除 | LaMa 是候选填补架构。端侧需转换并验证权重、输入尺寸和跨块接缝。手动修复可解决小面积问题。 | 未完成端侧模型转换、调度与实拍验收。 |
| 深度虚化 | Depth Anything V2 Small 权重采用 Apache 2.0，大型变体的权重条款不同。相对深度还需遮挡处理、边缘细化与点扩散函数验证。 | 未完成模型接入和真实设备验证。 |

当前测试环境仅枚举到模拟器，无法取得 ARM64 手机的推理耗时、温控、大图内存和真实 HDR 屏幕结果。候选软件的许可证不自动覆盖全部权重及训练素材，集成后应记录逐项来源和哈希。

所用 FP32 权重 SHA-256 为 `c6748b1253a99067ef71f7e26ca71096cd449baefa8f101900ea23016507e0e0`，与公开镜像所列的官方 Google 权重一致。模型输出转为 96 × 96 置信度图并随蒙版存储；旋转、裁剪和导出均读取原图归一化坐标。96 × 96 存储会限制细发丝与边缘保真。参见 [Google 模型卡](https://storage.googleapis.com/mediapipe-assets/Model%20Card%20Multiclass%20Segmentation.pdf) 和 [权重哈希记录](https://huggingface.co/litert-community/MediaPipe-ImageSegmenter-Selfie-Multiclass)。

官方参考包括 [MediaPipe Image Segmenter](https://ai.google.dev/edge/mediapipe/solutions/vision/image_segmenter)、[Interactive Segmenter](https://ai.google.dev/edge/mediapipe/solutions/vision/interactive_segmenter)、[16 KB 支持的 MediaPipe 版本说明](https://github.com/google-ai-edge/mediapipe/releases/tag/v0.10.26)、[LaMa](https://github.com/advimman/lama) 和 [Depth Anything V2](https://github.com/DepthAnything/Depth-Anything-V2)。
