# Phase 0 auf einem Geraet ausfuehren: App installieren, Modelle kopieren, messen, Ergebnisse holen.
# Beispiel:  .\bench\run.ps1 -Serial <adb-serial> -Jobs all
param(
    [string]$Serial = "",
    [string]$Jobs = "all",
    [string]$Out = "",
    [int]$TimeoutMin = 90,
    [switch]$SkipPush,
    [switch]$Keep
)
$ErrorActionPreference = "Stop"
$here = Split-Path -Parent $MyInvocation.MyCommand.Path
$adb = Join-Path $env:LOCALAPPDATA "Android\Sdk\platform-tools\adb.exe"
$pkg = "dev.hermeshome.bench"
$dir = "/sdcard/Android/data/$pkg/files"
$sel = @(); if ($Serial) { $sel = @("-s", $Serial) }
# PowerShell 5.1 macht aus stderr sonst einen Abbruch.
function Invoke-Adb { $ErrorActionPreference = "Continue"; & $adb @sel @args }

if (-not $Serial -and @(& $adb devices | Select-String "\tdevice$").Count -ne 1) {
    throw "Genau ein Geraet anschliessen (USB-Debugging an) oder -Serial angeben."
}
$apk = Join-Path $here "build\outputs\apk\debug\bench-debug.apk"
if (-not (Test-Path $apk)) { throw "APK fehlt. Zuerst: .\gradlew.bat :bench:assembleDebug" }
Invoke-Adb install -r -g $apk | Out-Null
if ($LASTEXITCODE -ne 0) { throw "Installation fehlgeschlagen." }
Invoke-Adb shell appops set $pkg SYSTEM_ALERT_WINDOW allow | Out-Null

# Einmal starten, damit die App ihren Datenordner selbst anlegt.
Invoke-Adb shell am start -n "$pkg/.MainActivity" | Out-Null
Start-Sleep 3
if (-not $SkipPush) {
    $have = @(Invoke-Adb shell "ls $dir/models 2>/dev/null" | ForEach-Object { $_.Trim() })
    Get-ChildItem (Join-Path $here "models") | Where-Object { $have -notcontains $_.Name } | ForEach-Object {
        Write-Host "kopiere $($_.Name)"
        Invoke-Adb push --sync $_.FullName "$dir/models/$($_.Name)" | Out-Null
        if ($LASTEXITCODE -ne 0) { throw "Kopieren fehlgeschlagen: $($_.Name)" }
    }
}
$clear = if ($Keep) { "false" } else { "true" }
Invoke-Adb shell am start -n "$pkg/.MainActivity" --es jobs $Jobs --ez clear $clear | Out-Null
if (-not $Out) { $Out = Join-Path $here "results\$(Get-Date -Format yyyyMMdd-HHmm)" }
New-Item -ItemType Directory -Force $Out | Out-Null
$file = Join-Path $Out "results.jsonl"
$end = (Get-Date).AddMinutes($TimeoutMin); $seen = 0
while ((Get-Date) -lt $end) {
    Start-Sleep 5
    $lines = @(Invoke-Adb shell "cat $dir/results.jsonl 2>/dev/null")
    for (; $seen -lt $lines.Count; $seen++) {
        $r = $lines[$seen] | ConvertFrom-Json
        Write-Host ("{0,-24} {1}" -f $r.job, $r.status)
    }
    if ($lines.Count -and ($lines[-1] | ConvertFrom-Json).job -eq "end") { break }
}
Invoke-Adb pull "$dir/results.jsonl" $file | Out-Null
python (Join-Path $here "report.py") $file | Tee-Object (Join-Path $Out "report.md")
