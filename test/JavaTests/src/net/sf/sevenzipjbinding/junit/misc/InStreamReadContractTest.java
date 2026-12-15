package net.sf.sevenzipjbinding.junit.misc;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.Arrays;
import java.util.Date;
import java.util.Random;

import org.junit.Test;

import net.sf.sevenzipjbinding.ArchiveFormat;
import net.sf.sevenzipjbinding.ExtractOperationResult;
import net.sf.sevenzipjbinding.IInArchive;
import net.sf.sevenzipjbinding.IInStream;
import net.sf.sevenzipjbinding.IOutCreateArchive;
import net.sf.sevenzipjbinding.IOutCreateCallback;
import net.sf.sevenzipjbinding.IOutFeatureSetLevel;
import net.sf.sevenzipjbinding.IOutFeatureSetMultithreading;
import net.sf.sevenzipjbinding.IOutFeatureSetSolid;
import net.sf.sevenzipjbinding.IOutItemAllFormats;
import net.sf.sevenzipjbinding.ISequentialInStream;
import net.sf.sevenzipjbinding.SevenZip;
import net.sf.sevenzipjbinding.SevenZipException;
import net.sf.sevenzipjbinding.impl.OutItemFactory;
import net.sf.sevenzipjbinding.junit.JUnitNativeTestBase;
import net.sf.sevenzipjbinding.junit.VoidContext;
import net.sf.sevenzipjbinding.util.ByteArrayStream;

/**
 * The native layer must not trust the value returned by {@link ISequentialInStream#read(byte[])} (issue #103). 7-Zip
 * uses it as the number of valid bytes in its own buffer (CRC, match finder, ...). Returning <code>-1</code> at the end
 * of the stream, like {@link java.io.InputStream#read(byte[])} does, crashed the JVM in <code>CrcUpdate</code>. A
 * negative value or a value larger than <code>data.length</code> must end the operation with a
 * {@link SevenZipException} explaining the contract instead. Checked for the streams of the items being compressed
 * ({@link IOutCreateCallback#getStream(int)}) and for the archive stream ({@link IInStream}) during opening and
 * extraction.
 *
 * @author Boris Brodski
 * @since 26.06-2.4
 */
public class InStreamReadContractTest extends JUnitNativeTestBase<VoidContext> {
    private static final int MB = 1024 * 1024;

    /** 3 MB: several reads per item, multi-threaded match finder at level 9. */
    private static final byte[] DATA = data(3 * MB);

    private static final String CONTRACT = "Implementation of 'int ISequentialInStream.read(byte[])' "
            + "should return the number of bytes read (0 to data.length=";

    private static byte[] data(int size) {
        Random random = new Random(size);
        byte[] data = new byte[size];
        for (int i = 0; i < size; i++) {
            data[i] = (byte) ('a' + random.nextInt(16));
        }
        return data;
    }

    /**
     * Delegates to a {@link ByteArrayStream}. Once armed, the read with number <code>badReadIndex</code> (0-based,
     * counted from arming) returns <code>badValue(data.length)</code> instead of the real result.
     */
    private static abstract class BadStream implements IInStream {
        private final ByteArrayStream delegate;
        private boolean armed;
        private int readsSinceArmed;
        private final int badReadIndex;
        int reads;
        int lastBadDataLength = -1;

        BadStream(byte[] content, boolean armed, int badReadIndex) {
            this.delegate = new ByteArrayStream(content, false);
            this.armed = armed;
            this.badReadIndex = badReadIndex;
        }

        void arm() {
            armed = true;
        }

        abstract int badValue(int dataLength, int realResult);

        public int read(byte[] data) throws SevenZipException {
            reads++;
            int result = delegate.read(data);
            if (armed && readsSinceArmed++ == badReadIndex) {
                lastBadDataLength = data.length;
                return badValue(data.length, result);
            }
            return result;
        }

        public long seek(long offset, int seekOrigin) throws SevenZipException {
            return delegate.seek(offset, seekOrigin);
        }

        public void close() {
        }
    }

    /** -1 instead of 0 at the end of the stream, like {@link java.io.InputStream}. */
    private static class MinusOneAtEndOfStream extends BadStream {
        MinusOneAtEndOfStream(byte[] content) {
            super(content, false, 0);
        }

        @Override
        public int read(byte[] data) throws SevenZipException {
            int result = super.read(data);
            return result == 0 && data.length > 0 ? -1 : result;
        }

        @Override
        int badValue(int dataLength, int realResult) {
            throw new IllegalStateException();
        }
    }

    private static class Fixed extends BadStream {
        private final int value;

        Fixed(byte[] content, boolean armed, int badReadIndex, int value) {
            super(content, armed, badReadIndex);
            this.value = value;
        }

        @Override
        int badValue(int dataLength, int realResult) {
            return value;
        }
    }

    /** Returns one more than the array can hold. */
    private static class OneTooMany extends BadStream {
        OneTooMany(byte[] content, boolean armed, int badReadIndex) {
            super(content, armed, badReadIndex);
        }

        @Override
        int badValue(int dataLength, int realResult) {
            return dataLength + 1;
        }
    }

    private static byte[] create(ArchiveFormat format, final ISequentialInStream itemStream) throws Exception {
        IOutCreateArchive<IOutItemAllFormats> outArchive = SevenZip.openOutArchive(format);
        try {
            if (format == ArchiveFormat.SEVEN_ZIP) {
                // The setup of issue #103
                ((IOutFeatureSetLevel) outArchive).setLevel(9);
                ((IOutFeatureSetSolid) outArchive).setSolid(true);
                ((IOutFeatureSetMultithreading) outArchive).setThreadCount(2);
            }
            ByteArrayStream archive = new ByteArrayStream(Integer.MAX_VALUE);
            outArchive.createArchive(archive, 1, new IOutCreateCallback<IOutItemAllFormats>() {
                public IOutItemAllFormats getItemInformation(int index,
                        OutItemFactory<IOutItemAllFormats> outItemFactory) {
                    IOutItemAllFormats item = outItemFactory.createOutItem();
                    item.setPropertyPath("data.bin");
                    item.setDataSize((long) DATA.length);
                    item.setPropertyLastModificationTime(new Date());
                    return item;
                }

                public ISequentialInStream getStream(int index) {
                    return itemStream;
                }

                public void setOperationResult(boolean operationResultOk) {
                }

                public void setTotal(long total) {
                }

                public void setCompleted(long complete) {
                }
            });
            return Arrays.copyOf(archive.getBytes(), (int) archive.getSize());
        } finally {
            outArchive.close();
        }
    }

    private static byte[] extract(IInArchive inArchive) throws SevenZipException {
        assertEquals(1, inArchive.getNumberOfItems());
        final ByteArrayStream out = new ByteArrayStream(Integer.MAX_VALUE);
        assertEquals(ExtractOperationResult.OK, inArchive.extractSlow(0, out));
        return Arrays.copyOf(out.getBytes(), (int) out.getSize());
    }

    private static String extendedTrace(SevenZipException exception) {
        StringWriter stringWriter = new StringWriter();
        exception.printStackTraceExtended(new PrintWriter(stringWriter));
        return stringWriter.toString();
    }

    private static void assertContractViolation(SevenZipException exception, int dataLength, int returned) {
        String expected = CONTRACT + dataLength + ", 0 means end of stream). Returned: " + returned;
        String trace = extendedTrace(exception);
        assertTrue("Expected '" + expected + "' in:\n" + trace, trace.contains(expected));
    }

    private void assertCreateFails(ArchiveFormat format, BadStream itemStream, int returned) throws Exception {
        try {
            create(format, itemStream);
            fail("SevenZipException expected");
        } catch (SevenZipException exception) {
            assertTrue("bad read happened", itemStream.lastBadDataLength > 0);
            assertContractViolation(exception, itemStream.lastBadDataLength, returned);
        }
    }

    // ---- Compression: stream of the item (IOutCreateCallback.getStream()) ----

    @Test
    public void createWithCorrectStreamWorks7z() throws Exception {
        byte[] archive = create(ArchiveFormat.SEVEN_ZIP, new ByteArrayStream(DATA, false));
        IInArchive inArchive = SevenZip.openInArchive(ArchiveFormat.SEVEN_ZIP, new ByteArrayStream(archive, false));
        try {
            assertArrayEquals(DATA, extract(inArchive));
        } finally {
            inArchive.close();
        }
    }

    @Test
    public void createMinusOneAtEndOfStream7z() throws Exception {
        MinusOneAtEndOfStream itemStream = new MinusOneAtEndOfStream(DATA);
        try {
            create(ArchiveFormat.SEVEN_ZIP, itemStream);
            fail("SevenZipException expected");
        } catch (SevenZipException exception) {
            String trace = extendedTrace(exception);
            assertTrue(trace, trace.contains(CONTRACT));
            assertTrue(trace, trace.contains("0 means end of stream). Returned: -1"));
        }
    }

    @Test
    public void createMinusOneAtEndOfStreamZip() throws Exception {
        MinusOneAtEndOfStream itemStream = new MinusOneAtEndOfStream(DATA);
        try {
            create(ArchiveFormat.ZIP, itemStream);
            fail("SevenZipException expected");
        } catch (SevenZipException exception) {
            String trace = extendedTrace(exception);
            assertTrue(trace, trace.contains(CONTRACT));
            assertTrue(trace, trace.contains("0 means end of stream). Returned: -1"));
        }
    }

    @Test
    public void createMinusOneInTheMiddle7z() throws Exception {
        assertCreateFails(ArchiveFormat.SEVEN_ZIP, new Fixed(DATA, true, 1, -1), -1);
    }

    @Test
    public void createIntegerMinValue7z() throws Exception {
        assertCreateFails(ArchiveFormat.SEVEN_ZIP, new Fixed(DATA, true, 0, Integer.MIN_VALUE), Integer.MIN_VALUE);
    }

    @Test
    public void createOneTooMany7z() throws Exception {
        OneTooMany itemStream = new OneTooMany(DATA, true, 0);
        try {
            create(ArchiveFormat.SEVEN_ZIP, itemStream);
            fail("SevenZipException expected");
        } catch (SevenZipException exception) {
            assertContractViolation(exception, itemStream.lastBadDataLength, itemStream.lastBadDataLength + 1);
        }
    }

    @Test
    public void createOneTooManyZip() throws Exception {
        OneTooMany itemStream = new OneTooMany(DATA, true, 0);
        try {
            create(ArchiveFormat.ZIP, itemStream);
            fail("SevenZipException expected");
        } catch (SevenZipException exception) {
            assertContractViolation(exception, itemStream.lastBadDataLength, itemStream.lastBadDataLength + 1);
        }
    }

    @Test
    public void createIntegerMaxValue7z() throws Exception {
        assertCreateFails(ArchiveFormat.SEVEN_ZIP, new Fixed(DATA, true, 0, Integer.MAX_VALUE), Integer.MAX_VALUE);
    }

    // ---- Opening and extraction: archive stream (IInStream) ----

    private static byte[] sevenZipArchive;

    private static synchronized byte[] sevenZipArchive() throws Exception {
        if (sevenZipArchive == null) {
            sevenZipArchive = create(ArchiveFormat.SEVEN_ZIP, new ByteArrayStream(DATA, false));
        }
        return sevenZipArchive;
    }

    @Test
    public void openWithMinusOne() throws Exception {
        Fixed inStream = new Fixed(sevenZipArchive(), true, 0, -1);
        try {
            IInArchive inArchive = SevenZip.openInArchive(ArchiveFormat.SEVEN_ZIP, inStream);
            inArchive.close();
            fail("SevenZipException expected");
        } catch (SevenZipException exception) {
            assertTrue("bad read happened", inStream.lastBadDataLength > 0);
            assertContractViolation(exception, inStream.lastBadDataLength, -1);
        }
    }

    @Test
    public void openWithOneTooMany() throws Exception {
        OneTooMany inStream = new OneTooMany(sevenZipArchive(), true, 0);
        try {
            IInArchive inArchive = SevenZip.openInArchive(ArchiveFormat.SEVEN_ZIP, inStream);
            inArchive.close();
            fail("SevenZipException expected");
        } catch (SevenZipException exception) {
            assertTrue("bad read happened", inStream.lastBadDataLength > 0);
            assertContractViolation(exception, inStream.lastBadDataLength, inStream.lastBadDataLength + 1);
        }
    }

    private void assertExtractFails(BadStream inStream, boolean oneTooMany, int returned) throws Exception {
        IInArchive inArchive = SevenZip.openInArchive(ArchiveFormat.SEVEN_ZIP, inStream);
        try {
            int readsAfterOpen = inStream.reads;
            inStream.arm();
            try {
                extract(inArchive);
                fail("SevenZipException expected");
            } catch (SevenZipException exception) {
                assertTrue("bad read happened during extraction",
                        inStream.lastBadDataLength > 0 && inStream.reads > readsAfterOpen);
                assertContractViolation(exception, inStream.lastBadDataLength,
                        oneTooMany ? inStream.lastBadDataLength + 1 : returned);
            }
        } finally {
            inArchive.close();
        }
    }

    @Test
    public void extractWithMinusOne() throws Exception {
        assertExtractFails(new Fixed(sevenZipArchive(), false, 0, -1), false, -1);
    }

    @Test
    public void extractWithOneTooMany() throws Exception {
        assertExtractFails(new OneTooMany(sevenZipArchive(), false, 0), true, 0);
    }

    @Test
    public void extractWithCorrectStreamWorks() throws Exception {
        Fixed inStream = new Fixed(sevenZipArchive(), false, 0, -1); // never armed
        IInArchive inArchive = SevenZip.openInArchive(ArchiveFormat.SEVEN_ZIP, inStream);
        try {
            assertArrayEquals(DATA, extract(inArchive));
            assertTrue(inStream.reads > 0);
        } finally {
            inArchive.close();
        }
    }
}
