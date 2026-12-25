# Fork 说明（hapgam/NeriPlayer）

本仓库是 [cwuom/NeriPlayer](https://github.com/cwuom/NeriPlayer) 的个人自用 fork：
在官方最新 release 之上保留本地听歌识曲（麦克风 + 内录）等增强，并直接以本仓库的 Releases 作为手机端「应用内更新」的更新源。
当前基座：上游 `NeriPlayer-6b7718877.12250204`（commit `6b7718877`，2026-12-24，已含上游 Mod / LX 功能）。

## 与上游的差异

| 改动 | 说明 |
|---|---|
| 听歌识曲 | 探索页搜索框的麦克风图标：录音 → 网易官方 `afp.wasm` 指纹 → 网易云音频匹配接口 |
| 内录识曲（默认主入口） | 耳机图标：`MediaProjection` + `AudioPlaybackCapture` 采集系统媒体音频（1 次授权 / 次）；耳机、蓝牙、静音播放都能识别；Android 14+ 授权弹窗预设「整个屏幕」 |
| 识曲状态条 | 搜索框正下方常驻：识别中 / 识别成功（首条歌名 + 歌手 + 结果数）/ 识别失败原因。识别完不自动弹层，点「查看」才打开结果 / 重试弹层，避免打断当前页 |
| 应用内更新 | `GitHubAppUpdateSource.DEFAULT_REPOSITORY = "hapgam/NeriPlayer"`；包名 `moe.ouom.neriplayer.local`，本地 key 签名，只服务本 fork 的 Release |
| 网易云包名兼容测试版（仅测试） | 分支 `exp/netease-sim`：`-PneteaseSim=true` 把 applicationId 改为 `com.netease.cloudmusic`。用于 ColorOS 17 无 Root 复用系统内置网易云锁屏歌词白名单，详见下文 |

更细的代码位置：
- 识曲引擎：`modules/platform/src/main/java/moe/ouom/neriplayer/platform/netease/api/recognition/`、`app/src/main/assets/netease_audio_match/`
- 识曲状态与 UI：`ExploreRecognitionState.kt`、`ExploreViewModel.kt`、`ExploreScreen.kt`、`ExploreRecognitionStatus.kt`（搜索栏图标、下方状态条与结果 / 重试弹层）
- 内录服务：`app/src/main/java/moe/ouom/neriplayer/core/recognition/InternalAudioCaptureService.kt`
- 本地包名开关：`app/build.gradle.kts` 的 `localBuild` 属性（`.local` 后缀）

## 分支约定

| 分支 | 用途 |
|---|---|
| `master` | 上游镜像，只读；不在这里提交（跟随 cwuom/NeriPlayer） |
| `mod/recognition` | 唯一开发分支：识曲 + 内录 + 自建更新源；上游发新版后合到新基座再继续 |
| `exp/netease-sim` | 可选实验分支：`mod/recognition` + 网易云包名构建开关 + 说明文案；不合并进主开发线 |

其它上游分支（`dev`、`feat/*` 等）是 fork 自带的，与我们的改动无关。
历史快照分支 `local-recog`（11‑17 基座）、`local-recog-1201`、`local-recog-1217`、`mod-base` 仅留在本机，不进本仓库。

## Release 与更新源

- App 只读取 `releases/latest`（非 draft、非 prerelease）。
- 每个 Release 至少要包含：
  - `build-metadata.json`：`build_uuid`、`build_timestamp`、`build_version`、`artifacts[{name, abis, size, sha256}]`
  - 与 metadata 中 `artifacts[0].name` **同名**的 arm64-v8a APK（本 fork 的 `.local` 包、本地 key 签名）
- `build_uuid` / `build_timestamp` 必须与 APK 内 BuildConfig 一致（构建时用 `-PbuildUuid` / `-PbuildTimestamp` 固定）；App 用 `build_timestamp` 判断新旧。
- 命名约定（仿 PiliNara fork）：版本号 `<基座>-<变体>-<build>`，如 `6b7718877-recog-1`；tag = 版本号；Release 名 `NeriPlayer <版本> (识曲+内录 · arm64)`；APK 资产 `NeriPlayer_<版本>_arm64-v8a.apk`（如 `NeriPlayer_6b7718877-recog-1_arm64-v8a.apk`）；metadata 的 `build_version` 用同一友好版本号。APK 内部 versionName 仍沿用上游构建规则 `<短提交>.<MMddHHmm>-local`（与 metadata 的 `build_version` 独立）。Release 的 target 指向 `mod/recognition` 的构建提交。
- 官方包（`moe.ouom.neriplayer`、官方签名）与本 fork 的 `.local` 包包名、签名都不同，可以并存，互不覆盖。
- 网易云包名测试版（可选）：同一 Release 另挂 `NeriPlayer_<版本>_netease_arm64-v8a.apk` 与 `SHA256SUMS.txt`。它们**不写入 `build-metadata.json`**，不参与应用内更新；更新逻辑只指向 `.local` 主包。

## 网易云包名兼容测试版（ColorOS 锁屏岛歌词，无 Root；仅测试）

自 `29bc2168b-recog-1` 起，Release 额外附带一个 applicationId 为 `com.netease.cloudmusic` 的测试 APK（源码：分支 `exp/netease-sim`；该分支从 `mod/recognition` 重基，保留完全相同的识曲功能后再叠加包名开关与说明文案）。

- **为什么**：ColorOS 17 的 `com.oplus.romupdate.provider.db`（RUS）要求 `oplus.permission.OPLUS_COMPONENT_SAFE` / `oplus.permission.RUS_WRITE_DATABASE`，两者都是 signature 级权限；Shizuku 以 shell(uid 2000) 运行时读 provider 就被 `SecurityException` 拒绝（App 日志 `privileged_permission_denied`），非 Root 无法「检查/应用」系统白名单。
- **怎么绕开**：`com.netease.cloudmusic` 已在 ColorOS 的 `app_systemui_oplus_media_controller_config.xml` 白名单和 policy 中（`lyricEntrance="52"`，`oplusActionConfig='[{"key":"oplusLike"}]'`）。测试版把 applicationId 改成这个包名，系统便按网易云的配置读取 MediaMetadata 里的 `lyricInfo`，**不需要 Root、Shizuku，也不需要「配置」对话框**；打开「ColorOS 锁屏岛歌词」开关播放带歌词的歌曲即可在锁屏岛显示歌词，`lyricInfo` 里的 `provider`/`source` 会自动随之变为该包名。
- **界面**：该包名版点「配置」只显示说明文案（ColorOS 已内置该包名白名单，无需配置），不再走 Root/Shizuku 检查。
- **可调项**：应用内的歌词来源、歌词偏移、显示歌词翻译、逐字歌词/高级歌词等继续生效；系统侧白名单和 policy 由 ColorOS 固定，非 Root 不能改。
- **代价 / 限制（仅个人测试，自担风险）**：
  - 全新包名 = 全新数据，需重新登录；**不能与官方网易云音乐共存**（同名不同签名，安装会冲突）。
  - 网易云 policy 带 `oplusLike` 收藏动作，NeriPlayer 未实现对应接口，岛上相关按钮可能无效。
  - 不参与自动更新：`build-metadata.json` 只描述 `.local` 主包；若该测试版触发更新会下载到 `.local` 包，包名不同无法安装。
  - 只是借用包名命中系统已有白名单，并非官方适配，仅供本机研究测试；不建议公开二次分发该测试包，也别在装它的手机上再装官方网易云。

## 构建自用版（.local + 本地 key）

```powershell
$env:JAVA_HOME = 'D:\tools\jdk\jdk-17.0.20+8'
$env:ANDROID_HOME = 'D:\tools\android-sdk'
$uuid = [guid]::NewGuid().ToString()
$ts = [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds()
Set-Location <repo>
.\gradlew.bat :app:assembleRelease -PbuildUuid=$uuid -PbuildTimestamp=$ts -PlocalBuild=true `
  -PKEYSTORE_FILE=<本地 neri-local.jks 路径> -PKEYSTORE_PASSWORD=<pw> -PKEY_ALIAS=key0 -PKEY_PASSWORD=<pw>
```

签名文件和密码只存在本机，**不进仓库**。

网易云包名测试版（仅 `exp/netease-sim` 分支）：把 `-PlocalBuild=true` 换成 `-PneteaseSim=true`，包名变为 `com.netease.cloudmusic`、versionName 后缀 `-netease`；主分支不包含这两个实验改动。

## 发布下一版到更新源

```powershell
pwsh fork/publish-update.ps1 -Apk <生成的 apk> -BuildUuid $uuid -BuildTimestamp $ts -VersionName "6b7718877-recog-1" -TargetCommit <commit sha> -Notes "<更新说明>"
```

脚本通过本机 git credential manager 取 GitHub 凭据（不落盘），创建 Release、写 tag 并上传 `build-metadata.json` 与 APK。

## 同步上游

```powershell
git fetch origin                          # origin = https://github.com/cwuom/NeriPlayer.git
git switch mod/recognition
git rebase <上游新 tag 或 master 提交>      # 主要解 Explore 页、视状态、strings 与 quality 配置白名单的冲突
# 重新构建、发布
```

## License

与上游一致：GPL-3.0。本 fork 仅作个人自用修改。
