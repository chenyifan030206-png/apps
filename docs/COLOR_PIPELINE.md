# 色彩管线

1. LibRaw 解包 CFA，解析黑/白电平、方向及相机信息，使用相机白平衡和原始彩色矩阵。预览对 Bayer 使用 LibRaw half-size 传感器路径，导出请求 AHD 去马赛克，保留两条路径的分辨率差异。启用 LibRaw 高光模式 2。
2. 取 LibRaw 输出的 16 位相机通道，利用 `rgb_cam` 映射到线性 sRGB 基，再经 XYZ D65 进入线性 Rec.2020。FP32 矩阵保留负值及超过 1 的工作值。LibRaw 去马赛克前相机通道使用 16 位整数，仍受其归一化与裁切限制。
3. 以相机白平衡为起点，通过 XYZ / Bradford LMS 做相对暖冷与绿品红调整。滑杆采用相对量，尚未标定色温 Kelvin 或双光源相机输入配置。线性曝光倍率为 `2^EV`。
4. 转换到线性 sRGB，亮度函数作用于阴影、高光和对比度，软肩压高光，保持亮度并沿中性轴压缩出界的色度。使用标准 sRGB 分段 OETF。GLSL 和 CPU 维持相同运算顺序，矩阵由 JNI 共用。FP32 代理和可重复 CPU 参考可用于后续误差校验。
5. 普通照片先转换到扩展 sRGB 或按输入配置转换到 sRGB，再线性化进入同一个 Rec.2020 工作空间。普通显示参照输入在默认设置下保持原有亮度，RAW 与 Radiance HDR 使用高光软肩。Android 解码器处理受支持的嵌入色彩配置，TIFF、JPEG XL 和 JPEG 2000 支持兼容的 RGB/灰度 ICC。
6. 导出 JPEG、PNG 或 16 位 TIFF。JPEG 和 TIFF 嵌入 sRGB ICC，PNG 写入 sRGB 标记。PNG 与 TIFF 保留支持的透明度，JPEG 将透明内容合成在白底。导出继续采用 CPU，EXIF、GPS 和独立相机 ICC 标定待实现。

## Professional 预览版的输出配置

JPEG、PNG 和 16 位 TIFF 可选择 sRGB、Display P3 或 Adobe RGB。Display P3 使用 D65 白点、P3 原色和 sRGB 传递曲线，Adobe RGB 使用 D65、对应原色和 563/256 幂函数。Little CMS 在 JPEG APP2、PNG iCCP 和 TIFF ICC 标签中提供相应配置；sRGB PNG 使用标准 sRGB 块。

基础线性路径在选择广色域目的地时先保留扩展分量，再在目的地映射。专业颜色工具和局部调整使用现有线性 sRGB 显示参照运算后再转换，不能保证全图保留源色域边界。使用含增益图的 Ultra HDR 文件时，目前交付仅包含 SDR 工作流。另见 [Android Ultra HDR 规格](https://developer.android.com/media/platform/hdr-image-format)。
