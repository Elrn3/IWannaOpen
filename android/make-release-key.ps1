<#
.SYNOPSIS
    Creates the key that published versions are signed with. This is done once, for the first version.

.DESCRIPTION
    Android only installs a new version over an old one if both are signed with the same key. Whoever has the key and
    its password can publish versions that phones take for real ones, and without it, nobody can ever update the app
    again. So the key isn't kept in the project's folder: keep a copy of it and its password in a safe place of your
    own (not only on this PC), and never publish either.

    The password is asked for twice. Nothing but the project's name is written into the key's certificate, which is
    part of every published version.

.EXAMPLE
    .\android\make-release-key.ps1
#>
param(
    [string]$Keystore = $(if ($env:IWANNAOPEN_KEYSTORE) { $env:IWANNAOPEN_KEYSTORE } else { "$env:USERPROFILE\iwannaopen-release.keystore" })
)
$ErrorActionPreference = 'Stop'
$repo = Split-Path -Parent $PSScriptRoot
$jdk = (Get-ChildItem "$repo\tools" -Directory -Filter 'jdk-*' -ErrorAction SilentlyContinue | Select-Object -First 1).FullName
if (-not $jdk) { $jdk = $env:JAVA_HOME }
$keytool = "$jdk\bin\keytool.exe"
if (-not (Test-Path $keytool)) { throw 'there is no JDK (see docs\building.md)' }
if (Test-Path $Keystore) { throw "there is a key already: $Keystore" }
if ([IO.Path]::GetFullPath($Keystore).StartsWith([IO.Path]::GetFullPath($repo) + '\', 'OrdinalIgnoreCase')) {
    throw "keep the key outside of the project's folder"
}

# (Other characters could become different ones on the way to keytool or apksigner)
$allowed = '^[ -~]{12,}$'
$rule = '12 characters or more: letters without accents, digits, signs'
$asked = -not $env:IWANNAOPEN_KEY_PASSWORD
while ($asked) {
    $first = (New-Object Net.NetworkCredential '', (Read-Host "New password for the key ($rule)" -AsSecureString)).Password
    if ($first -cnotmatch $allowed) { Write-Host "   That one can't be used. It needs $rule"; continue }
    $second = (New-Object Net.NetworkCredential '', (Read-Host 'The same again' -AsSecureString)).Password
    if ($first -ceq $second) { $env:IWANNAOPEN_KEY_PASSWORD = $first; break }
    Write-Host "   The two weren't the same. Once more, please"
}
try {
    if ($env:IWANNAOPEN_KEY_PASSWORD -cnotmatch $allowed) { throw "the password needs $rule" }
    # (keytool says what it does on stderr; valid for 100 years, as the app can't be updated once it has run out)
    $ErrorActionPreference = 'Continue'
    & $keytool -genkeypair -keystore $Keystore -storetype PKCS12 -storepass:env IWANNAOPEN_KEY_PASSWORD -alias iwannaopen `
        -keyalg RSA -keysize 4096 -validity 36500 -dname 'CN=IWannaOpen' 2>&1 | ForEach-Object { "$_" }
    if ($LASTEXITCODE -ne 0) { throw "keytool failed (exit code $LASTEXITCODE)" }
    $listed = & $keytool -J'-Duser.language=en' -list -v -keystore $Keystore -storepass:env IWANNAOPEN_KEY_PASSWORD 2>&1
} finally {
    if ($asked) { Remove-Item Env:IWANNAOPEN_KEY_PASSWORD -ErrorAction SilentlyContinue }
}
$fingerprint = ($listed | Select-String 'SHA256: ([0-9A-F:]+)' | Select-Object -First 1).Matches.Groups[1].Value
"The key is in $Keystore"
"Its fingerprint, for Certificate in android\release.psd1 (this isn't secret):"
$fingerprint
'Now copy the key and its password to a safe place of your own. If they are lost, the app can never be updated again.'
