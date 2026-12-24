#!/bin/bash
# Builds a minimal Android application against the freshly built AAR and runs it on devices: the check that
# the AAR works for a real application. Unlike android/test/run-android-tests.sh (the JUnit suite with
# dalvikvm) this goes through Gradle and the Android Gradle plugin:
#   - the AAR is resolved from a Maven repository by its POM (a local repository in build/, with the POM
#     of scripts/release/maven-pom-template.xml, as published),
#   - the release build is shrunk and obfuscated by R8 with nothing but the consumer rules of the AAR,
#   - the native library is loaded from inside the APK (stored, page aligned), not from a directory.
#
# Usage: android/test/consumer-app/run.sh <build directory of android/build-aar.sh> [<adb serial>...]
#        Without a serial the application is only built and the APK checked.
# On a device the application is installed once per ABI of the device (64-bit and 32-bit), started, and
# has to log "RESULT <token> OK"; then it is uninstalled.
#
# Environment: JAVA_HOME (JDK 17+; default /usr/lib/jvm/java-17-openjdk-amd64), ANDROID_HOME (default
# ~/Android/Sdk). Gradle downloads the Android Gradle plugin on the first run.
set -euo pipefail

[ $# -ge 1 ] || { sed -n '2,16p' "$0"; exit 2; }
APP=$(cd "$(dirname "$0")" && pwd)
SRC=$(cd "$APP/../../.." && pwd)
BUILD=$(cd "$1" && pwd)
shift

export ANDROID_HOME=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Android/Sdk}}
if [ -z "${JAVA_HOME:-}" ] && [ -d /usr/lib/jvm/java-17-openjdk-amd64 ]; then
    export JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64
fi
ADB=$ANDROID_HOME/platform-tools/adb
BUILD_TOOLS=$(ls -d "$ANDROID_HOME"/build-tools/*/ | sort -V | tail -1)
PACKAGE=consumerapp.smoke
TAG=7zjb-consumer

AAR=$(ls "$BUILD"/sevenzipjbinding-android-*.aar 2>/dev/null | head -1)
[ -n "$AAR" ] || { echo "No sevenzipjbinding-android-*.aar in $BUILD"; exit 2; }
VERSION=$(basename "$AAR" .aar); VERSION=${VERSION#sevenzipjbinding-android-}

# --- a Maven repository with the AAR and its POM, as on Maven Central --------------------------------------
REPO=$BUILD/consumer-app/repo
ARTIFACT_DIR=$REPO/net/sf/sevenzipjbinding/sevenzipjbinding-android/$VERSION
rm -rf "$BUILD/consumer-app"
mkdir -p "$ARTIFACT_DIR"
cp "$AAR" "$ARTIFACT_DIR/sevenzipjbinding-android-$VERSION.aar"
sed -e "s/{{dist-version}}/$VERSION/" -e "s/{{dist-artifactId-postfix}}/-android/" \
    -e "s/{{dist-name-postfix}}/-Android/" -e "s/{{dist-packaging}}/aar/" \
    "$SRC/scripts/release/maven-pom-template.xml" > "$ARTIFACT_DIR/sevenzipjbinding-android-$VERSION.pom"

# --- build: release, R8 ------------------------------------------------------------------------------------
echo "==> Building the application against sevenzipjbinding-android $VERSION (Gradle, R8)"
"$SRC/test/spring-boot-test/gradlew" -p "$APP" --no-daemon --console=plain \
    --project-cache-dir "$BUILD/consumer-app/gradle-cache" \
    -PsevenZipJBindingRepo="$REPO" -PsevenZipJBindingVersion="$VERSION" \
    clean assembleRelease > "$BUILD/consumer-app/gradle.log" 2>&1 \
    || { tail -40 "$BUILD/consumer-app/gradle.log"; echo "Gradle failed: $BUILD/consumer-app/gradle.log"; exit 1; }
APK=$(find "$APP/app/build/outputs/apk/release" -name '*.apk' | head -1)
[ -n "$APK" ] || { echo "No APK was built"; exit 1; }
cp "$APK" "$BUILD/consumer-app/consumer-app-release.apk"
APK=$BUILD/consumer-app/consumer-app-release.apk

# --- the APK -----------------------------------------------------------------------------------------------
echo "==> Checking $APK"
unzip -Z1 "$APK" > "$BUILD/consumer-app/apk-files.txt"
for abi in arm64-v8a armeabi-v7a x86_64 x86; do
    grep -qx "lib/$abi/lib7-Zip-JBinding.so" "$BUILD/consumer-app/apk-files.txt" \
        || { echo "The APK has no library for $abi"; exit 1; }
done
# The libraries are stored (not compressed) and aligned for 16 KB pages: from Android 6 on they are mapped
# from the APK and not extracted (useLegacyPackaging = false in app/build.gradle).
STORED=$(unzip -lv "$APK" | awk '$NF ~ /lib7-Zip-JBinding.so$/ && $2 == "Stored"' | wc -l)
[ "$STORED" = 4 ] || { unzip -lv "$APK" | grep "\.so"; echo "The libraries in the APK aren't stored"; exit 1; }
"${BUILD_TOOLS}zipalign" -c -P 16 -v 4 "$APK" > "$BUILD/consumer-app/zipalign.log" 2>&1 \
    || { grep -v "(OK" "$BUILD/consumer-app/zipalign.log" | tail; echo "The APK isn't aligned for 16 KB pages"; exit 1; }
# R8 has renamed the classes of the application, and kept those of 7-Zip-JBinding.
MAPPING=$(find "$APP/app/build/outputs/mapping/release" -name mapping.txt | head -1)
# (R8's own helper classes for calls to newer Android APIs, ...$$ExternalSynthetic..., don't count.)
if grep -E "^net\.sf\.sevenzipjbinding\.[A-Za-z0-9_.\$]+ -> " "$MAPPING" | grep -v 'ExternalSynthetic' | awk '{ gsub(":", "", $3); if ($1 != $3) { bad = 1; print } } END { exit !bad }'; then
    echo "R8 renamed classes of 7-Zip-JBinding: the consumer rules of the AAR don't work"; exit 1
fi
grep -q "^consumerapp.smoke.SmokeActivity\$CreateCallback -> [a-zA-Z0-9_.\$]*:" "$MAPPING" \
    && ! grep -q "^consumerapp.smoke.SmokeActivity\$CreateCallback -> consumerapp.smoke.SmokeActivity\$CreateCallback:" "$MAPPING" \
    || { echo "R8 didn't rename the callback classes of the application: is the release build shrunk?"; exit 1; }
echo "APK: 4 ABIs, libraries stored and 16 KB aligned, application classes renamed by R8, 7-Zip-JBinding kept"

# --- devices -----------------------------------------------------------------------------------------------
FAILED=0
for serial in "$@"; do
    A="$ADB -s $serial"
    abis=$($A shell getprop ro.product.cpu.abilist | tr -d '\r'); [ -n "$abis" ] || abis=$($A shell getprop ro.product.cpu.abi | tr -d '\r')
    for abi in ${abis//,/ }; do
        case "$abi" in arm64-v8a|armeabi-v7a|x86_64|x86) ;; *) continue ;; esac
        $A uninstall $PACKAGE > /dev/null 2>&1 || true
        $A install --abi "$abi" "$APK" > "$BUILD/consumer-app/install-$serial-$abi.log" 2>&1 \
            || { tail -3 "$BUILD/consumer-app/install-$serial-$abi.log"; echo "$serial $abi: install FAILED"; FAILED=$((FAILED + 1)); continue; }
        token=run$RANDOM$RANDOM
        $A shell am start -n $PACKAGE/.SmokeActivity --es token $token > /dev/null
        result=
        for _ in $(seq 1 90); do
            result=$($A logcat -d -s "$TAG:*" | grep -a "RESULT $token " | head -1 | tr -d '\r' || true)
            [ -n "$result" ] && break
            sleep 2
        done
        $A logcat -d > "$BUILD/consumer-app/logcat-$serial-$abi.log" 2>&1 || true
        $A uninstall $PACKAGE > /dev/null 2>&1 || true
        # The process has the word size of the installed ABI (devices with one word size: plain app_process).
        case "$abi" in arm64-v8a|x86_64) bits=64 ;; *) bits=32 ;; esac
        case "$result" in
            *"RESULT $token OK version=$VERSION "*" process=app_process$bits "*|*"RESULT $token OK version=$VERSION "*" process=app_process "*)
                echo "$serial $abi: ${result#*RESULT $token }" ;;
            *) echo "$serial $abi: FAILED: ${result:-no result within 3 minutes} (logcat-$serial-$abi.log)"; FAILED=$((FAILED + 1)) ;;
        esac
    done
done
[ $FAILED -eq 0 ] || { echo "$FAILED consumer application run(s) FAILED"; exit 1; }
echo "Consumer application: OK"
