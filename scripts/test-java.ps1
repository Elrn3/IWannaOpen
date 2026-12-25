<#
.SYNOPSIS
    Runs the tests of the app's Java code that work without Android, and of its texts (android\tests).
.EXAMPLE
    .\scripts\test-java.ps1
#>
$ErrorActionPreference = 'Stop'
$repo = Split-Path -Parent $PSScriptRoot
$jdk = (Get-ChildItem "$repo\tools" -Directory -Filter 'jdk-*' | Select-Object -First 1).FullName
if (-not $jdk) { $jdk = $env:JAVA_HOME }
$out = "$repo\android\build\test-classes"
New-Item -ItemType Directory -Force $out | Out-Null
$res = "$repo\android\app\src\main\res"
$app = "$repo\android\app\src\main\java\io\github\elrn3\iwannaopen"
$tests = "$repo\android\tests\io\github\elrn3\iwannaopen"

# The numbers of the texts, which Android's tools give them when the app is built. Any will do here.
$texts = New-Object System.Xml.XmlDocument
$texts.Load("$res\values\strings.xml")
$number = 0
$fields = $texts.SelectNodes('/resources/string') | ForEach-Object {
    $number++
    "static final int $($_.name) = $number;"
}
$r = "$out\R.java"
"package io.github.elrn3.iwannaopen; final class R { static final class string { $fields } }" |
    Out-File -Encoding ascii $r

$sources = "$app\SaveFiles.java", "$app\Media.java", "$app\RegistryFile.java", "$app\PublicReport.java", "$app\Keys.java",
    "$app\Pad.java", "$app\PadKeys.java", "$app\PadHold.java", "$app\Words.java", "$tests\DataTests.java",
    "$tests\TextTests.java", "$tests\PadTests.java", $r
# Only for the numbers of Android's keys, which the compiler puts into the classes
$sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { "$env:LOCALAPPDATA\Android\Sdk" }
& "$jdk\bin\javac.exe" -encoding UTF-8 -cp "$sdk\platforms\android-36\android.jar" -d $out $sources
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
& "$jdk\bin\java.exe" -cp $out io.github.elrn3.iwannaopen.DataTests $res
exit $LASTEXITCODE
