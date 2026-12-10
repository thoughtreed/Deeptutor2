<#
.SYNOPSIS
    构建 DeepTutor 移动端 APK —— 不依赖 Gradle / Android Studio。

.DESCRIPTION
    只用 Android SDK 里的 aapt2 / d8 / zipalign / apksigner 加 JDK 的 javac，
    把 app/src/main 直接编译成已签名 APK。适合没装 Android Studio 的机器，
    也让构建过程完全可复核（每一步命令都在下面）。

    前置条件：
      * JDK 17（JAVA_HOME 指向它，需要 javac / keytool）
      * Android SDK：build-tools（含 aapt2、d8、zipalign、apksigner）与 platforms/android-34 或更高

.PARAMETER SdkRoot
    Android SDK 根目录。默认取 $env:ANDROID_SDK_ROOT，其次 $env:ANDROID_HOME，
    最后尝试本脚本同级的 AndroidSdk 目录。

.PARAMETER VersionName
    versionName，默认 1.4.1。

.PARAMETER VersionCode
    versionCode，默认 1。

.EXAMPLE
    .\build-apk.ps1 -SdkRoot "C:\Users\me\android-sdk"
#>
[CmdletBinding()]
param(
    [string]$SdkRoot = "",
    [string]$VersionName = "1.4.1",
    [int]$VersionCode = 25,
    [string]$OutDir = (Join-Path $PSScriptRoot "dist"),
    [string]$KeystorePass = "deeptutor-mobile"
)

$ErrorActionPreference = "Stop"
$ProgressPreference = "SilentlyContinue"

function Fail($msg) { Write-Host "ERROR: $msg" -ForegroundColor Red; exit 1 }
function Step($msg) { Write-Host "==> $msg" -ForegroundColor Cyan }
function Run([string]$exe, [string[]]$arguments) {
    Write-Verbose "$exe $($arguments -join ' ')"
    # PowerShell 5.1 会把原生命令的 stderr 当成错误记录，而 keytool / javac / aapt2
    # 的常规输出与诊断信息都在 stderr 上。这里临时放开，仅以退出码判定成败。
    $prev = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    & $exe @arguments 2>&1 | ForEach-Object { Write-Host "$_" }
    $code = $LASTEXITCODE
    $ErrorActionPreference = $prev
    if ($code -ne 0) { Fail "$([IO.Path]::GetFileName($exe)) 退出码 $code" }
}

# ---------------------------------------------------------------- 工具链定位
$ProjectRoot = $PSScriptRoot
$AppDir = Join-Path $ProjectRoot "app"
$SrcMain = Join-Path $AppDir "src\main"
$BuildDir = Join-Path $ProjectRoot "build"
$KeystoreDir = Join-Path $ProjectRoot "keystore"
$Keystore = Join-Path $KeystoreDir "deeptutor-release.jks"

if (-not $SdkRoot) {
    if ($env:ANDROID_SDK_ROOT) { $SdkRoot = $env:ANDROID_SDK_ROOT }
    elseif ($env:ANDROID_HOME) { $SdkRoot = $env:ANDROID_HOME }
    elseif (Test-Path (Join-Path $ProjectRoot "AndroidSdk")) { $SdkRoot = Join-Path $ProjectRoot "AndroidSdk" }
}
if (-not $SdkRoot -or -not (Test-Path $SdkRoot)) {
    Fail "找不到 Android SDK。请用 -SdkRoot 指定，或设置 ANDROID_SDK_ROOT 环境变量。`n需要包含：build-tools（aapt2/d8/zipalign/apksigner）与 platforms/android-34。"
}

$BuildTools = Get-ChildItem (Join-Path $SdkRoot "build-tools") -Directory -ErrorAction SilentlyContinue |
    Where-Object { Test-Path (Join-Path $_.FullName "aapt2.exe") } |
    Sort-Object { [version]($_.Name -replace '[^0-9\.].*$', '') } -Descending |
    Select-Object -First 1
if (-not $BuildTools) { Fail "$SdkRoot\build-tools 下没有可用的 build-tools（缺 aapt2.exe）。" }

$Platform = Get-ChildItem (Join-Path $SdkRoot "platforms") -Directory -ErrorAction SilentlyContinue |
    Where-Object { Test-Path (Join-Path $_.FullName "android.jar") } |
    Sort-Object Name -Descending |
    Select-Object -First 1
if (-not $Platform) { Fail "$SdkRoot\platforms 下没有 android.jar（需要 platforms/android-34 或更高）。" }

$Aapt2 = Join-Path $BuildTools.FullName "aapt2.exe"
$D8 = Join-Path $BuildTools.FullName "d8.bat"
$ZipAlign = Join-Path $BuildTools.FullName "zipalign.exe"
$ApkSigner = Join-Path $BuildTools.FullName "apksigner.bat"
$AndroidJar = Join-Path $Platform.FullName "android.jar"

if ($env:JAVA_HOME) {
    $Javac = Join-Path $env:JAVA_HOME "bin\javac.exe"
    $Keytool = Join-Path $env:JAVA_HOME "bin\keytool.exe"
} else {
    $Javac = "javac"; $Keytool = "keytool"
}
foreach ($tool in @($Aapt2, $D8, $ZipAlign, $ApkSigner, $AndroidJar)) {
    if (-not (Test-Path $tool)) { Fail "缺少 $tool" }
}

Step "SDK: $SdkRoot"
Write-Host "    build-tools: $($BuildTools.Name)"
Write-Host "    platform:    $($Platform.Name)"
Write-Host "    javac:       $Javac"

# -------------------------------------------------------------------- 清理
if (Test-Path $BuildDir) { Remove-Item $BuildDir -Recurse -Force }
New-Item -ItemType Directory -Force -Path $BuildDir, $OutDir, $KeystoreDir | Out-Null

# ------------------------------------------------------------------ 签名密钥
if (-not (Test-Path $Keystore)) {
    Step "生成签名密钥 keystore/deeptutor-release.jks"
    Run $Keytool @(
        "-genkeypair", "-keystore", $Keystore, "-alias", "deeptutor",
        "-keyalg", "RSA", "-keysize", "2048", "-validity", "10950",
        "-storepass", $KeystorePass, "-keypass", $KeystorePass,
        "-dname", "CN=DeepTutor Mobile, OU=Community Client, O=DeepTutor Mobile, L=Hong Kong, C=CN"
    )
} else {
    Write-Host "    复用已有签名密钥：$Keystore"
}

# ------------------------------------------------------------------ Manifest
Step "注入 package 到临时 Manifest（源码 Manifest 保持 AGP 兼容）"
$manifestSrc = Join-Path $SrcMain "AndroidManifest.xml"
$manifestBuild = Join-Path $BuildDir "AndroidManifest.xml"
$manifestText = Get-Content $manifestSrc -Raw -Encoding UTF8
$anchor = '<manifest xmlns:android="http://schemas.android.com/apk/res/android">'
if ($manifestText -notmatch [regex]::Escape($anchor)) { Fail "Manifest 结构已改动，找不到注入锚点。" }
$manifestText = $manifestText.Replace($anchor, '<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="com.deeptutor.mobile">')
[IO.File]::WriteAllText($manifestBuild, $manifestText, (New-Object System.Text.UTF8Encoding($false)))

# -------------------------------------------------------------------- 资源
Step "aapt2 compile（资源编译）"
$resZip = Join-Path $BuildDir "res.zip"
Run $Aapt2 @("compile", "--dir", (Join-Path $SrcMain "res"), "-o", $resZip)

Step "aapt2 link（生成资源 APK 与 R.java）"
$genDir = Join-Path $BuildDir "gen"
New-Item -ItemType Directory -Force -Path $genDir | Out-Null
$baseApk = Join-Path $BuildDir "base.apk"
Run $Aapt2 @(
    "link", "-o", $baseApk,
    "-I", $AndroidJar,
    "--manifest", $manifestBuild,
    "--java", $genDir,
    "-R", $resZip,
    "--auto-add-overlay",
    "--min-sdk-version", "29",
    "--target-sdk-version", "34",
    "--version-code", "$VersionCode",
    "--version-name", "$VersionName"
)

# -------------------------------------------------------------------- 编译
Step "javac 编译 Java 源码"
$classesDir = Join-Path $BuildDir "classes"
New-Item -ItemType Directory -Force -Path $classesDir | Out-Null
$javaFiles = @(Get-ChildItem (Join-Path $SrcMain "java") -Recurse -Filter *.java | ForEach-Object { $_.FullName })
$javaFiles += @(Get-ChildItem $genDir -Recurse -Filter *.java | ForEach-Object { $_.FullName })
if ($javaFiles.Count -eq 0) { Fail "没有找到 Java 源文件。" }
$javacArgs = @(
    "-J-Duser.language=en", "-J-Duser.country=US",
    "-encoding", "UTF-8",
    "-source", "11", "-target", "11",
    "-nowarn",
    "-classpath", $AndroidJar,
    "-d", $classesDir
) + $javaFiles
Run $Javac $javacArgs

Step "d8 生成 classes.dex"
$dexDir = Join-Path $BuildDir "dex"
New-Item -ItemType Directory -Force -Path $dexDir | Out-Null
$classFiles = @(Get-ChildItem $classesDir -Recurse -Filter *.class | ForEach-Object { $_.FullName })
$dexArgs = @(
    "--release",
    "--lib", $AndroidJar,
    "--min-api", "29",
    "--output", $dexDir
) + $classFiles
Run $D8 $dexArgs

# ------------------------------------------------------------------- 打包
Step "把 classes.dex 写入 APK"
Add-Type -AssemblyName System.IO.Compression.FileSystem
$dex = Join-Path $dexDir "classes.dex"
$zip = [System.IO.Compression.ZipFile]::Open($baseApk, "Update")
try {
    [System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip, $dex, "classes.dex", "Optimal") | Out-Null
    # native 库：安装后会被解到 nativeLibraryDir 并带可执行位（内置运行时靠这个 exec proot）
    $jniRoot = Join-Path $SrcMain "jniLibs"
    if (Test-Path $jniRoot) {
        foreach ($abi in Get-ChildItem $jniRoot -Directory) {
            foreach ($so in Get-ChildItem $abi.FullName -File -Filter *.so) {
                $entry = "lib/$($abi.Name)/$($so.Name)"
                [System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip, $so.FullName, $entry, "Optimal") | Out-Null
                Write-Host "    + $entry ($([math]::Round($so.Length/1KB,1)) KB)"
            }
        }
    }
} finally {
    $zip.Dispose()
}

Step "zipalign 对齐"
$aligned = Join-Path $BuildDir "aligned.apk"
Run $ZipAlign @("-p", "-f", "4", $baseApk, $aligned)

# -------------------------------------------------------------------- 签名
Step "apksigner 签名"
$finalName = "DeepTutor-Mobile-v$VersionName.apk"
$finalApk = Join-Path $OutDir $finalName
Run $ApkSigner @(
    "sign",
    "--ks", $Keystore,
    "--ks-key-alias", "deeptutor",
    "--ks-pass", "pass:$KeystorePass",
    "--key-pass", "pass:$KeystorePass",
    "--v1-signing-enabled", "true",
    "--v2-signing-enabled", "true",
    "--v3-signing-enabled", "true",
    "--out", $finalApk,
    $aligned
)

# -------------------------------------------------------------------- 验证
# 注意：apksigner 默认按 APK 自身的 minSdkVersion 校验，minSdk>=28 时只汇报 v3。
# 用 --min-sdk-version 21 校准后才会逐项校验 v1/v2/v3，这里用它做完整断言。
Step "验证签名（v1 + v2 + v3）"
$prev = $ErrorActionPreference
$ErrorActionPreference = "Continue"
$verifyOut = & $ApkSigner verify --verbose --min-sdk-version 21 --max-sdk-version 34 --print-certs $finalApk 2>&1 | Out-String
$ErrorActionPreference = $prev
Write-Host $verifyOut.Trim()
foreach ($scheme in @("v1", "v2", "v3")) {
    if ($verifyOut -notmatch "Verified using $scheme scheme.*: true") { Fail "$scheme 签名校验未通过" }
}

Step "读取 APK 元信息"
& $Aapt2 dump badging $finalApk | Select-Object -First 12

$size = [math]::Round((Get-Item $finalApk).Length / 1KB, 1)
Write-Host ""
Write-Host "完成：$finalApk（$size KB）" -ForegroundColor Green
Write-Host "SHA-256：$((Get-FileHash $finalApk -Algorithm SHA256).Hash)" -ForegroundColor Green
