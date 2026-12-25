<#
.SYNOPSIS
    Writes the licences of everything in the app, for its "about" screen. build-apk.ps1 runs this for every build.

.DESCRIPTION
    First comes docs\licences.md (code that was adapted, and what comes with the compilers), then the licence of every
    crate that goes into the native library, from the crate's own sources. A crate that lets one choose is used under
    the MIT licence, which goes with this project's GPL-2.0.

    Sections are separated by a line of "=".
#>
param(
    [Parameter(Mandatory = $true)][string]$Out
)
$ErrorActionPreference = 'Stop'
$repo = Split-Path -Parent $PSScriptRoot
$line = '=' * 72
$utf8 = New-Object Text.UTF8Encoding $false

Push-Location "$repo\android\native"
try {
    # (Not the procedural macros: they only run in the compiler)
    $tree = cargo tree --locked -e normal,no-proc-macro --target aarch64-linux-android --prefix none --format '{p}|{l}|{r}'
    if ($LASTEXITCODE -ne 0) { throw 'cargo tree failed' }
} finally {
    Pop-Location
}
$cargoHome = if ($env:CARGO_HOME) { $env:CARGO_HOME } else { "$env:USERPROFILE\.cargo" }

# Each licence text once, with the crates it's for
$texts = [ordered]@{}
foreach ($entry in $tree | ForEach-Object { $_ -replace ' \(\*\)', '' } | Sort-Object -Unique) {
    $crate, $licence, $page = $entry -split '\|'
    # Those with a path are this project's own
    if ($crate -notmatch '^(\S+) v(\S+)$') { continue }
    $name, $version = $Matches[1], $Matches[2]
    $dir = Get-ChildItem "$cargoHome\registry\src\*\$name-$version" -Directory | Select-Object -First 1
    if (-not $dir) { throw "no sources of $name $version" }
    $files = @(Get-ChildItem -LiteralPath $dir.FullName -Recurse -File |
        Where-Object { $_.Name -match '^(licen[sc]e|copying|copyright|notice|unlicense)' -and $_.Extension -ne '.rs' })
    if ($files | Where-Object { $_.Name -match 'MIT' }) {
        $files = @($files | Where-Object { $_.Name -notmatch 'APACHE|ZLIB|UNLICENSE|COPYRIGHT' })
    }
    $found = @($files | ForEach-Object { [IO.File]::ReadAllText($_.FullName) } | Where-Object { $_.Trim() })
    if ($found.Count -eq 0) {
        if ($licence -notmatch 'MIT') { throw "no licence text for $name $version ($licence)" }
        $mit = [IO.File]::ReadAllText("$PSScriptRoot\native\mit.txt")
        $found = @("(The crate has no licence file, but says that it can be used under $licence.)`n`nCopyright (c) the authors of $name`n`n$mit")
    }
    foreach ($text in $found) {
        $text = ($text -replace "`r", '' -replace '[ \t]+(?=\n|$)', '').Trim("`n")
        # The same but for line breaks counts as the same
        $key = $text -replace '\s+', ' '
        if (-not $texts.Contains($key)) { $texts[$key] = @{ Text = $text; For = New-Object Collections.ArrayList } }
        $about = "$name $version ($licence)$(if ($page) { ": $page" })"
        if (-not $texts[$key].For.Contains($about)) { [void]$texts[$key].For.Add($about) }
    }
}

function Read-Lines([string]$path) { ([IO.File]::ReadAllText($path) -replace "`r", '').Trim("`n") + "`n" }

$all = New-Object Text.StringBuilder
# (Without what makes it Markdown: the app shows it as it is)
[void]$all.Append(((Read-Lines "$repo\docs\licences.md") -replace '(?m)^```\n', '' -replace '(?m)^## ', "$line`n`n" -replace '(?m)^# ', ''))
$ours = [ordered]@{
    'ramen' = "$repo\forks\ramen\LICENCE.org"
    'Apache License 2.0 (udon, and the libraries of the LLVM Project)' = "$repo\forks\udon\LICENSE"
    'GNU General Public License, version 2' = "$repo\LICENSE"
}
foreach ($name in $ours.Keys) { [void]$all.Append("`n$line`n`n$name`n`n").Append((Read-Lines $ours[$name])) }
foreach ($item in $texts.Values) {
    [void]$all.Append("`n$line`n`n").Append($item.For -join "`n").Append("`n`n").Append($item.Text).Append("`n")
}
[IO.File]::WriteAllText($Out, $all.ToString(), $utf8)
"$($texts.Count) licence texts, $([math]::Round((Get-Item $Out).Length / 1KB)) KB"
