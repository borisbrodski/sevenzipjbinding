package net.sf.sevenzipjbinding.junit.tools;

import org.junit.Assume;

/**
 * The test suite also runs on Android (<code>dalvikvm</code>, see the Android lane of the test farm). Some tests need
 * a desktop JVM: start a child JVM, load the library from a platform jar or read <code>.class</code> files.
 */
public class AndroidTools {
    private AndroidTools() {
    }

    /** True on Android: Dalvik and ART both report <code>java.vm.name</code> "Dalvik". */
    public static boolean isAndroid() {
        return "Dalvik".equals(System.getProperty("java.vm.name"));
    }

    /** Skip the test (or, in <code>@BeforeClass</code>, the test class) on Android. */
    public static void assumeNotAndroid(String reason) {
        Assume.assumeFalse("Not on Android: " + reason, isAndroid());
    }
}
