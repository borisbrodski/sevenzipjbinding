package net.sf.sevenzipjbinding.junit.snippets;

/* BEGIN_SNIPPET(CompressSetProperty) */
import java.io.IOException;
import java.util.Date;

import net.sf.sevenzipjbinding.IInArchive;
import net.sf.sevenzipjbinding.IOutCreateArchive;
import net.sf.sevenzipjbinding.IOutCreateCallback;
import net.sf.sevenzipjbinding.IOutItemAllFormats;
import net.sf.sevenzipjbinding.ISequentialInStream;
import net.sf.sevenzipjbinding.PropID;
import net.sf.sevenzipjbinding.SevenZip;
import net.sf.sevenzipjbinding.SevenZipException;
import net.sf.sevenzipjbinding.ArchiveFormat;
import net.sf.sevenzipjbinding.impl.OutItemFactory;
import net.sf.sevenzipjbinding.util.ByteArrayStream;

public class CompressSetProperty {
    static final byte[] DATA = sampleData();

    public static void main(String[] args) {
        IOutCreateArchive<IOutItemAllFormats> outArchive = null;
        ByteArrayStream archive = new ByteArrayStream(1024 * 1024);
        try {
            outArchive = SevenZip.openOutArchive(ArchiveFormat.SEVEN_ZIP);

            // Any 7-Zip compression property, by name, exactly like the -m switch of the
            // command line: -m0=PPMd:o6 -mx=9  (issue #107). The default 7z codec is LZMA2;
            // these switch it to PPMd with model order 6 at the maximum compression level.
            outArchive.setProperty("0", "PPMd:o6"); // -m0=PPMd:o6 : codec + model order
            outArchive.setProperty("x", "9");        // -mx=9       : maximum compression

            outArchive.createArchive(archive, 1, new IOutCreateCallback<IOutItemAllFormats>() {
                public IOutItemAllFormats getItemInformation(int index,//
                        OutItemFactory<IOutItemAllFormats> factory) {
                    IOutItemAllFormats item = factory.createOutItem();
                    item.setPropertyPath("data.txt");
                    item.setPropertyLastModificationTime(new Date(/*f*/0/**/));
                    item.setDataSize((long) /*f*/DATA/**/./*f*/length/**/);
                    return item;
                }

                public ISequentialInStream getStream(int index) {
                    return new ByteArrayStream(DATA, false);
                }

                public void setOperationResult(boolean ok) {
                }

                public void setTotal(long total) {
                }

                public void setCompleted(long complete) {
                }
            });
        } catch (SevenZipException e) {
            System.err.println("7z-Error occurs: " + e.getMessage());
            return;
        } finally {
            if (outArchive != null) {
                try {
                    outArchive.close();
                } catch (IOException e) {
                    System.err.println("Error closing archive: " + e);
                }
            }
        }

        // Re-open and show which codec 7-Zip actually used.
        IInArchive inArchive = null;
        try {
            archive.rewind();
            inArchive = SevenZip.openInArchive(ArchiveFormat.SEVEN_ZIP, archive);
            System.out.println("Method used: " + inArchive.getProperty(0, PropID.METHOD));
        } catch (SevenZipException e) {
            System.err.println("7z-Error occurs: " + e.getMessage());
        } finally {
            if (inArchive != null) {
                try {
                    inArchive.close();
                } catch (SevenZipException e) {
                    System.err.println("Error closing archive: " + e);
                }
            }
        }
    }

    private static byte[] sampleData() {
        StringBuilder stringBuilder = new StringBuilder();
        for (int i = 0; i < 5000; i++) {
            stringBuilder.append("7-Zip-JBinding line ").append(i).append('\n');
        }
        return stringBuilder.toString().getBytes();
    }
}
/* END_SNIPPET */
