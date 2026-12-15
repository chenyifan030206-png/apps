# 清影 · 原生鸿蒙编辑器

**版本候选 0.1.0 (100)，源码移植中。主机引擎已验证；鸿蒙 Release 构建受阻；AppTest 未提交。**
这不是可安装包。Android 的版本号、签名、真机表现和测试分发记录不沿用。

## 基线和设计

- 主线编辑器取自 Android V2.4 实际出包代码 `bdba7225c194bef82e781e8492d0dc1685f6dd67`，基于 [PR #4](https://github.com/chenyifan030206-png/apps/pull/4) 的 `a1a1164b6142273207bd2b9fba6e066cb5a9665b` 开发；后者仅追加验证资料。未切换到独立的 RenderLab。
- 只增加本目录。打开工程时保留仓库上层结构：CMake 从原有 `app/src/main/cpp` 复用 RawFrame、色彩变换、调色、局部编辑、裁剪、编码和并行行处理。安卓 Bitmap/JNI、平台追踪和线程优先级调整不进入鸿蒙模块。未嵌套 APK、WebView 或安卓兼容环境。
- `PhotoStore.ets` 从系统照片或文件选择器获得单项授权。普通照片经 ImageKit 转为 sRGB RGBA；RAW、TIFF 取私有副本交给 LibRaw、libtiff。上限为单文件 512 MiB、4500 万像素，具体格式和可用内存仍受设备限制。原件仅以只读打开；关闭或下次启动清理临时缓存。
- `Index.ets` 和 `Recipe.ts` 管理手势、四角裁剪、比例、可逆编辑、径向局部曝光、预设和导出。自动曝光需手动点击。参数拖动仅保留最近一次待渲染请求。长边 1400 像素预览不等同于 100% 原像素检查。编码任务复制参数，按原片尺寸重新处理再裁剪，可继续调色、查看进度、取消。完成后用系统选择器保存新副本，不要求全相册权限。
- JPEG、PNG、16 位 TIFF；sRGB、Display P3、Adobe RGB；可选文字水印。普通照片入口为 8 位 sRGB，写出 16 位容器不会恢复输入时已丢失的精度。RAW 走独立流程。
- **与 Android 尚有差距**：相册持久化和星级筛选、跨次启动编辑恢复、分块原像素浏览、跨多层的蒙版/智能分割、完整曲线及 HSL 工具、额外的 JXL/JP2 解码器和相册直写均未移植。系统相册选中的 RAW 可能只是照片副本，RAW 测试务必用文件入口。没有宣称 Android 效果或性能等价。

## 构建

1. 在仓库根目录使用 Python 3、Pillow 和 Git，运行 `python harmonyos/tools/fetch_deps.py`。按现有 `scripts/fetch-deps.ps1` 中的 SHA 拉取并校验 5 个依赖；不要手工覆盖已有外部目录。运行 `python harmonyos/tools/check.py`。
2. 用官方 DevEco Studio 26 + 兼容的 SDK、Native C++ 工具链、JBR、OHPM、Hvigor 打开 **harmonyos** 目录。目标 arm64-v8a，兼容版本 6.1.1(24)，工程目标 26.0.0。先检查候选包名是否与清影在开发者后台的独立记录一致。没有确认前不得签发给另一个应用。
3. Windows 可在仓库根目录使用 `powershell -File harmonyos/tools/release.ps1 -DevEco "<DevEco 安装目录>"` 尝试 Release `assembleApp`。脚本只做新产物检查，不登录、不提交、不替代签名。工具路径不匹配时应在 IDE 核对，不要调用其他应用的固定上传脚本。Linux 需另装[华为官方 Command Line Tools](https://developer.huawei.com/consumer/cn/download/command-line-tools-for-hmos)，配置 `DEVECO_CLI_CLT_PATH`；npm 的开发助手不是 SDK。
4. 用 `python harmonyos/tools/check.py <本次发布文件.app>` 核对包内容及 SHA-256，另行确认发布签名。资源被改名或混淆时脚本会要求手工复核，不代表自检结论。详见[发测手册](docs/APPTEST.md)。

## 实际验证

Linux 上安装 CMake、Ninja、C++17、zlib 开发文件、Python/Pillow 和 Node 24。设置 `QY_NODE_HEADERS` 指向包含 node_api.h 的头文件目录，执行：

```bash
bash harmonyos/tools/host_test.sh [公开样片.ARW] [公开样片.DNG]
```

[已执行的验证与阻塞项](docs/VALIDATION.md)。主机测试不编译 ArkUI，也不代表设备测试或 AppTest 审核。

## 第三方依赖

本模块静态链接 LibRaw、libjpeg-turbo、libpng、libtiff 和 Little CMS，另依赖平台 zlib；版本以仓库的固定提交为准。参阅[许可证记录](../docs/THIRD_PARTY_LICENSES.md)和各锁定版本的版权文件。在交付二进制前需确定 LibRaw 适用许可分支、对应源码/重链接义务以及完整的版权和许可声明。仓库应用源码未重新许可。测试样片、证书、终端截图及账号材料不随提交分发。
