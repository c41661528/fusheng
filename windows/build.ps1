# Florics for Windows: compiles, tests, and packs Florics-Windows-<version>.zip.
#
#   .\build.ps1            everything; the result is in windows\build\
#   .\build.ps1 -Run       only compiles, then starts the program from the classes
#
# Needs a JDK 17 (with jpackage) in $env:JDK or ..\..\FuSheng-tools\jdk17, and three downloads, which the script fetches once
# into windows\lib\ and checks against the SHA-256 written here: FFmpeg (LGPL build), JNA and android-json.
param([switch]$Run, [switch]$NoTests)
$ErrorActionPreference = 'Stop'
Set-Location $PSScriptRoot
$Version = '1.1.0'
$Jdk = if ($env:JDK) { $env:JDK } else { "$PSScriptRoot\..\..\FuSheng-tools\jdk17" }
if (-not (Test-Path "$Jdk\bin\jpackage.exe")) { throw 'Set $env:JDK to the folder of a JDK 17' }
$Android = '..\app\src\main'
$Exports = '--add-exports=java.desktop/sun.font=ALL-UNNAMED'
$Out = 'build'

function Invoke-Tool([string]$Exe, [string[]]$Arguments) {
    & $Exe @Arguments
    if ($LASTEXITCODE -ne 0) { throw "$Exe failed ($LASTEXITCODE)" }
}

function Get-Part([string]$Url, [string]$Name, [string]$Sha) {
    $f = "lib\$Name"
    if (-not (Test-Path $f)) {
        New-Item -ItemType Directory -Force lib | Out-Null
        Write-Host "download $Name"
        Invoke-WebRequest $Url -OutFile "$f.part"
        Move-Item "$f.part" $f
    }
    if ((Get-FileHash $f -Algorithm SHA256).Hash -ne $Sha) { throw "$f is not the expected file" }
}

$FfName = 'ffmpeg-n8.1.4-55-g7a270aa3e4-win64-lgpl-shared-8.1'
Get-Part "https://github.com/BtbN/FFmpeg-Builds/releases/download/autobuild-2027-01-01-12-40/$FfName.zip" "$FfName.zip" 'C35EAA4C4C5903DC5E5E4A825601DF7BB97656A772F7C69350AAB1442F092EF1'
Get-Part 'https://repo1.maven.org/maven2/net/java/dev/jna/jna/5.18.1/jna-5.18.1.jar' 'jna.jar' '260C4B1E22B1DB9E110EE441C4F13CE115F841FA48C41D78750986214B395557'
Get-Part 'https://repo1.maven.org/maven2/com/vaadin/external/google/android-json/0.0.20131108.vaadin1/android-json-0.0.20131108.vaadin1.jar' 'android-json.jar' 'DFB7BAE2F404CFE0B72B4D23944698CB716B7665171812A0A4D0F5926C0FAC79'
if (-not (Test-Path "lib\$FfName\bin\ffmpeg.exe")) { Expand-Archive "lib\$FfName.zip" lib -Force }

'[1/4] compile'
if (Test-Path $Out) { Remove-Item $Out -Recurse -Force }
New-Item -ItemType Directory -Force "$Out\classes", "$Out\input\ffmpeg", "$Out\tmp" | Out-Null
# these come from the Android app as they are
$Pkg = "$Android\java\tw\colin"
$Shared = @(Get-ChildItem "$Pkg\floatlyrics\core", "$Pkg\shengjing\meta", "$Pkg\shengjing\cast" -Filter *.java | ForEach-Object FullName)
$Shared += 'CoverFinder', 'CoverUpload', 'PresenceInfo', 'NaturalOrder', 'audio\PcmRing', 'audio\PcmConvert', 'analysis\Fft', 'analysis\Spectrum',
    'analysis\StereoMath', 'analysis\CorrTimeline', 'analysis\LiveAnalyzer' | ForEach-Object { (Resolve-Path "$Pkg\shengjing\$_.java").Path }
$Own = @(Get-ChildItem src -Recurse -Filter *.java | ForEach-Object FullName)
($Shared + $Own | ForEach-Object { '"' + $_.Replace('\', '/') + '"' }) | Set-Content "$Out\sources.txt"
Invoke-Tool "$Jdk\bin\javac.exe" @('-encoding', 'UTF-8', '-nowarn', '-XDignore.symbol.file', $Exports, '-cp', 'lib\jna.jar;lib\android-json.jar', '-d', "$Out\classes", "@$Out\sources.txt")
New-Item -ItemType Directory -Force "$Out\classes\icons" | Out-Null
Copy-Item "$Android\res\drawable\ic_*.xml" "$Out\classes\icons" -Exclude 'ic_launcher*'
Copy-Item "$Android\assets\s2tw.txt" "$Out\classes"
Copy-Item '..\fusheng.png' "$Out\classes\florics.png"
$Ff = (Resolve-Path "lib\$FfName\bin").Path
if ($Run) {
    Start-Process "$Jdk\bin\javaw.exe" @($Exports, "-Dflorics.ffmpeg=`"$Ff`"", '-cp', "$Out\classes;lib\jna.jar;lib\android-json.jar", 'tw.colin.shengjing.Main')
    return
}

'[2/4] tests'
if (-not $NoTests) {
    New-Item -ItemType Directory -Force "$Out\test" | Out-Null
    $T = @('..\tools\jvmtest\tw\colin\floatlyrics\core\CoreTest.java', '..\tools\jvmtest\tw\colin\shengjing\PlayerCoreTest.java', "$Pkg\shengjing\WidgetColors.java") +
        @(Get-ChildItem test -Recurse -Filter *.java | ForEach-Object FullName)
    $Cp = "$Out\classes;lib\jna.jar;lib\android-json.jar"
    Invoke-Tool "$Jdk\bin\javac.exe" (@('-encoding', 'UTF-8', '-nowarn', $Exports, '-cp', $Cp, '-d', "$Out\test") + $T)
    $env:FLORICS_HOME = "$PSScriptRoot\$Out\test-home"
    try {
        Invoke-Tool "$Jdk\bin\java.exe" @('-Dfile.encoding=UTF-8', '-cp', "$Out\test;$Cp", 'tw.colin.floatlyrics.core.CoreTest', "$Android\assets\s2tw.txt")
        Invoke-Tool "$Jdk\bin\java.exe" @('-Dfile.encoding=UTF-8', '-cp', "$Out\test;$Cp", 'tw.colin.shengjing.PlayerCoreTest')
        Invoke-Tool "$Jdk\bin\java.exe" @('-Dfile.encoding=UTF-8', $Exports, "-Dflorics.ffmpeg=$Ff", '-cp', "$Out\test;$Cp", 'tw.colin.shengjing.WindowsTest', "$PSScriptRoot\$Out\tmp")
        # the phone's sending code against the real player: on 127.0.0.1 only, at volume 0
        Invoke-Tool "$Jdk\bin\java.exe" @('-Dfile.encoding=UTF-8', $Exports, '-Dflorics.lan=127.0.0.1', '-Dflorics.tailnet=127.0.0.2', "-Dflorics.ffmpeg=$Ff", '-cp', "$Out\test;$Cp", 'tw.colin.shengjing.ReceiverTest', "$PSScriptRoot\$Out\tmp")
    } finally { $env:FLORICS_HOME = $null }
}

'[3/4] package'
Invoke-Tool "$Jdk\bin\jar.exe" @('cf', "$Out\input\florics.jar", '-C', "$Out\classes", '.')
Copy-Item 'lib\jna.jar', 'lib\android-json.jar' "$Out\input"
Copy-Item "$Ff\ffmpeg.exe", "$Ff\ffprobe.exe", "$Ff\*.dll" "$Out\input\ffmpeg"
Invoke-Tool "$Jdk\bin\java.exe" @("$PSScriptRoot\tools\MakeIcon.java", '..\fusheng.png', "$Out\florics.ico")
Invoke-Tool "$Jdk\bin\jpackage.exe" @('--type', 'app-image', '--name', 'Florics', '--app-version', $Version, '--vendor', 'c41661528',
    '--description', 'Florics', '--copyright', 'Florics', '--input', "$Out\input", '--main-jar', 'florics.jar', '--main-class', 'tw.colin.shengjing.Main',
    '--icon', "$Out\florics.ico", '--dest', "$Out\image", '--temp', "$Out\tmp\jpackage",
    '--add-modules', 'java.base,java.desktop,java.logging,java.naming,java.xml,jdk.charsets,jdk.crypto.ec,jdk.crypto.mscapi,jdk.localedata,jdk.unsupported,jdk.accessibility',
    '--jlink-options', '--strip-debug --no-man-pages --no-header-files --compress=2 --include-locales=zh-TW,ja,en',
    '--java-options', $Exports, '--java-options', '-Xmx768m', '--java-options', '-XX:+UseSerialGC', '--java-options', '-Dfile.encoding=UTF-8')
Copy-Item licenses "$Out\image\Florics\licenses" -Recurse
Copy-Item "lib\$FfName\LICENSE.txt" "$Out\image\Florics\licenses\FFmpeg-LICENSE.txt"
Copy-Item "$Android\assets\opencc-LICENSE.txt" "$Out\image\Florics\licenses\OpenCC-LICENSE.txt"
Copy-Item "$Out\image\Florics\runtime\legal" "$Out\image\Florics\licenses\OpenJDK" -Recurse

'[4/4] zip'
$Zip = "$Out\Florics-Windows-$Version.zip"
Push-Location "$Out\image"
try { Invoke-Tool "$env:SystemRoot\System32\tar.exe" @('-a', '-c', '-f', "..\Florics-Windows-$Version.zip", 'Florics') } finally { Pop-Location }
Get-Item $Zip | ForEach-Object { "OK -> $($_.FullName)  $([math]::Round($_.Length / 1MB)) MB" }
