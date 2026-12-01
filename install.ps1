# Puts Hermes Home on an Android device connected over USB.
#   .\install.ps1                 install the app, copy models that are here, start
#   .\install.ps1 -Serial XYZ     a certain device
#   .\install.ps1 -NoModels       load the models in the app later
#   .\install.ps1 -Control        also enables device control (accessibility) over USB.
#                                 For ROMs whose settings page crashes. Hermes can then operate apps.
param([string]$Serial = "", [switch]$NoModels, [switch]$Control, [string]$Apk = "")
$ErrorActionPreference = "Stop"
$here = Split-Path -Parent $MyInvocation.MyCommand.Path
$adb = @((Join-Path $here "adb.exe"), (Join-Path $env:LOCALAPPDATA "Android\Sdk\platform-tools\adb.exe")) | Where-Object { Test-Path $_ } | Select-Object -First 1
if (-not $adb) { $c = Get-Command adb -ErrorAction SilentlyContinue; if ($c) { $adb = $c.Source } else { throw "adb not found." } }
$pkg = "dev.hermeshome.app"
$dir = "/sdcard/Android/data/$pkg/files/models"
$sel = @(); if ($Serial) { $sel = @("-s", $Serial) }
function Invoke-Adb { $ErrorActionPreference = "Continue"; & $adb @sel @args }

if (-not $Apk) { $Apk = Get-ChildItem (Join-Path $here "dist\HermesHome-*.apk") | Sort-Object LastWriteTime | Select-Object -Last 1 -ExpandProperty FullName }
if (-not $Apk) { throw "No APK found in dist\." }
if (-not $Serial -and @(& $adb devices | Select-String "\tdevice$").Count -ne 1) { throw "Connect exactly one device and confirm USB debugging (or pass -Serial)." }
$abi = (Invoke-Adb shell getprop ro.product.cpu.abi).Trim()
if ($abi -ne "arm64-v8a") { Write-Warning "The device reports $abi. The app is built for arm64-v8a." }
$sdk = [int](Invoke-Adb shell getprop ro.build.version.sdk)
if ($sdk -lt 31) { throw "Android 12 or newer needed, found API $sdk." }

Write-Host "Installing $(Split-Path -Leaf $Apk)"
Invoke-Adb install -r -g $Apk
if ($LASTEXITCODE -ne 0) { throw "Installation failed. On a signature conflict uninstall first (deletes settings)." }
Invoke-Adb shell am start -n "$pkg/.ui.MainActivity" | Out-Null

$src = Join-Path $here "bench\models"
if (-not $NoModels -and (Test-Path $src)) {
    Start-Sleep 5
    $sets = "sherpa-onnx-streaming-zipformer-de-kroko-2025-08-06", "sherpa-onnx-supertonic-3-tts-int8-2026-05-11", "3dspeaker_speech_campplus_sv_en_voxceleb_16k.onnx", "sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8"
    foreach ($s in $sets) {
        $p = Join-Path $src $s
        if (-not (Test-Path $p)) { continue }
        Write-Host "Copying $s"
        Invoke-Adb push --sync $p "$dir/$s" | Out-Null
        if ($LASTEXITCODE -ne 0) { Write-Warning "Cannot copy. Please load the models in the app."; break }
    }
    Invoke-Adb shell am force-stop $pkg
    Invoke-Adb shell am start -n "$pkg/.ui.MainActivity" | Out-Null
}
if ($Control) {
    Invoke-Adb shell pm grant $pkg android.permission.WRITE_SECURE_SETTINGS
    $me = "$pkg/dev.hermeshome.app.device.ControlService"
    $now = (Invoke-Adb shell settings get secure enabled_accessibility_services | Out-String).Trim()
    if ($now -notlike "*$me*") {
        $all = if ($now -and $now -ne "null") { "${now}:$me" } else { $me }
        Invoke-Adb shell settings put secure enabled_accessibility_services $all
    }
    Invoke-Adb shell settings put secure accessibility_enabled 1
    Start-Sleep 3
    $bound = (Invoke-Adb shell dumpsys accessibility | Out-String) -match "Bound services:\{[^}]*Hermes"
    if ($bound) { Write-Host "Device control is on." } else { Write-Warning "Device control was not accepted by the system. Please look at the log in the app." }
}
Write-Host "Done. Continue on the device."
