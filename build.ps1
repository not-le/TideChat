param(
    [switch]$Install,
    [switch]$SkipClean,
    [switch]$DebugBuild,
    [string]$Serial = ''
)

$ErrorActionPreference = 'Stop'
$Root = $PSScriptRoot
# 可以用环境变量覆盖，方便别人在自己机器上构建：
#   $env:ANDROID_SDK_ROOT / $env:ANDROID_HOME、$env:JAVA_HOME
$Sdk = if ($env:ANDROID_SDK_ROOT) { $env:ANDROID_SDK_ROOT }
       elseif ($env:ANDROID_HOME) { $env:ANDROID_HOME }
       elseif (Test-Path 'D:\visual studio\Share\Android\android-sdk') { 'D:\visual studio\Share\Android\android-sdk' }
       else { Join-Path $env:LOCALAPPDATA 'Android\Sdk' }
$BtVersion = if ($env:ANDROID_BUILD_TOOLS) { $env:ANDROID_BUILD_TOOLS } else { '35.0.0' }
$Bt = Join-Path $Sdk "build-tools\$BtVersion"
if (-not (Test-Path $Bt)) {
    $candidate = Get-ChildItem (Join-Path $Sdk 'build-tools') -Directory -ErrorAction SilentlyContinue |
        Sort-Object { [version]($_.Name -replace '[^0-9.]', '') } -ErrorAction SilentlyContinue |
        Select-Object -Last 1
    if ($candidate) { $Bt = $candidate.FullName }
}
$AndroidJar = Join-Path $Sdk 'platforms\android-35\android.jar'
$Jdk = if ($env:JAVA_HOME) { $env:JAVA_HOME }
       elseif (Test-Path 'E:\personalApps\Java') { 'E:\personalApps\Java' }
       else { '' }
$Build = Join-Path $Root 'build'
$OutDir = Join-Path $Root 'out'
$Keystore = Join-Path $Root 'keystore\debug.keystore'
$ApkUnsigned = Join-Path $Build 'app-unsigned.apk'
$ApkAligned = Join-Path $Build 'app-aligned.apk'
$ApkSigned = Join-Path $OutDir 'TideChat.apk'
$Javac = if ($Jdk) { Join-Path $Jdk 'bin\javac.exe' } else { 'javac' }
$Jar = if ($Jdk) { Join-Path $Jdk 'bin\jar.exe' } else { 'jar' }

function Step($name) { Write-Host "`n==> $name" -ForegroundColor Cyan }
function Fail($msg) { Write-Host "ERROR: $msg" -ForegroundColor Red; exit 1 }

foreach ($p in @($Sdk, $Bt, $AndroidJar, $Jdk)) {
    if (-not (Test-Path $p)) { Fail "missing $p" }
}

if (-not $SkipClean -and (Test-Path $Build)) {
    $resolved = (Resolve-Path $Build).Path
    if (-not $resolved.StartsWith($Root, [StringComparison]::OrdinalIgnoreCase)) { Fail "refuse to delete $resolved" }
    Remove-Item -Recurse -Force $Build
}
New-Item -ItemType Directory -Force -Path $Build, $OutDir, (Join-Path $Build 'gen'), (Join-Path $Build 'classes'), (Join-Path $Build 'dex') | Out-Null
if (-not (Test-Path (Split-Path $Keystore))) { New-Item -ItemType Directory -Force -Path (Split-Path $Keystore) | Out-Null }
if (-not (Test-Path $Keystore)) {
    Step 'Generate debug keystore'
    & "$Jdk\bin\keytool.exe" -genkeypair -keystore $Keystore -storepass android -keypass android `
        -alias androiddebugkey -dname 'CN=Android Debug,O=Android,C=US' -keyalg RSA -keysize 2048 -validity 10000
    if ($LASTEXITCODE -ne 0) { Fail 'keytool failed' }
}

Step 'aapt2 compile'
& "$Bt\aapt2.exe" compile --dir (Join-Path $Root 'res') -o (Join-Path $Build 'res.zip')
if ($LASTEXITCODE -ne 0) { Fail 'aapt2 compile failed' }

Step 'aapt2 link'
$debugFlag = @()
if ($DebugBuild) { $debugFlag = @('--debug-mode') }
& "$Bt\aapt2.exe" link -o $ApkUnsigned -I $AndroidJar `
    --manifest (Join-Path $Root 'AndroidManifest.xml') `
    -R (Join-Path $Build 'res.zip') `
    --java (Join-Path $Build 'gen') `
    --auto-add-overlay --min-sdk-version 26 --target-sdk-version 35 `
    --version-code 2 --version-name 2.1.0 @debugFlag
if ($LASTEXITCODE -ne 0) { Fail 'aapt2 link failed' }

Step 'javac'
$sources = @()
$sources += Get-ChildItem -Path (Join-Path $Root 'java') -Recurse -Filter *.java -ErrorAction SilentlyContinue | ForEach-Object { $_.FullName }
$sources += Get-ChildItem -Path (Join-Path $Build 'gen') -Recurse -Filter *.java | ForEach-Object { $_.FullName }
if ($sources.Count -eq 0) { Fail 'no java sources' }
$argfile = Join-Path $Build 'sources.txt'
$lines = $sources | ForEach-Object { '"' + ($_ -replace '\\', '/') + '"' }
[System.IO.File]::WriteAllLines($argfile, $lines, (New-Object System.Text.UTF8Encoding($false)))
& $Javac -encoding UTF-8 --release 17 -nowarn -classpath $AndroidJar -d (Join-Path $Build 'classes') "@$argfile"
if ($LASTEXITCODE -ne 0) { Fail 'javac failed' }

Step 'jar classes'
& $Jar --create --file (Join-Path $Build 'classes.jar') -C (Join-Path $Build 'classes') .
if ($LASTEXITCODE -ne 0) { Fail 'jar failed' }

Step 'd8'
& "$Bt\d8.bat" --lib $AndroidJar --min-api 26 --output (Join-Path $Build 'dex') (Join-Path $Build 'classes.jar')
if ($LASTEXITCODE -ne 0) { Fail 'd8 failed' }

Step 'package dex'
& $Jar --update --file $ApkUnsigned -C (Join-Path $Build 'dex') classes.dex
if ($LASTEXITCODE -ne 0) { Fail 'packaging classes.dex failed' }

Step 'zipalign'
& "$Bt\zipalign.exe" -f 4 $ApkUnsigned $ApkAligned
if ($LASTEXITCODE -ne 0) { Fail 'zipalign failed' }

Step 'apksigner'
& "$Bt\apksigner.bat" sign --ks $Keystore --ks-pass pass:android --key-pass pass:android --out $ApkSigned $ApkAligned
if ($LASTEXITCODE -ne 0) { Fail 'apksigner failed' }
& "$Bt\apksigner.bat" verify --print-certs $ApkSigned | Select-Object -First 4

$size = [math]::Round((Get-Item $ApkSigned).Length / 1KB, 1)
Write-Host "`nOK  $ApkSigned  ($size KB)" -ForegroundColor Green

if ($Install) {
    Step 'adb install'
    # 多设备时用 -s 指定（可设环境变量 ADB_SERIAL，或脚本参数 -Serial）
    $adbPrefix = @()
    $serial = if ($Serial) { $Serial } elseif ($env:ADB_SERIAL) { $env:ADB_SERIAL } else { '' }
    if ($serial) { $adbPrefix = @('-s', $serial) }
    & adb @adbPrefix install -r $ApkSigned
    if ($LASTEXITCODE -ne 0) { Fail 'adb install failed' }
    & adb @adbPrefix shell am force-stop com.tidechat.app
    & adb @adbPrefix shell am start -n com.tidechat.app/.MainActivity
}
