package net.sf.sevenzipjbinding.impl;

import java.io.File;

import net.sf.sevenzipjbinding.IInStream;
import net.sf.sevenzipjbinding.SevenZipException;

/**
 * A seekable input stream that reads a file directly in the native layer, without a JNI call per chunk.
 * <p>
 * This is a faster alternative to wrapping a {@link java.io.RandomAccessFile} in a {@link RandomAccessFileInStream}
 * when the data really is a local file: 7-Zip-JBinding recognizes a {@code NativeFileInStream} and lets the bundled
 * 7-Zip engine open and read the file with its own native file stream, so every read stays in C++. Compared with a
 * Java stream this avoids a JNI round-trip and a fresh {@code byte[]} for each block the engine reads, which also
 * removes the matching Java-heap and garbage-collection pressure (a notable win on Android, see issues #104/#109).
 * <p>
 * Pass it anywhere an {@link IInStream} is accepted: as the archive to
 * {@link net.sf.sevenzipjbinding.SevenZip#openInArchive(net.sf.sevenzipjbinding.ArchiveFormat, IInStream)}, as a
 * volume returned from {@link net.sf.sevenzipjbinding.IArchiveOpenVolumeCallback}, or as the per-item input returned
 * from {@link net.sf.sevenzipjbinding.IOutCreateCallback#getStream(int)} when compressing.
 * <p>
 * The file is opened and closed by the native layer for the duration of the operation; this object holds no file
 * handle and needs no {@code close()}. If the file can't be opened (it doesn't exist, no permission, ...), the
 * operation that uses this stream fails with a {@link SevenZipException} naming the path.
 * <p>
 * For data that isn't a plain file path - a network source, an in-memory buffer or an Android {@code content://}
 * URI - keep using a Java {@link IInStream} implementation such as {@link RandomAccessFileInStream} or
 * {@link net.sf.sevenzipjbinding.util.ByteArrayStream}.
 *
 * @author Boris Brodski
 * @since 26.06-2.5
 */
public class NativeFileInStream implements IInStream {
    private final String path;

    /**
     * Create a native input stream for the given file.
     *
     * @param file
     *            the file to read; its {@linkplain File#getPath() path} is opened by the native layer
     */
    public NativeFileInStream(File file) {
        this(pathOf(file));
    }

    /**
     * Create a native input stream for the file at the given path.
     *
     * @param path
     *            the path of the file to read, opened by the native layer (resolved against the process working
     *            directory if relative)
     */
    public NativeFileInStream(String path) {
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
     * Return the path opened by the native layer. Called by 7-Zip-JBinding; there is usually no reason to call it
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
     * Not used: a {@code NativeFileInStream} is read by the native layer, which never calls this method.
     */
    public int read(byte[] data) throws SevenZipException {
        throw handledNatively();
    }

    /**
     * {@inheritDoc}
     * <p>
     * Not used: a {@code NativeFileInStream} is read by the native layer, which never calls this method.
     */
    public long seek(long offset, int seekOrigin) throws SevenZipException {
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
        return new SevenZipException("NativeFileInStream is read by the native layer; its stream methods "
                + "must not be called directly");
    }
}
