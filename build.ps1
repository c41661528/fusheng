# Builds a signed APK on Windows (PowerShell 7) without Gradle: the same steps as build.sh with Google's own tools,
# plus the native code that talks to the Discord Social SDK.
#   clang++ (NDK) -> aapt2 -> javac -> d8 -> zipalign -> apksigner -> JVM tests
#
#   .\build.ps1                          arm64 phones (practically all since 2017)
#   .\build.ps1 -Abis arm64-v8a,armeabi-v7a
#
# Expects in $Tools: jdk17, ndk, build-tools\35.0.1, platforms\android-35, test\android-json.jar
# and in discord-sdk: include\, aar\ (the unpacked discord_partner_sdk.aar), see README.md.
param(
    [string]$Tools = "$HOME\FuSheng-tools",
    [int]$VersionCode = 12,
    [string]$VersionName = '1.6.0',
    [string[]]$Abis = @('arm64-v8a')
)
$ErrorActionPreference = 'Stop'
Set-Location $PSScriptRoot

$Pkg = 'tw.colin.shengjing'     # never change: it is what lets a new version install over the old one
$ApkName = 'Florics'
$MinSdk = 26
$TargetSdk = 35
$KeyStore = 'keystore\debug.jks'
$KsPass = 'android'
$KeyAlias = 'androiddebugkey'

$Java = "$Tools\jdk17\bin\java.exe"
$Javac = "$Tools\jdk17\bin\javac.exe"
$Jar = "$Tools\jdk17\bin\jar.exe"
$BuildTools = "$Tools\build-tools\35.0.1"
$AndroidJar = "$Tools\platforms\android-35\android.jar"
$JsonJar = "$Tools\test\android-json.jar"       # android.jar only has empty shells; the lyrics tests need a working org.json
$Clang = "$Tools\ndk\toolchains\llvm\prebuilt\windows-x86_64\bin\clang++.exe"
$Sdk = 'discord-sdk'
$Targets = @{ 'arm64-v8a' = 'aarch64-linux-android'; 'armeabi-v7a' = 'armv7a-linux-androideabi'; 'x86_64' = 'x86_64-linux-android' }

foreach ($f in $Java, $BuildTools, $AndroidJar, $JsonJar, $Clang, "$Sdk\include\discordpp.h", "$Sdk\aar\libs\discord_partner_sdk.jar") {
    if (-not (Test-Path $f)) { throw "missing: $f" }
}
function Invoke-Tool([string]$exe, [string[]]$arguments) {
    & $exe @arguments
    if ($LASTEXITCODE) { throw "$(Split-Path $exe -Leaf) failed ($LASTEXITCODE)" }
}
function Write-ArgFile([string]$file, $paths) {        # javac's @file: one path per line, / instead of \
    [IO.File]::WriteAllLines("$PWD\$file", [string[]]($paths | ForEach-Object { '"' + $_.Replace('\', '/') + '"' }))
}

$Src = 'app\src\main'
$Out = 'build'
if (Test-Path $Out) { Remove-Item $Out -Recurse -Force }
New-Item -ItemType Directory "$Out\gen", "$Out\classes", "$Out\dex", "$Out\test" | Out-Null

'[1/8] native code'
foreach ($abi in $Abis) {
    if (-not $Targets[$abi]) { throw "unknown ABI: $abi" }
    New-Item -ItemType Directory "$Out\lib\$abi" | Out-Null
    Copy-Item "$Sdk\aar\jni\$abi\libdiscord_partner_sdk.so" "$Out\lib\$abi\"
    Invoke-Tool $Clang @("--target=$($Targets[$abi])$MinSdk", '-std=c++17', '-O2', '-Wall', '-fPIC', '-shared', '-s',
        '-fvisibility=hidden', '-ffunction-sections', '-fdata-sections', '-static-libstdc++',
        '-Wl,--gc-sections', '-Wl,--no-undefined', '-Wl,-z,max-page-size=16384',
        '-isystem', "$Sdk\include", "$Src\cpp\discord_jni.cpp",
        "-L$Out\lib\$abi", '-ldiscord_partner_sdk', '-llog', '-o', "$Out\lib\$abi\libfusheng_discord.so")
}

'[2/8] aapt2'
$ns = '<manifest xmlns:android="http://schemas.android.com/apk/res/android"'
$manifest = [IO.File]::ReadAllText("$PWD\$Src\AndroidManifest.xml")
if (-not $manifest.Contains("$ns>")) { throw 'unexpected <manifest> line' }
[IO.File]::WriteAllText("$PWD\$Out\AndroidManifest.xml", $manifest.Replace("$ns>", "$ns package=`"$Pkg`">"))
Invoke-Tool "$BuildTools\aapt2.exe" @('compile', '--dir', "$Src\res", '-o', "$Out\res.zip")
Invoke-Tool "$BuildTools\aapt2.exe" @('link', '-o', "$Out\base.apk", '-I', $AndroidJar, '--manifest', "$Out\AndroidManifest.xml",
    '--min-sdk-version', "$MinSdk", '--target-sdk-version', "$TargetSdk",
    '--version-code', "$VersionCode", '--version-name', $VersionName,
    '-A', "$Src\assets", '--java', "$Out\gen", "$Out\res.zip")

'[3/8] javac'
Write-ArgFile "$Out\sources.txt" (Get-ChildItem "$Src\java", "$Out\gen" -Recurse -Filter *.java).FullName
Invoke-Tool $Javac @('--release', '8', '-cp', $AndroidJar, '-Xlint:all,-options,-serial,-deprecation,-classfile',
    '-encoding', 'UTF-8', '-d', "$Out\classes", "@$Out\sources.txt")
Invoke-Tool $Jar @('cf', "$Out\app.jar", '-C', "$Out\classes", '.')

'[4/8] d8'
Invoke-Tool $Java @('-cp', "$BuildTools\lib\d8.jar", 'com.android.tools.r8.D8', '--release', '--min-api', "$MinSdk",
    '--lib', $AndroidJar, '--output', "$Out\dex", "$Out\app.jar",
    "$Sdk\aar\libs\discord_partner_sdk.jar", "$Sdk\aar\libs\libwebrtc.jar")

'[5/8] package + zipalign'
Copy-Item "$Out\base.apk" "$Out\unsigned.apk"
Add-Type -AssemblyName System.IO.Compression, System.IO.Compression.FileSystem
$zip = [IO.Compression.ZipFile]::Open("$PWD\$Out\unsigned.apk", 'Update')
try {
    foreach ($f in Get-ChildItem "$Out\dex" -Filter *.dex) {
        [void][IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip, $f.FullName, $f.Name, 'Optimal')
    }
    foreach ($abi in $Abis) {           # stored, not compressed: Android then loads them straight from the APK
        foreach ($f in Get-ChildItem "$Out\lib\$abi" -Filter *.so) {
            [void][IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip, $f.FullName, "lib/$abi/$($f.Name)", 'NoCompression')
        }
    }
} finally { $zip.Dispose() }
Invoke-Tool "$BuildTools\zipalign.exe" @('-P', '16', '-f', '4', "$Out\unsigned.apk", "$Out\aligned.apk")
Invoke-Tool "$BuildTools\zipalign.exe" @('-c', '-P', '16', '4', "$Out\aligned.apk")

'[6/8] sign'
$Apk = "$Out\$ApkName-$VersionName.apk"
Invoke-Tool $Java @('-jar', "$BuildTools\lib\apksigner.jar", 'sign', '--ks', $KeyStore, '--ks-pass', "pass:$KsPass",
    '--ks-key-alias', $KeyAlias, '--out', $Apk, "$Out\aligned.apk")
Invoke-Tool $Java @('-jar', "$BuildTools\lib\apksigner.jar", 'verify', $Apk)

'[7/8] compile the JVM tests'
$j = "$Src\java\tw\colin"
$testSources = @(
    (Get-ChildItem "$j\floatlyrics\core", "$j\shengjing\meta" -Recurse -Filter *.java).FullName
    'Fft', 'Spectrum', 'StereoMath', 'CorrTimeline' | ForEach-Object { "$j\shengjing\analysis\$_.java" }
    'NaturalOrder', 'WidgetColors', 'PresenceInfo', 'CoverFinder', 'CoverUpload' | ForEach-Object { "$j\shengjing\$_.java" }
    'PcmRing', 'PcmConvert' | ForEach-Object { "$j\shengjing\audio\$_.java" }
    (Get-ChildItem "$j\shengjing\cast", 'tools\fakedevice', 'tools\jvmtest\tw\colin\shengjing\cast' -Recurse -Filter *.java).FullName
    'tools\jvmtest\tw\colin\floatlyrics\core\CoreTest.java', 'tools\jvmtest\tw\colin\shengjing\PlayerCoreTest.java'
)
Write-ArgFile "$Out\test-sources.txt" $testSources
Invoke-Tool $Javac @('--release', '11', '-nowarn', '-encoding', 'UTF-8', '-cp', "$JsonJar;$AndroidJar", '-d', "$Out\test", "@$Out\test-sources.txt")

'[8/8] run them'
$utf8 = '-Dfile.encoding=UTF-8', '-Dsun.stdout.encoding=UTF-8', '-Dsun.stderr.encoding=UTF-8'
$cp = "$Out\test;$JsonJar;$AndroidJar"
Invoke-Tool $Java ($utf8 + @('-cp', $cp, 'tw.colin.floatlyrics.core.CoreTest', "$Src\assets\s2tw.txt"))
Invoke-Tool $Java ($utf8 + @('-cp', $cp, 'tw.colin.shengjing.PlayerCoreTest'))
Invoke-Tool $Java ($utf8 + @('-cp', $cp, 'tw.colin.shengjing.cast.CastTest'))

"OK -> $((Resolve-Path $Apk).Path)  ({0:N1} MB)" -f ((Get-Item $Apk).Length / 1MB)
