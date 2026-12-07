# 研究版架构

- Android 入口为 `MainActivity`。Compose 根据窗口尺寸切换布局，通过 Activity Result 打开或创建 SAF 文档。
- ViewModel 以只读方式接收源 URI，把文件复制到有大小上限的应用缓存，再由 `PhotoFile` 根据内容选择 LibRaw、Android ImageDecoder 或原生图像解码器。解码和导出在 I/O dispatcher 运行。
- 应用私有 SharedPreferences 保存每个 URI 对应的版本化编辑 JSON 和上次打开位置。会话内编辑历史保留在进程中。Room、可携带 Sidecar、相册、项目浏览和持久历史待实现。
- 预览代理以线性 Rec.2020 RGB 传入 OpenGL ES 3 或 CPU 参考路径。有透明通道的输入保留原透明度，预览时合成白底。两种预览路径使用同一个 JNI 色彩矩阵。
- 导出重新读取完整源图，在 CPU 上处理并逐行编码 JPEG、PNG 或 TIFF，先生成临时文件，再写到 SAF 创建的目标。相机 RAW 走完整传感器解码。
- Rust/wgpu Vulkan 方案需在 Compose Surface 内进一步验证所有权、尺寸变化和失效恢复。

当前每次只处理一个输入。输入上限为 256 MiB 和 4500 万像素。原尺寸解码仍需整图内存。
