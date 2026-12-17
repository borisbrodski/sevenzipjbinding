package net.sf.sevenzipjbinding.junit.misc;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.junit.Assume.assumeTrue;

import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Random;
import java.util.Set;

import org.junit.Test;

import net.sf.sevenzipjbinding.ArchiveFormat;
import net.sf.sevenzipjbinding.ExtractAskMode;
import net.sf.sevenzipjbinding.ExtractOperationResult;
import net.sf.sevenzipjbinding.IArchiveExtractCallback;
import net.sf.sevenzipjbinding.IInArchive;
import net.sf.sevenzipjbinding.IInStream;
import net.sf.sevenzipjbinding.IOutCreateArchive;
import net.sf.sevenzipjbinding.IOutCreateCallback;
import net.sf.sevenzipjbinding.IOutFeatureSetLevel;
import net.sf.sevenzipjbinding.IOutFeatureSetMultithreading;
import net.sf.sevenzipjbinding.IOutItemAllFormats;
import net.sf.sevenzipjbinding.IOutUpdateArchive7z;
import net.sf.sevenzipjbinding.IOutItem7z;
import net.sf.sevenzipjbinding.ISequentialInStream;
import net.sf.sevenzipjbinding.ISequentialOutStream;
import net.sf.sevenzipjbinding.PropID;
import net.sf.sevenzipjbinding.SevenZip;
import net.sf.sevenzipjbinding.SevenZipException;
import net.sf.sevenzipjbinding.impl.OutItemFactory;
import net.sf.sevenzipjbinding.junit.JUnitNativeTestBase;
import net.sf.sevenzipjbinding.junit.VoidContext;
import net.sf.sevenzipjbinding.util.ByteArrayStream;

/**
 * {@link IInArchive#setThreadCount(int)}: the number of threads 7-Zip may use for extraction (issue #102). 7-Zip
 * decodes multi-block LZMA2 (7z, xz) on its own worker threads, and runs the coders of a 7z folder with a filter
 * (BCJ + LZMA2) on threads of its coder mixer; the callbacks then run there. Each test records the threads that call
 * {@link ISequentialOutStream#write(byte[])} and the archive's {@link IInStream}: with a thread count of 1 only the
 * test thread, otherwise also a 7-Zip thread (multi-block LZMA2 only on hosts with at least two processors).
 * <p>
 * In 7z the thread count of extraction and compression is one property of the archive object, and 7-Zip resets the
 * whole property set on every change. The tests at the end pin down that the connected out-archive and the
 * in-archive don't lose each other's settings.
 *
 * @author Boris Brodski
 * @since 26.06-2.4
 */
public class ExtractThreadCountTest extends JUnitNativeTestBase<VoidContext> {
    private static final int MB = 1024 * 1024;

    /** 3 MB: LZMA2 blocks of 1 MB (several compression threads, level 1). */
    private static final byte[] DATA = data(3 * MB, 1);

    private static byte[] sevenZip;
    private static byte[] xz;

    private static byte[] data(int size, long seed) {
        Random random = new Random(seed);
        byte[] data = new byte[size];
        for (int i = 0; i < size; i++) {
            data[i] = (byte) ('a' + random.nextInt(8));
        }
        return data;
    }

    private static synchronized byte[] sevenZip() throws SevenZipException {
        if (sevenZip == null) {
            sevenZip = create(ArchiveFormat.SEVEN_ZIP, 2, 1);
        }
        return sevenZip;
    }

    private static synchronized byte[] xz() throws SevenZipException {
        if (xz == null) {
            xz = create(ArchiveFormat.XZ, 2, 1);
        }
        return xz;
    }

    private static byte[] create(ArchiveFormat format, int threadCount, int level) throws SevenZipException {
        ByteArrayStream outStream = new ByteArrayStream(Integer.MAX_VALUE);
        IOutCreateArchive<IOutItemAllFormats> outArchive = SevenZip.openOutArchive(format);
        try {
            if (outArchive instanceof IOutFeatureSetMultithreading) {
                ((IOutFeatureSetMultithreading) outArchive).setThreadCount(threadCount);
            }
            if (level >= 0) {
                ((IOutFeatureSetLevel) outArchive).setLevel(level);
            }
            outArchive.createArchive(outStream, 1, new IOutCreateCallback<IOutItemAllFormats>() {
                public void setOperationResult(boolean operationResultOk) {
                }

                public void setTotal(long total) {
                }

                public void setCompleted(long complete) {
                }

                public IOutItemAllFormats getItemInformation(int index,
                        OutItemFactory<IOutItemAllFormats> outItemFactory) {
                    IOutItemAllFormats item = outItemFactory.createOutItem();
                    item.setPropertyPath("data.txt");
                    item.setDataSize(Long.valueOf(DATA.length));
                    return item;
                }

                public ISequentialInStream getStream(int index) {
                    return new ByteArrayStream(DATA, true);
                }
            });
        } finally {
            close(outArchive);
        }
        return Arrays.copyOf(outStream.getBytes(), (int) outStream.getSize());
    }

    private static void close(java.io.Closeable closeable) {
        try {
            closeable.close();
        } catch (java.io.IOException e) {
            throw new RuntimeException(e);
        }
    }

    private static IInArchive open(byte[] archive) throws SevenZipException {
        return SevenZip.openInArchive(null, new ByteArrayStream(archive, false));
    }

    /**
     * The archive stream: records the threads that read or seek it.
     */
    private static final class RecordingInStream implements IInStream {
        private final ByteArrayStream stream;
        volatile Set<Thread> threads = Collections.synchronizedSet(new HashSet<Thread>());

        RecordingInStream(byte[] archive) {
            stream = new ByteArrayStream(archive, false);
        }

        public int read(byte[] data) throws SevenZipException {
            threads.add(Thread.currentThread());
            return stream.read(data);
        }

        public long seek(long offset, int seekOrigin) throws SevenZipException {
            threads.add(Thread.currentThread());
            return stream.seek(offset, seekOrigin);
        }

        public void close() {
        }
    }

    /**
     * Extract item 0 and return the threads that wrote its data or read the archive meanwhile.
     */
    private static Set<Thread> extractThreads(IInArchive inArchive, RecordingInStream inStream, byte[] expected)
            throws SevenZipException {
        final Set<Thread> threads = Collections.synchronizedSet(new HashSet<Thread>());
        inStream.threads = threads;
        final ByteArrayStream target = new ByteArrayStream(Integer.MAX_VALUE);
        final ExtractOperationResult[] result = new ExtractOperationResult[1];
        inArchive.extract(new int[] { 0 }, false, new IArchiveExtractCallback() {
            public ISequentialOutStream getStream(int index, ExtractAskMode extractAskMode) {
                return new ISequentialOutStream() {
                    public int write(byte[] data) throws SevenZipException {
                        threads.add(Thread.currentThread());
                        return target.write(data);
                    }
                };
            }

            public void prepareOperation(ExtractAskMode extractAskMode) {
            }

            public void setOperationResult(ExtractOperationResult extractOperationResult) {
                result[0] = extractOperationResult;
            }

            public void setTotal(long total) {
            }

            public void setCompleted(long complete) {
            }
        });
        assertEquals(ExtractOperationResult.OK, result[0]);
        assertArrayEquals(expected, Arrays.copyOf(target.getBytes(), (int) target.getSize()));
        return new HashSet<Thread>(threads);
    }

    /**
     * Open <code>archive</code>, set the thread count (<code>null</code>: don't call setThreadCount()), extract item 0.
     */
    private static Set<Thread> extractThreads(byte[] archive, Integer threadCount, byte[] expected)
            throws SevenZipException {
        RecordingInStream inStream = new RecordingInStream(archive);
        IInArchive inArchive = SevenZip.openInArchive(null, inStream);
        try {
            if (threadCount != null) {
                inArchive.setThreadCount(threadCount.intValue());
            }
            return extractThreads(inArchive, inStream, expected);
        } finally {
            inArchive.close();
        }
    }

    private static Set<Thread> extractThreads(byte[] archive, int threadCount) throws SevenZipException {
        return extractThreads(archive, Integer.valueOf(threadCount), DATA);
    }

    /**
     * {@link ClassLoaderIsolationTest}'s BCJ + LZMA2 archive: one item of 256 KB, a 7z folder with two coders.
     */
    private static byte[] filtered7z() throws Exception {
        return Files.readAllBytes(Paths.get("testdata/misc/classloader/bcj-lzma2.7z"));
    }

    private static final byte[] FILTERED_DATA = data(256 * 1024, 256 * 1024);

    private static void assumeMultipleProcessors() {
        assumeTrue("needs at least two processors", Runtime.getRuntime().availableProcessors() >= 2);
    }

    private static void assertOnlyCallingThread(Set<Thread> threads) {
        assertEquals(Collections.singleton(Thread.currentThread()), threads);
    }

    private static void assertWorkerThread(Set<Thread> threads) {
        Set<Thread> others = new HashSet<Thread>(threads);
        others.remove(Thread.currentThread());
        assertTrue("expected a 7-Zip worker thread, got " + threads, !others.isEmpty());
    }

    @Test
    public void sevenZipSingleThreaded() throws Exception {
        assertOnlyCallingThread(extractThreads(sevenZip(), 1));
    }

    @Test
    public void sevenZipTwoThreads() throws Exception {
        assumeMultipleProcessors();
        assertWorkerThread(extractThreads(sevenZip(), 2));
    }

    @Test
    public void xzSingleThreaded() throws Exception {
        assertOnlyCallingThread(extractThreads(xz(), 1));
    }

    @Test
    public void xzTwoThreads() throws Exception {
        assumeMultipleProcessors();
        assertWorkerThread(extractThreads(xz(), 2));
    }

    /**
     * The thread count applies to every following extraction, and changing it back takes effect too.
     */
    @Test
    public void changeBetweenExtractions() throws Exception {
        assumeMultipleProcessors();
        RecordingInStream inStream = new RecordingInStream(sevenZip());
        IInArchive inArchive = SevenZip.openInArchive(null, inStream);
        try {
            inArchive.setThreadCount(1);
            assertOnlyCallingThread(extractThreads(inArchive, inStream, DATA));
            assertOnlyCallingThread(extractThreads(inArchive, inStream, DATA));
            inArchive.setThreadCount(2);
            assertWorkerThread(extractThreads(inArchive, inStream, DATA));
            inArchive.setThreadCount(1);
            assertOnlyCallingThread(extractThreads(inArchive, inStream, DATA));
        } finally {
            inArchive.close();
        }
    }

    /**
     * 7z folder with a filter: 7-Zip's coder mixer runs the coders on its own threads, on any number of CPUs. A thread
     * count of 1 also switches the mixer off.
     */
    @Test
    public void sevenZipFilteredDefault() throws Exception {
        assertWorkerThread(extractThreads(filtered7z(), null, FILTERED_DATA));
    }

    @Test
    public void sevenZipFilteredSingleThreaded() throws Exception {
        assertOnlyCallingThread(extractThreads(filtered7z(), Integer.valueOf(1), FILTERED_DATA));
    }

    /**
     * Formats without a thread count (no ISetProperties: arj) accept and ignore it.
     */
    @Test
    public void formatWithoutThreadCount() throws Exception {
        byte[] arj = Files.readAllBytes(Paths.get("testdata/simple/arj/simple5.dat.2.arj"));
        byte[] expected = Files.readAllBytes(Paths.get("testdata/simple/simple5.dat"));
        assertOnlyCallingThread(extractThreads(arj, Integer.valueOf(1), expected));
    }

    @Test
    public void rejectsThreadCountBelowMinusOne() throws Exception {
        IInArchive inArchive = open(sevenZip());
        try {
            inArchive.setThreadCount(-2);
            fail("IllegalArgumentException expected");
        } catch (IllegalArgumentException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("-2"));
        } finally {
            inArchive.close();
        }
    }

    @Test
    public void closedArchive() throws Exception {
        IInArchive inArchive = open(sevenZip());
        inArchive.close();
        try {
            inArchive.setThreadCount(1);
            fail("SevenZipException expected");
        } catch (SevenZipException e) {
            assertEquals("InArchive closed", e.getMessage());
        }
    }

    /**
     * Update through the connected out-archive: adds one item with new data, returns the new archive.
     */
    private static byte[] addItem(IOutUpdateArchive7z outArchive, int count, byte[] newData)
            throws SevenZipException {
        return addItem(outArchive, count, newData, Collections.synchronizedSet(new HashSet<Thread>()));
    }

    /**
     * @param readThreads
     *            receives the threads that read the new data
     */
    private static byte[] addItem(IOutUpdateArchive7z outArchive, final int count, final byte[] newData,
            final Set<Thread> readThreads) throws SevenZipException {
        ByteArrayStream outStream = new ByteArrayStream(Integer.MAX_VALUE);
        outArchive.updateItems(outStream, count + 1, new IOutCreateCallback<IOutItem7z>() {
            public void setOperationResult(boolean operationResultOk) {
            }

            public void setTotal(long total) {
            }

            public void setCompleted(long complete) {
            }

            public IOutItem7z getItemInformation(int index, OutItemFactory<IOutItem7z> outItemFactory)
                    throws SevenZipException {
                if (index < count) {
                    return outItemFactory.createOutItem(index);
                }
                IOutItem7z item = outItemFactory.createOutItem();
                item.setPropertyPath("new" + index + ".txt");
                item.setDataSize(Long.valueOf(newData.length));
                return item;
            }

            public ISequentialInStream getStream(int index) {
                if (index != count) {
                    return null;
                }
                final ByteArrayStream stream = new ByteArrayStream(newData, true);
                return new ISequentialInStream() {
                    public int read(byte[] data) throws SevenZipException {
                        readThreads.add(Thread.currentThread());
                        return stream.read(data);
                    }

                    public void close() {
                    }
                };
            }
        });
        return Arrays.copyOf(outStream.getBytes(), (int) outStream.getSize());
    }

    private static String method(byte[] archive, int index) throws SevenZipException {
        IInArchive inArchive = open(archive);
        try {
            return inArchive.getStringProperty(index, PropID.METHOD);
        } finally {
            inArchive.close();
        }
    }

    /**
     * An extraction with a thread count between two updates doesn't wipe the compression level of the connected
     * out-archive (7-Zip resets the whole property set when the in-archive sends its thread count).
     */
    @Test
    public void extractionKeepsLevelOfConnectedOutArchive() throws Exception {
        byte[] newData = data(100000, 2);
        RecordingInStream inStream = new RecordingInStream(sevenZip());
        IInArchive inArchive = SevenZip.openInArchive(null, inStream);
        try {
            IOutUpdateArchive7z outArchive = inArchive.getConnectedOutArchive7z();
            outArchive.setLevel(0);
            inArchive.setThreadCount(1);
            assertEquals("Copy", method(addItem(outArchive, 1, newData), 1));
            assertOnlyCallingThread(extractThreads(inArchive, inStream, DATA));
            assertEquals("Copy", method(addItem(outArchive, 1, newData), 1));
        } finally {
            inArchive.close();
        }
    }

    /**
     * Without a thread count of its own, an update through the connected out-archive uses the one set for extraction:
     * with 1, 7-Zip's LZMA2 encoder reads the new data on the calling thread only.
     */
    @Test
    public void updateUsesExtractionThreadCount() throws Exception {
        assumeMultipleProcessors();
        IInArchive inArchive = open(sevenZip());
        try {
            inArchive.setThreadCount(1);
            IOutUpdateArchive7z outArchive = inArchive.getConnectedOutArchive7z();
            outArchive.setLevel(1);
            Set<Thread> readThreads = Collections.synchronizedSet(new HashSet<Thread>());
            addItem(outArchive, 1, DATA, readThreads);
            assertOnlyCallingThread(new HashSet<Thread>(readThreads));
        } finally {
            inArchive.close();
        }
    }

    /**
     * Reference for {@link #updateUsesExtractionThreadCount()}: with two threads the encoder reads on its own threads.
     */
    @Test
    public void updateWithTwoThreadsReadsOnWorkerThread() throws Exception {
        assumeMultipleProcessors();
        IInArchive inArchive = open(sevenZip());
        try {
            inArchive.setThreadCount(2);
            IOutUpdateArchive7z outArchive = inArchive.getConnectedOutArchive7z();
            outArchive.setLevel(1);
            Set<Thread> readThreads = Collections.synchronizedSet(new HashSet<Thread>());
            addItem(outArchive, 1, DATA, readThreads);
            assertWorkerThread(new HashSet<Thread>(readThreads));
        } finally {
            inArchive.close();
        }
    }

    /**
     * An update with its own thread count doesn't change the thread count of the following extractions.
     */
    @Test
    public void updateKeepsExtractionThreadCount() throws Exception {
        assumeMultipleProcessors();
        byte[] newData = data(100000, 3);
        RecordingInStream inStream = new RecordingInStream(sevenZip());
        IInArchive inArchive = SevenZip.openInArchive(null, inStream);
        try {
            inArchive.setThreadCount(1);
            assertOnlyCallingThread(extractThreads(inArchive, inStream, DATA));
            IOutUpdateArchive7z outArchive = inArchive.getConnectedOutArchive7z();
            outArchive.setThreadCount(2);
            addItem(outArchive, 1, newData);
            assertOnlyCallingThread(extractThreads(inArchive, inStream, DATA));
        } finally {
            inArchive.close();
        }
    }
}
