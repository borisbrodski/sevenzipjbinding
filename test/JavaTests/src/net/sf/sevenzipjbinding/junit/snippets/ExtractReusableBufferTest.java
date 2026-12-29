package net.sf.sevenzipjbinding.junit.snippets;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/**
 * Tests the {@link ExtractReusableBuffer} snippet (zero-allocation extraction through
 * {@link net.sf.sevenzipjbinding.IReusableBufferOutStream}, issue #104 / #109).
 *
 * @author Boris Brodski
 * @since 26.06-2.5
 */
public class ExtractReusableBufferTest extends SnippetTest {
    @Test
    public void testExtractReusableBuffer() {
        /* BEGIN_OUTPUT(ExtractReusableBuffer) */
        String expected = "Result: OK\n";
        expected += "Extracted bytes: 1000000\n";
        expected += "CRC32: 8AEE0D6E\n";
        expected += "Distinct buffer arrays 7-Zip used: 1\n";
        /* END_OUTPUT */
        expected = expected.replace("\n", NEW_LINE);

        beginSnippetTest();
        ExtractReusableBuffer.main(new String[0]);
        String output = endSnippetTest();
        assertEquals(expected, output);
    }
}
