package net.sf.sevenzipjbinding.junit.tools;

import org.junit.Assume;

/**
 * The test suite also runs on Android (<code>dalvikvm</code>, see the Android lane of the test farm). Some tests need
 * a desktop JVM: start a child JVM, load the library from a platform jar or read <code>.class</code> files.
 */
public class AndroidTools {
    private static final String API_LEVEL_PROPERTY = "sevenziptest.android_api";

    private AndroidTools() {
    }

    /** True on Android: Dalvik and ART both report <code>java.vm.name</code> "Dalvik". */
    public static boolean isAndroid() {
        return "Dalvik".equals(System.getProperty("java.vm.name"));
    }

    /**
     * True if the Java class library of this VM has the class. A desktop JVM has every class the tests use; Android
     * got parts of the Java 8 class library later (<code>java.util.OptionalInt</code>: API level 24,
     * <code>java.nio.file</code>: API level 26). The API level itself (<code>android.os.Build</code>) can't be read
     * by tests started with <code>dalvikvm</code>: the natives of the Android framework aren't registered there.
     */
    public static boolean hasClass(String className) {
        try {
            Class.forName(className);
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        }
    }

    /** Skip the test on an Android device whose Java class library doesn't have the class yet. */
    public static void assumeClass(String className) {
        Assume.assumeTrue("Not on this Android version: " + className, hasClass(className));
    }

    /**
     * The API level of the Android device, {@link Integer#MAX_VALUE} on a desktop JVM. The Android lane
     * (android/test/run-android-tests.sh) passes it as the system property {@value #API_LEVEL_PROPERTY}:
     * <code>android.os.Build</code> can't be used by tests started with <code>dalvikvm</code>.
     */
    public static int apiLevel() {
        if (!isAndroid()) {
            return Integer.MAX_VALUE;
        }
        String apiLevel = System.getProperty(API_LEVEL_PROPERTY);
        if (apiLevel == null) {
            throw new IllegalStateException("On Android the system property " + API_LEVEL_PROPERTY + " has to be set");
        }
        return Integer.parseInt(apiLevel);
    }

    /** Skip the test (or, in <code>@BeforeClass</code>, the test class) on Android. */
    public static void assumeNotAndroid(String reason) {
        Assume.assumeFalse("Not on Android: " + reason, isAndroid());
    }
}
