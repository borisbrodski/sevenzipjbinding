package net.sf.sevenzipjbinding.junit.misc;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.Date;
import java.util.Random;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.Test;

import net.sf.sevenzipjbinding.ArchiveFormat;
import net.sf.sevenzipjbinding.ExtractOperationResult;
import net.sf.sevenzipjbinding.ICryptoGetTextPassword;
import net.sf.sevenzipjbinding.IInArchive;
import net.sf.sevenzipjbinding.IOutCreateArchive;
import net.sf.sevenzipjbinding.IOutCreateCallback;
import net.sf.sevenzipjbinding.IOutItemAllFormats;
import net.sf.sevenzipjbinding.ISequentialInStream;
import net.sf.sevenzipjbinding.PropID;
import net.sf.sevenzipjbinding.SevenZip;
import net.sf.sevenzipjbinding.SevenZipException;
import net.sf.sevenzipjbinding.impl.OutItemFactory;
import net.sf.sevenzipjbinding.junit.JUnitNativeTestBase;
import net.sf.sevenzipjbinding.junit.VoidContext;
import net.sf.sevenzipjbinding.util.ArchiveItemInputStream;
import net.sf.sevenzipjbinding.util.ByteArrayStream;

/**
 * Issue #108: {@link ArchiveItemInputStream}, an {@link InputStream} over one archive item.
 *
 * @author Boris Brodski
 * @since 26.06-2.5
 */
public class ArchiveItemInputStreamTest extends JUnitNativeTestBase<VoidContext> {
    private static final String PASSWORD = "item-stream-test";
    private static final int BIG = 3 * 1024 * 1024 + 4321; // Many times the buffer, not a multiple of it
    private static final long TIMEOUT = 20000;

    /** Item contents: two big ones, a small one, an empty one; null is a folder */
    private static final byte[][] ITEMS = new byte[][] { data(BIG, 1), data(BIG, 2), data(1000, 3), new byte[0],
            null };

    private static byte[] data(int size, int seed) {
        byte[] data = new byte[size];
        new Random(seed).nextBytes(data);
        return data;
    }

    private static class CreateCallback implements IOutCreateCallback<IOutItemAllFormats> {
        public IOutItemAllFormats getItemInformation(int index, OutItemFactory<IOutItemAllFormats> outItemFactory) {
            IOutItemAllFormats item = outItemFactory.createOutItem();
            item.setPropertyPath(ITEMS[index] == null ? "folder" : "item" + index + ".bin");
            item.setPropertyIsDir(Boolean.valueOf(ITEMS[index] == null));
            item.setPropertyLastModificationTime(new Date());
            item.setDataSize(Long.valueOf(ITEMS[index] == null ? 0 : ITEMS[index].length));
            return item;
        }

        public ISequentialInStream getStream(int index) {
            return ITEMS[index] == null ? null : new ByteArrayStream(ITEMS[index], false);
        }

        public void setOperationResult(boolean operationResultOk) {
            assertTrue(operationResultOk);
        }

        public void setTotal(long total) {
        }

        public void setCompleted(long complete) {
        }
    }

    private static class CreateCallbackWithPassword extends CreateCallback implements ICryptoGetTextPassword {
        public String cryptoGetTextPassword() {
            return PASSWORD;
        }
    }

    private byte[] create(ArchiveFormat format, int level, CreateCallback callback) throws SevenZipException {
        IOutCreateArchive<IOutItemAllFormats> outArchive = closeLater(SevenZip.openOutArchive(format));
        if (level != -1) {
            outArchive.setProperty("x", Integer.toString(level));
        }
        ByteArrayStream out = new ByteArrayStream(Integer.MAX_VALUE);
        outArchive.createArchive(out, ITEMS.length, callback);
        return out.getBytes();
    }

    private IInArchive open(byte[] archive) throws SevenZipException {
        return closeLater(SevenZip.openInArchive(null, new ByteArrayStream(archive, false)));
    }

    /** Index of the item with the content (7-Zip may reorder the items) */
    private static int itemOf(IInArchive inArchive, int index) throws SevenZipException {
        String path = inArchive.getStringProperty(index, PropID.PATH);
        for (int i = 0; i < ITEMS.length; i++) {
            if (path.equals(ITEMS[i] == null ? "folder" : "item" + i + ".bin")) {
                return i;
            }
        }
        throw new AssertionError("unknown item " + path);
    }

    /** Read with a mix of single bytes and odd-sized chunks */
    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] chunk = new byte[7777];
        for (int i = 0;; i++) {
            if (i % 10 == 0) {
                int b = in.read();
                if (b == -1) {
                    break;
                }
                out.write(b);
            } else {
                int read = in.read(chunk, 1, chunk.length - 1);
                if (read == -1) {
                    break;
                }
                assertTrue(read > 0);
                out.write(chunk, 1, read);
            }
        }
        return out.toByteArray();
    }

    private static boolean extractionThreadAlive() {
        for (Thread thread : Thread.getAllStackTraces().keySet()) {
            if (thread.getName().startsWith("7-Zip-JBinding ArchiveItemInputStream") && thread.isAlive()) {
                return true;
            }
        }
        return false;
    }

    private void assertEveryItemReadable(IInArchive inArchive, String password) throws Exception {
        assertEquals(ITEMS.length, inArchive.getNumberOfItems());
        for (int i = 0; i < inArchive.getNumberOfItems(); i++) {
            byte[] expected = ITEMS[itemOf(inArchive, i)];
            InputStream in = ArchiveItemInputStream.open(inArchive, i, password);
            try {
                assertArrayEquals("item " + i, expected == null ? new byte[0] : expected, readAll(in));
                assertEquals(-1, in.read()); // Stays at the end
            } finally {
                in.close();
            }
        }
    }

    @Test
    public void readsEveryItemOf7z() throws Exception {
        assertEveryItemReadable(open(create(ArchiveFormat.SEVEN_ZIP, 1, new CreateCallback())), null);
    }

    @Test
    public void readsEveryItemOfZip() throws Exception {
        assertEveryItemReadable(open(create(ArchiveFormat.ZIP, 0, new CreateCallback())), null);
    }

    @Test
    public void readsEncryptedItemsWithThePassword() throws Exception {
        assertEveryItemReadable(open(create(ArchiveFormat.SEVEN_ZIP, 1, new CreateCallbackWithPassword())), PASSWORD);
    }

    @Test
    public void wrongPasswordIsAnIOException() throws Exception {
        IInArchive inArchive = open(create(ArchiveFormat.SEVEN_ZIP, 1, new CreateCallbackWithPassword()));
        int index = indexOfItem(inArchive, 2);
        InputStream in = ArchiveItemInputStream.open(inArchive, index, "wrong");
        try {
            readAll(in);
            fail("wrong password: no error");
        } catch (IOException expected) {
            String message = String.valueOf(expected.getMessage());
            assertTrue(message, message.contains(ExtractOperationResult.WRONG_PASSWORD.toString())
                    || message.contains(ExtractOperationResult.DATAERROR.toString())
                    || message.contains(ExtractOperationResult.CRCERROR.toString()));
        } finally {
            in.close();
        }
    }

    @Test
    public void crcErrorIsAnIOExceptionAfterTheData() throws Exception {
        byte[] archive = create(ArchiveFormat.ZIP, 0, new CreateCallback()); // Stored: the data is in the archive
        // Corrupt the last byte of the small item
        byte[] small = ITEMS[2];
        int position = indexOf(archive, small);
        archive[position + small.length - 1] ^= 0x55;
        IInArchive inArchive = open(archive);
        InputStream in = ArchiveItemInputStream.open(inArchive, indexOfItem(inArchive, 2));
        ByteArrayOutputStream read = new ByteArrayOutputStream();
        try {
            byte[] chunk = new byte[100];
            int count;
            while ((count = in.read(chunk)) != -1) {
                read.write(chunk, 0, count);
            }
            fail("CRC error: no error");
        } catch (IOException expected) {
            assertTrue(expected.getMessage(),
                    expected.getMessage().contains(ExtractOperationResult.CRCERROR.toString()));
        } finally {
            in.close();
        }
        assertEquals("data before the error", small.length, read.size());
    }

    @Test
    public void closeStopsTheExtraction() throws Exception {
        final IInArchive inArchive = open(create(ArchiveFormat.SEVEN_ZIP, 1, new CreateCallback()));
        final int bigIndex = indexOfItem(inArchive, 0);
        final InputStream in = ArchiveItemInputStream.open(inArchive, bigIndex);
        assertEquals(ITEMS[0][0], (byte) in.read());
        assertTrue(extractionThreadAlive()); // Waits for the reader: the item is larger than the buffer

        runWithTimeout("close()", new Runnable() {
            public void run() {
                try {
                    in.close();
                } catch (IOException e) {
                    throw new RuntimeException(e);
                }
            }
        });
        assertFalse("extraction thread still running after close()", extractionThreadAlive());

        // The archive is free: another extraction and another item stream work
        final AtomicReference<byte[]> extracted = new AtomicReference<byte[]>();
        runWithTimeout("extractSlow()", new Runnable() {
            public void run() {
                try {
                    ByteArrayStream out = new ByteArrayStream(Integer.MAX_VALUE);
                    assertEquals(ExtractOperationResult.OK, inArchive.extractSlow(indexOfItem(inArchive, 1), out));
                    extracted.set(out.getBytes());
                } catch (SevenZipException e) {
                    throw new RuntimeException(e);
                }
            }
        });
        assertArrayEquals(ITEMS[1], extracted.get());
        InputStream again = ArchiveItemInputStream.open(inArchive, bigIndex);
        try {
            assertArrayEquals(ITEMS[0], readAll(again));
        } finally {
            again.close();
        }
    }

    @Test
    public void readAfterCloseThrows() throws Exception {
        IInArchive inArchive = open(create(ArchiveFormat.SEVEN_ZIP, 1, new CreateCallback()));
        InputStream in = ArchiveItemInputStream.open(inArchive, indexOfItem(inArchive, 2));
        long deadline = System.currentTimeMillis() + TIMEOUT;
        while (in.available() < ITEMS[2].length && System.currentTimeMillis() < deadline) {
            Thread.sleep(10); // The whole item in the buffer: a read could still return data
        }
        assertEquals(ITEMS[2].length, in.available());
        in.close();
        in.close(); // Twice is fine
        try {
            in.read();
            fail("read after close");
        } catch (IOException expected) {
            assertEquals("Stream closed", expected.getMessage());
        }
    }

    @Test
    public void fullBufferMakesTheExtractionWait() throws Exception {
        IInArchive inArchive = open(create(ArchiveFormat.SEVEN_ZIP, 1, new CreateCallback()));
        InputStream in = ArchiveItemInputStream.open(inArchive, indexOfItem(inArchive, 0));
        try {
            long deadline = System.currentTimeMillis() + TIMEOUT;
            while (in.available() < ArchiveItemInputStream.BUFFER_SIZE && System.currentTimeMillis() < deadline) {
                Thread.sleep(10);
            }
            assertEquals(ArchiveItemInputStream.BUFFER_SIZE, in.available());
            Thread.sleep(200);
            assertEquals(ArchiveItemInputStream.BUFFER_SIZE, in.available());
            assertTrue(extractionThreadAlive());
            assertArrayEquals(ITEMS[0], readAll(in)); // Nothing overwritten or lost
        } finally {
            in.close();
        }
    }

    @Test
    public void oneExtractingItemStreamPerArchive() throws Exception {
        byte[] archive = create(ArchiveFormat.SEVEN_ZIP, 1, new CreateCallback());
        IInArchive inArchive = open(archive);
        IInArchive otherArchive = open(archive);
        InputStream first = ArchiveItemInputStream.open(inArchive, indexOfItem(inArchive, 0));
        try {
            InputStream second = null;
            try {
                second = ArchiveItemInputStream.open(inArchive, indexOfItem(inArchive, 1));
            } catch (IllegalStateException expected) {
            }
            if (second != null) {
                // Its extraction waits for the first one: close in this order, or the test would hang
                first.close();
                second.close();
                fail("second item stream of the same archive opened");
            }
            // Another archive object is independent
            InputStream other = ArchiveItemInputStream.open(otherArchive, indexOfItem(otherArchive, 1));
            try {
                assertArrayEquals(ITEMS[1], readAll(other));
            } finally {
                other.close();
            }
            assertArrayEquals(ITEMS[0], readAll(first));
        } finally {
            first.close();
        }
        InputStream second = ArchiveItemInputStream.open(inArchive, indexOfItem(inArchive, 1));
        try {
            assertArrayEquals(ITEMS[1], readAll(second));
        } finally {
            second.close();
        }
    }

    @Test
    public void indexOutOfRange() throws Exception {
        IInArchive inArchive = open(create(ArchiveFormat.SEVEN_ZIP, 1, new CreateCallback()));
        for (int index : new int[] { -1, ITEMS.length }) {
            try {
                ArchiveItemInputStream.open(inArchive, index);
                fail("index " + index + " accepted");
            } catch (SevenZipException expected) {
            }
        }
        // A rejected index doesn't block the archive
        InputStream in = ArchiveItemInputStream.open(inArchive, indexOfItem(inArchive, 2));
        try {
            assertArrayEquals(ITEMS[2], readAll(in));
        } finally {
            in.close();
        }
    }

    private static int indexOfItem(IInArchive inArchive, int item) {
        try {
            for (int i = 0; i < inArchive.getNumberOfItems(); i++) {
                if (itemOf(inArchive, i) == item) {
                    return i;
                }
            }
        } catch (SevenZipException e) {
            throw new RuntimeException(e);
        }
        throw new AssertionError("item " + item + " not in the archive");
    }

    private static int indexOf(byte[] haystack, byte[] needle) {
        outer: for (int i = 0; i <= haystack.length - needle.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (haystack[i + j] != needle[j]) {
                    continue outer;
                }
            }
            return i;
        }
        throw new AssertionError("data not found in the archive: " + Arrays.toString(Arrays.copyOf(needle, 4)));
    }

    private static void runWithTimeout(String what, Runnable runnable) throws Exception {
        final AtomicReference<Throwable> failure = new AtomicReference<Throwable>();
        final Runnable task = runnable;
        Thread thread = new Thread(what) {
            @Override
            public void run() {
                try {
                    task.run();
                } catch (Throwable e) {
                    failure.set(e);
                }
            }
        };
        thread.setDaemon(true);
        thread.start();
        thread.join(TIMEOUT);
        assertFalse(what + " didn't return within " + TIMEOUT + " ms", thread.isAlive());
        if (failure.get() != null) {
            throw new AssertionError(what + " failed: " + failure.get(), failure.get());
        }
    }
}
