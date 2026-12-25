# Runs a GM8 game in the locally built OpenGMK with the devtest harness and collects screenshots + logs.
# Usage example:
#   .\scripts\run-test.ps1 -GameExe "..\testgames\sheep100\i wanna sheep 100 final.exe" -Name sheep_real -Shots 1,50,300 -Exit 300
param(
    [Parameter(Mandatory = $true)][string]$GameExe,
    [Parameter(Mandatory = $true)][string]$Name,
    [int[]]$Shots = @(1, 50, 150, 300),
    [int]$Exit = 300,
    [string]$Keys = '',
    [switch]$DummyDlls,
    [switch]$DummyAudio,
    [switch]$Emulate,      # use the DLL re-implementations (supersound etc.) instead of the real DLLs
    [switch]$LogAudio,     # log audio DLL calls too
    [switch]$AudioDump,    # write the mixed audio to audio.f32 in the results folder instead of playing it
    [switch]$RealTime,
    [int]$TimeoutSec = 90
)

$root = Split-Path -Parent $PSScriptRoot
$emu = Join-Path $root 'OpenGMK\target\release\gm8emulator.exe'
$outDir = Join-Path $root "results\$Name"
New-Item -ItemType Directory -Force -Path $outDir | Out-Null
Get-ChildItem -LiteralPath $outDir -File | Remove-Item -Force

$env:GM8DEV_SHOTS = ($Shots -join ',')
$env:GM8DEV_SHOT_DIR = $outDir
$env:GM8DEV_EXIT = "$Exit"
$env:GM8DEV_KEYS = $Keys
if ($DummyDlls) { $env:GM8DEV_DUMMY_DLLS = '1' } else { Remove-Item Env:GM8DEV_DUMMY_DLLS -ErrorAction SilentlyContinue }
if ($DummyAudio) { $env:GM8DEV_DUMMY_AUDIO = '1' } else { Remove-Item Env:GM8DEV_DUMMY_AUDIO -ErrorAction SilentlyContinue }
if ($Emulate) { $env:GM8DEV_EMULATE = '1' } else { Remove-Item Env:GM8DEV_EMULATE -ErrorAction SilentlyContinue }
if ($LogAudio) { $env:GM8DEV_LOG_AUDIO = '1' } else { Remove-Item Env:GM8DEV_LOG_AUDIO -ErrorAction SilentlyContinue }
if ($AudioDump) { $env:GM8DEV_AUDIO_DUMP = (Join-Path $outDir 'audio.f32') } else { Remove-Item Env:GM8DEV_AUDIO_DUMP -ErrorAction SilentlyContinue }

$gamePath = (Resolve-Path -LiteralPath $GameExe).Path
$emuArgs = @("`"$gamePath`"")
if (-not $RealTime) { $emuArgs += '-l' }   # -l: no frame limiter, runs as fast as possible

$sw = [Diagnostics.Stopwatch]::StartNew()
$p = Start-Process -FilePath $emu -ArgumentList $emuArgs -PassThru -NoNewWindow `
    -RedirectStandardOutput (Join-Path $outDir 'stdout.txt') -RedirectStandardError (Join-Path $outDir 'stderr.txt')
$null = $p.Handle   # without this, Windows PowerShell forgets the exit code
if (-not $p.WaitForExit($TimeoutSec * 1000)) {
    Stop-Process -Id $p.Id -Force
    "TIMEOUT after $TimeoutSec s (killed)" | Tee-Object -FilePath (Join-Path $outDir 'result.txt')
} else {
    "exit code $($p.ExitCode) after $([math]::Round($sw.Elapsed.TotalSeconds,1)) s" | Tee-Object -FilePath (Join-Path $outDir 'result.txt')
}
"--- stdout"; Get-Content -LiteralPath (Join-Path $outDir 'stdout.txt') -ErrorAction SilentlyContinue | Select-Object -Last 30
"--- stderr"; Get-Content -LiteralPath (Join-Path $outDir 'stderr.txt') -ErrorAction SilentlyContinue | Select-Object -Last 40
"--- files"; Get-ChildItem -LiteralPath $outDir -Filter *.png | ForEach-Object { $_.Name }
