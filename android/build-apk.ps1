<#
.SYNOPSIS
    Builds the Android app without Gradle: for testing, or to publish it.

.DESCRIPTION
    1. Rust library (OpenGMK + the glue in native\) for each ABI, with cargo-ndk
    2. Resources and manifest with aapt2, and the licences of everything in the app (third-party.ps1)
    3. Java code with javac, then dex with d8
    4. The dex and native libraries are added to the APK
    5. zipalign (16 KB page alignment for the native libraries) and apksigner

    Without -Release it's signed with a local debug key and called "IWannaOpen (dev)". Its package name is another one
    than the published app's, so both can be on a phone at the same time.
    Output: android\build\IWannaOpen-debug.apk

    -Release builds the version in AndroidManifest.xml as it's published: from committed sources only, with the package
    name in release.psd1, signed with the release key, whose password it asks for (see docs\releasing.md).
    Output: android\build\release\IWannaOpen-VERSION.apk

.EXAMPLE
    .\android\build-apk.ps1                  # arm64-v8a (phones) and x86_64 (emulator)
    .\android\build-apk.ps1 -Abis x86_64     # emulator only, faster
    .\android\build-apk.ps1 -SkipNative      # Java changes only
    .\android\build-apk.ps1 -Abis arm64-v8a -Profiling    # for simpleperf: to find out what takes the time
    .\android\build-apk.ps1 -Release
#>
param(
    [string[]]$Abis = @('arm64-v8a', 'x86_64'),
    [switch]$SkipNative,
    [switch]$Profiling,
    [switch]$Release,
    [string]$Settings = "$PSScriptRoot\release.psd1",   # another file is for trying out how versions follow each other
    [string]$ExtraAssets                                # a folder with files to add to the app's assets
)
$ErrorActionPreference = 'Stop'
# powershell -File passes "a,b" as one string
$Abis = $Abis -split ','

$root = $PSScriptRoot                    # IWannaOpen\android
$repo = Split-Path -Parent $root         # IWannaOpen
$sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { "$env:LOCALAPPDATA\Android\Sdk" }
$buildTools = "$sdk\build-tools\36.1.0"
$platformJar = "$sdk\platforms\android-36\android.jar"
$ndk = (Get-ChildItem "$sdk\ndk" -Directory -ErrorAction SilentlyContinue | Sort-Object Name -Descending |
    Select-Object -First 1).FullName
if (-not $ndk) { $ndk = "$sdk\ndk\29" }  # (for the message below)
$jdk = (Get-ChildItem "$repo\tools" -Directory -Filter 'jdk-*' | Select-Object -First 1).FullName
if (-not $jdk) { $jdk = $env:JAVA_HOME }
foreach ($needed in $platformJar, $buildTools, $ndk, "$jdk\bin\javac.exe") {
    if (-not (Test-Path $needed)) { throw "not found: '$needed' (see docs\building.md)" }
}

$env:JAVA_HOME = $jdk
$env:ANDROID_HOME = $sdk
$env:ANDROID_NDK_HOME = $ndk
$env:Path = "$jdk\bin;$env:USERPROFILE\.cargo\bin;$env:Path"

$app = "$root\app\src\main"
$out = "$root\build"
New-Item -ItemType Directory -Force $out | Out-Null
$utf8 = New-Object Text.UTF8Encoding $false

function Invoke-Checked([string]$what, [scriptblock]$cmd) {
    # Tools print progress on stderr, which PowerShell would otherwise treat as an error; rely on the exit code
    $ErrorActionPreference = 'Continue'
    & $cmd 2>&1 | ForEach-Object { "$_" }
    if ($LASTEXITCODE -ne 0) { throw "$what failed (exit code $LASTEXITCODE)" }
}

function Invoke-WithPassword([scriptblock]$cmd) {
    # The key's password is in a variable of this process that others don't see, and only while a program needs it
    $ErrorActionPreference = 'Continue'
    if ($password) { $env:IWANNAOPEN_KEY_PASSWORD = (New-Object Net.NetworkCredential '', $password).Password }
    try { & $cmd } finally { if ($password) { Remove-Item Env:IWANNAOPEN_KEY_PASSWORD -ErrorAction SilentlyContinue } }
}

$manifestText = [IO.File]::ReadAllText("$app\AndroidManifest.xml")
$version = [regex]::Match($manifestText, 'android:versionName="([^"]+)"').Groups[1].Value
$settingsData = Import-PowerShellDataFile $Settings
$repositories = [ordered]@{ IWannaOpen = $repo; OpenGMK = "$repo\OpenGMK"; ramen = "$repo\forks\ramen"; udon = "$repo\forks\udon" }

if ($Release) {
    if ($SkipNative -or $Profiling) { throw '-Release builds everything anew: leave out -SkipNative and -Profiling' }
    foreach ($name in 'Package', 'ProjectPage', 'Certificate') {
        if (-not $settingsData[$name]) { throw "$name isn't set in $Settings (see docs\releasing.md)" }
    }
    # The version code follows from the name, so that a later version always has a higher one
    if ($version -notmatch '^(\d+)\.(\d{1,2})\.(\d{1,2})$') { throw "the version should look like 1.2.3, not $version" }
    $code = 10000 * $Matches[1] + 100 * $Matches[2] + [int]$Matches[3]
    if ($manifestText -notmatch "android:versionCode=`"$code`"") { throw "the version code for $version is $code" }
    # Whoever gets the app has to be able to get exactly what it was built from
    foreach ($name in $repositories.Keys) {
        $dir = $repositories[$name]
        if (git -C $dir status --porcelain) { throw "there are changes in $name that aren't committed" }
        $tag = if ($name -eq 'IWannaOpen') { "v$version" } else { "iwannaopen-$version" }  # (OpenGMK has versions of its own)
        if (git -C $dir tag --list $tag --no-contains HEAD) { throw "$tag of $name is another commit: raise the version" }
    }
    $keystore = if ($env:IWANNAOPEN_KEYSTORE) { $env:IWANNAOPEN_KEYSTORE } else { "$env:USERPROFILE\iwannaopen-release.keystore" }
    if (-not (Test-Path $keystore)) { throw "there's no release key at $keystore (see docs\releasing.md)" }
    # Asked for and tried now, as building takes a while
    do {
        $password = if (-not $env:IWANNAOPEN_KEY_PASSWORD) { Read-Host "Password of $keystore" -AsSecureString }
        $found = Invoke-WithPassword {
            & "$jdk\bin\keytool.exe" -J'-Duser.language=en' -list -v -keystore $keystore -storepass:env IWANNAOPEN_KEY_PASSWORD 2>&1
        } | Select-String 'SHA256: ([0-9A-F:]+)' | Select-Object -First 1
        if (-not $found) { Write-Host "   The key can't be opened with this password" }
    } until ($found -or -not $password)
    if (-not $found) { throw "couldn't open $keystore" }
    $certificate = $found.Matches.Groups[1].Value
    if ($certificate -ne $settingsData.Certificate) { throw "this isn't the key in release.psd1: its certificate is $certificate" }
}
$commits = @(foreach ($name in $repositories.Keys) {
    # The commits, with a "+" if anything was changed since
    $dir = $repositories[$name]
    "$name $(git -C $dir rev-parse --short HEAD)$(if (git -C $dir status --porcelain --untracked-files=no) { '+' })"
}) -join ', '
Write-Host "== IWannaOpen ${version}: $commits"

# 1. Native library
if (-not $SkipNative) {
    Write-Host "== Rust library: $($Abis -join ', ')"
    $targets = foreach ($abi in $Abis) { '-t'; $abi }
    $env:IWANNAOPEN_BUILD = $commits  # (for bug reports)
    # The names of the source files are in the library, for messages about panics. They needn't say whose PC it was.
    $paths = [ordered]@{ $env:USERPROFILE = '~' }
    $paths[$(if ($env:CARGO_HOME) { $env:CARGO_HOME } else { "$env:USERPROFILE\.cargo" })] = 'cargo'
    $paths[$repo] = 'IWannaOpen'
    $flags = @(foreach ($path in $paths.Keys) { "'--remap-path-prefix=$path=$($paths[$path])'" }) -join ', '
    $config = foreach ($target in 'aarch64-linux-android', 'x86_64-linux-android') { "[target.$target]"; "rustflags = [$flags]" }
    [IO.File]::WriteAllLines("$out\cargo.toml", $config, $utf8)
    Push-Location "$root\native"
    try {
        if ($Profiling) {
            # With the functions' names, and in a folder of its own
            $env:CARGO_PROFILE_RELEASE_STRIP = 'false'
            $env:CARGO_TARGET_DIR = "$out\profiling-target"
        }
        # -P 26: Android 8.0 is the minimum (AAudio)
        Invoke-Checked 'cargo ndk' {
            cargo ndk @targets -P 26 -o "$out\jniLibs" build --release --locked --config "$out\cargo.toml"
        }
    } finally {
        Pop-Location
    }
}

# 2. Resources and manifest
Write-Host '== Resources'
Remove-Item "$out\classes", "$out\dex", "$out\gen", "$out\res", "$out\assets", "$out\stage" -Recurse -Force -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Force "$out\classes", "$out\dex", "$out\gen", "$out\res\values", "$out\assets", "$out\stage" | Out-Null
$values = [ordered]@{
    app_name     = if ($Release) { 'IWannaOpen' } else { 'IWannaOpen (dev)' }
    project_page = $settingsData.ProjectPage
    commits      = $commits
}
$strings = foreach ($name in $values.Keys) {
    "<string name=`"$name`" translatable=`"false`">$([Security.SecurityElement]::Escape($values[$name]))</string>"
}
[IO.File]::WriteAllText("$out\res\values\strings.xml", "<resources>$strings</resources>", $utf8)
$aapt2 = "$buildTools\aapt2.exe"
Invoke-Checked 'aapt2 compile' { & $aapt2 compile --dir "$app\res" -o "$out\res.zip" }
Invoke-Checked 'aapt2 compile (this build)' { & $aapt2 compile --dir "$out\res" -o "$out\res-build.zip" }
Invoke-Checked 'third-party.ps1' { & "$root\third-party.ps1" -Out "$out\assets\licences.txt"; $global:LASTEXITCODE = 0 }
if ($ExtraAssets) { Copy-Item "$ExtraAssets\*" "$out\assets" -Recurse }
$manifest = "$out\AndroidManifest.xml"
# (Profiling lets simpleperf look into the app)
$text = if ($Profiling) {
    $manifestText -replace '(<application[^>]*>)', "`$1`n        <profileable android:shell=`"true`" />"
} else { $manifestText }
[IO.File]::WriteAllText($manifest, $text, $utf8)
$rename = if ($Release) { '--rename-manifest-package', $settingsData.Package }
Invoke-Checked 'aapt2 link' {
    & $aapt2 link -o "$out\base.apk" --manifest $manifest -I $platformJar -A "$out\assets" `
        --java "$out\gen" --custom-package io.github.elrn3.iwannaopen --min-sdk-version 26 --target-sdk-version 36 `
        @rename "$out\res.zip" -R "$out\res-build.zip"
}

# 3. Java -> dex
Write-Host '== Java'
$sources = Get-ChildItem "$app\java", "$out\gen" -Recurse -Filter *.java | ForEach-Object FullName
# core-lambda-stubs.jar provides what javac needs for lambdas (d8 turns them into plain classes)
$bootClasspath = "$platformJar;$buildTools\core-lambda-stubs.jar"
Invoke-Checked 'javac' { javac -encoding UTF-8 -source 8 -target 8 -bootclasspath $bootClasspath -Xlint:-options -d "$out\classes" @sources }
Invoke-Checked 'jar (classes)' { jar --create --file "$out\classes.jar" -C "$out\classes" . }
Invoke-Checked 'd8' { & "$buildTools\d8.bat" --release --min-api 26 --lib $platformJar --output "$out\dex" "$out\classes.jar" }

# 4. The dex and native libraries
Write-Host '== APK'
$stage = "$out\stage"
Copy-Item "$out\dex\classes.dex" $stage
foreach ($abi in $Abis) {
    $so = "$out\jniLibs\$abi\libiwannaopen.so"
    if (-not (Test-Path $so)) { throw "there's no $so" }
    New-Item -ItemType Directory -Force "$stage\lib\$abi" | Out-Null
    Copy-Item $so "$stage\lib\$abi\"
}
Copy-Item "$out\base.apk" "$out\unaligned.apk" -Force
Invoke-Checked 'jar (dex)' { jar --update --file "$out\unaligned.apk" --no-manifest -C $stage classes.dex }
# Native libraries are stored uncompressed, so Android can load them straight from the APK
Invoke-Checked 'jar (lib)' { jar --update --file "$out\unaligned.apk" --no-manifest --no-compress -C $stage lib }

# 5. Align and sign
Invoke-Checked 'zipalign' { & "$buildTools\zipalign.exe" -f -P 16 4 "$out\unaligned.apk" "$out\aligned.apk" }
if ($Release) {
    New-Item -ItemType Directory -Force "$out\release" | Out-Null
    $apk = "$out\release\IWannaOpen-$version.apk"
    Invoke-Checked 'apksigner' {
        Invoke-WithPassword {
            & "$buildTools\apksigner.bat" sign --ks $keystore --ks-pass env:IWANNAOPEN_KEY_PASSWORD `
                --v4-signing-enabled false --out $apk "$out\aligned.apk"
        }
    }
    # With another key, nobody could install it over the version they have
    $signed = (& "$buildTools\apksigner.bat" verify --print-certs $apk | Select-String 'certificate SHA-256 digest: (\w+)' |
        Select-Object -First 1).Matches.Groups[1].Value
    if ($signed -ne ($certificate -replace ':', '')) {
        Remove-Item $apk
        throw "it was signed with another key: $signed"
    }
    $hash = (Get-FileHash $apk -Algorithm SHA256).Hash.ToLowerInvariant()
    [IO.File]::WriteAllText("$apk.sha256", "$hash  IWannaOpen-$version.apk`n", $utf8)
    Write-Host "   $($settingsData.Package) $version ($code), SHA-256 $hash"
} else {
    $keystore = "$root\debug.keystore"
    if (-not (Test-Path $keystore)) {
        Write-Host '== creating a local debug signing key (android\debug.keystore)'
        Invoke-Checked 'keytool' {
            keytool -genkeypair -keystore $keystore -storepass android -keypass android -alias androiddebugkey `
                -keyalg RSA -keysize 2048 -validity 10000 -dname 'CN=Android Debug,O=Android,C=US'
        }
    }
    $apk = "$out\IWannaOpen-debug.apk"
    Invoke-Checked 'apksigner' {
        & "$buildTools\apksigner.bat" sign --ks $keystore --ks-pass pass:android --key-pass pass:android `
            --v4-signing-enabled false --out $apk "$out\aligned.apk"
    }
    Invoke-Checked 'apksigner verify' { & "$buildTools\apksigner.bat" verify $apk }
}
Write-Host ("== done: {0} ({1:N1} MB)" -f $apk, ((Get-Item $apk).Length / 1MB))
