# TN-14 · 从 B 站标题查找本地音频的曲目资料

## 复用与差异

参照相邻 `AlgerMusicPlayer` 工作区 `7d4bcc1`，根许可证 MIT，Copyright (c) 2026 Alger。旧版依赖 Vue、Capacitor 与 JS 歌曲模型；原生音栖沿用现有 OkHttp 4.12、平台 JSON、Html 和 Unicode NFKC，直接将以下规则和数据映射适配到 Kotlin，不引入 Node、JS 运行时或另一个模糊搜索库。

- `src/renderer/android/bilibiliSearch.ts`、`bilibiliCatalogue.ts`：原搜索词优先；移除画质、修复、宣传字样。仅搜歌手且选中《曲名》时把歌名补到可编辑关键词中。绝不把 UP 主代入歌手。
- `src/renderer/services/musicSource/androidFallbackMatching.ts` 和 `src/renderer/services/metadata/bilibiliEnrichment.ts`：复用标题、歌手、书名号与现场、翻唱、伴奏、混音、纯音乐版本提示。只排序用户选择的资料源返回的曲目，平分保持接口顺序，不改 B 站原顺序，不自动确认。MV 时长不作为排除条件；最终文件时长由导入流程核对。此处不是声纹识别，搜索词不准、专辑歧义时需用户修正或选定。
- `src/renderer/services/metadata/androidQqMetadata.ts`：匿名 HTTPS 查询 QQ 音乐，按 8 条映射并按歌曲 MID 去重。保留歌名、歌手、专辑、时长、可用年份和曲序，仅用校验过的专辑 MID 生成固定 `y.gtimg.cn` 封面地址。来源隔离：`import:qq:<mid>` 是待关联资料，不是可播放音源。5 分钟、48 项内存缓存，主动清理后在途回复不回填。失败不缓存。无需账号，不请求音频或歌词、无第三方中转。字段和封面格式沿用 Alger 对 lx-music-mobile（lyswhut 和贡献者，Apache-2.0，`d2956044533150057d65bfeaf2ae0fb5179433f5`）的调研，不复制 LX 代码；来源记录见旧项目 `src/renderer/services/metadata/README.md` 和 `LX-LICENSE.txt`。

## 验证范围

- Windows 主机用相同参数匿名查询「周杰伦 以父之名」：HTTP 200、业务码 0，返回 8 条，5 个标题包含歌名，6 条带专辑 MID。仅验证当时网页元数据，不保证服务稳定或每条都有封面；没有请求媒体或凭据。
- 设备离线测试入口 `biliMatchChecks(result)`，覆盖标题清洗、用户纠错、同名不同歌手、现场版、长 MV、排序不改原始输入、模拟 QQ 新旧字段、MID 验证、去重和缓存清理。APK 验证以主流程 QA 结果为准。
