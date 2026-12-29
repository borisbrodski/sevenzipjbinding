package net.sf.sevenzipjbinding.junit.snippets;

import static org.junit.Assert.assertEquals;

import java.io.File;

import org.junit.Test;

/**
 * Tests the {@link ExtractViaInputStream} snippet (reading an archive item through
 * {@link net.sf.sevenzipjbinding.util.ArchiveItemInputStream}, issue #108).
 *
 * @author Boris Brodski
 * @since 26.06-2.5
 */
public class ExtractViaInputStreamTest extends SnippetTest {
    private String getExpectedOutput() {
        /* BEGIN_OUTPUT(ExtractViaInputStream) */
        String expected = "     Size |      CRC32 | Filename\n";
        expected += "----------+------------+---------\n";
        expected += "     4481 |   54DE3445 | file1.txt\n";
        expected += "       75 |   79D1D956 | file2.txt\n";
        expected += "        6 |   D01F9586 | folder/file in folder.txt\n";
        /* END_OUTPUT */

        expected = expected.replace("\n", NEW_LINE);
        expected = expected.replace('/', File.separatorChar);
        return expected;
    }

    @Test
    public void testExtractViaInputStream() {
        String expected = getExpectedOutput();

        beginSnippetTest();
        ExtractViaInputStream.main(new String[] { "testdata/snippets/simple.zip" });
        String output = endSnippetTest();
        assertEquals(expected, output);
    }
}
