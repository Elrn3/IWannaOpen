# Plays a bug report from the app back on the PC, up to the moment it was saved, and says whether the game did the same
# again (see OpenGMK/gm8emulator/src/report.rs). The game's folder is copied, and the saves in the report are put in
# the copy, so nothing in the original changes.
#
# Usage example (-Report is a report's folder, or the ZIP file the app exports; -Game is the game's folder):
#   .\scripts\replay-report.ps1 -Report "D:\2026-12-23 01.10.00 rukimin.zip" -Game testgames\i_wanna_be_the_rukimin_ver7c
#
# To copy the reports from a phone:
#   adb pull /sdcard/Android/data/io.github.elrn3.iwannaopen.dev/files/reports
#
# The result is in results\replay_<Name>: the report the replay saved at the same moment (to compare with the player's),
# screenshots of -Shots, and stderr.txt.
param(
    [Parameter(Mandatory = $true)][string]$Report,
    [Parameter(Mandatory = $true)][string]$Game,
    [string]$Name = 'report',
    [int[]]$Shots = @(),
    [switch]$RealTime,     # at the game's own speed, with sound, to watch it (otherwise as fast as it goes)
    [switch]$RealDlls,     # for a report made on Windows with the game's own DLLs
    [string[]]$Switches = @(), # test switches that were on then, e.g. 'GM8DEV_GOTO=30:17' (see devtest.rs; others are off)
    [int]$TimeoutSec = 3600
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$emu = Join-Path $root 'OpenGMK\target\release\gm8emulator.exe'
$reportDir = (Resolve-Path -LiteralPath $Report).Path
$gameDir = (Resolve-Path -LiteralPath $Game).Path
$outDir = Join-Path $root "results\replay_$Name"
if (Test-Path -LiteralPath $outDir) { Remove-Item -LiteralPath $outDir -Recurse -Force }
$copy = Join-Path $outDir 'game'
New-Item -ItemType Directory -Force -Path $copy | Out-Null
if ($reportDir -like '*.zip') {
    $unpacked = Join-Path $outDir 'report'
    Expand-Archive -LiteralPath $reportDir -DestinationPath $unpacked
    $reportDir = (Get-ChildItem -LiteralPath $unpacked -Recurse -File -Filter inputs.txt | Select-Object -First 1).DirectoryName
}
$memo = Join-Path $reportDir 'memo.txt'
if (Test-Path -LiteralPath $memo) { "memo: $(Get-Content -LiteralPath $memo -Raw -Encoding UTF8)" }
# What the game stopped with, if the report is about that
function Get-StopReason($dir) {
    (Get-Content -LiteralPath (Join-Path $dir 'report.txt') -Encoding UTF8 | Where-Object { $_ -match '^error: ' } | Select-Object -First 1) -replace '^error: ', ''
}
$reason = Get-StopReason $reportDir
if ($reason) { "it stopped with: $reason" }

# The report's files are named from the exe's folder, which may be somewhere inside the one given
$text = Get-Content -LiteralPath (Join-Path $reportDir 'report.txt') -Encoding UTF8
$exeName = ($text | Where-Object { $_ -match '^exe: (.+) \(\d+ bytes, ' } | Select-Object -First 1) -replace '^exe: (.+) \(\d+ bytes, .*$', '$1'
$exe = Get-ChildItem -LiteralPath $gameDir -Recurse -File | Where-Object { $_.Name -eq $exeName } |
    Sort-Object { $_.FullName.Length } | Select-Object -First 1
if (-not $exe) { throw "the game's exe ($exeName) isn't in $gameDir" }
$gameDir = $exe.DirectoryName

# The game as it was: a copy of the folder, without what wasn't there, and with the saves that were
& robocopy $gameDir $copy /MIR /NJH /NJS /NDL /NFL /NP /R:1 /W:1 | Out-Null
$there = @{}
$missing = @()
$emptyFolders = @()
foreach ($line in Get-Content -LiteralPath (Join-Path $reportDir 'files.txt') -Encoding UTF8) {
    # A mark (* in the report, + changed but too big for it, or nothing), the size, the time and the name
    if ($line -notmatch '^(.) +(\d+) (\d+) (.+)$') { continue }
    $mark, $size, $file = $Matches[1], [long]$Matches[2], $Matches[4].Replace('/', '\')
    if ($file.EndsWith('\')) { $emptyFolders += $file.TrimEnd('\'); continue }
    $there[$file.ToLowerInvariant()] = $true
    if ($mark -eq '*') { continue }
    $here = Get-Item -LiteralPath (Join-Path $copy $file) -ErrorAction SilentlyContinue
    if (-not $here -or $here.Length -ne $size) { $missing += "$file ($size bytes)" }
}
if ($there.Count -gt 0) {
    foreach ($file in Get-ChildItem -LiteralPath $copy -Recurse -File -Force) {
        $relative = $file.FullName.Substring($copy.Length + 1)
        if (-not $there.ContainsKey($relative.ToLowerInvariant())) {
            "not there when the game started, left out: $relative"
            Remove-Item -LiteralPath $file.FullName -Force
            # So are folders that only had such files
            $folder = $file.Directory
            while ($folder.FullName.Length -gt $copy.Length -and @(Get-ChildItem -LiteralPath $folder.FullName -Force).Count -eq 0) {
                Remove-Item -LiteralPath $folder.FullName -Force
                $folder = $folder.Parent
            }
        }
    }
}
foreach ($folder in $emptyFolders) { New-Item -ItemType Directory -Force -Path (Join-Path $copy $folder) | Out-Null }
if ($missing.Count -gt 0) { "different from the player's, or missing here:"; $missing | Select-Object -First 20 | ForEach-Object { "  $_" } }
$saves = Join-Path $reportDir 'start'
if (Test-Path -LiteralPath $saves) {
    & robocopy $saves $copy /E /IS /IT /NJH /NJS /NDL /NFL /NP /R:1 /W:1 | Out-Null
}

$exe = Get-Item -LiteralPath (Join-Path $copy $exeName)

$names = 'GM8DEV_REPLAY', 'GM8DEV_REPORT_DIR', 'GM8DEV_REGISTRY', 'GM8DEV_DUMMY_DLLS', 'GM8DEV_SHOTS', 'GM8DEV_SHOT_DIR'
foreach ($variable in Get-ChildItem Env: | Where-Object { $_.Name -like 'GM8DEV_*' }) { Remove-Item "Env:$($variable.Name)" }
$env:GM8DEV_REPLAY = $reportDir
$env:GM8DEV_REPORT_DIR = $outDir
if (-not $RealDlls) { $env:GM8DEV_DUMMY_DLLS = '1' }
if ($Shots.Count -gt 0) { $env:GM8DEV_SHOTS = ($Shots -join ','); $env:GM8DEV_SHOT_DIR = $outDir }
$registry = Join-Path $outDir 'registry.txt'
if (Test-Path -LiteralPath (Join-Path $reportDir 'registry.txt')) {
    Copy-Item -LiteralPath (Join-Path $reportDir 'registry.txt') -Destination $registry
}
$env:GM8DEV_REGISTRY = $registry
foreach ($switch in $Switches) {
    $name, $value = $switch -split '=', 2
    Set-Item "Env:$name" $value
    $names += $name
}

$emuArgs = @("`"$($exe.FullName)`"")
if (-not $RealTime) { $emuArgs += '-l' }
$sw = [Diagnostics.Stopwatch]::StartNew()
$p = Start-Process -FilePath $emu -ArgumentList $emuArgs -PassThru -NoNewWindow `
    -RedirectStandardOutput (Join-Path $outDir 'stdout.txt') -RedirectStandardError (Join-Path $outDir 'stderr.txt')
if (-not $p.WaitForExit($TimeoutSec * 1000)) {
    Stop-Process -Id $p.Id -Force
    "TIMEOUT after $TimeoutSec s (killed)"
}
foreach ($name in $names) { Remove-Item "Env:$name" -ErrorAction SilentlyContinue }
"took $([math]::Round($sw.Elapsed.TotalSeconds, 1)) s"
$printed = @(Get-Content -LiteralPath (Join-Path $outDir 'stderr.txt') -Encoding UTF8)
for ($i = 0; $i -lt $printed.Count; $i++) {
    # (What it panicked about is on the next line)
    if ($printed[$i] -match '^\[replay\]|panicked|bug report' -or ($i -gt 0 -and $printed[$i - 1] -match 'panicked')) { $printed[$i] }
}

$again = Get-ChildItem -LiteralPath $outDir -Directory | Where-Object { $_.Name -notin 'game', 'report' } | Sort-Object LastWriteTime | Select-Object -Last 1
if ($again) {
    $reason = Get-StopReason $again.FullName
    if ($reason) { "now it stopped with: $reason" }
}
$before = Join-Path $reportDir 'state.txt'
if ($again -and (Test-Path -LiteralPath $before)) {
    $a = @(Get-Content -LiteralPath $before -Encoding UTF8)
    $b = @(Get-Content -LiteralPath (Join-Path $again.FullName 'state.txt') -Encoding UTF8)
    $different = @(Compare-Object $a $b)
    "state.txt: $($a.Count) lines, $($different.Count) of them different"
    $different | Select-Object -First 10 | ForEach-Object { "  $($_.SideIndicator) $($_.InputObject)" }
}
