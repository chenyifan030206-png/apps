# 照片格式兼容矩阵

Android 研究版可从系统文件选择器导入普通照片和相机 RAW。导入根据文件内容识别格式，常用 RAW 扩展名提供补充提示。预览、撤销、裁剪和导出走同一套编辑工具。

| 输入 | 解码路径与范围 |
| --- | --- |
| JPEG、PNG、WebP、BMP、GIF、ICO | Android ImageDecoder。动画编辑首帧 |
| HEIC / HEIF、AVIF | Android ImageDecoder，具体编码和位深取决于设备；Android 15 模拟器验证了静态 HEIC 和基线 AVIF |
| TIFF / BigTIFF | LibTIFF。测试覆盖 JPEG 压缩、16 位灰度 LZW、方向校正。连续 RGB 或灰度行保留受支持的 16 位样本，其他布局由 LibTIFF RGBA 转换。多页 TIFF 编辑第一页 |
| JPEG 2000（JP2、J2K） | OpenJPEG。支持已验证的 RGB JP2 容器和裸码流，以及解码器支持的灰度、RGB、sYCC |
| JPEG XL | libjxl。动画编辑首帧 |
| TGA、PSD、PPM、PGM、Radiance HDR | stb_image。PSD 读取文件中的合成图，Netpbm 覆盖二进制 P5/P6 |
| 相机 RAW | LibRaw 完整传感器解码。Sony A7C II 及多品牌样本在下表列出 |

Android 系统格式能力参见 [Android 支持的媒体格式](https://developer.android.com/media/platform/supported-formats)。HEIF/AVIF 在部分 Android 版本或设备上会受系统解码器限制。

| 已用实拍样本验证的 RAW | 相机 |
| --- | --- |
| ARW | Sony A7C II，5 份原有样本 |
| CR2、CR3 | Canon EOS 7D、EOS R6 |
| NEF、RAF、ORF | Nikon D2H、Fujifilm FinePix S5000、Olympus E-10 |
| RW2、PEF、SRW | Panasonic DMC-LX7、Pentax K10D、Samsung NX500 |
| DNG | Blackmagic Micro Cinema Camera |

导出可选 JPEG、PNG、16 位 TIFF，遵循当前裁剪。PNG 和 TIFF 保留支持的透明通道，预览和 JPEG 将透明内容合成在白底上。普通照片按显示参照值处理，曝光等控件仍在线性工作空间运算。RAW 与 Radiance HDR 走高光压缩。Professional 预览版提供 sRGB、Display P3 和 Adobe RGB 输出。

当前上限为 4500 万像素及 256 MB 原始文件。未逐一覆盖所有厂商的历史机型、RAW 压缩模式、专有格式、PSD 图层结构或动画序列。仓库保留 [相机 RAW 样本的细分验证](RAW_COMPATIBILITY.md)。

## 0.2 验证

测试工程使用 19 份实际编码的普通照片，涵盖透明 PNG、带透明度的 JPEG XL、带方向标签 JPEG、动画 GIF、16 位 TIFF、JPEG 压缩 TIFF、JP2 和 J2K。还使用 14 份真实 RAW，覆盖表列 10 种扩展名。输入通过预览、实际参数修改和输出尺寸检查。JPEG、PNG 与 16 位 TIFF 均经导出和重新导入验证，另验收了裁剪、PNG 透明度和 TIFF 位深。

使用 Android 15 x86_64 的 4 KB 和 16 KB 页模拟器运行相同的 6 项仪器化测试。另外在 4 KB 模拟器通过文件选择器导入 7008 × 4672 JPEG，调整曝光并导出原尺寸 PNG，使用 Pillow 复读并检查了图片完整性。ARM64 包含在 APK 内并完成包内对齐检查，真机运行待验证。

使用 `python scripts/fetch-fixtures.py <目录> --vendors` 获取经 SHA-256 校验的实拍样本。安装 Pillow、pillow-heif 和 pillow-jxl-plugin 后，运行 `python scripts/make-format-fixtures.py <目录>` 可生成普通照片测试文件。按照 [测试报告](TEST_REPORT.md#复现)复制到应用的 `files/` 目录。
