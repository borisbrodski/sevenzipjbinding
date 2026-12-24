package net.sf.sevenzipjbinding.junit.common;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

import org.junit.Test;

import net.sf.sevenzipjbinding.ArchiveFormat;
import net.sf.sevenzipjbinding.IOutCreateArchive;
import net.sf.sevenzipjbinding.IOutCreateCallback;
import net.sf.sevenzipjbinding.IOutItemAllFormats;
import net.sf.sevenzipjbinding.ISequentialInStream;
import net.sf.sevenzipjbinding.SevenZip;
import net.sf.sevenzipjbinding.SevenZipException;
import net.sf.sevenzipjbinding.impl.OutItemFactory;
import net.sf.sevenzipjbinding.junit.JUnitNativeTestBase;
import net.sf.sevenzipjbinding.junit.VoidContext;
import net.sf.sevenzipjbinding.util.ByteArrayStream;

/**
 * The messages the native library builds name the archive format (and the number of items). The format name is a
 * wide string in 7-Zip. Formatted with <code>"%S"</code> it came out as
 * <code>Error creating 'S' archive with -1426052480 items</code> on Android 5 and 6, whose C library can't format wide
 * strings.
 *
 * @author Boris Brodski
 * @since 26.06-2.5
 */
public class NativeErrorMessageTest extends JUnitNativeTestBase<VoidContext> {
    private static final byte[] NO_ARCHIVE = "This is no archive at all: neither zip nor 7z nor tar.".getBytes();

    @Test
    public void openErrorNamesTheFormat() throws Exception {
        assertOpenError("zip", ArchiveFormat.ZIP);
        assertOpenError("7z", ArchiveFormat.SEVEN_ZIP);
        assertOpenError("Rar5", ArchiveFormat.RAR5);
    }

    private static void assertOpenError(String formatName, ArchiveFormat archiveFormat) throws Exception {
        try {
            SevenZip.openInArchive(archiveFormat, new ByteArrayStream(NO_ARCHIVE, false)).close();
            fail("Opened a text as " + archiveFormat);
        } catch (SevenZipException e) {
            assertEquals("Archive file (format: " + formatName + ") can't be opened", withoutHResult(e));
        }
    }

    /** The message without its beginning <code>"HRESULT: 0x1 (FALSE). "</code>. */
    private static String withoutHResult(SevenZipException e) {
        return e.getSevenZipExceptionMessage().replaceFirst("^HRESULT: 0x[0-9A-Fa-f]+ \\([^)]*\\)\\. ", "");
    }

    @Test
    public void createErrorNamesTheFormatAndTheNumberOfItems() throws Exception {
        IOutCreateArchive<IOutItemAllFormats> outArchive = SevenZip.openOutArchive(ArchiveFormat.SEVEN_ZIP);
        try {
            // The callback fails for the first item: 7-Zip gives up creating the archive.
            outArchive.createArchive(new ByteArrayStream(100000), 3, new IOutCreateCallback<IOutItemAllFormats>() {
                public void setTotal(long total) {
                }

                public void setCompleted(long complete) {
                }

                public void setOperationResult(boolean operationResultOk) {
                }

                public IOutItemAllFormats getItemInformation(int index,
                        OutItemFactory<IOutItemAllFormats> outItemFactory) throws SevenZipException {
                    throw new SevenZipException("No information for item " + index);
                }

                public ISequentialInStream getStream(int index) {
                    return null;
                }
            });
            fail("Created an archive without item information");
        } catch (SevenZipException e) {
            assertEquals("Error creating '7z' archive with 3 items", withoutHResult(e));
        } finally {
            outArchive.close();
        }
    }
}
