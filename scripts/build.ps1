[CmdletBinding()]
param(
    [ValidateSet('Debug', 'Release')]
    [string]$Variant = 'Debug',

    [switch]$RunTests,

    [switch]$AssembleAndroidTest
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$gradle = Join-Path $repoRoot 'gradlew.bat'

if (-not (Test-Path -LiteralPath $gradle)) {
    throw "找不到 Gradle Wrapper: $gradle"
}

$localProperties = Join-Path $repoRoot 'local.properties'
if (-not (Test-Path -LiteralPath $localProperties)) {
    throw "缺少 local.properties。请先配置 Android SDK 路径，例如 sdk.dir=C:\\Users\\<用户名>\\AppData\\Local\\Android\\Sdk"
}

$java = Get-Command java -ErrorAction SilentlyContinue
if (-not $java) {
    throw '找不到 java。请安装 JDK 21，并把 java 加入 PATH 或设置 JAVA_HOME。'
}

$task = ":app:assemble$Variant"
$gradleArgs = @($task, '--no-daemon')
if ($RunTests) {
    $gradleArgs += ":app:test${Variant}UnitTest"
}
if ($AssembleAndroidTest) {
    $gradleArgs += ":app:assemble${Variant}AndroidTest"
}

Write-Host "TuneNest 构建开始"
Write-Host "项目目录: $repoRoot"
Write-Host "变体: $Variant"
Write-Host "任务: $($gradleArgs -join ' ')"

Push-Location $repoRoot
try {
    & $gradle @gradleArgs
    if ($LASTEXITCODE -ne 0) {
        throw "Gradle 构建失败，退出码: $LASTEXITCODE"
    }
} finally {
    Pop-Location
}

$apkDir = Join-Path $repoRoot "app\\build\\outputs\\apk\\$($Variant.ToLowerInvariant())"
$apks = @(Get-ChildItem -LiteralPath $apkDir -Filter '*.apk' -File -ErrorAction SilentlyContinue)
if ($apks.Count -eq 0) {
    throw "构建成功但没有找到 APK: $apkDir"
}

Write-Host ''
Write-Host '构建完成:'
foreach ($apk in $apks) {
    $hash = (Get-FileHash -LiteralPath $apk.FullName -Algorithm SHA256).Hash
    Write-Host "- $($apk.FullName)"
    Write-Host "  SHA-256: $hash"
}
