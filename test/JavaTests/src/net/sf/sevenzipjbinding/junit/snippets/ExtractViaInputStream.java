package net.sf.sevenzipjbinding.junit.snippets;

/* BEGIN_SNIPPET(ExtractViaInputStream) */
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.util.zip.CRC32;

import net.sf.sevenzipjbinding.IInArchive;
import net.sf.sevenzipjbinding.PropID;
import net.sf.sevenzipjbinding.SevenZip;
import net.sf.sevenzipjbinding.SevenZipException;
import net.sf.sevenzipjbinding.impl.RandomAccessFileInStream;
import net.sf.sevenzipjbinding.util.ArchiveItemInputStream;

public class ExtractViaInputStream {
    public static void main(String[] args) {
        if (args./*f*/length/* */== 0) {
            System.out.println("Usage: java ExtractViaInputStream <archive-name>");
            return;
        }
        RandomAccessFile randomAccessFile = null;
        IInArchive inArchive = null;
        try {
            randomAccessFile = new RandomAccessFile(args[0], "r");
            inArchive = SevenZip.openInArchive(null, // autodetect archive type
                    new RandomAccessFileInStream(randomAccessFile));

            System.out.println("     Size |      CRC32 | Filename");
            System.out.println("----------+------------+---------");

            int count = inArchive.getNumberOfItems();
            for (int index = 0; index < count; index++) {
                if ((Boolean) inArchive.getProperty(index, PropID.IS_FOLDER)) {
                    continue;
                }

                // Read the item like any other java.io.InputStream. 7-Zip-JBinding runs the
                // extraction on a background thread and feeds the bytes through this stream.
                long size = 0;
                CRC32 crc = new CRC32();
                byte[] buffer = new byte[8192];
                InputStream in = ArchiveItemInputStream.open(inArchive, index);
                try {
                    int read;
                    while ((read = in.read(buffer)) != -1) {
                        crc.update(buffer, 0, read);
                        size += read;
                    }
                } finally {
                    in.close(); // closes the stream and joins the extraction before the next item
                }

                System.out.println(String.format("%9d | %10X | %s", //
                        size, crc.getValue(), inArchive.getProperty(index, PropID.PATH)));
            }
        } catch (Exception e) {
            System.err.println("Error occurs: " + e);
        } finally {
            if (inArchive != null) {
                try {
                    inArchive.close();
                } catch (SevenZipException e) {
                    System.err.println("Error closing archive: " + e);
                }
            }
            if (randomAccessFile != null) {
                try {
                    randomAccessFile.close();
                } catch (IOException e) {
                    System.err.println("Error closing file: " + e);
                }
            }
        }
    }
}
/* END_SNIPPET */
