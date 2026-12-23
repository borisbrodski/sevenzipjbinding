package net.sf.sevenzipjbinding.junit.misc;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.Test;

import net.sf.sevenzipjbinding.ExtractOperationResult;
import net.sf.sevenzipjbinding.IInArchive;
import net.sf.sevenzipjbinding.IInStream;
import net.sf.sevenzipjbinding.IOutCreateArchive7z;
import net.sf.sevenzipjbinding.IOutCreateCallback;
import net.sf.sevenzipjbinding.IOutItem7z;
import net.sf.sevenzipjbinding.ISequentialInStream;
import net.sf.sevenzipjbinding.SevenZip;
import net.sf.sevenzipjbinding.SevenZipException;
import net.sf.sevenzipjbinding.impl.OutItemFactory;
import net.sf.sevenzipjbinding.junit.JUnitNativeTestBase;
import net.sf.sevenzipjbinding.junit.VoidContext;
import net.sf.sevenzipjbinding.util.ByteArrayStream;

/**
 * Issue #104: 7-Zip-JBinding passes the same <code>byte[]</code> to {@link ISequentialInStream#read(byte[])} for every
 * chunk of the same size instead of a new array per call, for the archive stream (extraction) and for the item
 * streams (compression). Concurrent reads of one stream (two <code>extract()</code> calls on one archive) never get
 * the same array at the same time.
 * <p>
 * Note: concurrent <code>extract()</code> calls on one archive don't extract correctly (CRC errors, also before
 * 26.06-2.5): they share the position of the archive stream, which 7-Zip's <code>CLockedInStream</code> caches. The
 * concurrency test checks only the arrays.
 *
 * @author Boris Brodski
 * @since 26.06-2.5
 */
public class InStreamBufferReuseTest extends JUnitNativeTestBase<VoidContext> {
    private static final int DATA_SIZE = 4 * 1024 * 1024 + 12345; // Not a multiple of any chunk size
    private static final byte[] DATA = data(DATA_SIZE, 1);
    private static final byte[] DATA2 = data(DATA_SIZE, 2);

    private static byte[] data(int size, int seed) {
        Random random = new Random(seed);
        byte[] data = new byte[size];
        random.nextBytes(data); // Incompressible: the archive holds the data as it is, read in many chunks
        return data;
    }

    /**
     * Records the arrays passed to <code>read()</code>, per array length. Optionally checks that no array is used by
     * two reads at the same time.
     */
    private static class ReadRecorder {
        final Map<Integer, Map<byte[], Boolean>> arraysByLength = new HashMap<Integer, Map<byte[], Boolean>>();
        final Map<Integer, Integer> callsByLength = new HashMap<Integer, Integer>();
        final Map<byte[], Thread> inUse = new IdentityHashMap<byte[], Thread>();
        final AtomicReference<String> sharedArray = new AtomicReference<String>();
        int maxConcurrentReads;

        synchronized void record(byte[] buffer) {
            Integer length = Integer.valueOf(buffer.length);
            Map<byte[], Boolean> arrays = arraysByLength.get(length);
            if (arrays == null) {
                arrays = new IdentityHashMap<byte[], Boolean>();
                arraysByLength.put(length, arrays);
            }
            arrays.put(buffer, Boolean.TRUE);
            Integer calls = callsByLength.get(length);
            callsByLength.put(length, Integer.valueOf(calls == null ? 1 : calls.intValue() + 1));
        }

        void enter(byte[] buffer) {
            synchronized (this) {
                Thread other = inUse.put(buffer, Thread.currentThread());
                maxConcurrentReads = Math.max(maxConcurrentReads, inUse.size() + (other == null ? 0 : 1));
                if (other != null) {
                    sharedArray.compareAndSet(null, "the same array is used by " + other.getName() + " and "
                            + Thread.currentThread().getName());
                }
            }
        }

        synchronized void leave(byte[] buffer) {
            inUse.remove(buffer);
        }

        /** The array length with the most calls: the chunk size of the coder */
        synchronized int chunkLength() {
            int best = -1;
            for (Map.Entry<Integer, Integer> entry : callsByLength.entrySet()) {
                if (best == -1 || entry.getValue().intValue() > callsByLength.get(Integer.valueOf(best)).intValue()) {
                    best = entry.getKey().intValue();
                }
            }
            return best;
        }

        synchronized void assertReused() {
            int chunkLength = chunkLength();
            int calls = callsByLength.get(Integer.valueOf(chunkLength)).intValue();
            int arrays = arraysByLength.get(Integer.valueOf(chunkLength)).size();
            assertTrue("only " + calls + " reads of " + chunkLength + " bytes", calls >= 10);
            assertEquals(calls + " reads of " + chunkLength + " bytes: arrays", 1, arrays);
        }
    }

    /**
     * Archive stream over a byte array with a position per thread (one extraction doesn't move the position of the
     * other directly).
     */
    private static class ArchiveStream implements IInStream {
        final byte[] archive;
        final ReadRecorder recorder;
        final boolean slow;
        final ThreadLocal<long[]> position = new ThreadLocal<long[]>() {
            @Override
            protected long[] initialValue() {
                return new long[1];
            }
        };

        ArchiveStream(byte[] archive, ReadRecorder recorder, boolean slow) {
            this.archive = archive;
            this.recorder = recorder;
            this.slow = slow;
        }

        public long seek(long offset, int seekOrigin) {
            long[] pos = position.get();
            switch (seekOrigin) {
            case SEEK_SET:
                pos[0] = offset;
                break;
            case SEEK_CUR:
                pos[0] += offset;
                break;
            case SEEK_END:
                pos[0] = archive.length + offset;
                break;
            default:
                throw new IllegalArgumentException("seek origin " + seekOrigin);
            }
            return pos[0];
        }

        public int read(byte[] reusedBuffer) throws SevenZipException {
            recorder.record(reusedBuffer);
            recorder.enter(reusedBuffer);
            try {
                long[] pos = position.get();
                int count = (int) Math.max(0, Math.min(reusedBuffer.length, archive.length - pos[0]));
                System.arraycopy(archive, (int) pos[0], reusedBuffer, 0, count);
                pos[0] += count;
                if (slow) {
                    Thread.yield(); // Widen the window in which another read could get the same array
                    Thread.sleep(1);
                }
                return count;
            } catch (InterruptedException e) {
                throw new SevenZipException(e);
            } finally {
                recorder.leave(reusedBuffer);
            }
        }

        public void close() {
        }
    }

    /** Item stream for the compression, recording the arrays */
    private static class ItemStream implements ISequentialInStream {
        final ByteArrayStream stream;
        final ReadRecorder recorder;

        ItemStream(byte[] data, ReadRecorder recorder) {
            this.stream = new ByteArrayStream(data, false);
            this.recorder = recorder;
        }

        public int read(byte[] reusedBuffer) throws SevenZipException {
            recorder.record(reusedBuffer);
            return stream.read(reusedBuffer);
        }

        public void close() {
        }
    }

    private static byte[] create(final byte[][] items, final ReadRecorder recorder) throws Exception {
        ByteArrayStream outStream = new ByteArrayStream(Integer.MAX_VALUE);
        IOutCreateArchive7z outArchive = SevenZip.openOutArchive7z();
        try {
            outArchive.setLevel(0); // Copy: the archive stream is read in chunks of the item data
            outArchive.setThreadCount(1);
            outArchive.createArchive(outStream, items.length, new IOutCreateCallback<IOutItem7z>() {
                public IOutItem7z getItemInformation(int index, OutItemFactory<IOutItem7z> outItemFactory) {
                    IOutItem7z item = outItemFactory.createOutItem();
                    item.setPropertyPath("item" + index + ".bin");
                    item.setDataSize(Long.valueOf(items[index].length));
                    return item;
                }

                public ISequentialInStream getStream(int index) {
                    return recorder == null ? new ByteArrayStream(items[index], false)
                            : new ItemStream(items[index], recorder);
                }

                public void setOperationResult(boolean operationResultOk) {
                    assertTrue(operationResultOk);
                }

                public void setTotal(long total) {
                }

                public void setCompleted(long complete) {
                }
            });
        } finally {
            outArchive.close();
        }
        return outStream.getBytes();
    }

    private static byte[] extract(IInArchive inArchive, int index) throws SevenZipException {
        ByteArrayStream out = new ByteArrayStream(Integer.MAX_VALUE);
        assertEquals(ExtractOperationResult.OK, inArchive.extractSlow(index, out));
        return out.getBytes();
    }

    @Test
    public void archiveStreamReusesItsBuffer() throws Exception {
        byte[] archive = create(new byte[][] { DATA }, null);
        ReadRecorder recorder = new ReadRecorder();
        IInArchive inArchive = closeLater(SevenZip.openInArchive(null, new ArchiveStream(archive, recorder, false)));
        assertArrayEquals(DATA, extract(inArchive, 0));
        recorder.assertReused();
    }

    @Test
    public void itemStreamReusesItsBuffer() throws Exception {
        ReadRecorder recorder = new ReadRecorder();
        byte[] archive = create(new byte[][] { DATA }, recorder);
        recorder.assertReused();
        IInArchive inArchive = closeLater(SevenZip.openInArchive(null, new ByteArrayStream(archive, false)));
        assertArrayEquals(DATA, extract(inArchive, 0));
    }

    @Test
    public void concurrentReadsNeverShareABuffer() throws Exception {
        final byte[][] items = new byte[][] { DATA, DATA2 };
        byte[] archive = create(items, null);
        final ReadRecorder recorder = new ReadRecorder();
        final IInArchive inArchive = closeLater(
                SevenZip.openInArchive(null, new ArchiveStream(archive, recorder, true)));
        final CyclicBarrier barrier = new CyclicBarrier(items.length);
        final List<Throwable> failures = Collections.synchronizedList(new ArrayList<Throwable>());
        List<Thread> threads = new ArrayList<Thread>();
        for (int i = 0; i < items.length; i++) {
            final int index = i;
            Thread thread = new Thread("extract-item-" + index) {
                @Override
                public void run() {
                    try {
                        barrier.await();
                        // The result doesn't matter (see the class comment): the reads must overlap without crashing
                        inArchive.extractSlow(index, new ByteArrayStream(Integer.MAX_VALUE));
                    } catch (Throwable e) {
                        failures.add(e);
                    }
                }
            };
            threads.add(thread);
            thread.start();
        }
        for (Thread thread : threads) {
            thread.join();
        }
        assertNull(recorder.sharedArray.get());
        assertEquals("failures: " + failures, 0, failures.size());
        assertTrue("the reads didn't overlap: the test proves nothing", recorder.maxConcurrentReads >= 2);
    }
}
