param(
    [Parameter(Mandatory = $true)][string]$Apk,
    [Parameter(Mandatory = $true)][string]$BuildUuid,
    [Parameter(Mandatory = $true)][long]$BuildTimestamp,
    [string]$VersionName = "",
    [string]$Repo = "hapgam/NeriPlayer",
    [string]$ReleaseName = "",
    [string]$Notes = "",
    [string]$Tag = "",
    [long]$ReleaseId = 0,
    [string]$TargetCommit = "mod/recognition"
)

$ErrorActionPreference = "Stop"

function Get-GitHubToken {
    $lines = @("protocol=https", "host=github.com", "", "")
    $out = ($lines -join [char]10) | git credential fill 2>$null
    $pw = (($out | Where-Object { $_ -match "^password=" }) -replace "^password=", "")
    if (-not $pw) { throw "GitHub credential not found in git credential manager" }
    return $pw
}

function Invoke-GitHubJson {
    param([string]$Method, [string]$Url, [string]$Token, [string]$BodyFile = "")
    for ($i = 0; $i -lt 5; $i++) {
        $tmp = [IO.Path]::GetTempFileName()
        $curlArgs = @("-sS", "-X", $Method, "-o", $tmp, "-w", "%{http_code}", "-H", "Authorization: Bearer $Token", "-H", "Accept: application/vnd.github+json", "-H", "X-GitHub-Api-Version: 2022-11-28")
        if ($BodyFile) { $curlArgs += @("-H", "Content-Type: application/json", "-d", "@$BodyFile") }
        $curlArgs += $Url
        $code = & curl.exe @curlArgs
        $text = Get-Content $tmp -Raw
        Remove-Item $tmp -Force -ErrorAction SilentlyContinue
        if ($code -notin @("502", "503", "504", "000")) {
            if ($code -notmatch "^2") { throw "GitHub HTTP $code for $Method $Url : $text" }
            return $text
        }
        Start-Sleep -Seconds 3
    }
    throw "GitHub unreachable for $Method $Url"
}

function Send-GitHubAsset {
    param([string]$Url, [string]$Token, [string]$FilePath, [string]$ContentType)
    for ($i = 0; $i -lt 5; $i++) {
        $tmp = [IO.Path]::GetTempFileName()
        $code = & curl.exe -sS -X POST -o $tmp -w "%{http_code}" -H "Authorization: Bearer $Token" -H "Accept: application/vnd.github+json" -H "Content-Type: $ContentType" --data-binary "@$FilePath" $Url
        $text = Get-Content $tmp -Raw
        Remove-Item $tmp -Force -ErrorAction SilentlyContinue
        if ($code -notin @("502", "503", "504", "000")) {
            if ($code -notmatch "^2") { throw "Upload HTTP $code : $text" }
            return ($text | ConvertFrom-Json)
        }
        Start-Sleep -Seconds 3
    }
    throw "Upload unreachable: $Url"
}

$apkItem = Get-Item $Apk
if (-not $VersionName) {
    if ($apkItem.BaseName -match "^NeriPlayer-(.+)$") { $VersionName = $Matches[1] } else { throw "Cannot infer VersionName from $($apkItem.Name); pass -VersionName" }
}
$assetName = "NeriPlayer_" + ($VersionName -replace '[^A-Za-z0-9.]+', '_') + "_arm64-v8a.apk"
$sha = (Get-FileHash $apkItem.FullName -Algorithm SHA256).Hash.ToLower()
$size = $apkItem.Length
$buildTime = [DateTimeOffset]::FromUnixTimeMilliseconds($BuildTimestamp).UtcDateTime.ToString("yyyy-MM-ddTHH:mm:ss.fff+00:00")
$meta = [ordered]@{
    build_uuid = $BuildUuid
    build_timestamp = $BuildTimestamp
    build_time = $buildTime
    build_version = $VersionName
    repository = $Repo
    artifacts = @(@{ name = $assetName; abi = "arm64-v8a"; abis = @("arm64-v8a"); size = $size; sha256 = $sha })
}
$work = Join-Path ([IO.Path]::GetTempPath()) ("neri-update-release-" + $VersionName)
New-Item -ItemType Directory -Path $work -Force | Out-Null
$metaFile = Join-Path $work "build-metadata.json"
[IO.File]::WriteAllText($metaFile, ($meta | ConvertTo-Json -Depth 6), (New-Object System.Text.UTF8Encoding($false)))
Write-Host "metadata written: $metaFile"

$token = Get-GitHubToken
if (-not $Tag) { $Tag = $VersionName }
if (-not $ReleaseName) { $ReleaseName = "NeriPlayer $VersionName (识曲+内录 · arm64)" }
if (-not $Notes) { $Notes = "自行构建版（听歌识曲 + 内录识曲）`n`n- 版本：$VersionName`n- 构建时间戳：$BuildTimestamp" }
$relFile = Join-Path $work "release-body.json"
[IO.File]::WriteAllText($relFile, (@{ tag_name = $Tag; name = $ReleaseName; body = $Notes; draft = $false; prerelease = $false; target_commitish = $TargetCommit } | ConvertTo-Json), (New-Object System.Text.UTF8Encoding($false)))
if ($ReleaseId -gt 0) {
    $rel = @{ id = $ReleaseId; html_url = "(existing release $ReleaseId)" }
    Write-Host "reusing release id=$ReleaseId"
} else {
    $rel = Invoke-GitHubJson -Method POST -Url "https://api.github.com/repos/$Repo/releases" -Token $token -BodyFile $relFile | ConvertFrom-Json
    Write-Host "release created: id=$($rel.id) html=$($rel.html_url)"
}
$up = "https://uploads.github.com/repos/$Repo/releases/$($rel.id)/assets"
$m = Send-GitHubAsset -Url ("{0}?name=build-metadata.json" -f $up) -Token $token -FilePath $metaFile -ContentType "application/json"
Write-Host "uploaded metadata: $($m.name) ($($m.size))"
$a = Send-GitHubAsset -Url ("{0}?name={1}" -f $up, $assetName) -Token $token -FilePath $apkItem.FullName -ContentType "application/vnd.android.package-archive"
Write-Host "uploaded apk: $($a.name) ($($a.size)) state=$($a.state)"