# Fork 说明（hapgam/NeriPlayer）

本仓库是 [cwuom/NeriPlayer](https://github.com/cwuom/NeriPlayer) 的个人自用 fork：
在官方代码之上加了两项本地功能，并直接以本仓库的 Releases 作为手机端「应用内更新」的更新源。

## 与上游的差异

| 改动 | 说明 |
|---|---|
| 听歌识曲 | 探索页搜索框的麦克风图标：录音 → 网易官方 `afp.wasm` 指纹 → 网易云音频匹配接口 |
| 内录识曲（默认主入口） | 耳机图标：`MediaProjection` + `AudioPlaybackCapture` 采集系统媒体音频（1 次授权 / 次）；耳机、蓝牙、静音播放都能识别；Android 14+ 授权弹窗预设「整个屏幕」 |
| 应用内更新 | `GitHubAppUpdateSource.DEFAULT_REPOSITORY = "hapgam/NeriPlayer"`；包名 `moe.ouom.neriplayer.local`，本地 key 签名，只服务本 fork 的 Release |

更细的代码位置：
- 识曲引擎：`modules/platform/src/main/java/moe/ouom/neriplayer/platform/netease/api/recognition/`、`app/src/main/assets/netease_audio_match/`
- 识曲状态与 UI：`ExploreRecognitionState.kt`、`ExploreViewModel.kt`、`ExploreScreen.kt`（搜索栏图标与结果弹层）
- 内录服务：`app/src/main/java/moe/ouom/neriplayer/core/recognition/InternalAudioCaptureService.kt`
- 本地包名开关：`app/build.gradle.kts` 的 `localBuild` 属性（`.local` 后缀）

## 分支约定

| 分支 | 用途 |
|---|---|
| `master` | 上游镜像，只读；不在这里提交（跟随 cwuom/NeriPlayer） |
| `mod/recognition` | 唯一开发分支：识曲 + 内录 + 自建更新源；上游发新版后合到新基座再继续 |

其它上游分支（`dev`、`feat/*` 等）是 fork 自带的，与我们的改动无关。
历史快照分支 `local-recog`（11‑17 基座）、`local-recog-1201`、`local-recog-1217`、`mod-base` 仅留在本机，不进本仓库。

## Release 与更新源

- App 只读取 `releases/latest`（非 draft、非 prerelease）。
- 每个 Release 至少要包含：
  - `build-metadata.json`：`build_uuid`、`build_timestamp`、`build_version`、`artifacts[{name, abis, size, sha256}]`
  - 与 metadata 中 `artifacts[0].name` **同名**的 arm64-v8a APK（本 fork 的 `.local` 包、本地 key 签名）
- `build_uuid` / `build_timestamp` 必须与 APK 内 BuildConfig 一致（构建时用 `-PbuildUuid` / `-PbuildTimestamp` 固定）；App 用 `build_timestamp` 判断新旧。
- 命名约定（仿 PiliNara fork）：版本号 `<基座>-<变体>-<build>`，如 `bd65d2f9-recog-1`；tag = 版本号；Release 名 `NeriPlayer <版本> (识曲+内录 · arm64)`；APK 资产 `NeriPlayer_<版本>_arm64-v8a.apk`（如 `NeriPlayer_bd65d2f9_recog_1_arm64-v8a.apk`）；metadata 的 `build_version` 用同一友好版本号。APK 内部 versionName 仍沿用上游构建规则 `<短提交>.<MMddHHmm>-local`（与 metadata 的 `build_version` 独立）。Release 的 target 指向 `mod/recognition` 的构建提交。
- 官方包（`moe.ouom.neriplayer`、官方签名）与本 fork 的 `.local` 包包名、签名都不同，可以并存，互不覆盖。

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

## 发布下一版到更新源

```powershell
pwsh fork/publish-update.ps1 -Apk <生成的 apk> -BuildUuid $uuid -BuildTimestamp $ts -VersionName "bd65d2f9-recog-2" -TargetCommit <commit sha> -Notes "<更新说明>"
```

脚本通过本机 git credential manager 取 GitHub 凭据（不落盘），创建 Release、写 tag 并上传 `build-metadata.json` 与 APK。

## 同步上游

```powershell
git fetch origin                          # origin = https://github.com/cwuom/NeriPlayer.git
git switch mod/recognition
git rebase <上游新 tag 或 master 提交>      # 只需解 Explore 页 + quality 配置的冲突
# 重新构建、发布
```

## License

与上游一致：GPL-3.0。本 fork 仅作个人自用修改。
