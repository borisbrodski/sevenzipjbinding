package net.sf.sevenzipjbinding.junit.compression;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.UnsupportedEncodingException;
import java.util.Date;

import org.junit.Test;

import net.sf.sevenzipjbinding.ArchiveFormat;
import net.sf.sevenzipjbinding.ExtractOperationResult;
import net.sf.sevenzipjbinding.ICryptoGetTextPassword;
import net.sf.sevenzipjbinding.IInArchive;
import net.sf.sevenzipjbinding.IOutArchiveBase;
import net.sf.sevenzipjbinding.IOutCreateArchive;
import net.sf.sevenzipjbinding.IOutCreateArchive7z;
import net.sf.sevenzipjbinding.IOutCreateCallback;
import net.sf.sevenzipjbinding.IOutItem7z;
import net.sf.sevenzipjbinding.IOutItemAllFormats;
import net.sf.sevenzipjbinding.IOutUpdateArchive;
import net.sf.sevenzipjbinding.ISequentialInStream;
import net.sf.sevenzipjbinding.PropID;
import net.sf.sevenzipjbinding.SevenZip;
import net.sf.sevenzipjbinding.SevenZipException;
import net.sf.sevenzipjbinding.impl.OutItemFactory;
import net.sf.sevenzipjbinding.junit.JUnitNativeTestBase;
import net.sf.sevenzipjbinding.junit.VoidContext;
import net.sf.sevenzipjbinding.util.ByteArrayStream;

/**
 * Issue #107: {@link IOutArchiveBase#setProperty(String, String)} sets any 7-Zip compression property, as the
 * <code>-m</code> switch of the 7-Zip command line does.
 *
 * @author Boris Brodski
 * @since 26.06-2.5
 */
public class CompressSetPropertyTest extends JUnitNativeTestBase<VoidContext> {
    private static final String PASSWORD = "set-property-test";
    private static final byte[] DATA = data();

    private static byte[] data() {
        StringBuilder stringBuilder = new StringBuilder();
        for (int i = 0; i < 20000; i++) {
            stringBuilder.append(i).append('\n');
        }
        try {
            return stringBuilder.toString().getBytes("ASCII");
        } catch (UnsupportedEncodingException e) {
            throw new RuntimeException(e);
        }
    }

    private static class CreateCallback implements IOutCreateCallback<IOutItemAllFormats> {
        public IOutItemAllFormats getItemInformation(int index, OutItemFactory<IOutItemAllFormats> outItemFactory) {
            IOutItemAllFormats item = outItemFactory.createOutItem();
            item.setPropertyPath("item" + index + ".txt");
            item.setPropertyLastModificationTime(new Date());
            item.setDataSize(Long.valueOf(DATA.length));
            return item;
        }

        public ISequentialInStream getStream(int index) {
            return new ByteArrayStream(DATA, false);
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

    private static int itemCount(ArchiveFormat format) {
        return format.supportMultipleFiles() ? 2 : 1;
    }

    private byte[] create(IOutCreateArchive<IOutItemAllFormats> outArchive, CreateCallback callback)
            throws SevenZipException {
        ByteArrayStream outStream = new ByteArrayStream(Integer.MAX_VALUE);
        outArchive.createArchive(outStream, itemCount(outArchive.getArchiveFormat()), callback);
        return outStream.getBytes();
    }

    private byte[] create(IOutCreateArchive<IOutItemAllFormats> outArchive) throws SevenZipException {
        return create(outArchive, new CreateCallback());
    }

    /** Open, check the data of every item and return the method of the first one */
    private String openAndVerify(ArchiveFormat format, byte[] archive, String password) throws SevenZipException {
        IInArchive inArchive = closeLater(SevenZip.openInArchive(format, new ByteArrayStream(archive, false)));
        assertEquals(itemCount(format), inArchive.getNumberOfItems());
        for (int i = 0; i < inArchive.getNumberOfItems(); i++) {
            ByteArrayStream out = new ByteArrayStream(Integer.MAX_VALUE);
            ExtractOperationResult result = password == null ? inArchive.extractSlow(i, out)
                    : inArchive.extractSlow(i, out, password);
            assertEquals(ExtractOperationResult.OK, result);
            assertArrayEquals(DATA, out.getBytes());
        }
        return (String) inArchive.getProperty(0, PropID.METHOD);
    }

    private String createAndGetMethod(ArchiveFormat format, String... properties) throws SevenZipException {
        IOutCreateArchive<IOutItemAllFormats> outArchive = closeLater(SevenZip.openOutArchive(format));
        for (int i = 0; i < properties.length; i += 2) {
            outArchive.setProperty(properties[i], properties[i + 1]);
        }
        return openAndVerify(format, create(outArchive), null);
    }

    private static void assertStartsWith(String expectedPrefix, String actual) {
        assertTrue("'" + actual + "' doesn't start with '" + expectedPrefix + "'",
                actual != null && actual.startsWith(expectedPrefix));
    }

    @Test
    public void sevenZipCompressionMethod() throws Exception {
        assertStartsWith("LZMA2", createAndGetMethod(ArchiveFormat.SEVEN_ZIP));
        assertStartsWith("PPMD", createAndGetMethod(ArchiveFormat.SEVEN_ZIP, "0", "PPMd"));
        assertEquals("BZip2", createAndGetMethod(ArchiveFormat.SEVEN_ZIP, "0", "BZip2"));
        assertEquals("Copy", createAndGetMethod(ArchiveFormat.SEVEN_ZIP, "0", "Copy"));
        assertStartsWith("LZMA:", createAndGetMethod(ArchiveFormat.SEVEN_ZIP, "0", "LZMA", "fb", "273"));
        assertStartsWith("LZMA2", createAndGetMethod(ArchiveFormat.SEVEN_ZIP, "fb", "273", "f", "off"));
    }

    @Test
    public void numbersAreSentAsNumbers() throws Exception {
        // 7-Zip accepts the level only as a number: as the string "0" it would be rejected
        assertEquals("Copy", createAndGetMethod(ArchiveFormat.SEVEN_ZIP, "x", "0"));
    }

    @Test
    public void emptyValueIsTheSwitchWithoutValue() throws Exception {
        assertStartsWith("LZMA2", createAndGetMethod(ArchiveFormat.SEVEN_ZIP, "qs", ""));
        assertStartsWith("LZMA2", createAndGetMethod(ArchiveFormat.SEVEN_ZIP, "qs-", ""));
        assertStartsWith("LZMA2", createAndGetMethod(ArchiveFormat.SEVEN_ZIP, "qs+", ""));
    }

    @Test
    public void zipCompressionMethod() throws Exception {
        assertEquals("Deflate64", createAndGetMethod(ArchiveFormat.ZIP, "m", "Deflate64"));
        assertEquals("BZip2", createAndGetMethod(ArchiveFormat.ZIP, "m", "BZip2"));
        assertEquals("Deflate", createAndGetMethod(ArchiveFormat.ZIP, "cp", "65001"));
    }

    @Test
    public void zipEncryptionMethod() throws Exception {
        IOutCreateArchive<IOutItemAllFormats> outArchive = closeLater(SevenZip.openOutArchive(ArchiveFormat.ZIP));
        outArchive.setProperty("em", "AES256");
        byte[] archive = create(outArchive, new CreateCallbackWithPassword());
        assertEquals("AES-256 Deflate", openAndVerify(ArchiveFormat.ZIP, archive, PASSWORD));
    }

    @Test
    public void otherFormatsAcceptTheirProperties() throws Exception {
        createAndGetMethod(ArchiveFormat.TAR, "cp", "65001");
        createAndGetMethod(ArchiveFormat.GZIP, "fb", "258", "pass", "2");
        createAndGetMethod(ArchiveFormat.BZIP2, "d", "900k", "pass", "2");
        assertStartsWith("LZMA2", createAndGetMethod(ArchiveFormat.XZ, "0", "LZMA2:d=1m"));
    }

    @Test
    public void unknownPropertyIsRejectedByName() throws Exception {
        for (ArchiveFormat format : new ArchiveFormat[] { ArchiveFormat.SEVEN_ZIP, ArchiveFormat.ZIP,
                ArchiveFormat.TAR, ArchiveFormat.GZIP, ArchiveFormat.BZIP2, ArchiveFormat.XZ }) {
            IOutCreateArchive<IOutItemAllFormats> outArchive = closeLater(SevenZip.openOutArchive(format));
            outArchive.setProperty("x", "5");
            outArchive.setProperty("nonsense", "1");
            try {
                create(outArchive);
                fail(format + ": unknown property accepted");
            } catch (SevenZipException e) {
                String message = e.getMessage();
                assertTrue(format + ": " + message, message.contains("Rejected: nonsense=1"));
            }
        }
    }

    @Test
    public void propertyOverridesTypedSetting() throws Exception {
        IOutCreateArchive7z outArchive = closeLater(SevenZip.openOutArchive7z());
        outArchive.setLevel(0); // Copy
        outArchive.setProperty("x", "5");
        ByteArrayStream outStream = new ByteArrayStream(Integer.MAX_VALUE);
        outArchive.createArchive(outStream, 2, new CreateCallbackAdapter());
        assertStartsWith("LZMA2", openAndVerify(ArchiveFormat.SEVEN_ZIP, outStream.getBytes(), null));
    }

    @Test
    public void setAgainReplacesIgnoringCaseAndNullRemoves() throws Exception {
        IOutCreateArchive<IOutItemAllFormats> outArchive = closeLater(SevenZip.openOutArchive(ArchiveFormat.ZIP));
        outArchive.setProperty("m", "BZip2");
        outArchive.setProperty("M", "Deflate64");
        assertEquals("Deflate64", openAndVerify(ArchiveFormat.ZIP, create(outArchive), null));

        // Same archive object: removed (in yet another case) means back to the default for the next archive
        outArchive.setProperty("M", null);
        assertEquals("Deflate", openAndVerify(ArchiveFormat.ZIP, create(outArchive), null));
    }

    @Test
    public void updateUsesTheProperties() throws Exception {
        byte[] archive = create(closeLater(SevenZip.openOutArchive(ArchiveFormat.SEVEN_ZIP)));
        IInArchive inArchive = closeLater(
                SevenZip.openInArchive(ArchiveFormat.SEVEN_ZIP, new ByteArrayStream(archive, false)));
        IOutUpdateArchive<IOutItemAllFormats> outArchive = inArchive.getConnectedOutArchive();
        outArchive.setProperty("0", "BZip2");
        ByteArrayStream outStream = new ByteArrayStream(Integer.MAX_VALUE);
        // Replace both items with new data
        outArchive.updateItems(outStream, 2, new CreateCallback() {
            @Override
            public IOutItemAllFormats getItemInformation(int index,
                    OutItemFactory<IOutItemAllFormats> outItemFactory) {
                IOutItemAllFormats item;
                try {
                    item = outItemFactory.createOutItemAndCloneProperties(index);
                } catch (SevenZipException e) {
                    throw new RuntimeException(e);
                }
                item.setUpdateIsNewData(true);
                item.setDataSize(Long.valueOf(DATA.length));
                return item;
            }
        });
        assertEquals("BZip2", openAndVerify(ArchiveFormat.SEVEN_ZIP, outStream.getBytes(), null));
    }

    @Test
    public void invalidNamesAreRejectedImmediately() throws Exception {
        IOutCreateArchive<IOutItemAllFormats> outArchive = closeLater(SevenZip.openOutArchive(ArchiveFormat.ZIP));
        for (String name : new String[] { null, "", "m=Deflate" }) {
            try {
                outArchive.setProperty(name, "1");
                fail("name '" + name + "' accepted");
            } catch (IllegalArgumentException expected) {
            }
        }
    }

    /** The 7z-specific archive takes an IOutCreateCallback of IOutItem7z: adapt the generic callback */
    private static class CreateCallbackAdapter implements IOutCreateCallback<IOutItem7z> {
        public IOutItem7z getItemInformation(int index, OutItemFactory<IOutItem7z> outItemFactory) {
            IOutItem7z item = outItemFactory.createOutItem();
            item.setPropertyPath("item" + index + ".txt");
            item.setDataSize(Long.valueOf(DATA.length));
            return item;
        }

        public ISequentialInStream getStream(int index) {
            return new ByteArrayStream(DATA, false);
        }

        public void setOperationResult(boolean operationResultOk) {
            assertTrue(operationResultOk);
        }

        public void setTotal(long total) {
        }

        public void setCompleted(long complete) {
        }
    }
}
