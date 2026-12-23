package net.sf.sevenzipjbinding;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;

import java.io.File;
import java.lang.management.ManagementFactory;

import org.junit.Test;

/**
 * Process ID and random seed of {@link NativeLibraryExtractor}: JVMs started at the same moment must not draw the same
 * random names. The user part of the directory name. Lives in package {@code net.sf.sevenzipjbinding} to call the package-private methods directly.
 *
 * @author Boris Brodski
 * @since 26.06-2.5
 */
public class NativeLibraryExtractorTest {
    @Test
    public void processIdIsTheIdOfThisProcess() throws Exception {
        long expected;
        File procSelf = new File("/proc/self");
        if (procSelf.exists()) {
            expected = Long.parseLong(procSelf.getCanonicalFile().getName());
        } else {
            String name = ManagementFactory.getRuntimeMXBean().getName();
            expected = Long.parseLong(name.substring(0, name.indexOf('@')));
        }
        assertEquals(expected, NativeLibraryExtractor.processId());
    }

    @Test
    public void seedDependsOnTheProcessId() {
        long baseSeed = 1234567890123L;
        assertEquals(NativeLibraryExtractor.seed(baseSeed, 4711), NativeLibraryExtractor.seed(baseSeed, 4711));
        assertNotEquals(NativeLibraryExtractor.seed(baseSeed, 4711), NativeLibraryExtractor.seed(baseSeed, 4712));
        assertNotEquals(NativeLibraryExtractor.seed(baseSeed, 4711), NativeLibraryExtractor.seed(baseSeed + 1, 4711));
    }

    @Test
    public void userPartIsTheSafeUserName() {
        assertEquals("boris", NativeLibraryExtractor.userPartForPath("boris", 1000));
        assertEquals("boris", NativeLibraryExtractor.userPartForPath("boris", null));
        assertEquals("a_b_c.d-e", NativeLibraryExtractor.userPartForPath("a/b c.d-e", 1000));
        assertEquals("_", NativeLibraryExtractor.userPartForPath("?", null));
        assertEquals("unknown", NativeLibraryExtractor.userPartForPath("", null));
    }

    @Test
    public void userPartOfAUserWithoutNameIsTheUid() {
        assertEquals("uid1000", NativeLibraryExtractor.userPartForPath("?", 1000));
        assertEquals("uid4711", NativeLibraryExtractor.userPartForPath("", 4711));
        assertEquals("uid0", NativeLibraryExtractor.userPartForPath(null, 0));
    }
}
