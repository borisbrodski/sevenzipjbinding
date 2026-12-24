#!/bin/bash
# Builds 7-Zip-JBinding for Android:
#   1. the native library for every ABI with the NDK (root CMakeLists.txt, one build directory per ABI),
#   2. sevenzipjbinding-android-<version>.aar: classes.jar, the stripped libraries, the consumer R8 rules,
#   3. sevenzipjbinding-<version>-Android.zip: the release zip (AAR, sources, JavaDoc, licenses).
#
# Usage: android/build-aar.sh <build directory> [<ABI>...]
#        ABIs: arm64-v8a armeabi-v7a x86_64 x86 (default: all four)
#
# Environment:
#   ANDROID_NDK_HOME  the NDK (r28 or newer: 16 KB pages by default). Default: the newest NDK in
#                     $ANDROID_HOME/ndk or ~/Android/Sdk/ndk
#   JAVA_JDK          JDK for javac, jar and javadoc (default: the tools on the PATH)
#   JOBS              parallel compile jobs (default: number of CPUs)
set -euo pipefail

MIN_API=21                # lowest API level the NDK supports; also in AndroidManifest.xml
ALL_ABIS="arm64-v8a armeabi-v7a x86_64 x86"

[ $# -ge 1 ] || { sed -n '2,15p' "$0"; exit 2; }
SRC=$(cd "$(dirname "$0")/.." && pwd)
mkdir -p "$1"
BUILD=$(cd "$1" && pwd)
shift
ABIS=${*:-$ALL_ABIS}
JOBS=${JOBS:-$(nproc)}

if [ -z "${ANDROID_NDK_HOME:-}" ]; then
    for sdk in "${ANDROID_HOME:-}" "${ANDROID_SDK_ROOT:-}" "$HOME/Android/Sdk"; do
        if [ -n "$sdk" ] && [ -d "$sdk/ndk" ]; then
            ANDROID_NDK_HOME=$(ls -d "$sdk"/ndk/*/ | sort -V | tail -1)
            break
        fi
    done
fi
NDK=${ANDROID_NDK_HOME:?"No NDK found: set ANDROID_NDK_HOME"}
NDK=${NDK%/}
TOOLS=$(ls -d "$NDK"/toolchains/llvm/prebuilt/*/ | head -1)
echo "NDK: $NDK ($(sed -n 's/^Pkg.Revision *= *//p' "$NDK/source.properties"))"

JDK_OPTION=()
JAR=jar
if [ -n "${JAVA_JDK:-}" ]; then
    JDK_OPTION=("-DJAVA_JDK=$JAVA_JDK")
    JAR="$JAVA_JDK/bin/jar"
fi

for abi in $ABIS; do
    echo "===== $abi ====="
    cmake -S "$SRC" -B "$BUILD/$abi" \
        -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" \
        -DANDROID_ABI="$abi" -DANDROID_PLATFORM="$MIN_API" \
        -DCMAKE_BUILD_TYPE=Release \
        "${JDK_OPTION[@]}" > "$BUILD/$abi-cmake.log" 2>&1 \
        || { tail -30 "$BUILD/$abi-cmake.log"; echo "cmake failed: $BUILD/$abi-cmake.log"; exit 1; }
    make -C "$BUILD/$abi" -j"$JOBS" > "$BUILD/$abi-make.log" 2>&1 \
        || { grep -B2 -A12 -m5 "error" "$BUILD/$abi-make.log" || tail -30 "$BUILD/$abi-make.log"
             echo "make failed: $BUILD/$abi-make.log"; exit 1; }
done

VERSION=$(sed -n 's/^SET(SEVENZIPJBINDING_VERSON \(.*\))$/\1/p' "$SRC/CMakeLists.txt")
AAR_NAME=sevenzipjbinding-android-$VERSION.aar
FIRST_ABI=${ABIS%% *}
STAGE=$BUILD/aar
rm -rf "$STAGE"
mkdir -p "$STAGE/META-INF/com/android/build/gradle"

cp "$SRC/android/AndroidManifest.xml" "$SRC/android/proguard.txt" "$STAGE/"
grep -q "android:minSdkVersion=\"$MIN_API\"" "$STAGE/AndroidManifest.xml" \
    || { echo "AndroidManifest.xml: minSdkVersion isn't $MIN_API"; exit 1; }
cp "$BUILD/$FIRST_ABI/jbinding-java/sevenzipjbinding.jar" "$STAGE/classes.jar"
: > "$STAGE/R.txt"
printf 'aarFormatVersion=1.0\naarMetadataVersion=1.0\nminCompileSdk=1\n' \
    > "$STAGE/META-INF/com/android/build/gradle/aar-metadata.properties"
for license in COPYING LGPL LGPL-Java-Exception.txt License.txt; do
    cp "$SRC/$license" "$STAGE/META-INF/"
done

for abi in $ABIS; do
    mkdir -p "$STAGE/jni/$abi"
    lib=$STAGE/jni/$abi/lib7-Zip-JBinding.so
    "${TOOLS}bin/llvm-strip" --strip-unneeded -o "$lib" "$BUILD/$abi/jbinding-cpp/lib7-Zip-JBinding.so"
    # Google Play: 16 KB pages for apps that target Android 15 or higher. Only 64-bit devices have 16 KB
    # pages; the NDK aligns the 32-bit ABIs to 4 KB.
    case "$abi" in
        arm64-v8a|x86_64) align=0x4000; pages="16 KB" ;;
        *) align=0x1000; pages="4 KB" ;;
    esac
    if "${TOOLS}bin/llvm-readelf" -lW "$lib" | awk -v align=$align '$1 == "LOAD" && $NF != align { bad = 1 } END { exit !bad }'; then
        "${TOOLS}bin/llvm-readelf" -lW "$lib" | grep LOAD
        echo "$abi: a LOAD segment isn't aligned to $pages ($align)"
        exit 1
    fi
    # Only libraries every Android device has; the C++ runtime is linked statically.
    needed=$("${TOOLS}bin/llvm-readelf" -dW "$lib" | sed -n 's/.*(NEEDED).*\[\(.*\)\]/\1/p' | sort | tr '\n' ' ')
    case "$needed" in
        "libc.so libdl.so libm.so "|"libc.so libdl.so ") ;;
        *) echo "$abi: unexpected library dependencies: $needed"; exit 1 ;;
    esac
    printf '%-12s %8d bytes, %5s aligned, needs: %s\n' "$abi" "$(stat -c %s "$lib")" "$pages" "$needed"
done

rm -f "$BUILD/$AAR_NAME"
(cd "$STAGE" && "$JAR" cMf "$BUILD/$AAR_NAME" .)
echo "AAR: $BUILD/$AAR_NAME"

# The release zip: 'make package' of one ABI build, with the AAR instead of the jars.
cmake -DANDROID_AAR="$BUILD/$AAR_NAME" "$BUILD/$FIRST_ABI" > "$BUILD/package-cmake.log" 2>&1
make -C "$BUILD/$FIRST_ABI" package > "$BUILD/package-make.log" 2>&1 \
    || { tail -30 "$BUILD/package-make.log"; echo "make package failed"; exit 1; }
cmake -DANDROID_AAR= "$BUILD/$FIRST_ABI" >> "$BUILD/package-cmake.log" 2>&1
mv "$BUILD/$FIRST_ABI/sevenzipjbinding-$VERSION-Android.zip" "$BUILD/"
echo "Release zip: $BUILD/sevenzipjbinding-$VERSION-Android.zip"
