package net.sf.sevenzipjbinding;

import java.io.Closeable;

/**
 * Interface used to operate with a sequential input stream.
 * <p>
 * <b>Threading:</b> 7-Zip-JBinding may call this method on threads created by 7-Zip, for example during multithreaded
 * 7z or zip compression and LZMA2 decompression, not only on the thread that called the binding. Streams of different
 * archive items may be used concurrently, each from its own thread. Don't rely on the identity of the calling thread or
 * on thread-confined resources such as {@link ThreadLocal} values. Such a thread gets the context class loader of the
 * thread that called 7-Zip-JBinding.
 *
 * @author Boris Brodski
 * @since 4.65-1
 */
public interface ISequentialInStream extends Closeable {
    /**
     * Reads at least 1 and maximum <code>reusedBuffer.length</code> bytes from the in-stream into
     * <code>reusedBuffer</code>. If <code>reusedBuffer.length == 0</code> 0 should be returned. If
     * <code>reusedBuffer.length != 0</code>, then return value 0 indicates end-of-stream (EOF). This means no more bytes
     * can be read from the stream. <br>
     * This function is allowed to read fewer than the number of remaining bytes in the stream and fewer than
     * <code>reusedBuffer.length</code>. You must call the <code>read()</code> function in a loop if you need an exact
     * amount of data.<br>
     * <br>
     * <i>Note:</i> the array belongs to 7-Zip-JBinding and is passed again to the following calls (since 26.06-2.5, to
     * avoid one new array per chunk, issue #104). Only fill it: don't keep a reference to it and don't use it after
     * this method has returned.<br>
     * <br>
     * <i>Note:</i> unlike {@link java.io.InputStream#read(byte[])}, the end of the stream is signaled with 0, not with
     * -1. A negative return value or a value greater than <code>reusedBuffer.length</code> breaks the contract: the
     * current operation fails with a {@link SevenZipException}.<br>
     * <br>
     * <i>Note:</i> depending on the archive format and the data size this method may be called from different threads.
     * Synchronized implementation may be required.
     * 
     * 
     * @param reusedBuffer
     *            buffer to read the data into, reused for the following calls
     * 
     * @return number of bytes read into the <code>reusedBuffer</code> array; 0 indicates end of stream.
     * 
     * @throws SevenZipException
     *             in error case. If this method ends with an exception, the current operation will be reported to 7-Zip
     *             as failed. There is no guarantee that no further callback methods will be called. The
     *             first and last thrown exceptions will be saved and thrown later on from the originally called method
     *             such as <code>IInArchive.extract()</code> or <code>SevenZip.openInArchive()</code>. Up to
     *             four exceptions depending on the situation can be saved for further analysis. See
     *             {@link SevenZipException} and {@link SevenZipException#printStackTraceExtended()} for details.
     */
    public int read(byte[] reusedBuffer) throws SevenZipException;
}
