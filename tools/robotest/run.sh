#!/usr/bin/env bash
# Run after build.sh, with ANDROID_JAR pointing to the same android-all jar.
set -euo pipefail
cd "$(dirname "$0")/../.."
: "${ANDROID_JAR:?Set ANDROID_JAR to an absolute android-all jar path}"
jar cf build/app-classes.jar -C build/classes .
config=tools/robotest/src/test/resources/com/android/tools
mkdir -p "$config"
cat > "$config/test_config.properties" <<END
android_merged_manifest=$PWD/build/AndroidManifest.xml
android_resource_apk=$PWD/build/base.apk
android_merged_assets=$PWD/app/src/main/assets
android_custom_package=tw.colin.shengjing
END
mvn -B -ntp -f tools/robotest/pom.xml \
    -Drobolectric.dependency.repo.url=https://repo.maven.apache.org/maven2 test "$@"
