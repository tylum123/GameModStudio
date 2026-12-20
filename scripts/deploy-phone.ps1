param(
    [string]$DeviceSerial = "",
    [switch]$SkipBuild,
    [switch]$SkipLaunch
)

$ErrorActionPreference = "Stop"
$RepoRoot = Split-Path -Parent $PSScriptRoot
$ApkPath = Join-Path $RepoRoot "GameModStudio-debug.apk"
$Adb = "C:\Users\MyPC\AppData\Local\Android\Sdk\platform-tools\adb.exe"

if (-not (Test-Path $Adb)) {
    throw "ADB not found at $Adb"
}

if (-not $SkipBuild) {
    Write-Host "[1/4] Building :app:assembleDebug..." -ForegroundColor Cyan
    $env:JAVA_HOME = "C:\Program Files\Microsoft\jdk-17.0.15.6-hotspot"
    $env:ANDROID_HOME = "C:\Users\MyPC\AppData\Local\Android\Sdk"
    Push-Location $RepoRoot
    try {
        & .\gradlew.bat :app:assembleDebug --offline --console=plain
        if ($LASTEXITCODE -ne 0) { throw "Gradle assembleDebug failed ($LASTEXITCODE)" }
    } finally {
        Pop-Location
    }
}

if (-not (Test-Path $ApkPath)) {
    throw "APK not found at $ApkPath"
}

$adbArgs = @()
if ($DeviceSerial) { $adbArgs += @("-s", $DeviceSerial) }

Write-Host "[2/4] Pushing APK to /sdcard/Download/Zalo/GameModStudio-debug.apk..." -ForegroundColor Cyan
& $Adb @adbArgs push $ApkPath "/sdcard/Download/Zalo/GameModStudio-debug.apk"
if ($LASTEXITCODE -ne 0) { throw "adb push failed ($LASTEXITCODE)" }

& $Adb @adbArgs shell "am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file:///sdcard/Download/Zalo/GameModStudio-debug.apk" | Out-Null

Write-Host "[3/4] Installing APK on phone (adb install -r)..." -ForegroundColor Cyan
& $Adb @adbArgs install -r $ApkPath
if ($LASTEXITCODE -ne 0) { throw "adb install failed ($LASTEXITCODE)" }

if (-not $SkipLaunch) {
    Write-Host "[4/4] Launching GameModStudio..." -ForegroundColor Cyan
    & $Adb @adbArgs shell "am start -W -n com.gamemodstudio.app/.MainActivity"
}

Write-Host "Done! APK synced to /sdcard/Download/Zalo/GameModStudio-debug.apk and installed." -ForegroundColor Green
