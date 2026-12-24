package net.sf.sevenzipjbinding.junit.tools;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;

/**
 * File helpers on <code>java.io</code> for tests that also run on Android: <code>java.nio.file</code> exists there from
 * API level 26 only.
 */
public class FileTools {
    private FileTools() {
    }

    /** The whole content of the file. */
    public static byte[] readAllBytes(File file) throws IOException {
        RandomAccessFile randomAccessFile = new RandomAccessFile(file, "r");
        try {
            byte[] content = new byte[(int) randomAccessFile.length()];
            randomAccessFile.readFully(content);
            return content;
        } finally {
            randomAccessFile.close();
        }
    }

    /** The whole content of the file <code>path</code>. */
    public static byte[] readAllBytes(String path) throws IOException {
        return readAllBytes(new File(path));
    }
}
