# 曲库与存储 · 接入调研

范围：TN-02、TN-03，及 M3 的下载写入与清单迁移。对照 [PRD](PRD.md) §6–7、[产品决策](PLAN.md) D02、D03。此处记录静态证据与选择，实测以 QA 报告为准。

| 可复用方案 | 已检查的依据 | 本轮取舍 |
| --- | --- | --- |
| SAF + 原有 `FolderScanner` | 相邻 AlgerMusicPlayer，基线 `7d4bcc1`，`android/audio-core/src/main/java/com/zgl/musicformat/FolderScanner.java` 与 `AudioDocument.java` | 复用 SAF 目录批量查询、提供方加文档 ID、去环思路；原扫描器过滤配套词图，改为同一次遍历收集音频、歌词与封面。取消、失权、目录查询失败不以空库提交。只读扫描不申请全盘权限。 |
| TagLib 2.3.2 + `TagBridge` | 同仓库 `android/audio-core/src/main/cpp/tagbridge.cpp` 及 `TagBridge.java`；已有 FD 只读、图片优先封面、写入后重新打开核对代码 | 单独打包已有 arm64-v8a 和 x86_64 的 `libtagbridge.so`，复用 JNI 类；不引入转换器和 FFmpeg。桥来自 MusicFormatConverter 1.1（GPL-3.0-or-later），TagLib 采用 LGPL-2.1-or-later，许可和来源随应用保留。发行前需核对对应源码、构建材料及分发条件。 |
| 平台 `MediaMetadataRetriever` | 现有 Android 平台媒体 API | 读取时长和格式信息，TagLib 遇到不支持的格式时回退平台读取；不会把无法解码的文件当完整缓存。 |
| SQLiteOpenHelper / Room / 旧库 JSON | `android/app/src/main/java/com/zgl/algermusic/NativeLibrary.java` 当前使用 AtomicFile 保存 JSON | 暂用平台 SQLite 事务持久化录音、多个文件、喜欢和有序歌单，不增加注解处理器。批量扫描结束后再提交，不围绕耗时文件访问开启写事务。后续需要类型化复杂查询时再评估 Room，迁移不得清库。 |

## 拟交付约束

- 收藏按录音 ID。首选切换只改变后续解析。已有文件不移动、不回写，第三方编辑后重扫。清单只包含便携信息；恢复应先选根目录并重扫，不从清单读取任意 URI，也不导入账号、授权或下载链接。
- 新文件在私有暂存副本上写入和校验，目标按歌手/专辑整理，配套文件共同避让重名。写入失败只清理本次创建的文件。需验证本机文档提供方的创建、改名、读回和删除行为，不能假设跨文档事务可用。
- 验证：同名不同录音、撤权与取消、二次扫描、外部编辑、断网清缓存、已有目标文件同名、导入重复清单、两台设备复验。特别核对歌单顺序、歌词与封面、升级后能否切回。

## 接入记录

- `Library.kt` 提供阻塞式入口，由调用者在 IO 线程执行。`scan` 和 `save` 共用文件操作锁；`recordings` 存录音和首选文档、`assets` 存文件与当前扫描结果、`entries` 按行号保序。只有完整枚举后才事务切换索引。当前不修改原标签，不在丢失授权时清空曲库。
- `MusicDocuments.kt` 负责目录遍历、同名词图、原生标签和保存。内嵌封面按内容散列存放于应用文件目录，清播放缓存不会删；本地文件仍为资料原件。导出 `TuneNest` 版本 1 JSON 保存相对路径、大小、文件归属、首选版本与有序列表；需另拷贝音频及配套文件，先扫描再导入。未使用任意清单 URI 访盘。现阶段迁移用相对路径及已知大小核对，同路径同大小但内容被替换仍需人工复核。
- `app/src/main/jniLibs/{arm64-v8a,x86_64}/libtagbridge.so` 来自旧工程 `android/audio-core/build/intermediates/stripped_native_libs/release/stripReleaseDebugSymbols/out/lib/`。SHA-256 分别为 `ac3a39f18128af9ad13580af37f99c02f27098354e4e20efa2766dd939511ccc`、`453e0f492946550b1ae5284d9d25d724d7fbd921a751eb284ed4a547a138b7a6`。ARM64 动态依赖只有 z、m、dl、c；已检查三个调用的 JNI 符号。无需额外 Gradle 插件。
- 已通过 Android 36 桩 + Java 17 + Kotlin 2.2.20 的独立源文件编译；未以此替代整包、SAF 或设备测试。首轮优先验证内外部存储提供方是否支持临时文件改名、原名保留、写后读回和重新授权。应用被强制终止时，可能留下临时文件或尚未关联的词图，扫描跳过临时音频。取消任务的工人线程需传递中断；完整恢复与大库性能仍需实测。

## TN-12 · 批量保留版本

沿用上表 SAF、SQLite、TagLib 与平台媒体读取，复用 `MusicDocuments.sha256` 逐流比对完全相同的文件、`Library.versions` 的歌名/艺人/三秒差候选逻辑。旧桌面 fpcalc 无本项目 Android 二进制，未引入新 JNI 依赖。用平台 MediaExtractor 核对有明确编码的音轨，无法证明相同母带或无损来源，跨编码的独立本地文件须由用户核对后批选。仅本机计算，不上传指纹或音频。用自制副本复验清理前后引用和文件变化。
