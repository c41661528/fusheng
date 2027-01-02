#!/usr/bin/env bash
# Builds a signed APK without Gradle, the same way as FloatLyrics:
#   aapt2 (compile+link) -> javac -> dx (dalvik-exchange) -> zipalign -> apksigner
# Set D8 to the Android Build Tools executable to use D8 instead of dx.
# Tools: aapt2 (Apktool's prebuilt) with Apktool's framework-res as the resource table,
# an API 35 android.jar (or Robolectric's android-all 15 jar) for javac,
# dalvik-exchange / zipalign / apksigner from the Ubuntu packages, JDK 17+.
set -euo pipefail
cd "$(dirname "$0")"

PKG=tw.colin.shengjing          # never change: it is what lets a new version install over the old one
APK_NAME=${APK_NAME:-Florics}      # file name only; the name people see is app_name in res/values/strings.xml
VERSION_CODE=${VERSION_CODE:-10}
VERSION_NAME=${VERSION_NAME:-1.4.1}
MIN_SDK=26
TARGET_SDK=35

SDK_DIR=${SDK_DIR:-$HOME/sdk}
AAPT2=${AAPT2:-$SDK_DIR/bin/aapt2_64}
FRAMEWORK_RES=${FRAMEWORK_RES:-$SDK_DIR/platforms/framework-res.jar}   # resource table for aapt2 -I
ANDROID_JAR=${ANDROID_JAR:-$SDK_DIR/platforms/android-all-35.jar}       # classes for javac
DX=${DX:-dalvik-exchange}
KEYSTORE=${KEYSTORE:-keystore/debug.jks}
KS_PASS=${KS_PASS:-android}
KEY_ALIAS=${KEY_ALIAS:-androiddebugkey}

SRC=app/src/main
OUT=build
rm -rf "$OUT"
mkdir -p "$OUT/gen" "$OUT/classes" "$OUT/dex"

sed "s#<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\">#<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\" package=\"$PKG\">#" \
    "$SRC/AndroidManifest.xml" > "$OUT/AndroidManifest.xml"

echo "[1/7] aapt2 compile"
"$AAPT2" compile --dir "$SRC/res" -o "$OUT/res.zip"

echo "[2/7] aapt2 link"
"$AAPT2" link -o "$OUT/base.apk" -I "$FRAMEWORK_RES" \
    --manifest "$OUT/AndroidManifest.xml" \
    --min-sdk-version $MIN_SDK --target-sdk-version $TARGET_SDK \
    --version-code "$VERSION_CODE" --version-name "$VERSION_NAME" \
    -A "$SRC/assets" --java "$OUT/gen" "$OUT/res.zip"

echo "[3/7] javac"
find "$SRC/java" "$OUT/gen" -name '*.java' > "$OUT/sources.txt"
if ! javac --release 8 -Xmaxwarns 100000 -cp "$ANDROID_JAR" -Xlint:all,-options,-serial,-deprecation,-classfile -encoding UTF-8 \
    -d "$OUT/classes" @"$OUT/sources.txt" > "$OUT/javac.log" 2>&1; then
    grep -v -e '^Picked up' -e 'UnsupportedAppUsage' -e 'android.compat.annotation' "$OUT/javac.log"; echo "javac failed"; exit 1
fi
grep -v -e '^Picked up' -e 'UnsupportedAppUsage' -e 'android.compat.annotation' "$OUT/javac.log" || true

echo "[4/7] dex"
if [[ -n ${D8:-} ]]; then
    jar cf "$OUT/d8-input.jar" -C "$OUT/classes" .
    "$D8" --min-api "$MIN_SDK" --lib "$FRAMEWORK_RES" --output "$OUT/dex" "$OUT/d8-input.jar"
else
    "$DX" --dex --min-sdk-version=$MIN_SDK --output="$OUT/dex/classes.dex" "$OUT/classes"
fi

echo "[5/7] package + zipalign"
cp "$OUT/base.apk" "$OUT/unsigned.apk"
(cd "$OUT/dex" && zip -q -j ../unsigned.apk classes.dex)
zipalign -p -f 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"

echo "[6/7] sign"
apksigner sign --ks "$KEYSTORE" --ks-pass "pass:$KS_PASS" --ks-key-alias "$KEY_ALIAS" \
    --out "$OUT/$APK_NAME-$VERSION_NAME.apk" "$OUT/aligned.apk"
apksigner verify "$OUT/$APK_NAME-$VERSION_NAME.apk"

echo "[7/7] JVM tests"
mkdir -p "$OUT/test"
javac --release 11 -nowarn -encoding UTF-8 -cp "$ANDROID_JAR" -d "$OUT/test" \
    $(find app/src/main/java/tw/colin/floatlyrics/core app/src/main/java/tw/colin/shengjing/analysis/{Fft,Spectrum,StereoMath,CorrTimeline}.java \
      app/src/main/java/tw/colin/shengjing/{NaturalOrder,WidgetColors,PresenceInfo,CoverFinder,CoverUpload}.java \
      app/src/main/java/tw/colin/shengjing/audio/{PcmRing,PcmConvert}.java app/src/main/java/tw/colin/shengjing/meta -name '*.java') \
    tools/jvmtest/tw/colin/floatlyrics/core/CoreTest.java tools/jvmtest/tw/colin/shengjing/PlayerCoreTest.java
java -cp "$OUT/test:$ANDROID_JAR" tw.colin.floatlyrics.core.CoreTest "$SRC/assets/s2tw.txt" 2>&1 | grep -v '^Picked up'
java -cp "$OUT/test:$ANDROID_JAR" tw.colin.shengjing.PlayerCoreTest 2>&1 | grep -v '^Picked up'
echo "OK -> $OUT/$APK_NAME-$VERSION_NAME.apk"
