package net.sf.sevenzipjbinding.junit.snippets;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/**
 * Tests the {@link CompressSetProperty} snippet (setting a 7-Zip compression property by name, issue #107).
 *
 * @author Boris Brodski
 * @since 26.06-2.5
 */
public class CompressSetPropertySnippetTest extends SnippetTest {
    @Test
    public void testCompressSetProperty() {
        /* BEGIN_OUTPUT(CompressSetProperty) */
        String expected = "Method used: PPMD:o6:mem21\n";
        /* END_OUTPUT */
        expected = expected.replace("\n", NEW_LINE);

        beginSnippetTest();
        CompressSetProperty.main(new String[0]);
        String output = endSnippetTest();
        assertEquals(expected, output);
    }
}
