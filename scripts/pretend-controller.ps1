<#
.SYNOPSIS
    Connects a pretend game controller to the Android emulator, and uses it.
.DESCRIPTION
    Without parameters, it looks like HORI's wireless controller for the Switch. It's connected until the last step is
    done. It takes Android's "uinput" command, which emulators have from Android 12 on.
.PARAMETER Steps
    What to do and when, as "MILLISECONDS:STEP", separated by commas. A step is +N or -N (button N goes down or up; the
    buttons are 304 to 319), xV or yV (the left stick, from -1 to 1), or hxV or hyV (the d-pad: -1, 0 or 1).
.EXAMPLE
    .\scripts\pretend-controller.ps1 -Steps '3000:+304,3100:-304,4000:x1,4500:x0,5000:hx-1,5300:hx0'
.EXAMPLE
    .\scripts\pretend-controller.ps1 -Name 'HORIPAD S' -Product 0x00c1 -Cable -Steps '60000:x0'
#>
param(
    [string]$Steps = '60000:x0',
    [string]$Name = 'Lic Pro Controller',
    [int]$Vendor = 0x0f0d,
    [int]$Product = 0x00f6,
    # Like one with a cable, whose right stick is on other axes
    [switch]$Cable,
    [string]$Device = 'emulator-5554'
)
$ErrorActionPreference = 'Stop'
$sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { "$env:LOCALAPPDATA\Android\Sdk" }
$adb = "$sdk\platform-tools\adb.exe"

# The sticks go from 0 to 65535, the d-pad from -1 to 1
$right = if ($Cable) { 2, 5 } else { 3, 4 }
$axes = foreach ($axis in 0, 1 + $right) {
    "{""code"": $axis, ""info"": {""value"": 32768, ""minimum"": 0, ""maximum"": 65535, ""fuzz"": 255, ""flat"": 4095, ""resolution"": 0}}"
}
$axes += foreach ($axis in 16, 17) {
    "{""code"": $axis, ""info"": {""value"": 0, ""minimum"": -1, ""maximum"": 1, ""fuzz"": 0, ""flat"": 0, ""resolution"": 0}}"
}
$lines = @("{""id"": 1, ""command"": ""register"", ""name"": ""$Name"", ""vid"": $Vendor, ""pid"": $Product, ""bus"": ""bluetooth"", " +
    "`"configuration`": [{`"type`": 100, `"data`": [1, 3]}, {`"type`": 101, `"data`": [$((304..319) -join ', ')]}, " +
    "{`"type`": 103, `"data`": [0, 1, $($right -join ', '), 16, 17]}], `"ff_effects_max`": 0, `"abs_info`": [$($axes -join ', ')]}")
# Changes nothing, but the first event always has the time when the controller was connected, not its own
$lines += '{"id": 1, "command": "inject", "events": [3, 0, 32768, 0, 0, 0]}'
$time = 0
foreach ($step in $Steps -split ',') {
    if ($step.Trim() -notmatch '^(\d+):(?:([+-])(\d+)|(hx|hy|x|y)(-?[\d.]+))$') { throw "Not a step: $step" }
    $at = [int]$Matches[1]
    if ($at -lt $time) { throw "The steps must be in order: $step" }
    if ($at -gt $time) { $lines += "{""id"": 1, ""command"": ""delay"", ""duration"": $($at - $time)}" }
    $time = $at
    if ($Matches[2]) {
        $event = "1, $($Matches[3]), $(if ($Matches[2] -eq '+') { 1 } else { 0 })"
    } else {
        $value = [double]::Parse($Matches[5], [Globalization.CultureInfo]::InvariantCulture)
        $event = switch ($Matches[4]) {
            'x' { "3, 0, $([int](32767.5 + 32767.5 * $value))" }
            'y' { "3, 1, $([int](32767.5 + 32767.5 * $value))" }
            'hx' { "3, 16, $([int]$value)" }
            'hy' { "3, 17, $([int]$value)" }
        }
    }
    $lines += "{""id"": 1, ""command"": ""inject"", ""events"": [$event, 0, 0, 0]}"
}
$file = [IO.Path]::GetTempFileName()
$there = '/data/local/tmp/pretend-controller.json'
try {
    [IO.File]::WriteAllText($file, ($lines -join "`n") + "`n")
    & $adb -s $Device push $file $there | Out-Null
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
    & $adb -s $Device shell "uinput $there; rm $there"
    exit $LASTEXITCODE
} finally {
    Remove-Item $file
}
