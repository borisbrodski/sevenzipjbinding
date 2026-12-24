package net.sf.sevenzipjbinding.junit.misc;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;

import org.junit.Test;

import net.sf.sevenzipjbinding.ArchiveFormat;
import net.sf.sevenzipjbinding.ExtractAskMode;
import net.sf.sevenzipjbinding.ExtractOperationResult;
import net.sf.sevenzipjbinding.IArchiveExtractCallback;
import net.sf.sevenzipjbinding.IArchiveOpenCallback;
import net.sf.sevenzipjbinding.ICryptoGetTextPassword;
import net.sf.sevenzipjbinding.IInArchive;
import net.sf.sevenzipjbinding.IOutCreateArchive;
import net.sf.sevenzipjbinding.IOutCreateCallback;
import net.sf.sevenzipjbinding.IOutItemAllFormats;
import net.sf.sevenzipjbinding.IOutUpdateArchive;
import net.sf.sevenzipjbinding.ISequentialInStream;
import net.sf.sevenzipjbinding.ISequentialOutStream;
import net.sf.sevenzipjbinding.SevenZip;
import net.sf.sevenzipjbinding.SevenZipException;
import net.sf.sevenzipjbinding.impl.OutItemFactory;
import net.sf.sevenzipjbinding.junit.JUnitNativeTestBase;
import net.sf.sevenzipjbinding.junit.VoidContext;
import net.sf.sevenzipjbinding.util.ByteArrayStream;

/**
 * The native code must release the callbacks (and the streams they return) once the operation has ended: no JNI
 * global reference may keep them alive. Reported on the SourceForge forum ("After extraction CallBack stay in roots
 * like JNI Global", 2020, 16.02-2.01): a heap dump showed the extract callback and its output stream as JNI Global
 * roots after <code>close()</code>.
 * <p>
 * Each test runs an operation with callbacks that hold 1 MB of ballast, drops all Java references and expects the
 * garbage collector to clear the {@link WeakReference}s.
 *
 * @author Boris Brodski
 * @since 26.06-2.5
 */
public class CallbacksReleasedTest extends JUnitNativeTestBase<VoidContext> {
    private static final int ITEMS = 3;
    private static final int ITEM_SIZE = 1000;
    private static final int GC_ATTEMPTS = 20;

    private static class Ballast {
        @SuppressWarnings("unused")
        private final byte[] ballast = new byte[1024 * 1024];
    }

    private static class OutStream extends Ballast implements ISequentialOutStream {
        public int write(byte[] data) {
            return data.length;
        }
    }

    private static class ExtractCallback extends Ballast
            implements IArchiveExtractCallback, IArchiveOpenCallback, ICryptoGetTextPassword {
        private final List<WeakReference<Object>> references;

        ExtractCallback(List<WeakReference<Object>> references) {
            this.references = references;
            references.add(new WeakReference<Object>(this));
        }

        public ISequentialOutStream getStream(int index, ExtractAskMode extractAskMode) {
            OutStream outStream = new OutStream();
            references.add(new WeakReference<Object>(outStream));
            return outStream;
        }

        public void prepareOperation(ExtractAskMode extractAskMode) {
        }

        public void setOperationResult(ExtractOperationResult extractOperationResult) throws SevenZipException {
            assertEquals(ExtractOperationResult.OK, extractOperationResult);
        }

        public void setTotal(long total) {
        }

        public void setCompleted(long complete) {
        }

        public void setTotal(Long files, Long bytes) {
        }

        public void setCompleted(Long files, Long bytes) {
        }

        public String cryptoGetTextPassword() {
            return "";
        }
    }

    private static class CreateCallback extends Ballast implements IOutCreateCallback<IOutItemAllFormats> {
        private final List<WeakReference<Object>> references;
        private final boolean update;

        CreateCallback(List<WeakReference<Object>> references, boolean update) {
            this.references = references;
            this.update = update;
            if (references != null) {
                references.add(new WeakReference<Object>(this));
            }
        }

        public void setOperationResult(boolean operationResultOk) {
        }

        public void setTotal(long total) {
        }

        public void setCompleted(long complete) {
        }

        public IOutItemAllFormats getItemInformation(int index, OutItemFactory<IOutItemAllFormats> outItemFactory)
                throws SevenZipException {
            if (update && index < ITEMS) {
                IOutItemAllFormats item = outItemFactory.createOutItemAndCloneProperties(index);
                item.setUpdateIsNewData(true);
                item.setDataSize(Long.valueOf(ITEM_SIZE));
                return item;
            }
            IOutItemAllFormats item = outItemFactory.createOutItem();
            item.setDataSize(Long.valueOf(ITEM_SIZE));
            item.setPropertyPath("item-" + index);
            return item;
        }

        public ISequentialInStream getStream(int index) {
            ByteArrayStream stream = new ByteArrayStream(new byte[ITEM_SIZE], false);
            if (references != null) {
                references.add(new WeakReference<Object>(stream));
            }
            return stream;
        }
    }

    private static byte[] createArchive(List<WeakReference<Object>> references) throws Exception {
        ByteArrayStream archive = new ByteArrayStream(Integer.MAX_VALUE);
        IOutCreateArchive<IOutItemAllFormats> outArchive = SevenZip.openOutArchive(ArchiveFormat.SEVEN_ZIP);
        try {
            outArchive.createArchive(archive, ITEMS, new CreateCallback(references, false));
        } finally {
            outArchive.close();
        }
        return archive.getBytes();
    }

    private static OutStream newOutStream(List<WeakReference<Object>> references) {
        OutStream outStream = new OutStream();
        references.add(new WeakReference<Object>(outStream));
        return outStream;
    }

    private static void assertAllCollected(List<WeakReference<Object>> references) throws InterruptedException {
        for (int attempt = 0; attempt < GC_ATTEMPTS; attempt++) {
            // Not System.gc(): on Android it only notes the request and collects after the next finalization.
            Runtime.getRuntime().gc();
            boolean allCollected = true;
            for (WeakReference<Object> reference : references) {
                allCollected &= reference.get() == null;
            }
            if (allCollected) {
                return;
            }
            Thread.sleep(50);
        }
        List<String> alive = new ArrayList<String>();
        for (WeakReference<Object> reference : references) {
            Object object = reference.get();
            if (object != null) {
                alive.add(object.getClass().getSimpleName());
            }
        }
        fail("still reachable after the operation ended: " + alive);
    }

    @Test
    public void extractCallbackIsReleased() throws Exception {
        List<WeakReference<Object>> references = new ArrayList<WeakReference<Object>>();
        IInArchive inArchive = SevenZip.openInArchive(null, new ByteArrayStream(createArchive(null), false));
        try {
            inArchive.extract(null, false, new ExtractCallback(references));
        } finally {
            inArchive.close();
        }
        assertEquals(1 + ITEMS, references.size());
        assertAllCollected(references);
    }

    @Test
    public void extractSlowStreamIsReleased() throws Exception {
        List<WeakReference<Object>> references = new ArrayList<WeakReference<Object>>();
        extractSlow(references);
        assertAllCollected(references);
    }

    /**
     * The operation runs in a method of its own: its stack frame has to be gone before the check. Android's
     * interpreter keeps an object that was passed as an argument reachable until the calling method overwrites the
     * register or returns.
     */
    private static void extractSlow(List<WeakReference<Object>> references) throws Exception {
        IInArchive inArchive = SevenZip.openInArchive(null, new ByteArrayStream(createArchive(null), false));
        try {
            assertEquals(ExtractOperationResult.OK,
                    inArchive.getSimpleInterface().getArchiveItem(0).extractSlow(newOutStream(references)));
        } finally {
            inArchive.close();
        }
    }

    @Test
    public void openCallbackIsReleased() throws Exception {
        List<WeakReference<Object>> references = new ArrayList<WeakReference<Object>>();
        open(references);
        assertAllCollected(references);
    }

    /** In a method of its own, see {@link #extractSlow(List)}. */
    private static void open(List<WeakReference<Object>> references) throws Exception {
        IInArchive inArchive = SevenZip.openInArchive(null, new ByteArrayStream(createArchive(null), false),
                new ExtractCallback(references));
        try {
            assertEquals(ITEMS, inArchive.getNumberOfItems());
        } finally {
            inArchive.close();
        }
    }

    @Test
    public void createCallbackIsReleased() throws Exception {
        List<WeakReference<Object>> references = new ArrayList<WeakReference<Object>>();
        createArchive(references);
        assertEquals(1 + ITEMS, references.size());
        assertAllCollected(references);
    }

    @Test
    public void updateCallbackIsReleased() throws Exception {
        List<WeakReference<Object>> references = new ArrayList<WeakReference<Object>>();
        update(references);
        assertAllCollected(references);
    }

    /** In a method of its own, see {@link #extractSlow(List)}. */
    private static void update(List<WeakReference<Object>> references) throws Exception {
        IInArchive inArchive = SevenZip.openInArchive(null, new ByteArrayStream(createArchive(null), false));
        try {
            IOutUpdateArchive<IOutItemAllFormats> outArchive = inArchive.getConnectedOutArchive();
            outArchive.updateItems(new ByteArrayStream(Integer.MAX_VALUE), ITEMS + 1,
                    new CreateCallback(references, true));
        } finally {
            inArchive.close();
        }
    }
}
