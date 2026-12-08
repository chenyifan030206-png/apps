# 技术审计与 Android 测试报告

日期 2026-12-07。环境为 JDK 17、Gradle 8.11.1、AGP 8.9.2、SDK 35、NDK r28c 和 CMake 3.22.1。Android 15 API 35 x86_64 手机模拟器，内存页 4096 字节，GLES 软件转译。

## CalibRaw 上游

- 实际浅克隆固定提交 `1ceae7f06bb84ad818fc36c9b2c423a9b42ce9f2`。Windows 源码 `assembleDebug -PcalibrawAbis=arm64-v8a` 进入 `configureCMakeDebug[arm64-v8a]`，在 `find_program(CALIBRAW_MAKE_EXECUTABLE NAMES gmake make REQUIRED)` 处失败。转到 WSL 后，ARM64 CMake 配置已通过并生成 LibRaw、libiconv、libcharset 与 zlib 静态库。此次尚未生成 CalibRaw 源码 Debug APK。Linux 重试在 CMake 原生依赖阶段处理 ONNX Runtime，Rust 依赖同步已开始。
- 下载官方 [CalibRaw v1.5.1](https://github.com/Duecki1/CalibRaw/releases/tag/v1.5.1) ARM64 APK，模拟器通过 ABI 转译安装。4 KB 和 16 KB x86_64 模拟器上的启动均在 `android-activity 0.6.1` 的 `src/init.rs:277` 报 `Failed to get Application instance: JavaException` 并原生退出。此环境无法用 CalibRaw 完成 RAW 导入或导出。

## 清影 0.1 独立研究 APK

- `:app:assembleDebug` 和 `:app:assembleDebugAndroidTest` 构建通过。应用和测试 APK 安装通过。
- Android 仪器化测试 **3 项通过**，覆盖 +1 EV / −2 EV 线性倍率、相对暖冷和色调矩阵、中性色阶、暗部边界与高光软肩、参数 JSON 往返与非法参数、损坏输入、五份真实 A7C II 文件传感器解码与修改、JPEG 编码和尺寸、居中方形裁剪、原始 SHA-256 保持不变。
- 实际 SAF 选择并打开 6865，使用 Compose 曝光、暖冷、色调及 JPEG 导出。重启后恢复了文件及参数，另实测暖冷参数撤销、重做和原图对比。实地导出的 7008 × 4672 JPEG 经 Pillow 读取与完整性检查。GLES 日志报告 Android Emulator OpenGL ES Translator (Google SwiftShader)，并实际渲染照片。
- `apksigner verify` 通过。APK 内每个 ABI 的 `libqingying.so` 与 `libandroidx.graphics.path.so` 共四份 ELF 的各 `LOAD` 段均为 `0x4000` 对齐。`zipalign -c -P 16 -v 4` 通过。在 Android 15 Google APIs 16 KB x86_64 系统镜像运行，`getconf PAGE_SIZE` 返回 16384。首次测试被系统服务崩溃中断，系统恢复后重跑 **3 项通过**。五份 RAW 的输出尺寸、JPEG 字节数和源哈希与 4 KB 测试一致。ARM64 真机运行仍待验收。[Android 16 KB 验证方法](https://developer.android.com/guide/practices/page-sizes)
- 单张预览和导出的一次屏幕对照用于检查视觉偏差。以 6865 编辑截图的画面区域（x 0–1079，y 507–1226）与 JPEG 经 BOX 降采样得到的 1080 × 720 画面比较，RGB 8-bit 绝对差均值为 2.69 码值，P95 为 10。此比较包含去马赛克、缩放及 JPEG 压缩的差异。ColorChecker ΔE00、与桌面显影器对照、GPU/CPU 数值误差、整图与分块一致性、低内存及失败注入未完成。

## 复现

用 `python scripts/fetch-fixtures.py <fixtures>` 获取并校验样本。安装 app 和 AndroidTest 产物，通过 `adb push` 将样本传入 `/data/local/tmp/`，再用 `adb shell run-as studio.qingying.raw` 将其复制到应用 `files/` 目录。依次命名为 `6865.ARW` 至 `6869.ARW`，运行下方命令。

```text
adb shell "am instrument -w --user 0 -e samples 6865.ARW,6866.ARW,6867.ARW,6868.ARW,6869.ARW studio.qingying.raw.test/androidx.test.runner.AndroidJUnitRunner"
adb logcat -d -s RawStudioTest:I
```

## 清影 0.2 多格式回归

- 4 KB 与 16 KB 的 Android 15 x86_64 模拟器各通过 6 项测试，覆盖 19 份普通图档和 14 份相机 RAW。另验证真实 JPEG 的 SAF 导入、曝光修改及 7008 × 4672 PNG 导出。
- 实施中发现 Fuji Super CCD 的行宽会在 LibRaw 几何校正后改变。更新为校正后的行宽后，使用同一份 FinePix S5000 RAF 验证预览和 JPEG 导出。
- 0.2 APK 通过签名与 ZIP/ELF 16 KB 对齐检查。样本与限制见[照片格式兼容矩阵](PHOTO_FORMATS.md)。

```text
adb shell "am instrument -w --user 0 -e class studio.qingying.raw.PhotoFormatAcceptanceTest,studio.qingying.raw.RawAcceptanceTest -e samples 6865.ARW,6866.ARW,6867.ARW,6868.ARW,6869.ARW -e moreRaw 131.CR2,4659.CR3,2239.PEF,2726.RAF,3668.SRW,5227.NEF,5424.ORF,7008.RW2,7317.DNG studio.qingying.raw.test/androidx.test.runner.AndroidJUnitRunner"
adb logcat -d -s PhotoFormatsTest:I RawStudioTest:I
```

## Professional 预览版

Android 15 x86_64 模拟器按 4096 和 16384 字节页面分别执行完整套件。两个环境均通过 17 项仪器化测试，其中包含 23 张新增实拍的多场景用例。全套分别用时约 102.9 秒与 102.1 秒。APK v2 签名、ZIP 16 KB 对齐，以及 arm64-v8a 与 x86_64 共六份 ELF（含 MediaPipe）的 LOAD 段对齐均通过。

- 保留并复跑 19 份普通图档与 14 份实拍 RAW。检查解码、修改、导出尺寸、TIFF 位深及输入文件哈希。4 KB 与 16 KB 的完整运行日志随交付。
- 组合专业调色在普通 JPEG 测试图和 DNG 上原尺寸导出；60 项预设分别生成缩小图并校验像素输出差异。基础兼容断言覆盖正 5 EV 有效、超过 5 EV 无效。
- 普通 JPEG 与 RAW 均检查径向蒙版像素修改、蒙版外保持、覆盖预览、隐藏复原及旋转对齐。普通 JPEG 另外检查自由裁剪与仿制导出。自动污点取样的感知质量待实拍与真机验收。
- 参考匹配对不同亮度来源给出不同方向的曝光调整，摄影意图按统计产生参数差异。组图文件选择器、成组修改及重开后的完整人工操作仍待验收。
- Display P3 和 Adobe RGB 各完成 JPEG、PNG 和 16 位 TIFF 写出及回读。桌面 Pillow/Little CMS 从六个文件均解析到所选 ICC 配置。
- 实际界面截取了曲线、预设和蒙版。实拍比较使用 raw.pixls.us 的 Blackmagic Micro Cinema Camera DNG（SHA-256 见取样脚本），提供源 DNG、850 × 478 处理前后 PNG 和精确参数 JSON。该预览对照另有独立的原尺寸导出用例。
- 新增 23 张实拍 JPEG，涵盖肖像、低照度、夜景、逆光、风光、建筑和混合光。两种模拟器均逐张检查应用调整后的像素变化、输入及导出尺寸，以及源文件不变。样品数据中的 ISO 验证仍待补。
- MediaPipe 离线人像测试确认整人、头发及面部皮肤产生不同的覆盖图，面部皮肤局部曝光修改及蒙版往返通过。真机边缘质量、实拍 RAW 人像、通用主体、天空、AI 消除与估深仍待完成。
- 待完成全部控件 UI 自动化、独立桌面显影器视觉质量对照、真实设备性能与 30 分钟稳定性及 HDR 真机验收。

全套使用上文 0.2 的样本参数，移除 class 过滤运行即可。新测试分别为 ProfessionalAcceptanceTest、PresetAcceptanceTest、LocalEditingAcceptanceTest、StyleAndColorAcceptanceTest、PersonMaskAcceptanceTest 和 SceneAcceptanceTest。

新增场景图由 `python scripts/fetch-professional-scenes.py <fixtures>` 下载并校验。按前述流程将图复制至测试应用的 `files/`。人像分割用例另需以 `pro-portrait.jpg` 保存[测试肖像](https://images.unsplash.com/photo-1534528741775-53994a69daeb?w=768&q=85)，SHA-256 为 `dec96bc5986549c7ae44e43c717068e80b770f05e0b41044044af11093eee66e`。样本采用 [Unsplash License](https://unsplash.com/license)。

## 1.0.1 图库与编辑工作区

启动进入本地图库，旧版有读取权限的照片和已存调整迁移到图库。首次打开编辑工作区时展示光线。星级、相册及其成员保存在应用内，可按最低星级、确切星级或未评分筛选。

- 用模拟器系统文件选择器批量导入两张照片并加入同一相册；验证了新建相册、打 4 星、重启加载原评级、“至少 5 星”隐藏和“仅 4 星”显示。另验证横滑可在当前相册的照片间切换。
- 真正点击自动后，实拍 JPEG 的曝光从 1.25 EV 更新为 0.87 EV。点击高级自动中的人像优化后，光线面板显示 1.27 EV。仪器化测试使用 JPEG 和 RAW 验证六种模式均改变预览像素，保留无关参数并支持编辑状态往返。
- 用截图逐像素比较照片区，确认长按显示修改前，松手恢复相同的已编辑预览。工具分隔条在竖屏和横屏都能拖动；实测双击缩放、拖动照片和恢复适屏。
- APK 签名以及两个 ABI 共六份原生库的 ZIP/ELF 16 KB 对齐检查通过。真机触控和横屏适配尚未验收。
- Android 15 4 KB 和 16 KB 模拟器各通过 19 项完整仪器化测试，分别用时 106.1 秒和 105.7 秒。

## 1.0.2 性能回归

Android 15 x86_64 模拟器在 4 KB 与 16 KB 页面环境各通过 21 项仪器化测试，分别用时 106.6 秒和 105.5 秒。覆盖五份 Sony A7C II ARW、全尺寸导出、普通照片格式、两种尺寸的专业预览计时，以及原生预览取消后的重新渲染。

在 4 KB 模拟器打开 Sony A7C II ARW 连续拖动曝光，结束后强制关闭并重开应用，曝光恢复为 −1.51 EV。双击缩放与拖动照片期间实测使用 GLES 预览。APK 签名和六份原生 ELF 的 16 KB 对齐检查通过。计时配置与结果见 [性能实测](PERFORMANCE.md)。
