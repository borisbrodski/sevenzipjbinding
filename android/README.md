# 7-Zip-JBinding for Android

One artifact, `net.sf.sevenzipjbinding:sevenzipjbinding-android` (an AAR), holds everything an Android
application needs: the Java classes, the native library for four ABIs and the R8/ProGuard rules.
It is built from the same sources as the desktop jars; nothing is copied or forked.

| | |
|---|---|
| ABIs | `arm64-v8a`, `armeabi-v7a`, `x86_64`, `x86` |
| Minimum API level | 21 (Android 5.0) |
| 16 KB pages | yes: the 64-bit libraries are aligned to 16 KB (required by Google Play for apps targeting Android 15+) |
| Dependencies of the native library | `libc`, `libm`, `libdl` only; the C++ runtime is linked statically |
| Size | about 2 MB per ABI (1.3 MB for `armeabi-v7a`), 0.1 MB of classes |

## Use it in an application

```groovy
dependencies {
    implementation 'net.sf.sevenzipjbinding:sevenzipjbinding-android:<version>'
}
```

No initialization call is needed. The first use loads `lib7-Zip-JBinding.so` from the application with
`System.loadLibrary()`:

```java
try (RandomAccessFile file = new RandomAccessFile(path, "r");
        IInArchive archive = SevenZip.openInArchive(null, new RandomAccessFileInStream(file))) {
    int items = archive.getNumberOfItems();
}
```

- **Do not add the desktop artifacts** (`sevenzipjbinding`, `sevenzipjbinding-all-platforms`, ...) next to the
  AAR: it already contains the classes.
- **Fewer ABIs:** `android { defaultConfig { ndk { abiFilters 'arm64-v8a', 'armeabi-v7a' } } }` leaves the
  emulator ABIs out of a release.
- **R8 / ProGuard:** the AAR brings its own rules (`proguard.txt`). The native library finds classes, methods
  and fields by name, so nothing of `net.sf.sevenzipjbinding` may be renamed or removed.
- **API level 21 to 23 only — modern apps are unaffected.** `ItemType.unixMode()` and
  `WindowsAttributes.unixMode()` return `java.util.OptionalInt`, which Android has natively from API
  level 24 (Android 7.0). This matters **only** for an app whose `minSdkVersion` is 21, 22 or 23 **and**
  that calls one of these two methods — then enable
  [core library desugaring](https://developer.android.com/studio/write/java8-support#library-desugaring)
  once in the app's `build.gradle`:
  ```groovy
  android { compileOptions { coreLibraryDesugaringEnabled true } }
  dependencies { coreLibraryDesugaring 'com.android.tools:desugar_jdk_libs:2.1.3' }
  ```
  It is a one-time, build-time setting (not per call): on API 21–23 devices the backported `OptionalInt`
  is used, on API 24+ the platform's own. **Apps with `minSdkVersion` 24 or higher need nothing at all**,
  and there is no runtime cost on any newer Android version. Everything else of the API, `ItemType.of()`
  included, works from API level 21 with no desugaring.
- **Android 5 and 6 with a full Java heap:** if the heap runs full while 7-Zip works with several threads,
  these Android versions abort the process (the runtime fails to attach 7-Zip's thread, a defect fixed in
  Android 7). From Android 7 on the operation ends with an `OutOfMemoryError`, as on the desktop.
- **Content URIs:** 7-Zip reads through the `IInStream` you pass. For a `content://` document wrap a
  `FileChannel` (`ParcelFileDescriptor`) in your own `IInStream`; no file path is needed.
- **License:** LGPL 2.1 with the unRAR restriction, as on the desktop. `LGPL-Java-Exception.txt` allows
  compiling the Java part into the application's `classes.dex`; the native library stays a separate `.so`
  in the APK, which is what the LGPL asks for.

## Build

```sh
# NDK r28 or newer (ANDROID_NDK_HOME, or the newest one in ~/Android/Sdk/ndk), CMake 3.22+, JDK 8+
android/build-aar.sh <build directory>              # all four ABIs
android/build-aar.sh <build directory> arm64-v8a    # only some
```

The script runs the root `CMakeLists.txt` once per ABI with the NDK's toolchain file, then checks every
library (page alignment, library dependencies) and writes into the build directory:

- `sevenzipjbinding-android-<version>.aar`: `classes.jar`, `jni/<ABI>/lib7-Zip-JBinding.so` (stripped),
  `proguard.txt`, `AndroidManifest.xml`, the license files;
- `sevenzipjbinding-<version>-Android.zip`: the release zip with the AAR, the sources and the JavaDoc.

## Test

The JUnit suite of the desktop runs on Android too, from the content of the AAR:

```sh
android/test/run-android-tests.sh <adb serial> <build directory>                # every bundle
android/test/run-android-tests.sh <adb serial> <build directory> common misc    # some bundles
android/test/run-android-tests.sh --abi armeabi-v7a <adb serial> <build directory>
android/test/run-android-tests.sh --r8 <adb serial> <build directory> common snippets misc
```

The classes of the AAR, the tests and JUnit are compiled to dex with `d8` and run with the device's
`dalvikvm` in `/data/local/tmp`; the native library comes from `jni/<ABI>/` of the AAR and is loaded with
`System.loadLibrary()` as in an application. No APK and no Gradle are involved. `--r8` shrinks and
obfuscates everything with R8 and the consumer rules of the AAR first, like the release build of an
application.

Tests that need a desktop JVM are skipped on Android: they start child JVMs, load the library from a
platform jar or read `.class` files.

Release test matrix:

| Lane | Device | Where |
|---|---|---|
| `arm64-v8a` | Galaxy Note 8, Android 9 (API 28) | local, real hardware |
| `armeabi-v7a` | Galaxy Note 8, Android 9 (API 28), 32-bit runtime | local, real hardware |
| `x86_64`, API 21 | emulator, Android 5.0 (the minimum API level) | GitHub Actions (`android.yml`) and local |
| `x86`, API 21 | the same emulator, 32-bit runtime | GitHub Actions and local |
| `x86_64`, 16 KB pages | emulator, Android 16 (API 36), 16 KB page size image | GitHub Actions and local |
| R8 | `--r8` on the Android 16 emulator | GitHub Actions and local |
| Application | `android/test/consumer-app/run.sh` on every device above | GitHub Actions and local |

### As an application

```sh
android/test/consumer-app/run.sh <build directory> [<adb serial>...]
```

builds a minimal application against the AAR with Gradle and the Android Gradle plugin and starts it on the
devices, once per ABI of each device. It checks what the JUnit lane can't: the AAR is resolved from a Maven
repository by its POM, the release build is shrunk and obfuscated by R8 with nothing but the consumer rules
of the AAR, the APK holds the four libraries stored and aligned for 16 KB pages, and the library is loaded
from inside the APK.
