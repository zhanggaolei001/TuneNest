# 音栖 · TN-01 交互组件复用记录

来源核对阶段，未做真机性能或兼容性结论。

| 参考 | 可取之处与决定 |
| --- | --- |
| 相邻 Alger 工程 `src/renderer/android/responsiveLayout.ts`、`lyricFollow.ts`、`LocalMusicTrackRow.vue` | 沿用按窗口而非设备名适配、歌曲行统一、歌词随播放时间定位。其 Vue、DOM、浏览器存储依赖不能直接进入原生项目。不复制旧的展示层或歌词校准面板。 |
| [AndroidX Compose Material 3](https://developer.android.com/develop/ui/compose/components/navigation-bar) 1.3.2、[LazyColumn / LazyListState](https://developer.android.com/develop/ui/compose/lists)（AndroidX，Apache-2.0） | 采用原生导航栏、侧栏、弹层、懒列表和系统的滚动动画。只在歌词行变化时触发列表定位，手动滚动后允许返回当前句；纯文本不绑定伪时间轴。复用列表与动画，不自绘歌词、不引入 WebView。 |
| [LrcView](https://github.com/wangchenyan/lrcview) 2.2 | 支持 LRC、拖动跳转；已确认 JitPack POM 存在，GitHub API 没返回明确授权。暂不引入老 View 的桥接依赖，避免引入新仓库与授权不确定性。歌词时间解析与展示分开，后续可替换。 |
| [Coil](https://github.com/coil-kt/coil) 2.7（Apache-2.0） | 封面按组件尺寸异步加载；无封面和失效链接提供相同占位，不因缺封面阻塞点歌。 |

验收：同一构建同时核对窄屏、分屏、横向平板的底栏/侧栏与队列；操作系统返回、旋转和授权重试不应误触换曲。用自制短样本和带时间轴、无时间轴、头部 JSON 的词文件核对拖动跳转与缩放。B 站候选只跳转官方页面，避免用“已保存”文案暗示已取得本地文件。
