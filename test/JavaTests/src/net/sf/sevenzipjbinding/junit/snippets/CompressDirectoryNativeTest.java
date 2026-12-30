package net.sf.sevenzipjbinding.junit.snippets;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.TreeMap;

import org.junit.Test;

import net.sf.sevenzipjbinding.IInArchive;
import net.sf.sevenzipjbinding.PropID;
import net.sf.sevenzipjbinding.SevenZip;
import net.sf.sevenzipjbinding.SevenZipException;
import net.sf.sevenzipjbinding.impl.NativeFileInStream;
import net.sf.sevenzipjbinding.junit.JUnitNativeTestBase;
import net.sf.sevenzipjbinding.junit.VoidContext;

/**
 * Tests the {@link CompressDirectoryNative} snippet: it must archive a directory tree read from disk by
 * the native engine (via {@code NativeFileInStream}), print the planned table, and write a real 7z
 * archive whose entries have the right paths and sizes.
 */
public class CompressDirectoryNativeTest extends JUnitNativeTestBase<VoidContext> {

    private String getExpectedOutput() {
        /* BEGIN_OUTPUT(CompressDirectoryNative) */
        String expected = "     Size | Path\n";
        expected += "----------+--------------------------\n";
        expected += "     4481 | file1.txt\n";
        expected += "       75 | file2.txt\n";
        expected += "        6 | folder/file in folder.txt\n";
        expected += "----------+--------------------------\n";
        expected += "     4562 | 3 files\n";
        /* END_OUTPUT */
        return expected.replace("\n", SnippetTest.NEW_LINE);
    }

    @Test
    public void testCompressDirectoryNative() throws Exception {
        File root = new File(System.getProperty("java.io.tmpdir"),
                "sevenzipjbinding-compress-dir-native-" + System.nanoTime());
        File archive = new File(root.getParentFile(), root.getName() + ".7z");
        try {
            writeFile(new File(root, "file1.txt"), 4481);
            writeFile(new File(root, "file2.txt"), 75);
            writeFile(new File(root, "folder/file in folder.txt"), 6);

            String output = captureOut(new Runnable() {
                public void run() {
                    assertEquals("clean run must exit 0", 0,
                            CompressDirectoryNative.run(new String[] { root.getPath(), archive.getPath() }));
                }
            });
            assertEquals(getExpectedOutput(), output);

            // The archive on disk must contain exactly the three files with the right sizes, read back
            // through a NativeFileInStream (so this also exercises native opening of the created archive).
            assertTrue("archive not written", archive.isFile());
            TreeMap<String, Long> sizesByPath = new TreeMap<String, Long>();
            IInArchive inArchive = closeLater(SevenZip.openInArchive(null, new NativeFileInStream(archive)));
            int count = inArchive.getNumberOfItems();
            for (int i = 0; i < count; i++) {
                if (!Boolean.TRUE.equals(inArchive.getProperty(i, PropID.IS_FOLDER))) {
                    String path = normalize(inArchive.getStringProperty(i, PropID.PATH));
                    sizesByPath.put(path, (Long) inArchive.getProperty(i, PropID.SIZE));
                }
            }
            TreeMap<String, Long> expected = new TreeMap<String, Long>();
            expected.put("file1.txt", 4481L);
            expected.put("file2.txt", 75L);
            expected.put("folder/file in folder.txt", 6L);
            assertEquals(expected, sizesByPath);
        } finally {
            archive.delete();
            deleteRecursively(root);
        }
    }

    private static String normalize(String archivePath) {
        return archivePath == null ? "" : archivePath.replace('\\', '/');
    }

    private static void writeFile(File file, int size) throws IOException {
        file.getParentFile().mkdirs();
        byte[] content = new byte[size];
        for (int i = 0; i < size; i++) {
            content[i] = (byte) (i * 31 + 7);
        }
        Files.write(file.toPath(), content);
    }

    /** Capture System.out of the snippet run, restoring it afterwards. */
    private String captureOut(Runnable body) {
        java.io.PrintStream old = System.out;
        java.io.ByteArrayOutputStream buffer = new java.io.ByteArrayOutputStream();
        System.setOut(new java.io.PrintStream(buffer));
        try {
            body.run();
        } finally {
            System.setOut(old);
        }
        return new String(buffer.toByteArray());
    }

    private static void deleteRecursively(File file) {
        File[] children = file.listFiles();
        if (children != null) {
            for (File child : children) {
                deleteRecursively(child);
            }
        }
        file.delete();
    }
}
