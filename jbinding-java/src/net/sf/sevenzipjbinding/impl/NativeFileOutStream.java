package net.sf.sevenzipjbinding.impl;

import java.io.File;

import net.sf.sevenzipjbinding.IOutStream;
import net.sf.sevenzipjbinding.SevenZipException;

/**
 * A seekable output stream that writes a file directly in the native layer, without a JNI call per chunk.
 * <p>
 * This is a faster alternative to wrapping a {@link java.io.RandomAccessFile} in a {@link RandomAccessFileOutStream}
 * when the destination really is a local file: 7-Zip-JBinding recognizes a {@code NativeFileOutStream} and lets the
 * bundled 7-Zip engine create and write the file with its own native file stream, so every write stays in C++.
 * Compared with a Java stream this avoids a JNI round-trip for each block the engine writes and the matching
 * Java-heap and garbage-collection pressure (see issues #104/#109).
 * <p>
 * Pass it anywhere an {@link IOutStream} is accepted: as the archive to write when creating or updating an archive,
 * or as the per-item output returned from
 * {@link net.sf.sevenzipjbinding.IArchiveExtractCallback#getStream(int, net.sf.sevenzipjbinding.ExtractAskMode)}
 * when extracting directly to files. Because it is a true seekable stream, it works for every archive format,
 * including 7z.
 * <p>
 * The target file is <b>created or truncated</b> when the operation opens it (like
 * {@link java.io.FileOutputStream} without append). The file is opened and closed by the native layer for the
 * duration of the operation; this object holds no file handle and needs no {@code close()}. If the file can't be
 * created (the parent directory is missing, no permission, the disk is full, ...), the operation fails with a
 * {@link SevenZipException} naming the path.
 * <p>
 * For destinations that aren't a plain file path - a network sink, an in-memory buffer or an Android
 * {@code content://} URI - keep using a Java {@link IOutStream} / {@code ISequentialOutStream} implementation such
 * as {@link RandomAccessFileOutStream} or {@link net.sf.sevenzipjbinding.util.ByteArrayStream}.
 *
 * @author Boris Brodski
 * @since 26.06-2.5
 */
public class NativeFileOutStream implements IOutStream {
    private final String path;

    /**
     * Create a native output stream for the given file.
     *
     * @param file
     *            the file to write; its {@linkplain File#getPath() path} is created or truncated by the native layer
     */
    public NativeFileOutStream(File file) {
        this(pathOf(file));
    }

    /**
     * Create a native output stream for the file at the given path.
     *
     * @param path
     *            the path of the file to write, created or truncated by the native layer (resolved against the
     *            process working directory if relative)
     */
    public NativeFileOutStream(String path) {
        if (path == null) {
            throw new NullPointerException("path");
        }
        this.path = path;
    }

    private static String pathOf(File file) {
        if (file == null) {
            throw new NullPointerException("file");
        }
        return file.getPath();
    }

    /**
     * Return the path written by the native layer. Called by 7-Zip-JBinding; there is usually no reason to call it
     * from application code.
     *
     * @return the file path
     */
    public String getPath() {
        return path;
    }

    /**
     * {@inheritDoc}
     * <p>
     * Not used: a {@code NativeFileOutStream} is written by the native layer, which never calls this method.
     */
    public int write(byte[] data) throws SevenZipException {
        throw handledNatively();
    }

    /**
     * {@inheritDoc}
     * <p>
     * Not used: a {@code NativeFileOutStream} is written by the native layer, which never calls this method.
     */
    public long seek(long offset, int seekOrigin) throws SevenZipException {
        throw handledNatively();
    }

    /**
     * {@inheritDoc}
     * <p>
     * Not used: a {@code NativeFileOutStream} is written by the native layer, which never calls this method.
     */
    public void setSize(long newSize) throws SevenZipException {
        throw handledNatively();
    }

    /**
     * {@inheritDoc}
     * <p>
     * Does nothing: the native layer owns the file handle and closes it when the operation ends.
     */
    public void close() {
        // no resource held in Java
    }

    private static SevenZipException handledNatively() {
        return new SevenZipException("NativeFileOutStream is written by the native layer; its stream methods "
                + "must not be called directly");
    }
}
