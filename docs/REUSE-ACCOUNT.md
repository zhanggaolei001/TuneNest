# TN-14 · B 站可选账号

现有选型见 [音源调研](RESEARCH-SOURCE.md)。来源为本机 AlgerMusicPlayer `7d4bcc1` 的 `android/app/src/main/java/com/zgl/algermusic/`，按 `android/LICENSE` 与 `docs/ai/ANDROID_APP.md` 采用 GPL-3.0-or-later。许可证全文已随 APK 收录于 `assets/licenses/MusicFormatConverter-GPL-3.0.txt`；如对外分发需复核源码与许可材料。

- 直接适配 `BilibiliCookiePolicy.java` 的单行解析、格式与来源限制，缩小为只读查询所需的 SESSDATA，不保存网易凭据、CSRF、刷新票据或其他字段。多账号混贴直接拒绝。只向固定官方账号验证与搜索接口提供 B 站凭据，不写系统浏览器，不影响网易登录。
- 沿用 `BilibiliHttp.verify` 对 nav 的登录、过期和验证判定，以及 `AlgerBilibiliPlugin` 验证通过后才替换旧账号的逻辑。沿用项目 OkHttp 4.12.0（Apache-2.0）与 Android JSON，不依赖 Capacitor、WebView 或 Python。拒绝跳转，不回显响应或异常详情。
- `BilibiliAuthStore` 的 noBackup、AtomicFile、AndroidKeyStore 加密保存沿用音栖已集成的 `PrivateStore`，避免重复实现加密工具。独立文件，退出仅清除 B 站会话；不删除音栖其他会话共用的设备密钥。设置显示上次验证的昵称，允许重新验证、替换和退出。B 站官方页面使用浏览器或客户端自己的账号。
- 复用 `AlgerBilibiliAuthChecks` 的离线场景，在模拟器独立目录用临时构造的标记验证解析、隔离、覆盖失败、持久化和清除。真实 B 站账号验证另行实测；不将离线通过当作在线通过。

