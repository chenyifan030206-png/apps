# 清影鸿蒙 0.1.0 · Codex 交接

**仅在项目所有者单独批准后执行。** 本文件是交接记录，不触发构建、签名或上传。

## 从这里接手

- 在 Draft PR #6 的 `feature/qingying-v24-harmony-native` 分支继续。原有移植代码固定在 `83c252c72409d79d1b2949483e8a237c8cd9a0f2`，保留原 Android V2.4 和实验分支，不改 main。
- 清影当前已实现原生 ArkUI 编辑器、N-API 图像引擎、RAW 导入与全尺寸导出。主机 11 项源码预检和 6 组接口测试通过，A7C II ARW、DNG 均已在主机导出。现状与覆盖范围见 [项目说明](../README.md) 和 [验证记录](VALIDATION.md)。
- 当前状态：鸿蒙 Release 未编译成功、未生成可安装包、未做真机验证、未提交 AppTest。云端 npm CLI 缺官方 Linux CLT，不要把这个问题误当应用编译错误。Windows 接手时先检查已装的官方 DevEco 26 与匹配 SDK/NDK，不需要先等云端 Linux 工具包。

## 执行顺序

1. 从完整仓库检出，不单独搬运 `harmonyos/`，以保留与 Android 公用的 C++ 源码。运行 `python harmonyos/tools/fetch_deps.py` 和 `python harmonyos/tools/check.py`，保留实际输出。
2. 按 README 用 Windows DevEco 构建 Release `.app`。只修实际构建或运行阻塞，先不扩范围。运行 `python harmonyos/tools/check.py <本次输出.app>`，核对包名、版本号、arm64 原生库、分层包内图标与独立商店图标、权限及 SHA-256。签发/分发前复核依赖许可。
3. 核实清影独立的 AGC 应用记录和授权签名，不沿用连测匣身份。只有获得该阶段授权且配置齐全，才按 [AppTest 流程](APPTEST.md) 做云端自检与仅本人邀请测试，不公开上架。报告时区分包上传、云自检、邀请提交、平台审核和手机安装五个状态。
4. 用实际安装结果验收普通图和 ARW/DNG 导入、调整、裁剪、全尺寸导出、取消与原片保留。主机或模拟器结果不能当作真机通过。汇报具体提交、产物、SHA-256、命令、测试覆盖和阻塞；保留 Draft PR，不合并。不上 GitHub 的内容包括密钥、签名配置、真实用户照片和账号凭据。
