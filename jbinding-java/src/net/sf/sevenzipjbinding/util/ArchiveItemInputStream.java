package net.sf.sevenzipjbinding.util;

import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;

import net.sf.sevenzipjbinding.ExtractAskMode;
import net.sf.sevenzipjbinding.ExtractOperationResult;
import net.sf.sevenzipjbinding.IArchiveExtractCallback;
import net.sf.sevenzipjbinding.ICryptoGetTextPassword;
import net.sf.sevenzipjbinding.IInArchive;
import net.sf.sevenzipjbinding.IReusableBufferOutStream;
import net.sf.sevenzipjbinding.ISequentialOutStream;
import net.sf.sevenzipjbinding.SevenZipException;

/**
 * An {@link InputStream} over the content of one archive item, for code that pulls data (parsers, uploads,
 * {@link java.nio.file.Files#copy(InputStream, java.nio.file.Path, java.nio.file.CopyOption...) Files.copy()}) instead
 * of getting it pushed to an {@link ISequentialOutStream}:
 *
 * <pre>
 * try (InputStream in = ArchiveItemInputStream.open(inArchive, index)) {
 *     Files.copy(in, target);
 * }
 * </pre>
 *
 * The item is extracted on a background thread, which hands the data over through a buffer of
 * {@value #BUFFER_SIZE} bytes: the extraction waits while the buffer is full, so neither the item nor a large part of
 * it is held in memory.
 * <ul>
 * <li>An extraction error (wrong password, CRC or data error, ...) is thrown as an {@link IOException} by
 * <code>read()</code> after the data extracted before the error; the end of the stream is reported only for an item
 * extracted without errors.</li>
 * <li>{@link #close()} stops an unfinished extraction and returns when the background thread has ended. Always close
 * the stream (try-with-resources): until then the background thread waits for the reader.</li>
 * <li>Extractions of one archive run one at a time (see {@link IInArchive#close()}): while the stream is open, other
 * extractions and updates of the archive wait until the item is read to the end or the stream is closed. So only one
 * item stream per archive may be extracting at a time; {@link #open(IInArchive, int)} throws an
 * {@link IllegalStateException} for a second one until the first one is closed or its extraction has ended (all
 * its data is in the buffer). Property reads don't wait.</li>
 * <li>In a solid archive (7z, rar) every item is decoded from the start of its solid block: reading many items one
 * by one decodes the beginning of the block again and again. Use {@link IInArchive#extract(int[], boolean,
 * IArchiveExtractCallback)} with all indices to extract a solid archive in one pass.</li>
 * </ul>
 *
 * @author Boris Brodski
 * @since 26.06-2.5
 */
public final class ArchiveItemInputStream extends InputStream {
    /** Size of the buffer between the extraction and the reader, in bytes */
    public static final int BUFFER_SIZE = 256 * 1024;

    /** Archives with an open item stream */
    private static final Set<IInArchive> OPEN_ARCHIVES = Collections
            .synchronizedSet(Collections.newSetFromMap(new IdentityHashMap<IInArchive, Boolean>()));

    private final IInArchive inArchive;
    private final int index;
    private final Thread extractionThread;

    // Ring buffer, guarded by this
    private final byte[] buffer = new byte[BUFFER_SIZE];
    private int readPosition;
    private int count;
    private boolean finished; // The extraction has ended
    private boolean closed; // The reader closed the stream
    private IOException error; // Why the extraction failed, thrown after the data read before

    /**
     * Open a stream over the content of an item; for encrypted items see {@link #open(IInArchive, int, String)}.
     *
     * @param inArchive
     *            the opened archive
     * @param index
     *            index of the item
     * @return the stream; must be closed
     * @throws SevenZipException
     *             if the index is out of range or the archive is closed
     * @throws IllegalStateException
     *             if another item stream of the archive is open
     */
    public static ArchiveItemInputStream open(IInArchive inArchive, int index) throws SevenZipException {
        return open(inArchive, index, null);
    }

    /**
     * Open a stream over the content of an encrypted item.
     *
     * @param inArchive
     *            the opened archive
     * @param index
     *            index of the item
     * @param password
     *            password of the item, <code>null</code> if the item isn't encrypted
     * @return the stream; must be closed
     * @throws SevenZipException
     *             if the index is out of range or the archive is closed
     * @throws IllegalStateException
     *             if another item stream of the archive is open
     */
    public static ArchiveItemInputStream open(IInArchive inArchive, int index, String password)
            throws SevenZipException {
        int numberOfItems = inArchive.getNumberOfItems();
        if (index < 0 || index >= numberOfItems) {
            throw new SevenZipException("Index out of range. Index: " + index + ", NumberOfItems: " + numberOfItems);
        }
        if (!OPEN_ARCHIVES.add(inArchive)) {
            throw new IllegalStateException("Another item stream of this archive is open. Extractions of one archive "
                    + "run one at a time: close the other item stream first.");
        }
        ArchiveItemInputStream stream = new ArchiveItemInputStream(inArchive, index, password);
        stream.extractionThread.start();
        return stream;
    }

    private ArchiveItemInputStream(IInArchive inArchive, int index, String password) {
        this.inArchive = inArchive;
        this.index = index;
        final IArchiveExtractCallback callback = password == null ? new ExtractCallback()
                : new ExtractCallbackWithPassword(password);
        extractionThread = new Thread("7-Zip-JBinding ArchiveItemInputStream, item " + index) {
            @Override
            public void run() {
                extract(callback);
            }
        };
        extractionThread.setDaemon(true);
    }

    private void extract(IArchiveExtractCallback callback) {
        IOException failure = null;
        try {
            inArchive.extract(new int[] { index }, false, callback);
            ExtractOperationResult result = ((ExtractCallback) callback).result;
            if (result != ExtractOperationResult.OK) {
                failure = new IOException("Extraction of item " + index + " failed: " + result);
            }
        } catch (Throwable throwable) {
            failure = new IOException("Extraction of item " + index + " failed", throwable);
        } finally {
            synchronized (this) {
                finished = true;
                error = failure;
                notifyAll();
            }
            // The extraction no longer holds the archive: another item stream may be opened
            OPEN_ARCHIVES.remove(inArchive);
        }
    }

    private class ExtractCallback implements IArchiveExtractCallback {
        ExtractOperationResult result;

        public ISequentialOutStream getStream(int itemIndex, ExtractAskMode extractAskMode) {
            return extractAskMode == ExtractAskMode.EXTRACT ? new BufferWriter() : null;
        }

        public void prepareOperation(ExtractAskMode extractAskMode) {
        }

        public void setOperationResult(ExtractOperationResult extractOperationResult) {
            result = extractOperationResult;
        }

        public void setTotal(long total) {
        }

        public void setCompleted(long complete) {
        }
    }

    private class ExtractCallbackWithPassword extends ExtractCallback implements ICryptoGetTextPassword {
        private final String password;

        ExtractCallbackWithPassword(String password) {
            this.password = password;
        }

        public String cryptoGetTextPassword() {
            return password;
        }
    }

    /** Copies the data into the ring buffer, waiting while it is full */
    private class BufferWriter implements IReusableBufferOutStream {
        public int write(byte[] reusedBuffer, int offset, int length) throws SevenZipException {
            int written = 0;
            synchronized (ArchiveItemInputStream.this) {
                while (written < length) {
                    while (count == BUFFER_SIZE && !closed) {
                        try {
                            ArchiveItemInputStream.this.wait();
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            throw new SevenZipException("Extraction interrupted", e);
                        }
                    }
                    if (closed) {
                        throw new SevenZipException("ArchiveItemInputStream closed");
                    }
                    int writePosition = (readPosition + count) % BUFFER_SIZE;
                    int chunk = Math.min(length - written,
                            Math.min(BUFFER_SIZE - count, BUFFER_SIZE - writePosition));
                    System.arraycopy(reusedBuffer, offset + written, buffer, writePosition, chunk);
                    count += chunk;
                    written += chunk;
                    ArchiveItemInputStream.this.notifyAll();
                }
            }
            return length;
        }
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public int read() throws IOException {
        byte[] oneByte = new byte[1];
        int read = read(oneByte, 0, 1);
        return read == -1 ? -1 : oneByte[0] & 0xFF;
    }

    /**
     * {@inheritDoc}
     *
     * @throws IOException
     *             if the extraction failed (after the data extracted before the failure was read), the stream is
     *             closed or the thread was interrupted while waiting for data ({@link InterruptedIOException})
     */
    @Override
    public synchronized int read(byte[] b, int off, int len) throws IOException {
        if (off < 0 || len < 0 || len > b.length - off) {
            throw new IndexOutOfBoundsException();
        }
        while (count == 0 && !finished && !closed) {
            try {
                wait();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new InterruptedIOException("Interrupted while waiting for the extraction of item " + index);
            }
        }
        if (closed) {
            throw new IOException("Stream closed");
        }
        if (len == 0) {
            return 0;
        }
        if (count == 0) {
            if (error != null) {
                throw error;
            }
            return -1;
        }
        int chunk = Math.min(len, Math.min(count, BUFFER_SIZE - readPosition));
        System.arraycopy(buffer, readPosition, b, off, chunk);
        readPosition = (readPosition + chunk) % BUFFER_SIZE;
        count -= chunk;
        notifyAll();
        return chunk;
    }

    /**
     * Bytes that can be read without waiting for the extraction.
     */
    @Override
    public synchronized int available() throws IOException {
        if (closed) {
            throw new IOException("Stream closed");
        }
        return count;
    }

    /**
     * Close the stream. An unfinished extraction is stopped; returns when the background thread has ended, so the
     * archive is free for other extractions (and can be closed) afterwards. An extraction error not thrown by
     * <code>read()</code> yet isn't thrown here.
     *
     * @throws InterruptedIOException
     *             if the thread was interrupted while waiting for the background thread; the stream is closed anyway
     *             and the background thread ends soon
     */
    @Override
    public void close() throws IOException {
        synchronized (this) {
            closed = true;
            notifyAll();
        }
        try {
            extractionThread.join();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("Interrupted while waiting for the end of the extraction of item " + index);
        }
    }
}
