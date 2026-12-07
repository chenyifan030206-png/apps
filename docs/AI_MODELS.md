# 离线模型评估

当前应用提供手动蒙版、范围蒙版、自动调色、手动修复与仿制。应用包含的自动调色基于统计分析，未随 APK 分发模型权重。

| 所需能力 | 候选与工程边界 | 状态 |
| --- | --- | --- |
| 人像与人体部位 | MediaPipe 多类自拍分割可区分头发、身体皮肤、面部皮肤、衣物等训练标签。眼睛、牙齿、眉毛、唇需要专门的人脸解析模型与独立的标注验收。 | 未集成。候选运行时已有 16 KB 版本，项目内实际模型、打包和真机边缘验收尚未完成。 |
| 主体、天空、物体与背景 | 点击选区可评估 Interactive Segmenter。语义天空、自动主体与背景需要对应模型与失败样本，不能复用自拍标签。 | 未集成与验证。 |
| AI 消除 | LaMa 是候选填补架构。端侧需转换并验证权重、输入尺寸和跨块接缝。手动修复可解决小面积问题。 | 未完成端侧模型转换、调度与实拍验收。 |
| 深度虚化 | Depth Anything V2 Small 权重采用 Apache 2.0，大型变体的权重条款不同。相对深度还需遮挡处理、边缘细化与点扩散函数验证。 | 未完成模型接入和真实设备验证。 |

当前测试环境仅枚举到模拟器，无法取得 ARM64 手机的推理耗时、温控、大图内存和真实 HDR 屏幕结果。候选软件的许可证不自动覆盖全部权重及训练素材，集成后应记录逐项来源和哈希。

官方参考包括 [MediaPipe Image Segmenter](https://ai.google.dev/edge/mediapipe/solutions/vision/image_segmenter)、[Interactive Segmenter](https://ai.google.dev/edge/mediapipe/solutions/vision/interactive_segmenter)、[16 KB 支持的 MediaPipe 版本说明](https://github.com/google-ai-edge/mediapipe/releases/tag/v0.10.26)、[LaMa](https://github.com/advimman/lama) 和 [Depth Anything V2](https://github.com/DepthAnything/Depth-Anything-V2)。
