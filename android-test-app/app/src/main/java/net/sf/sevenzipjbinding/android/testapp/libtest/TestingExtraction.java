package net.sf.sevenzipjbinding.android.testapp.libtest;

import net.sf.sevenzipjbinding.IInArchive;
import net.sf.sevenzipjbinding.SevenZip;
import net.sf.sevenzipjbinding.SevenZipException;
import net.sf.sevenzipjbinding.impl.RandomAccessFileInStream;
import net.sf.sevenzipjbinding.simple.ISimpleInArchive;
import net.sf.sevenzipjbinding.simple.ISimpleInArchiveItem;

import java.io.IOException;
import java.io.PrintStream;
import java.io.RandomAccessFile;

public class TestingExtraction {
    public void extract(String filename, PrintStream ps) {
        ps.println("Extracting " + filename + " (autodetect format)");
        RandomAccessFile randomAccessFile = null;
        IInArchive inArchive = null;
        try {
            randomAccessFile = new RandomAccessFile(filename, "r");
            inArchive = SevenZip.openInArchive(null, // autodetect archive type
                    new RandomAccessFileInStream(randomAccessFile));

            ps.println("Detected format: " + inArchive.getArchiveFormat());

            // Getting simple interface of the archive inArchive
            ISimpleInArchive simpleInArchive = inArchive.getSimpleInterface();

            ps.println("   Size   | Compr.Sz. | Filename");
            ps.println("----------+-----------+---------");

            for (ISimpleInArchiveItem item : simpleInArchive.getArchiveItems()) {
                ps.println(String.format("%9s | %9s | %s", //
                        item.getSize(),
                        item.getPackedSize(),
                        item.getPath()));
            }
        } catch (SevenZipException e) {
            ps.println("Error occurs: " + e);
            e.printStackTraceExtended(ps);
        } catch (Exception e) {
            ps.println("Error occurs: " + e);
            e.printStackTrace(ps);
        } finally {
            if (inArchive != null) {
                try {
                    inArchive.close();
                } catch (SevenZipException e) {
                    ps.println("Error closing archive: " + e);
                    e.printStackTraceExtended(ps);
                }
            }
            if (randomAccessFile != null) {
                try {
                    randomAccessFile.close();
                } catch (IOException e) {
                    ps.println("Error closing file: " + e);
                    e.printStackTrace(ps);
                }
            }
        }
    }
}
