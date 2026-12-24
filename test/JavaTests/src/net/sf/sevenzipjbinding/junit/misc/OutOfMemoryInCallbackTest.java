package net.sf.sevenzipjbinding.junit.misc;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.Closeable;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Random;

import org.junit.Assume;
import org.junit.Test;

import net.sf.sevenzipjbinding.ArchiveFormat;
import net.sf.sevenzipjbinding.ExtractAskMode;
import net.sf.sevenzipjbinding.ExtractOperationResult;
import net.sf.sevenzipjbinding.IArchiveExtractCallback;
import net.sf.sevenzipjbinding.IArchiveOpenCallback;
import net.sf.sevenzipjbinding.IInArchive;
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
import net.sf.sevenzipjbinding.junit.tools.AndroidTools;
import net.sf.sevenzipjbinding.util.ByteArrayStream;

/**
 * Running out of Java heap inside a callback must end the operation with an {@link OutOfMemoryError} (directly or as
 * a cause of a {@link SevenZipException}, or a {@link SevenZipException} for E_OUTOFMEMORY if only a 7-Zip thread
 * couldn't be attached to the JVM) and must not abort the JVM. Up to 26.06-2.4 the native layer called
 * <code>FATAL()</code> when it had to build the exception for the caller while the heap was still full ("Out of
 * memory during method lookup"), and when a 7-Zip worker thread could not be attached to the JVM ("Can't attach
 * current thread").
 * <p>
 * Each test fills the heap at one callback ({@link Point}) and keeps it full until the native call has returned:
 * {@link Mode#THROW} lets the resulting {@link OutOfMemoryError} propagate out of the callback, {@link Mode#RETURN}
 * returns normally so that the native layer itself runs out of memory (e.g. <code>NewByteArray</code> for the next
 * read). Afterwards the binding must still work.
 * <p>
 * Runs in its own ctest bundle with a small heap (<code>JUnit-low-memory</code>, <code>-Xmx100M</code>), but works
 * with any heap size.
 *
 * @author Boris Brodski
 * @since 26.06-2.5
 */
public class OutOfMemoryInCallbackTest extends JUnitNativeTestBase<VoidContext> {
    /**
     * Android 5 and 6 (API level 21 to 23) abort the process when a native thread is attached to the VM while the
     * Java heap is full: <code>art/runtime/thread.cc, Thread::CreatePeer(): No pending exception expected:
     * java.lang.OutOfMemoryError</code>. Android 7 fails the attachment instead, as the desktop JVMs do. The binding
     * can't help it: on these versions the tests keep 7-Zip on the calling thread (one compression thread).
     */
    private static final boolean ATTACHING_WITH_A_FULL_HEAP_ABORTS_THE_VM = AndroidTools.apiLevel() < 24;

    private static final int KB = 1024;

    /** 768 KB: several reads and writes per item. */
    private static final byte[] DATA = data(768 * KB);

    enum Mode {
        /** Fill the heap and throw the {@link OutOfMemoryError} out of the callback. */
        THROW,
        /** Fill the heap and return normally: the native layer runs out of memory next. */
        RETURN
    }

    enum Point {
        OPEN_READ, //
        EXTRACT_READ, EXTRACT_GET_STREAM, EXTRACT_WRITE, EXTRACT_SET_OPERATION_RESULT, EXTRACT_SET_COMPLETED, //
        CREATE_GET_ITEM_INFORMATION, CREATE_GET_STREAM, CREATE_READ, CREATE_WRITE, CREATE_SET_COMPLETED
    }

    // ---- Heap filling ----

    /** Linked list of nodes <code>{next, byte[]}</code> keeping the heap full. */
    private static volatile Object[] hoard;
    private static volatile Object sink;

    /** Allocate until nothing fits any more, from 1 MB blocks down to 8 bytes. The heap stays full. */
    private static void fillHeap() {
        int size = 1024 * KB;
        while (size >= 8) {
            try {
                Object[] node = new Object[2];
                node[1] = new byte[size];
                node[0] = hoard;
                hoard = node;
            } catch (OutOfMemoryError e) {
                size >>= 1;
            }
        }
    }

    private static void releaseHeap() {
        hoard = null;
        sink = null;
    }

    /** Fires once, at the first call of its point. */
    private static class Trigger {
        private final Point point;
        private final Mode mode;
        volatile boolean fired;
        /** Closed by {@link #closeAll()} only after the heap was released: close() needs memory too. */
        private final List<Closeable> toClose = new ArrayList<Closeable>(4);

        Trigger(Point point, Mode mode) {
            this.point = point;
            this.mode = mode;
        }

        <T extends Closeable> T toClose(T closeable) {
            toClose.add(closeable);
            return closeable;
        }

        void closeAll() throws IOException {
            for (Closeable closeable : toClose) {
                closeable.close();
            }
            toClose.clear();
        }

        void at(Point current) {
            if (current != point || fired) {
                return;
            }
            fired = true;
            fillHeap();
            if (mode == Mode.THROW) {
                sink = new byte[1024 * KB]; // OutOfMemoryError
                fail("OutOfMemoryError expected");
            }
        }
    }

    // ---- Streams and callbacks, all allocated before the heap gets filled ----

    private static class TriggerInStream extends ByteArrayStream {
        private final Trigger trigger;
        private final Point point;
        volatile boolean armed = true;

        TriggerInStream(byte[] content, Trigger trigger, Point point) {
            super(content, false);
            this.trigger = trigger;
            this.point = point;
        }

        @Override
        public int read(byte[] data) throws SevenZipException {
            if (armed) {
                trigger.at(point);
            }
            return super.read(data);
        }
    }

    private static class TriggerOutStream extends ByteArrayStream {
        private final Trigger trigger;
        private final Point point;

        TriggerOutStream(Trigger trigger, Point point) {
            super(2 * DATA.length + 64 * KB);
            this.trigger = trigger;
            this.point = point;
        }

        @Override
        public int write(byte[] data) {
            trigger.at(point);
            return super.write(data);
        }
    }

    private static byte[] data(int size) {
        Random random = new Random(size);
        byte[] data = new byte[size];
        for (int i = 0; i < size; i++) {
            data[i] = (byte) ('a' + random.nextInt(16));
        }
        return data;
    }

    private static byte[] create(ArchiveFormat format, final Trigger trigger) throws Exception {
        final TriggerInStream itemStream = new TriggerInStream(DATA, trigger, Point.CREATE_READ);
        TriggerOutStream archive = new TriggerOutStream(trigger, Point.CREATE_WRITE);
        final Date date = new Date();
        IOutCreateArchive<IOutItemAllFormats> outArchive = trigger.toClose(SevenZip.openOutArchive(format));
        if (format == ArchiveFormat.SEVEN_ZIP) {
            ((IOutFeatureSetLevel) outArchive).setLevel(5);
            ((IOutFeatureSetMultithreading) outArchive).setThreadCount(ATTACHING_WITH_A_FULL_HEAP_ABORTS_THE_VM ? 1 : 2);
        }
        outArchive.createArchive(archive, 1, new IOutCreateCallback<IOutItemAllFormats>() {
            public IOutItemAllFormats getItemInformation(int index,
                    OutItemFactory<IOutItemAllFormats> outItemFactory) {
                IOutItemAllFormats item = outItemFactory.createOutItem();
                item.setPropertyPath("data.bin");
                item.setDataSize((long) DATA.length);
                item.setPropertyLastModificationTime(date);
                trigger.at(Point.CREATE_GET_ITEM_INFORMATION);
                return item;
            }

            public ISequentialInStream getStream(int index) {
                trigger.at(Point.CREATE_GET_STREAM);
                return itemStream;
            }

            public void setOperationResult(boolean operationResultOk) {
            }

            public void setTotal(long total) {
            }

            public void setCompleted(long complete) {
                trigger.at(Point.CREATE_SET_COMPLETED);
            }
        });
        return Arrays.copyOf(archive.getBytes(), (int) archive.getSize());
    }

    private static IInArchive open(ArchiveFormat format, byte[] archive, final Trigger trigger)
            throws SevenZipException {
        TriggerInStream inStream = new TriggerInStream(archive, trigger, Point.OPEN_READ);
        return trigger.toClose(SevenZip.openInArchive(format, inStream, new IArchiveOpenCallback() {
            public void setTotal(Long files, Long bytes) {
            }

            public void setCompleted(Long files, Long bytes) {
            }
        }));
    }

    private static byte[] extract(ArchiveFormat format, byte[] archive, final Trigger trigger)
            throws SevenZipException {
        // Reads during opening don't count as EXTRACT_READ
        TriggerInStream inStream = new TriggerInStream(archive, trigger, Point.EXTRACT_READ);
        inStream.armed = false;
        IInArchive inArchive = trigger.toClose(SevenZip.openInArchive(format, inStream));
        assertEquals(1, inArchive.getNumberOfItems());
        inStream.armed = true;
        final TriggerOutStream out = new TriggerOutStream(trigger, Point.EXTRACT_WRITE);
        final ExtractOperationResult[] result = new ExtractOperationResult[1];
        inArchive.extract(new int[] { 0 }, false, new IArchiveExtractCallback() {
            public ISequentialOutStream getStream(int index, ExtractAskMode extractAskMode) {
                trigger.at(Point.EXTRACT_GET_STREAM);
                return out;
            }

            public void prepareOperation(ExtractAskMode extractAskMode) {
            }

            public void setOperationResult(ExtractOperationResult extractOperationResult) {
                result[0] = extractOperationResult;
                trigger.at(Point.EXTRACT_SET_OPERATION_RESULT);
            }

            public void setTotal(long total) {
            }

            public void setCompleted(long complete) {
                trigger.at(Point.EXTRACT_SET_COMPLETED);
            }
        });
        assertEquals(ExtractOperationResult.OK, result[0]);
        return Arrays.copyOf(out.getBytes(), (int) out.getSize());
    }

    /** Without trigger: closes right away. */
    private static byte[] create(ArchiveFormat format) throws Exception {
        Trigger none = new Trigger(null, Mode.RETURN);
        try {
            return create(format, none);
        } finally {
            none.closeAll();
        }
    }

    /** Without trigger: closes right away. */
    private static byte[] extract(ArchiveFormat format, byte[] archive) throws Exception {
        Trigger none = new Trigger(null, Mode.RETURN);
        try {
            return extract(format, archive, none);
        } finally {
            none.closeAll();
        }
    }

    private static byte[] sevenZipArchive;
    private static byte[] zipArchive;

    private static synchronized byte[] archive(ArchiveFormat format) throws Exception {
        if (format == ArchiveFormat.SEVEN_ZIP) {
            if (sevenZipArchive == null) {
                sevenZipArchive = create(format);
            }
            return sevenZipArchive;
        }
        if (zipArchive == null) {
            zipArchive = create(format);
        }
        return zipArchive;
    }

    // ---- Verification ----

    /** E_OUTOFMEMORY reported by the native layer, e.g. a 7-Zip thread that couldn't be attached to the JVM. */
    private static final String NATIVE_OUT_OF_MEMORY = "HRESULT: 0x8007000E (Out of memory)";

    /**
     * An {@link OutOfMemoryError} anywhere in the causes, or a {@link SevenZipException} reporting
     * {@link #NATIVE_OUT_OF_MEMORY}.
     */
    private static boolean containsOutOfMemoryError(Throwable throwable, int depth) {
        if (throwable == null || depth > 10) {
            return false;
        }
        if (throwable instanceof OutOfMemoryError) {
            return true;
        }
        if (throwable instanceof SevenZipException && throwable.getMessage() != null
                && throwable.getMessage().startsWith(NATIVE_OUT_OF_MEMORY)) {
            return true;
        }
        if (throwable instanceof SevenZipException) {
            SevenZipException e = (SevenZipException) throwable;
            if (containsOutOfMemoryError(e.getCauseLastThrown(), depth + 1)
                    || containsOutOfMemoryError(e.getCauseFirstPotentialThrown(), depth + 1)
                    || containsOutOfMemoryError(e.getCauseLastPotentialThrown(), depth + 1)) {
                return true;
            }
        }
        return containsOutOfMemoryError(throwable.getCause(), depth + 1);
    }

    private static String trace(Throwable throwable) {
        StringWriter stringWriter = new StringWriter();
        if (throwable instanceof SevenZipException) {
            ((SevenZipException) throwable).printStackTraceExtended(new PrintWriter(stringWriter));
        } else {
            throwable.printStackTrace(new PrintWriter(stringWriter));
        }
        return stringWriter.toString();
    }

    private interface Operation {
        void run(Trigger trigger) throws Exception;
    }

    /**
     * Runs the operation with the trigger. The heap is released only after the native call returned. THROW: an
     * {@link OutOfMemoryError} must come out. RETURN: the operation may succeed (nothing native allocated any more)
     * or fail with an {@link OutOfMemoryError}. Either way the binding must work afterwards.
     */
    private void check(ArchiveFormat format, Point point, Mode mode, Operation operation) throws Exception {
        byte[] archive = archive(format); // before filling the heap
        Trigger trigger = new Trigger(point, mode);
        Throwable thrown = null;
        try {
            operation.run(trigger);
        } catch (Throwable throwable) {
            thrown = throwable;
        } finally {
            releaseHeap();
            trigger.closeAll();
        }
        assertTrue("Callback point " + point + " was never called", trigger.fired);
        if (thrown != null) {
            assertTrue("OutOfMemoryError expected, got:\n" + trace(thrown), containsOutOfMemoryError(thrown, 0));
        } else {
            assertEquals("OutOfMemoryError expected, but " + point + " succeeded", Mode.RETURN, mode);
        }

        // The binding still works
        assertArrayEquals(DATA, extract(format, archive));
    }

    private void checkOpen(final ArchiveFormat format, Point point, Mode mode) throws Exception {
        final byte[] archive = archive(format);
        check(format, point, mode, new Operation() {
            public void run(Trigger trigger) throws Exception {
                open(format, archive, trigger).getNumberOfItems();
            }
        });
    }

    private void checkExtract(final ArchiveFormat format, Point point, Mode mode) throws Exception {
        final byte[] archive = archive(format);
        check(format, point, mode, new Operation() {
            public void run(Trigger trigger) throws Exception {
                extract(format, archive, trigger);
            }
        });
    }

    private void checkCreate(final ArchiveFormat format, Point point, Mode mode) throws Exception {
        check(format, point, mode, new Operation() {
            public void run(Trigger trigger) throws Exception {
                create(format, trigger);
            }
        });
    }

    // ---- Opening ----

    @Test
    public void openRead7zThrow() throws Exception {
        checkOpen(ArchiveFormat.SEVEN_ZIP, Point.OPEN_READ, Mode.THROW);
    }

    @Test
    public void openRead7zReturn() throws Exception {
        checkOpen(ArchiveFormat.SEVEN_ZIP, Point.OPEN_READ, Mode.RETURN);
    }

    @Test
    public void openReadZipThrow() throws Exception {
        checkOpen(ArchiveFormat.ZIP, Point.OPEN_READ, Mode.THROW);
    }

    // ---- Extraction ----

    @Test
    public void extractRead7zThrow() throws Exception {
        checkExtract(ArchiveFormat.SEVEN_ZIP, Point.EXTRACT_READ, Mode.THROW);
    }

    @Test
    public void extractRead7zReturn() throws Exception {
        checkExtract(ArchiveFormat.SEVEN_ZIP, Point.EXTRACT_READ, Mode.RETURN);
    }

    @Test
    public void extractGetStream7zThrow() throws Exception {
        checkExtract(ArchiveFormat.SEVEN_ZIP, Point.EXTRACT_GET_STREAM, Mode.THROW);
    }

    @Test
    public void extractWrite7zThrow() throws Exception {
        checkExtract(ArchiveFormat.SEVEN_ZIP, Point.EXTRACT_WRITE, Mode.THROW);
    }

    @Test
    public void extractWrite7zReturn() throws Exception {
        checkExtract(ArchiveFormat.SEVEN_ZIP, Point.EXTRACT_WRITE, Mode.RETURN);
    }

    @Test
    public void extractSetOperationResult7zThrow() throws Exception {
        checkExtract(ArchiveFormat.SEVEN_ZIP, Point.EXTRACT_SET_OPERATION_RESULT, Mode.THROW);
    }

    @Test
    public void extractSetCompleted7zThrow() throws Exception {
        checkExtract(ArchiveFormat.SEVEN_ZIP, Point.EXTRACT_SET_COMPLETED, Mode.THROW);
    }

    @Test
    public void extractReadZipThrow() throws Exception {
        checkExtract(ArchiveFormat.ZIP, Point.EXTRACT_READ, Mode.THROW);
    }

    @Test
    public void extractReadZipReturn() throws Exception {
        checkExtract(ArchiveFormat.ZIP, Point.EXTRACT_READ, Mode.RETURN);
    }

    @Test
    public void extractWriteZipThrow() throws Exception {
        checkExtract(ArchiveFormat.ZIP, Point.EXTRACT_WRITE, Mode.THROW);
    }

    // ---- Compression ----

    @Test
    public void createGetItemInformation7zThrow() throws Exception {
        checkCreate(ArchiveFormat.SEVEN_ZIP, Point.CREATE_GET_ITEM_INFORMATION, Mode.THROW);
    }

    @Test
    public void createGetStream7zThrow() throws Exception {
        checkCreate(ArchiveFormat.SEVEN_ZIP, Point.CREATE_GET_STREAM, Mode.THROW);
    }

    @Test
    public void createGetStream7zReturn() throws Exception {
        checkCreate(ArchiveFormat.SEVEN_ZIP, Point.CREATE_GET_STREAM, Mode.RETURN);
    }

    /**
     * The 7z encoder threads call back into Java (reading the item stream) and must be attached to the JVM first,
     * which creates a <code>java.lang.Thread</code>: impossible with a full heap. Happens in about 8 of 10 runs of
     * {@link #createGetStream7zThrow()}, so repeated here.
     */
    @Test
    public void createGetStream7zThrowWorkerThreadNotAttachable() throws Exception {
        Assume.assumeFalse("Android 5 and 6 abort when a thread is attached with a full heap",
                ATTACHING_WITH_A_FULL_HEAP_ABORTS_THE_VM);
        for (int i = 0; i < 5; i++) {
            checkCreate(ArchiveFormat.SEVEN_ZIP, Point.CREATE_GET_STREAM, Mode.THROW);
        }
    }

    @Test
    public void createRead7zThrow() throws Exception {
        checkCreate(ArchiveFormat.SEVEN_ZIP, Point.CREATE_READ, Mode.THROW);
    }

    @Test
    public void createRead7zReturn() throws Exception {
        checkCreate(ArchiveFormat.SEVEN_ZIP, Point.CREATE_READ, Mode.RETURN);
    }

    @Test
    public void createWrite7zThrow() throws Exception {
        checkCreate(ArchiveFormat.SEVEN_ZIP, Point.CREATE_WRITE, Mode.THROW);
    }

    @Test
    public void createWrite7zReturn() throws Exception {
        checkCreate(ArchiveFormat.SEVEN_ZIP, Point.CREATE_WRITE, Mode.RETURN);
    }

    @Test
    public void createSetCompleted7zThrow() throws Exception {
        checkCreate(ArchiveFormat.SEVEN_ZIP, Point.CREATE_SET_COMPLETED, Mode.THROW);
    }

    @Test
    public void createReadZipThrow() throws Exception {
        checkCreate(ArchiveFormat.ZIP, Point.CREATE_READ, Mode.THROW);
    }

    @Test
    public void createWriteZipReturn() throws Exception {
        checkCreate(ArchiveFormat.ZIP, Point.CREATE_WRITE, Mode.RETURN);
    }
}
