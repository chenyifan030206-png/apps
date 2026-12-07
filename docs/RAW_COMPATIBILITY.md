# Sony A7C II RAW 兼容矩阵

下表来自 Android API 35 x86_64 模拟器上的真实 ARW 解码和全尺寸 JPEG 自动化测试。文件 SHA-256 与公开索引一致，测试前后 SHA-256 相同。所有样本均为横拍。

| 样本 | RAW 类型与拍摄范围 | 相机默认输出尺寸 | 结果 |
|---|---|---:|---|
| [6865](https://raw.pixls.us/getfile.php/6865/exif/DSC02429.ARW.exif.txt) | 14-bit 非压缩，全画幅 | 7008 × 4672 | 通过 |
| [6866](https://raw.pixls.us/getfile.php/6866/exif/DSC02430.ARW.exif.txt) | 14-bit 非压缩，APS-C | 4608 × 3072 | 通过 |
| [6867](https://raw.pixls.us/getfile.php/6867/exif/DSC02431.ARW.exif.txt) | RAW 子 IFD 的 JPEG SOF3 无损压缩，L 尺寸，全画幅。文件库按 RAW 平面标记 4:3 | 7008 × 4672 | 通过 |
| [6868](https://raw.pixls.us/getfile.php/6868/exif/DSC02435.ARW.exif.txt) | 14-bit 有损压缩，全画幅 | 7008 × 4672 | 通过 |
| [6869](https://raw.pixls.us/getfile.php/6869/exif/DSC02436.ARW.exif.txt) | 14-bit 有损压缩，APS-C | 4608 × 3072 | 通过 |

6867 的 RAW 子 IFD 存储平面为 7168 × 5120，首个 RAW tile 的压缩标记为 `FF C3`。以 Sony EXIF DefaultCropSize 作为原尺寸导出断言。五份样本在 [raw.pixls.us](https://raw.pixls.us/) 标为 CC0。样本哈希锁定在 `scripts/fetch-fixtures.py`。

尚待真实文件验证的条件包括 Lossless Compressed M/S、竖拍、不同 ISO/曝光/白平衡组合。其他品牌 RAW 与普通照片见[照片格式兼容矩阵](PHOTO_FORMATS.md)。Sony 对尺寸和 APS-C 的组合规定见 [Sony ILCE-7CM2 RAW File Type](https://helpguide.sony.net/ilc/2360/v1/en/contents/0404I_raw_file_type.html)。
