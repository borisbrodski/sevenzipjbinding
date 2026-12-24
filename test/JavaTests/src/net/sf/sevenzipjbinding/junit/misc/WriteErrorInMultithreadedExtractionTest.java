package net.sf.sevenzipjbinding.junit.misc;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.junit.Assume.assumeTrue;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.Arrays;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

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
import net.sf.sevenzipjbinding.ISequentialInStream;
import net.sf.sevenzipjbinding.ISequentialOutStream;
import net.sf.sevenzipjbinding.SevenZip;
import net.sf.sevenzipjbinding.SevenZipException;
import net.sf.sevenzipjbinding.impl.OutItemFactory;
import net.sf.sevenzipjbinding.junit.JUnitNativeTestBase;
import net.sf.sevenzipjbinding.junit.VoidContext;
import net.sf.sevenzipjbinding.util.ByteArrayStream;

/**
 * A write that fails while 7-Zip decodes a multi-block LZMA2 stream on several threads ends the extraction with an
 * exception. It used to end the JVM in some of the runs: 7-Zip's multi-thread decoder (C/MtDec.c, also used for xz)
 * let a thread decode its block without preparing the output buffer first, if the failure of another thread arrived
 * after the thread had read the last piece of the block. On the first block of a thread the buffer pointer was
 * still NULL (SIGSEGV in memcpy), later it was the buffer of the thread's previous block.
 * <p>
 * The test brings two threads close to this state:
 * <ul>
 * <li>The calling thread decodes the first block and writes it: the write waits.
 * <li>The second thread reads the second block in four pieces and reports the progress after each. Its last
 * progress call is the last time it looks for a failure before it decodes. That call tells the write to fail.
 * <li>The second thread returns to 7-Zip, copies the rest of its last piece for the third thread and decodes. The
 * failure has to arrive during that copy, a matter of microseconds: the write fails 0 to 78 microseconds after it
 * was told to.
 * </ul>
 * The last step can't be steered from Java, so the extraction is repeated. Without the fix the JVM ended in every
 * run on x86_64 (HotSpot), mostly between the 240th and the 250th extraction, when the callbacks were compiled, and
 * always before the 450th of the 1000. Found by {@link ArchiveItemInputStreamTest#closeStopsTheExtraction()}, about
 * every tenth run.
 *
 * @author Boris Brodski
 * @since 26.06-2.5
 */
public class WriteErrorInMultithreadedExtractionTest extends JUnitNativeTestBase<VoidContext> {
    private static final int MB = 1024 * 1024;
    private static final int REPEAT = 1000;
    private static final long TIMEOUT = 20; // Seconds
    private static final int SWEEP = 40;
    private static final long SWEEP_STEP_NANOS = 2000;
    private static final String MARKER = "write-error-in-multithreaded-extraction";

    /** Pieces a thread of 7-Zip reads for one of the blocks below (the first block takes one more) */
    private static final int READS_PER_BLOCK = 4;

    /** 8 MB that don't compress: LZMA2 blocks of 1 MB (several compression threads, level 1), stored. */
    private static final byte[] DATA = new byte[8 * MB];
    static {
        new Random(108).nextBytes(DATA);
    }

    private static byte[] create() throws Exception {
        ByteArrayStream outStream = new ByteArrayStream(Integer.MAX_VALUE);
        IOutCreateArchive<IOutItemAllFormats> outArchive = SevenZip.openOutArchive(ArchiveFormat.SEVEN_ZIP);
        try {
            ((IOutFeatureSetMultithreading) outArchive).setThreadCount(2);
            ((IOutFeatureSetLevel) outArchive).setLevel(1);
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
                    item.setPropertyPath("data.bin");
                    item.setDataSize(Long.valueOf(DATA.length));
                    return item;
                }

                public ISequentialInStream getStream(int index) {
                    return new ByteArrayStream(DATA, false);
                }
            });
        } finally {
            outArchive.close();
        }
        return Arrays.copyOf(outStream.getBytes(), (int) outStream.getSize());
    }

    /**
     * One extraction: the archive stream, the callback and the stream of the item. The calling thread is a Java
     * thread; the threads of 7-Zip get a new {@link Thread} with every callback, so they are told apart from the
     * calling thread only.
     */
    private static final class Extraction implements IInStream, IArchiveExtractCallback, ISequentialOutStream {
        private final Thread callingThread = Thread.currentThread();
        private final ByteArrayStream archive;
        private final boolean failing;
        private final ByteArrayStream extracted = new ByteArrayStream(Integer.MAX_VALUE);

        private final CountDownLatch writing = new CountDownLatch(1);
        private final long failDelayNanos;
        private volatile boolean fail;
        private final AtomicInteger readsOf7ZipThreads = new AtomicInteger();
        private volatile boolean extracting;
        private volatile boolean held;
        private volatile String problem;
        ExtractOperationResult result;

        Extraction(byte[] archive, boolean failing, long failDelayNanos) {
            this.archive = new ByteArrayStream(archive, false);
            this.failing = failing;
            this.failDelayNanos = failDelayNanos;
        }

        /** The archive is open (opening reads it too), the extraction begins */
        void extract(IInArchive inArchive) throws SevenZipException {
            extracting = true;
            inArchive.extract(new int[] { 0 }, false, this);
        }

        private void await(CountDownLatch latch, String what) {
            try {
                if (!latch.await(TIMEOUT, TimeUnit.SECONDS)) {
                    problem = "Timeout waiting for " + what;
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                problem = "Interrupted waiting for " + what;
            }
        }

        public int read(byte[] data) throws SevenZipException {
            int read = archive.read(data);
            if (failing && extracting && Thread.currentThread() != callingThread) {
                // The second thread of 7-Zip reads the second block: not before the first block is being written
                await(writing, "the first write");
                readsOf7ZipThreads.incrementAndGet();
            }
            return read;
        }

        public long seek(long offset, int seekOrigin) throws SevenZipException {
            return archive.seek(offset, seekOrigin);
        }

        public void close() {
        }

        public void setCompleted(long complete) {
            if (failing && Thread.currentThread() != callingThread && !held
                    && readsOf7ZipThreads.get() == READS_PER_BLOCK) {
                // The second block is read
                held = true;
                fail = true;
            }
        }

        public int write(byte[] data) throws SevenZipException {
            if (!failing) {
                return extracted.write(data);
            }
            writing.countDown();
            long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(TIMEOUT);
            while (!fail) {
                // Busy: no time to wake up
                if (System.nanoTime() > end) {
                    problem = "Timeout waiting for the last progress call of the thread reading the second block";
                    break;
                }
            }
            end = System.nanoTime() + failDelayNanos;
            while (System.nanoTime() < end) {
                // Busy: the other thread is on its way back from the progress call
            }
            throw new SevenZipException(MARKER);
        }

        public ISequentialOutStream getStream(int index, ExtractAskMode extractAskMode) {
            return extractAskMode == ExtractAskMode.EXTRACT ? this : null;
        }

        public void prepareOperation(ExtractAskMode extractAskMode) {
        }

        public void setOperationResult(ExtractOperationResult extractOperationResult) {
            result = extractOperationResult;
        }

        public void setTotal(long total) {
        }
    }

    private static String trace(SevenZipException exception) {
        StringWriter stringWriter = new StringWriter();
        exception.printStackTraceExtended(new PrintWriter(stringWriter));
        return stringWriter.toString();
    }

    @Test
    public void writeFailsWhileAnotherThreadIsAboutToDecode() throws Exception {
        assumeTrue("7-Zip decodes on several threads with at least two processors",
                Runtime.getRuntime().availableProcessors() >= 2);
        byte[] archive = create();
        for (int i = 0; i < REPEAT; i++) {
            Extraction extraction = new Extraction(archive, true, (i % SWEEP) * SWEEP_STEP_NANOS);
            IInArchive inArchive = SevenZip.openInArchive(null, extraction);
            try {
                try {
                    extraction.extract(inArchive);
                    fail("run " + i + ": no exception");
                } catch (SevenZipException expected) {
                    String trace = trace(expected);
                    assertTrue("run " + i + ": " + trace, trace.contains(MARKER));
                }
                // The threads met as described: otherwise the test tests nothing (7-Zip reads in another way?)
                assertEquals("run " + i, null, extraction.problem);
                assertTrue("run " + i + ": no progress call after the second block was read", extraction.held);
            } finally {
                inArchive.close();
            }
        }
    }

    @Test
    public void archiveWorksAfterAFailedWrite() throws Exception {
        byte[] archive = create();
        Extraction extraction = new Extraction(archive, true, 0);
        IInArchive inArchive = SevenZip.openInArchive(null, extraction);
        try {
            if (Runtime.getRuntime().availableProcessors() >= 2) {
                try {
                    extraction.extract(inArchive);
                    fail("no exception");
                } catch (SevenZipException expected) {
                    assertTrue(trace(expected), trace(expected).contains(MARKER));
                }
            }
            extraction = new Extraction(archive, false, 0);
            extraction.extract(inArchive);
            assertEquals(ExtractOperationResult.OK, extraction.result);
            assertArrayEquals(DATA,
                    Arrays.copyOf(extraction.extracted.getBytes(), (int) extraction.extracted.getSize()));
        } finally {
            inArchive.close();
        }
    }
}
