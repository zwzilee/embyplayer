# BP PLAYER —— Windows 命令行构建（无 Gradle / 无 sh / 无 zip）
#
# 与仓库自带 build.sh 等价，只是把 sed / zip / bash 换成了等价的 PowerShell
# 与 Python zipfile，这样在没装 Git Bash 的机器上也能出包。
#
# 用法：
#   .\build-tv.ps1
#   .\build-tv.ps1 -VName 2.71.14-tv -VCode 358
#   .\build-tv.ps1 -Unsigned          # 只出未签名包

param(
    [string]$VName = "2.71.13-tv",
    [string]$VCode = "357",
    [string]$Abi = "arm64-v8a",
    [switch]$NoLib,
    [switch]$Legacy
)

$ErrorActionPreference = "Continue"   # native 工具把进度写到 stderr，Stop 会误判为失败；各步骤自己查 LASTEXITCODE
$Root = Split-Path -Parent $MyInvocation.MyCommand.Path
$Proj = Join-Path $Root "bp-player-tv"
$Env  = Join-Path $Root "_buildenv"
if (-not (Test-Path $Env)) { $Env = $Root }   # ASCII 镜像布局：sdk/jdk17 直接挂在根上
$Jdk  = Join-Path $Env "jdk17\jdk-17.0.21.1+2"
$Sdk  = Join-Path $Env "sdk"
$BT   = Join-Path $Sdk "build-tools\34.0.0"
$AJar = Join-Path $Sdk "platforms\android-35\android.jar"
$D8Jar = Join-Path $Root "bt35\android-15\lib\d8.jar"
if (-not (Test-Path $D8Jar)) { $D8Jar = Join-Path $BT "lib\d8.jar" }
$Out  = Join-Path $Proj $(if ($Legacy) { "out-legacy" } else { "out" })
$MinSdk = $(if ($Legacy) { "14" } else { "26" })
$SrcDir = $(if ($Legacy) { "src-legacy" } else { "src" })
$LibJars = @(Get-ChildItem (Join-Path $Proj "libs") -Filter *.jar)
if ($Legacy) { $LibJars = @($LibJars | Where-Object { $_.Name -notlike "media3-*" }) }
$Tools = Join-Path $Root "tools"

$KS      = Join-Path $Proj "keystore\bp.jks"
$KSPass  = "bpplayer"
$KSAlias = "bpkey"

function Step($msg) { Write-Host ""; Write-Host "== $msg" -ForegroundColor Cyan }

Step "0. 环境检查"
foreach ($f in @("$BT\aapt2.exe", "$BT\zipalign.exe", "$BT\lib\d8.jar", $AJar, "$Proj\AndroidManifest.xml", (Join-Path $Proj $SrcDir))) {
    if (-not (Test-Path $f)) { throw "缺少：$f" }
}
# 版本号写回 Manifest，避免产物和脚本参数对不上
$man = Join-Path $Proj "AndroidManifest.xml"
$text = Get-Content $man -Raw -Encoding UTF8
$text = [regex]::Replace($text, 'android:versionCode="\d*"', 'android:versionCode="' + $VCode + '"')
$text = [regex]::Replace($text, 'android:versionName="[^"]*"', 'android:versionName="' + $VName + '"')
# aapt2 rejects a BOM in front of the XML declaration, so write UTF-8 without one.
[System.IO.File]::WriteAllText($man, $text, (New-Object System.Text.UTF8Encoding($false)))

if (Test-Path $Out) { Remove-Item $Out -Recurse -Force }
New-Item -ItemType Directory -Force -Path "$Out\classes", "$Out\dex", "$Out\res", "$Out\gen" | Out-Null

Step "1. aapt2 compile"
& "$BT\aapt2.exe" compile --dir "$Proj\res" -o "$Out\res"
if ($LASTEXITCODE -ne 0) { throw "aapt2 compile 失败" }

Step "2. aapt2 link"
$flats = Get-ChildItem "$Out\res" -Filter *.flat | ForEach-Object { $_.FullName }
$aargs = @(
    "link", "-I", $AJar,
    "--manifest", $man,
    "--java", "$Out\gen",
    "--min-sdk-version", $MinSdk, "--target-sdk-version", "34",
    "--version-code", $VCode, "--version-name", $VName,
    "--custom-package", "com.yamada.embypocket",
    "-A", "$Proj\assets",
    "-o", "$Out\base.apk"
) + $flats + @("--auto-add-overlay")
& "$BT\aapt2.exe" @aargs
if ($LASTEXITCODE -ne 0) { throw "aapt2 link 失败" }

Step "3. javac"
Push-Location $Proj
try {
    $src = Get-ChildItem (Join-Path $Proj $SrcDir) -Recurse -Filter *.java | ForEach-Object { $_.FullName }
    $src += "$Out\gen\com\yamada\embypocket\R.java"
    $cp = $AJar
    $LibJars | ForEach-Object { $cp += ";" + $_.FullName }
    $jargs = @("-J-Duser.language=en", "-J-Duser.country=US", "-source", "8", "-target", "8", "-classpath", $cp, "-encoding", "UTF-8",
        "-nowarn", "-d", "$Out\classes") + $src
    & "$Jdk\bin\javac.exe" @jargs
    if ($LASTEXITCODE -ne 0) { throw "javac 失败" }
} finally { Pop-Location }

Step "4. d8"
Push-Location "$Out\classes"
try {
    & "$Jdk\bin\jar.exe" cf "$Out\app.jar" .
} finally { Pop-Location }
$d8args = @("--min-api", $MinSdk, "--lib", $AJar, "--output", "$Out\dex", "$Out\app.jar")
$LibJars | ForEach-Object { $d8args += $_.FullName }
& "$Jdk\bin\java.exe" -Xmx2g -cp $D8Jar com.android.tools.r8.D8 @d8args
if ($LASTEXITCODE -ne 0) { throw "d8 失败" }

Step "5. 打包（dex + lib）"
# $Abi 决定打进哪个 ABI 目录；armeabi-v7a 只有 mihomo + hevtun（mpv 那组没有 32 位）。
# -NoLib 只出界面测试包，一个 .so 都不带。
$LibSrc = Join-Path $Proj "lib\$Abi"
New-Item -ItemType Directory -Force -Path "$Out\stage" | Out-Null
Copy-Item "$Out\base.apk" "$Out\unsigned.apk" -Force
Copy-Item "$Out\dex\*.dex" "$Out\stage\"
if (-not $NoLib) {
    if (-not (Test-Path $LibSrc)) { throw "缺少 ABI 目录：$LibSrc" }
    $soFiles = Get-ChildItem $LibSrc -Filter *.so
    if ($Legacy) { $soFiles = @($soFiles | Where-Object { $_.Name -notmatch '^(libmpv|libffmpeg|libass|libav)' }) }
    $soCount = @($soFiles).Count
    if ($soCount -eq 0) { throw "ABI 目录里没有 .so：$LibSrc" }
    New-Item -ItemType Directory -Force -Path "$Out\stage\lib\$Abi" | Out-Null
    $soFiles | ForEach-Object { Copy-Item $_.FullName "$Out\stage\lib\$Abi\" }
    Write-Host ("    ABI={0}  .so={1}" -f $Abi, $soCount)
} else {
    Write-Host "    -NoLib：跳过所有 .so"
}
& python (Join-Path $Tools "pack.py") "$Out\stage" "$Out\unsigned.apk"
if ($LASTEXITCODE -ne 0) { throw "打包失败" }

Step "6. zipalign"
& "$BT\zipalign.exe" -f -p 4 "$Out\unsigned.apk" "$Out\aligned.apk"
if ($LASTEXITCODE -ne 0) { throw "zipalign 失败" }

Step "7. 签名"
if ($Unsigned) {
    $dst = "$Out\BP-PLAYER-$VName-unsigned.apk"
    Copy-Item "$Out\aligned.apk" $dst -Force
    Write-Host "未签名产物：$dst"
} else {
    if (-not (Test-Path $KS)) {
        New-Item -ItemType Directory -Force -Path (Split-Path $KS) | Out-Null
        & "$Jdk\bin\keytool.exe" -genkeypair -keystore $KS -alias $KSAlias -keyalg RSA `
            -keysize 2048 -validity 10000 -storepass $KSPass -keypass $KSPass `
            -dname "CN=BP Player, OU=TV, O=BP, L=Home, ST=Home, C=CN"
    }
    $dst = "$Out\BP-PLAYER-$VName.apk"
    & "$Jdk\bin\java.exe" -jar "$BT\lib\apksigner.jar" sign `
        --ks $KS --ks-pass "pass:$KSPass" --key-pass "pass:$KSPass" `
        --ks-key-alias $KSAlias --out $dst "$Out\aligned.apk"
    if ($LASTEXITCODE -ne 0) { throw "签名失败" }
    & "$Jdk\bin\java.exe" -jar "$BT\lib\apksigner.jar" verify --print-certs $dst | Select-Object -First 4
    Write-Host "产物：$dst" -ForegroundColor Green
}
Write-Host "DONE" -ForegroundColor Green
