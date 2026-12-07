# 研究版架构

- Android 入口为 `MainActivity`。Compose 根据窗口在上下或左右布局间切换。Activity Result 提供打开与创建 SAF 文档。
- ViewModel 留存当前只读文件 URI，解码及导出在 I/O dispatcher 运行。文件提供者的原始数据先通过有大小上限的应用缓存复制到本地，供需要随机访问的 LibRaw 使用。导出阶段先生成临时 JPEG，再写到 SAF 创建的目标。
- 应用私有 SharedPreferences 保存每个 URI 对应的版本化编辑 JSON 和上次打开位置。当前编辑历史保留在进程内。Room、可携带 Sidecar、相册、项目浏览和持久历史待实现。
- Android JNI 负责解码代理、输出矩阵、CPU 预览和 JPEG 导出。OpenGL ES 3 用 FP32 纹理渲染代理，调整时更新 uniform。shader/纹理出错或系统报告缺少 GLES 3 时切换到 CPU 代理绘制。
- C++ 研究引擎链接 LibRaw 与 libjpeg-turbo。下一步的 Rust/wgpu Vulkan 方案需在 Compose Surface 内模型化所有权、尺寸变化与失效恢复后验证。

当前每次只处理一个输入。输入上限为 256 MiB、4500 万传感器像素。JPEG 输出在原尺寸完整解码之后按行编码。LibRaw 完整解码仍需整图内存。
