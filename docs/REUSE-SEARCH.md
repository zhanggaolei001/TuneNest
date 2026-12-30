# TN-14 · B 站搜索复用

接口：Sources.search(query,"B站",page) 与网易搜索一样，从 0 开始翻页；返回 List<Hit>，Hit.type 为 B站。需要页尾信息时用 Sources.biliPage(query,page) 返回 BiliSearchPage(rows: List<Hit>, hasMore: Boolean)。Sources.clearBiliCache() 可用于账号变更与清缓存。离线测试入口 biliSearchChecks(out: Bundle)。

## 复用差异与验证

- 来源：工作区 `AlgerMusicPlayer` 的 `src/renderer/services/bilibili/androidBilibili.ts`（最近修改 `69e16d7`）、`src/renderer/android/bilibiliSearch.ts`。参考其候选规则、1 起始页码、BV 判重、保留上游顺序、去 HTML 标记后解码标题和 UP 主、数字/时分秒时长、空结果及验证错误处理。保留原仓库根 `LICENSE` 的 MIT 归属，见下。旧项目的来源说明列有 yt-dlp `b77c9304`（Unlicense）公开搜索约定；本次使用音栖原有的公开搜索路径和三项参数，不打包 Python、可执行文件、签名或媒体解析逻辑。
- 适配：直接引入旧项目的 Vue + Capacitor 需要 JS 和原生双套状态；这里把候选规则适配到 Kotlin，复用 Android Html、LruCache、原有 OkHttp 4.12.0（Apache-2.0）、平台 JSON 和图片域名校验。保留网易云查询入口和原有候选方法，避免两条路径各自请求。与原版一样按 BV 去重，首条无效记录不会遮住后续同 ID 的有效记录。端点格式、验证要求将来可能变化，失败时明确提示，不绕过验证。
- 搜索只请求 `api.bilibili.com` 固定路径，不跟随重定向。可选登录仅添加对应平台 Cookie，网易云请求独立构造。只在内存缓存非空成功页（最多 12 页，90 秒），查询词和页码为键；会话指纹改变时整体失效，另有手动清理方法。响应期间切换账号或清缓存会丢弃旧结果，缓存不保存 Cookie、媒体地址和音频。
- 模拟验证入口 `biliSearchChecks(out)`：假数据验证请求地址、页码和编码、标题/作者、默认顺序、封面白名单、同一 BV 重复、空页、错误不复用、缓存到期、换号和中途退出。使用应用内已有的 `PlaybackChecks` 另验兜底候选。是否编译及通过以本版 QA 记录为准。

## AlgerMusicPlayer 根许可证

```
MIT License

Copyright (c) 2026 Alger

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```
