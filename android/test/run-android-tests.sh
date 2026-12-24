#!/bin/bash
# Runs the JUnit suite of 7-Zip-JBinding on an Android device or emulator, with the content of the AAR:
# classes.jar and the tests are compiled to dex (d8) and run with the device's dalvikvm from
# /data/local/tmp, the native library of the tested ABI is loaded from the AAR's jni/<ABI>/ by
# System.loadLibrary(), as in an application.
#
# Usage: android/test/run-android-tests.sh [options] <adb serial> <build directory> [<bundle>...]
#   <build directory>  of android/build-aar.sh: the AAR and <ABI>/jbinding-java/sevenzipjbinding-tests.jar
#   <bundle>           only these bundles (see the list below); default: all
# Options:
#   --abi <ABI>   the ABI to test; default: the first ABI of the device. A 64-bit device also runs its
#                 32-bit ABI (arm64-v8a devices: armeabi-v7a; x86_64 emulators up to API 30: x86)
#   --r8          shrink and obfuscate library and tests with R8 and the AAR's consumer rules (proguard.txt)
#   --out <dir>   directory for the logs; default: <build directory>/test-<serial>-<ABI>[-r8]
#
# Environment: ANDROID_HOME (default ~/Android/Sdk) with platform-tools, build-tools and a platform.
# Exit code 0: every bundle ended with JUnit's "OK".
set -uo pipefail

ABI=
R8=
OUT=
while [ $# -gt 0 ]; do
    case "$1" in
        --abi) ABI=$2; shift 2 ;;
        --r8) R8=-r8; shift ;;
        --out) OUT=$2; shift 2 ;;
        -*) echo "Unknown option $1"; exit 2 ;;
        *) break ;;
    esac
done
[ $# -ge 2 ] || { sed -n '2,17p' "$0"; exit 2; }
SERIAL=$1
BUILD=$(cd "$2" && pwd)
shift 2
ONLY=" $* "

SRC=$(cd "$(dirname "$0")/../.." && pwd)
SDK=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Android/Sdk}}
ADB="$SDK/platform-tools/adb -s $SERIAL"
BUILD_TOOLS=$(ls -d "$SDK"/build-tools/*/ | sort -V | tail -1)
ANDROID_JAR=$(ls "$SDK"/platforms/android-*/android.jar | sort -V | tail -1)
JAVA_TESTS=$SRC/test/JavaTests

AAR=$(ls "$BUILD"/sevenzipjbinding-android-*.aar 2>/dev/null | head -1)
[ -n "$AAR" ] || { echo "No sevenzipjbinding-android-*.aar in $BUILD"; exit 2; }
VERSION=$(basename "$AAR" .aar); VERSION=${VERSION#sevenzipjbinding-android-}

$ADB get-state > /dev/null || { echo "Device $SERIAL isn't connected"; exit 2; }
DEVICE_ABIS=$($ADB shell getprop ro.product.cpu.abilist | tr -d '\r')
[ -n "$DEVICE_ABIS" ] || DEVICE_ABIS=$($ADB shell getprop ro.product.cpu.abi | tr -d '\r')
ABI=${ABI:-${DEVICE_ABIS%%,*}}
case ",$DEVICE_ABIS," in
    *",$ABI,"*) ;;
    *) echo "Device $SERIAL runs $DEVICE_ABIS, not $ABI"; exit 2 ;;
esac
case "$ABI" in
    arm64-v8a|x86_64) DALVIKVM=dalvikvm64 ;;
    *) DALVIKVM=dalvikvm32 ;;
esac
# Devices with one word size have only 'dalvikvm'.
$ADB shell "command -v $DALVIKVM" > /dev/null 2>&1 || DALVIKVM=dalvikvm
API=$($ADB shell getprop ro.build.version.sdk | tr -d '\r')
PAGE_SIZE=$($ADB shell "getconf PAGE_SIZE 2>/dev/null" | tr -d '\r')

OUT=${OUT:-$BUILD/test-$SERIAL-$ABI$R8}
mkdir -p "$OUT"
WORK=$OUT/work
rm -rf "$WORK"
mkdir -p "$WORK/aar"
DEVICE_DIR=/data/local/tmp/7zjb-$ABI$R8

echo "Device $SERIAL: $($ADB shell getprop ro.product.model | tr -d '\r'), API $API, ABIs $DEVICE_ABIS," \
     "page size ${PAGE_SIZE:-?}"
echo "Testing $(basename "$AAR"), ABI $ABI${R8:+, shrunk with R8}, with $DALVIKVM; logs in $OUT"

# --- dex: the classes of the AAR + tests + JUnit --------------------------------------------------------
(cd "$WORK/aar" && unzip -q "$AAR") || exit 2
LIBRARY=$WORK/aar/jni/$ABI/lib7-Zip-JBinding.so
[ -f "$LIBRARY" ] || { echo "The AAR has no library for $ABI"; exit 2; }
TESTS_JAR=$(ls "$BUILD"/*/jbinding-java/sevenzipjbinding-tests.jar | head -1)
INPUTS=("$WORK/aar/classes.jar" "$TESTS_JAR" "$JAVA_TESTS/lib/junit-4.11.jar" "$JAVA_TESTS/lib/hamcrest-core-1.3.jar")
if [ -n "$R8" ]; then
    # Like the release build of an application: the consumer rules of the AAR have to keep everything
    # the native library needs. The second file only keeps the tests and JUnit (reflection).
    java -cp "${BUILD_TOOLS}lib/d8.jar" com.android.tools.r8.R8 --release --min-api 21 --lib "$ANDROID_JAR" \
        --pg-conf "$WORK/aar/proguard.txt" --pg-conf "$SRC/android/test/r8-tests.pro" \
        --pg-map-output "$OUT/r8-mapping.txt" --output "$WORK/tests-dex.jar" "${INPUTS[@]}" > "$OUT/dex.log" 2>&1
else
    "${BUILD_TOOLS}d8" --release --min-api 21 --lib "$ANDROID_JAR" --output "$WORK/tests-dex.jar" \
        "${INPUTS[@]}" > "$OUT/dex.log" 2>&1
fi || { tail -20 "$OUT/dex.log"; echo "Compiling to dex failed: $OUT/dex.log"; exit 2; }

# --- push ---------------------------------------------------------------------------------------------
$ADB shell "mkdir -p $DEVICE_DIR/lib $DEVICE_DIR/art/dalvik-cache $DEVICE_DIR/tmp" || exit 2
$ADB push "$LIBRARY" "$DEVICE_DIR/lib/" > /dev/null || exit 2
$ADB push "$WORK/tests-dex.jar" "$DEVICE_DIR/" > /dev/null || exit 2
# The test data (17 MB, 1250 files) only when it changed.
TESTDATA_ID=$(cd "$JAVA_TESTS" && find testdata -type f -printf '%p %s %T@\n' | sort | sha1sum | cut -c1-16)
if [ "$($ADB shell "cat $DEVICE_DIR/testdata.id 2>/dev/null" | tr -d '\r')" != "$TESTDATA_ID" ]; then
    echo "Pushing the test data..."
    $ADB shell "rm -rf $DEVICE_DIR/testdata" && $ADB push "$JAVA_TESTS/testdata" "$DEVICE_DIR/" > /dev/null \
        && $ADB shell "echo $TESTDATA_ID > $DEVICE_DIR/testdata.id" || exit 2
fi

# --- run ----------------------------------------------------------------------------------------------
FAILED=0
run() { # <name> <bundle of AllTestSuite> [dalvikvm options]
    local name=$1 bundle=$2 options=${3:-}
    [ "$ONLY" != "  " ] && [[ "$ONLY" != *" $name "* ]] && return
    local start=$(date +%s)
    $ADB shell "cd $DEVICE_DIR && rm -rf tmp && mkdir tmp && ANDROID_DATA=$DEVICE_DIR/art \
        LD_LIBRARY_PATH=$DEVICE_DIR/lib $DALVIKVM -Xmx512m $options \
        -Djava.library.path=$DEVICE_DIR/lib -Djava.io.tmpdir=$DEVICE_DIR/tmp \
        -Dsevenziptest.aar_version=$VERSION -Dsevenziptest.android_api=$API \
        -Dskip-debug-mode-tests=true '-DSINGLEBUNDLE=$bundle' \
        -cp $DEVICE_DIR/tests-dex.jar org.junit.runner.JUnitCore net.sf.sevenzipjbinding.junit.AllTestSuite; \
        echo exit=\$?" > "$OUT/$name.log" 2>&1
    local result=$(grep -aE "^OK \(|^Tests run:" "$OUT/$name.log" | tail -1 | tr -d '\r')
    if [[ "$result" != "OK ("* ]] || [[ "$result" == "OK (0 tests)" ]] || ! grep -aq "^exit=0" "$OUT/$name.log"; then
        FAILED=$((FAILED + 1))
        result="FAILED: ${result:-no JUnit result} ($(grep -a "^exit=" "$OUT/$name.log" | tr -d '\r'))"
    fi
    printf '%-18s %-46s %6ss\n' "$name" "$result" $(($(date +%s) - start))
}
run common          "Common tests"
run tools           "Tools tests"
run snippets        "Snippets tests"
run encoding-utf-8  "Encoding tests 1"      -Dfile.encoding=UTF8
run encoding-cp1252 "Encoding tests 2"      -Dfile.encoding=CP1252
run encoding-cp1251 "Encoding tests 3"      -Dfile.encoding=CP1251
run bug-reports     "Bug report tests"
run single-file     "Single file tests"
run multiple-files  "Multiple files tests"
run compression     "Compression tests"
run badarchive      "Bad archive tests"
run misc            "Misc tests"
run low-memory      "Low memory tests"      -Xmx100M

if [ $FAILED -ne 0 ]; then
    echo "$FAILED bundle(s) FAILED on $SERIAL ($ABI, API $API)"
    exit 1
fi
echo "All bundles OK on $SERIAL ($ABI, API $API)"
