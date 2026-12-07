# 第三方许可证

应用源码的最终开源或闭源发行方式待用户决定。

- LibRaw `b94e53da2e0a0a9ea9f5d0b003f1b72a298520c3` 提供 LGPL-2.1 或 CDDL-1.0 选择。研究 APK 使用静态链接。对外发行前需确定所采用条款，按其要求处理对应源代码、通知以及适用的重新链接义务，或者评估动态链接方案。[LibRaw 版权说明](https://github.com/LibRaw/LibRaw/blob/b94e53da2e0a0a9ea9f5d0b003f1b72a298520c3/COPYRIGHT)
- libjpeg-turbo `7723f50f3f66b9da74376e6d8badb6162464212c` 使用其 IJG、Modified BSD 和 zlib 许可证组合。源码和许可证由锁定的 checkout 提供。[libjpeg-turbo 许可证](https://github.com/libjpeg-turbo/libjpeg-turbo/blob/7723f50f3f66b9da74376e6d8badb6162464212c/LICENSE.md)
- AndroidX、Compose 和 Kotlin 依赖主要采用 Apache-2.0。完整传递依赖清单可用 `gradle :app:dependencies --configuration debugRuntimeClasspath` 生成。正式分发前逐项复核许可证及声明。
- CalibRaw 保留于独立上游 checkout。研究版源码未引入 CalibRaw、darktable、RawTherapee 或 ART 实现，APK 未打包其代码或 AI 权重。[CalibRaw 许可证](https://github.com/Duecki1/CalibRaw/blob/1ceae7f06bb84ad818fc36c9b2c423a9b42ce9f2/COPYING)
- 公共 RAW 样本用于测试，未随 APK 打包。样本编号与许可证见兼容矩阵。

## 照片格式扩展

- LibTIFF 4.7.2 为 BSD 风格许可证，libpng 1.6.56 为 PNG Reference Library License 2，Little CMS 为 MIT。stb_image 提供 MIT 或公有领域选项。
- OpenJPEG 为 BSD-2-Clause。libjxl 为 BSD-3-Clause，其锁定的 Brotli、Highway 和 SkCMS 子模块分别提供 MIT、Apache-2.0 与 BSD-3-Clause 许可证。
- 版本和提交由 `scripts/fetch-deps.ps1` 锁定。第三方源码 checkout 提供相应原始许可证。

Professional 预览版沿用以上第三方库，使用现有 Little CMS 生成输出 ICC 配置。内置预设为项目原创参数。未分发 Adobe 预设。

MediaPipe Tasks Vision 0.10.29 和 Google 的 MediaPipe 多类自拍分割模型使用 Apache License 2.0。APK 包含许可证副本，模型来源与哈希见 [AI 模型评估](AI_MODELS.md)。
