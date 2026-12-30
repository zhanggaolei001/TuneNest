# TuneNest 交接说明

更新时间：2026-12-17  
当前基线：`main` / `f5cd75d`  
项目名称：音栖 TuneNest  
项目目录：`D:\zgl\private\TuneNest`

这份文件给下一位开发者、评审者或未来的 AI 使用。先读本文件，再读 `README.md`、`AGENTS.md` 和 `docs/PLAN.md`，不要只根据 APK 里的现象猜测实现状态。

## 当前状态

- Android 原生 Kotlin + Jetpack Compose Material 3。
- 已有本地音乐索引、播放、缓存、网易云搜索/登录状态、B 站手动搜索入口、资料整理和本地入库等基础能力。
- `1.0.0-test.9` 已在 Android 15 模拟器覆盖安装验证。
- 受限音源当前只提示一次并结束本次操作，不自动跳转或自动搜索其他来源。
- 真机实听、鸿蒙兼容性、真实 B 站账号和完整发布验收仍需单独记录，不能把模拟器通过当成正式发布结论。

## 第一次接手

1. 确认仓库干净：

   ```powershell
   git status --short --branch
   git log -5 --oneline --decorate
   ```

2. 准备环境：

   - JDK 21，并确保 `java` 在 PATH 中或已设置 `JAVA_HOME`。
   - Android SDK 36。
   - 根目录 `local.properties` 中配置 `sdk.dir`。该文件属于本机配置，不提交 Git。
   - 如需签名发布包，在根目录单独配置 `signing.properties`；不要把密码提交到仓库。

3. 编译 Debug APK：

   ```powershell
   .\scripts\build.ps1
   ```

4. 编译 Release APK：

   ```powershell
   .\scripts\build.ps1 -Variant Release
   ```

5. 编译并运行单元测试：

   ```powershell
   .\scripts\build.ps1 -Variant Debug -RunTests
   ```

   需要 Android instrumentation APK 时追加 `-AssembleAndroidTest`。

脚本会打印 APK 的绝对路径和 SHA-256。默认产物位于 `app/build/outputs/apk/`，不会自动覆盖共享目录或用户手机。

## 代码导航

- `app/src/main/java/com/zgl/tunenest/NestViewModel.kt`：页面状态、用户操作和用例编排。
- `app/src/main/java/com/zgl/tunenest/Library`：本地曲库、歌单和目录索引。
- `app/src/main/java/com/zgl/tunenest/MusicDocuments`：音频文件、标签和目录访问。
- `app/src/main/java/com/zgl/tunenest/Playback`：Media3 播放、队列、媒体会话和缓存。
- `app/src/main/java/com/zgl/tunenest/Sources`：网易云、B 站等音源与搜索结果。
- `app/src/main/java/com/zgl/tunenest/Transfers`：下载、缓存复用和本地入库。
- `docs/PRD.md`：产品范围和非目标。
- `docs/PLAN.md`：当前工作项、优先级和验收。
- `docs/ENGINEERING.md`：架构边界、技术决策和数据影响。
- `docs/UX.md`：手机、平板和异常态交互。
- `docs/QUALITY.md`：设备矩阵、阻塞缺陷和发布标准。

## 修改约定

- 原有能力先做行为清单和回归用例，再改代码；不要因为重写 UI 把已有音源、缓存、播放或本地入库能力丢掉。
- 新依赖先查看已有调研和开源许可证，记录复用、适配或自研的理由。
- 影响本地文件、标签、歌单或缓存的数据迁移必须提供恢复路径。
- 重要改动完成后运行构建和相关测试，并提交 Git；提交信息说明用户可见的行为变化。
- 不要提交 `local.properties`、`signing.properties`、Cookie、API Key、模拟器日志或大体积构建产物。

## 交接时必须留下

- 当前提交号、工作区是否干净。
- 已验证的构建命令、APK 路径、SHA-256 和测试设备/系统版本。
- 未完成项、已知限制、复现步骤和下一步建议。
- 涉及数据格式或存储的变更说明，以及升级/回退办法。
- 若产生 APK 或说明文件，按约定复制到 `D:\zgl\http-files` 后再给出共享链接。

## 从 Git 备份 ZIP 恢复

压缩包如果包含 `.git` 目录，解压后直接进入项目目录即可：

```powershell
cd D:\zgl\private\TuneNest
 git status
 git log --oneline --decorate -5
```

如果解压到了其他目录，只需把 `cd` 路径换成实际目录，不需要再次 `git init`。先检查 `local.properties`、JDK 和 Android SDK，再执行构建脚本。

