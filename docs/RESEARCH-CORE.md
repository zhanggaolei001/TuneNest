# 开工调研与取舍：播放、下载、构建

| 模块 | 现成方案与实证来源 | 自研代价及取舍 | 需要验证 |
|---|---|---|---|
| 后台播放 | AndroidX Media3 1.8.0（Apache-2.0），旧 AlgerPlaybackService/AlgerPlaybackQueue | 复用单服务和系统会话，不移植 WebView 消息桥；系统管理焦点、耳机与通知。自写业务队列的录音/文件关联和失败处理，避免维护解码器。 | 旋转、重播、进度、后台、断网 |
| 下载 | 对比 Media3 DownloadService（适于缓存下载）、旧 ManagedDownload 与 OkHttp 4.12（Apache-2.0） | 需要写入用户目录、标签读回、核对授权，不能只留播放器缓存。采用 OkHttp 流与 WorkManager 持久调度，独立保存用户任务；仅在精确内容可复用时从 Media3 读取。成本是自己维护任务恢复、去重、取消窗口。 | 断点、删除记录、超 50 首、缓存及损坏文件 |
| 构建 | 复用 Alger Gradle Wrapper 8.14.3、AGP 8.13、SDK 36；Kotlin 2.2.20 同版本 Compose 编译插件 | 延续现有工作站工具链，独立签名。直接移植旧 Capacitor 包虽快但仍需维护两套状态。 | 离线二次构建、独立安装与签名校验 |

官方参考：[MediaSessionService](https://developer.android.com/media/media3/session/background-playback)、[缓存](https://developer.android.com/media/media3/exoplayer/network-stacks)、[下载](https://developer.android.com/media/media3/exoplayer/downloading-media)、[Compose](https://developer.android.com/develop/ui/compose/compiler)。

## TN-07 · 系统播控和续播决策

沿用已有结论，复用 [Media3 1.8.0 会话](https://github.com/androidx/media/blob/1.8.0/libraries/session/src/main/java/androidx/media3/session/MediaSession.java) 与 [默认通知](https://github.com/androidx/media/blob/1.8.0/libraries/session/src/main/java/androidx/media3/session/DefaultMediaNotificationProvider.java)（Apache-2.0）。同一个播放器对接应用、锁屏、通知和媒体键；会话的点击目标打开当前播放页。无需单独维护通知进度或旧 Alger 的 WebView 桥。系统决定卡片布局。

- [Gramophone，83ba176](https://github.com/FoedusProgramme/Gramophone/tree/83ba1764cbe222d67e188dde9ab30b8f8cdaef2a/app/src/main/java/org/akanework/gramophone/logic)（GPL-3.0）：GramophonePlaybackService.kt 的 setSessionActivity、onPlaybackResumption 和 utils/LastPlayedManager.kt 的位置与列表快照说明恢复需保留播放上下文。借鉴冷启动与实际播放分离，不移植定制通知和多队列。
- [Auxio，5f23379](https://github.com/OxygenCobalt/Auxio/tree/5f23379437f4c0cc2af3585b78307d2f8aff287b/app/src/main/java/org/oxycblt/auxio/playback)（GPL-3.0）：persist/PersistenceRepository.kt 用曲库标识找回歌曲，service/ExoPlaybackStateHolder.kt 推迟写入，service/MediaSessionHolder.kt 另行同步 MediaSessionCompat。借鉴按关联找回曲目，不引入第二层状态镜像和旧会话。两项目仅参考设计，不引入代码或依赖。
- 音栖仅保存重建队列所需的歌曲信息与游标；本地录音以原文件和当前曲库核对，在线地址重新解析。单独写进度，避免反复写整份队列。代价是自己处理撤权、旧记录和用户抢先选歌；实测应覆盖暂停、拖动、强停后恢复及断点播放。随机播放重新生成随机顺序；不承诺进程已死后直接按耳机键冷启动。
