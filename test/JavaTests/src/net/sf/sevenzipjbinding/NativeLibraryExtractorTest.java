package net.sf.sevenzipjbinding;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;

import java.io.File;
import java.lang.management.ManagementFactory;

import org.junit.Test;

/**
 * Process ID and random seed of {@link NativeLibraryExtractor}: JVMs started at the same moment must not draw the same
 * random names. Lives in package {@code net.sf.sevenzipjbinding} to call the package-private methods directly.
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
}
