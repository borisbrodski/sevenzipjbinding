package net.sf.sevenzipjbinding.junit.misc;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.CRC32;

import org.junit.After;
import org.junit.Test;

import net.sf.sevenzipjbinding.ArchiveFormat;
import net.sf.sevenzipjbinding.IInArchive;
import net.sf.sevenzipjbinding.IOutCreateArchive;
import net.sf.sevenzipjbinding.IOutCreateCallback;
import net.sf.sevenzipjbinding.IOutItemAllFormats;
import net.sf.sevenzipjbinding.ISequentialInStream;
import net.sf.sevenzipjbinding.PropID;
import net.sf.sevenzipjbinding.SevenZip;
import net.sf.sevenzipjbinding.SevenZipException;
import net.sf.sevenzipjbinding.impl.NativeFileInStream;
import net.sf.sevenzipjbinding.impl.NativeFileOutStream;
import net.sf.sevenzipjbinding.impl.OutItemFactory;
import net.sf.sevenzipjbinding.junit.JUnitNativeTestBase;
import net.sf.sevenzipjbinding.junit.VoidContext;

/**
 * Native file streams (issue #109): {@link NativeFileInStream} / {@link NativeFileOutStream} let the engine read and
 * write files in the native layer. This exercises all four data paths in one round trip - open an archive from a
 * file, read an item to compress from a file, write the archive to a file, and extract an item to a file - plus the
 * error path when a file can't be opened.
 *
 * @author Boris Brodski
 * @since 26.06-2.5
 */
public class NativeFileStreamTest extends JUnitNativeTestBase<VoidContext> {
    private static final String ITEM_PATH = "payload.bin";

    private final List<File> tempFiles = new ArrayList<File>();

    @After
    public void deleteTempFiles() {
        for (File file : tempFiles) {
            file.delete();
        }
        tempFiles.clear();
    }

    private File newTempFile(String suffix) throws Exception {
        File file = File.createTempFile("sevenzipjbinding-nativefilestream-", suffix);
        tempFiles.add(file);
        return file;
    }

    private static byte[] buildContent(int size, long seed) {
        // Mostly compressible with a sprinkle of noise, so 7z actually encodes rather than storing verbatim.
        byte[] content = new byte[size];
        long state = seed;
        for (int i = 0; i < size; i++) {
            state = state * 6364136223846793005L + 1442695040888963407L;
            content[i] = (i % 64 < 56) ? (byte) (i & 0x0f) : (byte) (state >>> 56);
        }
        return content;
    }

    private static long crc32(byte[] data) {
        CRC32 crc32 = new CRC32();
        crc32.update(data);
        return crc32.getValue();
    }

    private class CreateCallback implements IOutCreateCallback<IOutItemAllFormats> {
        private final File sourceFile;
        private final int dataSize;

        CreateCallback(File sourceFile, int dataSize) {
            this.sourceFile = sourceFile;
            this.dataSize = dataSize;
        }

        public void setTotal(long total) {
        }

        public void setCompleted(long complete) {
        }

        public void setOperationResult(boolean operationResultOk) throws SevenZipException {
            assertTrue(operationResultOk);
        }

        public IOutItemAllFormats getItemInformation(int index, OutItemFactory<IOutItemAllFormats> outItemFactory)
                throws SevenZipException {
            IOutItemAllFormats outItem = outItemFactory.createOutItem();
            outItem.setPropertyPath(ITEM_PATH);
            outItem.setDataSize((long) dataSize);
            return outItem;
        }

        public ISequentialInStream getStream(int index) throws SevenZipException {
            // Read the item to compress straight from the file in the native layer (site: update callback).
            return new NativeFileInStream(sourceFile);
        }
    }

    @Test
    public void sevenZipRoundTripThroughNativeFiles() throws Exception {
        byte[] content = buildContent(300000, 0x109109109L);

        File sourceFile = newTempFile(".bin");
        Files.write(sourceFile.toPath(), content);

        File archiveFile = newTempFile(".7z");
        File extractedFile = newTempFile(".out");

        // Create the archive, writing it to the file natively and reading the item to compress from a file natively.
        IOutCreateArchive<IOutItemAllFormats> outArchive = closeLater(SevenZip.openOutArchive(ArchiveFormat.SEVEN_ZIP));
        outArchive.createArchive(new NativeFileOutStream(archiveFile), 1, new CreateCallback(sourceFile, content.length));

        assertTrue("archive not written", archiveFile.length() > 0);

        // Open the archive from the file natively (autodetect), then extract the item to a file natively.
        IInArchive inArchive = closeLater(SevenZip.openInArchive(null, new NativeFileInStream(archiveFile)));
        assertEquals(1, inArchive.getNumberOfItems());
        assertEquals(ITEM_PATH, inArchive.getProperty(0, PropID.PATH));
        assertEquals((long) content.length, inArchive.getProperty(0, PropID.SIZE));

        inArchive.extractSlow(0, new NativeFileOutStream(extractedFile));

        byte[] extracted = Files.readAllBytes(extractedFile.toPath());
        assertEquals("extracted size", content.length, extracted.length);
        assertEquals("extracted CRC32", crc32(content), crc32(extracted));
        assertArrayEquals("extracted content", content, extracted);
    }

    @Test
    public void openingMissingFileReportsError() throws Exception {
        File missing = newTempFile(".7z");
        assertTrue(missing.delete()); // a path that does not exist

        try {
            closeLater(SevenZip.openInArchive(null, new NativeFileInStream(missing)));
            fail("Opening a NativeFileInStream on a missing file should fail");
        } catch (SevenZipException e) {
            assertTrue("message should name the file: " + e.getMessage(),
                    messageChain(e).contains(missing.getName()));
        }
    }

    private static String messageChain(Throwable throwable) {
        StringBuilder sb = new StringBuilder();
        for (Throwable t = throwable; t != null; t = t.getCause()) {
            sb.append(t.getMessage()).append('\n');
        }
        return sb.toString();
    }
}
