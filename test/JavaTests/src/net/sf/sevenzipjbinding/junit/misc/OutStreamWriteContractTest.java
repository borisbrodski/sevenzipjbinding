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
import net.sf.sevenzipjbinding.IOutCreateArchive;
import net.sf.sevenzipjbinding.IOutCreateCallback;
import net.sf.sevenzipjbinding.IOutItemAllFormats;
import net.sf.sevenzipjbinding.IReusableBufferOutStream;
import net.sf.sevenzipjbinding.ISequentialInStream;
import net.sf.sevenzipjbinding.ISequentialOutStream;
import net.sf.sevenzipjbinding.SevenZip;
import net.sf.sevenzipjbinding.SevenZipException;
import net.sf.sevenzipjbinding.impl.OutItemFactory;
import net.sf.sevenzipjbinding.junit.JUnitNativeTestBase;
import net.sf.sevenzipjbinding.junit.VoidContext;
import net.sf.sevenzipjbinding.util.ByteArrayStream;

/**
 * The native layer must not trust the value returned by {@link ISequentialOutStream#write(byte[])} and
 * {@link IReusableBufferOutStream#write(byte[], int, int)}, the mirror of issue #103 for reading. 7-Zip subtracts it
 * from the size of its own buffer and advances the data pointer by it. A value larger than the number of bytes passed
 * made the size wrap around and 7-Zip read past its buffer. A value outside <code>1 .. length</code> must end the
 * operation with a {@link SevenZipException} explaining the contract instead. Checked for the stream receiving the
 * extracted data and for the stream receiving the created archive.
 *
 * @author Boris Brodski
 * @since 26.06-2.5
 */
public class OutStreamWriteContractTest extends JUnitNativeTestBase<VoidContext> {
    private static final int MB = 1024 * 1024;

    /** 3 MB: several writes per item. */
    private static final byte[] DATA = data(3 * MB);

    private static final String CONTRACT = "Implementation of 'int ISequentialOutStream.write(byte[])' "
            + "should return the number of bytes written (1 to data.length=";
    private static final String REUSABLE_CONTRACT = "Implementation of "
            + "'int IReusableBufferOutStream.write(byte[], int, int)' "
            + "should return the number of bytes written (1 to length=";

    private static byte[] data(int size) {
        Random random = new Random(size);
        byte[] data = new byte[size];
        for (int i = 0; i < size; i++) {
            data[i] = (byte) ('a' + random.nextInt(16));
        }
        return data;
    }

    /** Computes the bad return value from the length of the data passed to write() and the real result. */
    private interface BadValue {
        int value(int length, int realResult);
    }

    private static final BadValue ONE_TOO_MANY = new BadValue() {
        public int value(int length, int realResult) {
            return length + 1;
        }
    };

    private static BadValue fixed(final int value) {
        return new BadValue() {
            public int value(int length, int realResult) {
                return value;
            }
        };
    }

    /**
     * Delegates to {@link ByteArrayStream}. Once armed, the write with number <code>badWriteIndex</code> (0-based,
     * counted from arming) returns the bad value instead of the real result. Implements {@link net.sf.sevenzipjbinding.IOutStream} through
     * {@link ByteArrayStream}, so it serves both as extraction target and as archive stream.
     */
    private static class BadOutStream extends ByteArrayStream {
        private final BadValue badValue;
        private final int badWriteIndex;
        private boolean armed;
        private int writesSinceArmed;
        int lastBadLength = -1;

        BadOutStream(boolean armed, int badWriteIndex, BadValue badValue) {
            super(Integer.MAX_VALUE);
            this.armed = armed;
            this.badWriteIndex = badWriteIndex;
            this.badValue = badValue;
        }

        int check(int length, int result) {
            if (armed && writesSinceArmed++ == badWriteIndex) {
                lastBadLength = length;
                return badValue.value(length, result);
            }
            return result;
        }

        @Override
        public int write(byte[] data) {
            return check(data.length, super.write(data));
        }
    }

    /** The same with the reusable buffer: 7-Zip-JBinding passes the same array again and again. */
    private static class BadReusableOutStream extends BadOutStream implements IReusableBufferOutStream {
        int writes;

        BadReusableOutStream(boolean armed, int badWriteIndex, BadValue badValue) {
            super(armed, badWriteIndex, badValue);
        }

        @Override
        public int write(byte[] data) {
            throw new IllegalStateException("write(byte[]) must not be called for IReusableBufferOutStream");
        }

        @Override
        public int write(byte[] buffer, int offset, int length) {
            writes++;
            return check(length, super.write(buffer, offset, length));
        }
    }

    private static void create(ArchiveFormat format, ByteArrayStream archive) throws Exception {
        IOutCreateArchive<IOutItemAllFormats> outArchive = SevenZip.openOutArchive(format);
        try {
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
                    return new ByteArrayStream(DATA, false);
                }

                public void setOperationResult(boolean operationResultOk) {
                }

                public void setTotal(long total) {
                }

                public void setCompleted(long complete) {
                }
            });
        } finally {
            outArchive.close();
        }
    }

    private static byte[] bytes(ByteArrayStream stream) {
        return Arrays.copyOf(stream.getBytes(), stream.getSize());
    }

    private static byte[] sevenZipArchive;
    private static byte[] zipArchive;

    private static synchronized byte[] archive(ArchiveFormat format) throws Exception {
        if (format == ArchiveFormat.SEVEN_ZIP) {
            if (sevenZipArchive == null) {
                ByteArrayStream archive = new ByteArrayStream(Integer.MAX_VALUE);
                create(format, archive);
                sevenZipArchive = bytes(archive);
            }
            return sevenZipArchive;
        }
        if (zipArchive == null) {
            ByteArrayStream archive = new ByteArrayStream(Integer.MAX_VALUE);
            create(format, archive);
            zipArchive = bytes(archive);
        }
        return zipArchive;
    }

    private static String extendedTrace(SevenZipException exception) {
        StringWriter stringWriter = new StringWriter();
        exception.printStackTraceExtended(new PrintWriter(stringWriter));
        return stringWriter.toString();
    }

    private static void assertContractViolation(SevenZipException exception, String contract, int length,
            int returned) {
        String expected = contract + length + "). Returned: " + returned;
        String trace = extendedTrace(exception);
        assertTrue("Expected '" + expected + "' in:\n" + trace, trace.contains(expected));
    }

    private static void extractAndExpectViolation(ArchiveFormat format, BadOutStream out, String contract,
            Integer returned) throws Exception {
        IInArchive inArchive = SevenZip.openInArchive(format, new ByteArrayStream(archive(format), false));
        try {
            inArchive.extractSlow(0, out);
            fail("SevenZipException expected");
        } catch (SevenZipException exception) {
            assertTrue("bad write happened", out.lastBadLength > 0);
            assertContractViolation(exception, contract, out.lastBadLength,
                    returned == null ? out.lastBadLength + 1 : returned);
        } finally {
            inArchive.close();
        }
    }

    private static void extractAndCheck(ArchiveFormat format, ISequentialOutStream out, ByteArrayStream result)
            throws Exception {
        IInArchive inArchive = SevenZip.openInArchive(format, new ByteArrayStream(archive(format), false));
        try {
            assertEquals(1, inArchive.getNumberOfItems());
            assertEquals(ExtractOperationResult.OK, inArchive.extractSlow(0, out));
            assertArrayEquals(DATA, bytes(result));
        } finally {
            inArchive.close();
        }
    }

    private static void createAndExpectViolation(ArchiveFormat format, BadOutStream archive, Integer returned)
            throws Exception {
        createAndExpectViolation(format, archive, CONTRACT, returned);
    }

    private static void createAndExpectViolation(ArchiveFormat format, BadOutStream archive, String contract,
            Integer returned) throws Exception {
        try {
            create(format, archive);
            fail("SevenZipException expected");
        } catch (SevenZipException exception) {
            assertTrue("bad write happened", archive.lastBadLength > 0);
            assertContractViolation(exception, contract, archive.lastBadLength,
                    returned == null ? archive.lastBadLength + 1 : returned);
        }
    }

    // ---- Extraction: ISequentialOutStream.write(byte[]) ----

    @Test
    public void extractOneTooMany7z() throws Exception {
        extractAndExpectViolation(ArchiveFormat.SEVEN_ZIP, new BadOutStream(true, 0, ONE_TOO_MANY), CONTRACT, null);
    }

    @Test
    public void extractOneTooManyInTheMiddle7z() throws Exception {
        extractAndExpectViolation(ArchiveFormat.SEVEN_ZIP, new BadOutStream(true, 1, ONE_TOO_MANY), CONTRACT, null);
    }

    @Test
    public void extractOneTooManyZip() throws Exception {
        extractAndExpectViolation(ArchiveFormat.ZIP, new BadOutStream(true, 0, ONE_TOO_MANY), CONTRACT, null);
    }

    @Test
    public void extractIntegerMaxValue7z() throws Exception {
        extractAndExpectViolation(ArchiveFormat.SEVEN_ZIP, new BadOutStream(true, 0, fixed(Integer.MAX_VALUE)),
                CONTRACT, Integer.MAX_VALUE);
    }

    @Test
    public void extractZero7z() throws Exception {
        extractAndExpectViolation(ArchiveFormat.SEVEN_ZIP, new BadOutStream(true, 0, fixed(0)), CONTRACT, 0);
    }

    @Test
    public void extractMinusOne7z() throws Exception {
        extractAndExpectViolation(ArchiveFormat.SEVEN_ZIP, new BadOutStream(true, 0, fixed(-1)), CONTRACT, -1);
    }

    @Test
    public void extractIntegerMinValue7z() throws Exception {
        extractAndExpectViolation(ArchiveFormat.SEVEN_ZIP, new BadOutStream(true, 0, fixed(Integer.MIN_VALUE)),
                CONTRACT, Integer.MIN_VALUE);
    }

    @Test
    public void extractWithCorrectStreamWorks7z() throws Exception {
        BadOutStream out = new BadOutStream(false, 0, ONE_TOO_MANY); // never armed
        extractAndCheck(ArchiveFormat.SEVEN_ZIP, out, out);
    }

    @Test
    public void extractWithCorrectStreamWorksZip() throws Exception {
        BadOutStream out = new BadOutStream(false, 0, ONE_TOO_MANY); // never armed
        extractAndCheck(ArchiveFormat.ZIP, out, out);
    }

    // ---- Extraction: IReusableBufferOutStream.write(byte[], int, int) ----

    @Test
    public void extractReusableOneTooMany7z() throws Exception {
        extractAndExpectViolation(ArchiveFormat.SEVEN_ZIP, new BadReusableOutStream(true, 0, ONE_TOO_MANY),
                REUSABLE_CONTRACT, null);
    }

    @Test
    public void extractReusableOneTooManyInTheMiddleZip() throws Exception {
        extractAndExpectViolation(ArchiveFormat.ZIP, new BadReusableOutStream(true, 1, ONE_TOO_MANY),
                REUSABLE_CONTRACT, null);
    }

    @Test
    public void extractReusableZero7z() throws Exception {
        extractAndExpectViolation(ArchiveFormat.SEVEN_ZIP, new BadReusableOutStream(true, 0, fixed(0)),
                REUSABLE_CONTRACT, 0);
    }

    @Test
    public void extractReusableWithCorrectStreamWorks7z() throws Exception {
        BadReusableOutStream out = new BadReusableOutStream(false, 0, ONE_TOO_MANY); // never armed
        extractAndCheck(ArchiveFormat.SEVEN_ZIP, out, out);
        assertTrue(out.writes > 1);
    }

    // ---- Compression: archive stream (IOutStream) ----

    @Test
    public void createOneTooMany7z() throws Exception {
        createAndExpectViolation(ArchiveFormat.SEVEN_ZIP, new BadOutStream(true, 0, ONE_TOO_MANY), null);
    }

    @Test
    public void createOneTooManyZip() throws Exception {
        createAndExpectViolation(ArchiveFormat.ZIP, new BadOutStream(true, 0, ONE_TOO_MANY), null);
    }

    @Test
    public void createIntegerMaxValue7z() throws Exception {
        createAndExpectViolation(ArchiveFormat.SEVEN_ZIP, new BadOutStream(true, 0, fixed(Integer.MAX_VALUE)),
                Integer.MAX_VALUE);
    }

    @Test
    public void createReusableOneTooMany7z() throws Exception {
        createAndExpectViolation(ArchiveFormat.SEVEN_ZIP, new BadReusableOutStream(true, 0, ONE_TOO_MANY),
                REUSABLE_CONTRACT, null);
    }

    @Test
    public void createReusableOneTooManyZip() throws Exception {
        createAndExpectViolation(ArchiveFormat.ZIP, new BadReusableOutStream(true, 0, ONE_TOO_MANY),
                REUSABLE_CONTRACT, null);
    }

    @Test
    public void createReusableWithCorrectStreamWorksZip() throws Exception {
        BadReusableOutStream archive = new BadReusableOutStream(false, 0, ONE_TOO_MANY); // never armed
        create(ArchiveFormat.ZIP, archive);
        assertTrue(archive.writes > 0);
        IInArchive inArchive = SevenZip.openInArchive(ArchiveFormat.ZIP, new ByteArrayStream(bytes(archive), false));
        try {
            ByteArrayStream out = new ByteArrayStream(Integer.MAX_VALUE);
            assertEquals(ExtractOperationResult.OK, inArchive.extractSlow(0, out));
            assertArrayEquals(DATA, bytes(out));
        } finally {
            inArchive.close();
        }
    }

    @Test
    public void createZeroZip() throws Exception {
        createAndExpectViolation(ArchiveFormat.ZIP, new BadOutStream(true, 0, fixed(0)), 0);
    }
}
