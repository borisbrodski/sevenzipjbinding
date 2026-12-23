package net.sf.sevenzipjbinding;

import java.io.Closeable;
import java.util.Arrays;

import net.sf.sevenzipjbinding.simple.ISimpleInArchive;

/**
 * This interface provides functionality to query archive and archive-item parameters, and to extract item content. <br>
 * <br>
 * Standard way to get implementation is to use {@link SevenZip}.<br>
 * <br>
 * The last call should be a call to the method {@link IInArchive#close()}. After this call no more methods should be
 * called.
 * 
 * @author Boris Brodski
 * @since 4.65-1
 * 
 */
public interface IInArchive extends Closeable {
    /**
     * Close archive. This method should be the last one called on the implementation of this interface. After this call
     * every other method throws a {@link SevenZipException} ("InArchive closed").
     * <p>
     * Calls to this archive are serialized against <code>close()</code>: if another thread is still inside a method of
     * this archive (or of its connected out-archive), <code>close()</code> waits for that call to return, and a call
     * that starts afterwards throws instead of touching the closed archive. Reading properties from several threads at
     * once is fine. Extractions and updates of the connected out-archive run one at a time: they share the position of
     * the archive stream, so a second one waits until the running one returns (since 26.06-2.5; before, concurrent
     * extractions read wrong data). Property reads don't wait for a running extraction. A callback may start another
     * extraction on the thread running the extraction, but not on one of 7-Zip's worker threads (see
     * {@link #setThreadCount(int)}): that waits forever. <code>close()</code> must not be called from a
     * callback of this archive (on the thread running the extraction or update): it throws a
     * {@link SevenZipException} instead of deadlocking.
     *
     * @throws SevenZipException
     *             7-Zip or 7-Zip-JBinding error occurs. Use {@link SevenZipException#printStackTraceExtended()} to get
     *             stack traces of this SevenZipException and of all thrown 'caused by' exceptions.
     */
    public void close() throws SevenZipException;

    /**
     * Returns count of items in archive. Depending on archive type directories are considered to be items or not.
     * 
     * @return count of items in archive
     * @throws SevenZipException
     *             7-Zip or 7-Zip-JBinding error occurs. Use {@link SevenZipException#printStackTraceExtended()} to get
     *             stack traces of this SevenZipException and of all thrown 'caused by' exceptions.
     */
    public int getNumberOfItems() throws SevenZipException;

    /**
     * Get value of property <code>propID</code> of the item with the index <code>index</code>.<br>
     * <br>
     * <i>NOTE:</i> Some properties may only be available after the extraction operation completes.<br>
     * Example: PACKED_SIZE of the LZMA archives.
     * 
     * @param index
     *            index of item to get property value. 0 - first archive item.
     * @param propID
     *            property to get value of
     * @return value of property <code>propID</code> of item with index <code>index</code>
     * 
     * @throws SevenZipException
     *             7-Zip or 7-Zip-JBinding error occurs. Use {@link SevenZipException#printStackTraceExtended()} to get
     *             stack traces of this SevenZipException and of all thrown 'caused by' exceptions.
     */
    public Object getProperty(int index, PropID propID) throws SevenZipException;

    /**
     * Return property content in human readable form. Example for {@link PropID#ATTRIBUTES}: <code>D</code> for a
     * directory.
     * 
     * @param index
     *            index of item in archive to get property of. 0 - first archive item.
     * @param propID
     *            property to return
     * @return property <code>propID</code> of item with id <code>index</code> in human readable form.
     * 
     * @throws SevenZipException
     *             7-Zip or 7-Zip-JBinding error occurs. Use {@link SevenZipException#printStackTraceExtended()} to get
     *             stack traces of this SevenZipException and of all thrown 'caused by' exceptions.
     */
    public String getStringProperty(int index, PropID propID) throws SevenZipException;

    /**
     * Extract archive items with indices <code>indices</code>. <br>
     * Note: passing a sorted <code>indices</code> array is more efficient. However, it is not recommended to manually
     * sort the indices with something like {@link Arrays#sort(int[])} unless you can do it faster than a generic sort
     * algorithm: <code>O(n*log(n))</code>.
     * 
     * @param indices
     *            (optional) array of indices of archive items to extract.<br>
     *            <code>null</code> - all archive items.
     * 
     * @param testMode
     *            <code>true</code> - test archive items only<br>
     *            <code>false</code> - extract archive items
     * 
     * @param extractCallback
     *            extraction callback object. Optional implementation of {@link ICryptoGetTextPassword}.
     * 
     * @throws SevenZipException
     *             7-Zip or 7-Zip-JBinding error occurs. Use {@link SevenZipException#printStackTraceExtended()} to get
     *             stack traces of this SevenZipException and of all thrown 'caused by' exceptions.
     */
    public void extract(int[] indices, boolean testMode, IArchiveExtractCallback extractCallback)
            throws SevenZipException;

    /**
     * Extract one item from archive. Multiple calls of this method are inefficient for some archive types.
     * 
     * @param index
     *            index of the item to extract. 0 - first archive item.
     * @param outStream
     *            sequential output stream to get content of the item
     * @return result status of the extraction
     * 
     * @throws SevenZipException
     *             7-Zip or 7-Zip-JBinding error occurs. Use {@link SevenZipException#printStackTraceExtended()} to get
     *             stack traces of this SevenZipException and of all thrown 'caused by' exceptions.
     */
    public ExtractOperationResult extractSlow(int index, ISequentialOutStream outStream) throws SevenZipException;

    /**
     * Extract one item from archive. Multiple calls of this method are inefficient for some archive types.
     * 
     * @param index
     *            index of the item to extract. 0 - first archive item.
     * @param outStream
     *            sequential output stream to get content of the item
     * @param password
     *            password to use
     * @return result status of the extraction
     * 
     * @throws SevenZipException
     *             7-Zip or 7-Zip-JBinding error occurs. Use {@link SevenZipException#printStackTraceExtended()} to get
     *             stack traces of this SevenZipException and of all thrown 'caused by' exceptions.
     */
    public ExtractOperationResult extractSlow(int index, ISequentialOutStream outStream, String password)
            throws SevenZipException;

    /**
     * Set the maximum number of threads 7-Zip may use to <b>extract</b> items of this archive, the way
     * {@link IOutFeatureSetMultithreading#setThreadCount(int)} does for compression. Takes effect for every following
     * {@link #extract(int[], boolean, IArchiveExtractCallback)} and <code>extractSlow()</code> call.
     * <p>
     * 7-Zip decodes multi-block LZMA2 (7z, xz) on its own worker threads and runs the coders of a 7z folder with a
     * filter (BCJ, BCJ2) on threads of its coder mixer; {@link IArchiveExtractCallback}, the {@link ISequentialOutStream}
     * and the archive's {@link IInStream} are then called from those threads. The thread count also limits the decoder
     * threads of bzip2 and of zip items. With a thread count of <code>1</code> extraction runs single-threaded and every
     * callback runs on the thread that called <code>extract()</code>. Use it if your callbacks use thread-confined
     * resources (<code>ThreadLocal</code>s, JDBC connections, UI toolkits).
     * <p>
     * Formats without multi-threaded decoding (tar, gzip, iso, ...) accept and ignore the call, like 7-Zip's
     * <code>-mmt</code> switch. Multi-threaded LZMA2 decoding is also limited by the available memory, so 7-Zip may
     * decode single-threaded although more threads are allowed.
     * <p>
     * In a 7z archive the thread count of extraction and compression is one setting. If the connected out-archive
     * ({@link #getConnectedOutArchive7z()}) sets no thread count of its own, an update uses this one, for compression
     * as well as for decoding the existing data.
     *
     * @param threadCount
     *            maximum number of threads,<br>
     *            <code>1</code> - single-threaded, every callback on the calling thread,<br>
     *            <code>0</code> - match the count of available processors,<br>
     *            <code>-1</code> - 7-Zip default (the count of available processors)
     * @throws IllegalArgumentException
     *             <code>threadCount</code> is less than <code>-1</code>
     * @throws SevenZipException
     *             the archive is closed
     * @since 26.06-2.4
     */
    public void setThreadCount(int threadCount) throws SevenZipException;

    /**
     * Get value of archive property <code>propID</code>.
     * 
     * @param propID
     *            property to get value of
     * @return value of archive property <code>propID</code>
     * 
     * @throws SevenZipException
     *             7-Zip or 7-Zip-JBinding error occurs. Use {@link SevenZipException#printStackTraceExtended()} to get
     *             stack traces of this SevenZipException and of all thrown 'caused by' exceptions.
     */
    public Object getArchiveProperty(PropID propID) throws SevenZipException;

    /**
     * Return property value in human readable form.
     * 
     * @param propID
     *            property to return
     * @return property <code>propID</code> of archive in human readable form.
     * 
     * @throws SevenZipException
     *             7-Zip or 7-Zip-JBinding error occurs. Use {@link SevenZipException#printStackTraceExtended()} to get
     *             stack traces of this SevenZipException and of all thrown 'caused by' exceptions.
     */
    public String getStringArchiveProperty(PropID propID) throws SevenZipException;

    /**
     * Return count of properties of each archive item
     * 
     * @return count of properties of each archive item
     * 
     * @throws SevenZipException
     *             7-Zip or 7-Zip-JBinding error occurs. Use {@link SevenZipException#printStackTraceExtended()} to get
     *             stack traces of this SevenZipException and of all thrown 'caused by' exceptions.
     */
    public int getNumberOfProperties() throws SevenZipException;

    /**
     * Get information about archive item property with index <code>index</code>.
     * 
     * @see #getNumberOfProperties()
     * @param index
     *            property index
     * @return information about property of archive item
     * 
     * @throws SevenZipException
     *             7-Zip or 7-Zip-JBinding error occurs. Use {@link SevenZipException#printStackTraceExtended()} to get
     *             stack traces of this SevenZipException and of all thrown 'caused by' exceptions.
     */
    public PropertyInfo getPropertyInfo(int index) throws SevenZipException;

    /**
     * Get count of properties of archive
     * 
     * @return count of properties of archive
     * @throws SevenZipException
     *             7-Zip or 7-Zip-JBinding error occurs. Use {@link SevenZipException#printStackTraceExtended()} to get
     *             stack traces of this SevenZipException and of all thrown 'caused by' exceptions.
     */
    public int getNumberOfArchiveProperties() throws SevenZipException;

    /**
     * Get information about archive property with index <code>index</code>.<br>
     * 
     * @see #getNumberOfArchiveProperties()
     * 
     * @param index
     *            property index
     * @return information about archive property
     * 
     * @throws SevenZipException
     *             7-Zip or 7-Zip-JBinding error occurs. Use {@link SevenZipException#printStackTraceExtended()} to get
     *             stack traces of this SevenZipException and of all thrown 'caused by' exceptions.
     */
    public PropertyInfo getArchivePropertyInfo(int index) throws SevenZipException;

    /**
     * Return simple 7-Zip interface for the archive
     * 
     * @return simple 7-Zip interface for the archive
     */
    public ISimpleInArchive getSimpleInterface();

    /**
     * Return archive format of the opened archive.
     * 
     * @return archive format of the opened archive
     */
    public ArchiveFormat getArchiveFormat();

    /**
     * Get an instance of {@link IOutUpdateArchive} connected to the current archive. This is a part of the archive-format-independent API. The new instance allows modification of the currently opened archive. Multiple calls of this method return the same instance. Closing the returned instance of {@link IOutUpdateArchive} isn't
     * necessary, since it will be closed automatically. This happens when the parent instance of the {@link IInArchive}
     * gets closed. Calls to the {@link IOutArchive#close()} methods of such connected instances will be ignored.
     * 
     * @return an instance of the {@link IOutUpdateArchive} interface
     * 
     * @throws SevenZipException
     *             7-Zip or 7-Zip-JBinding error occurs. Use {@link SevenZipException#printStackTraceExtended()} to get
     *             stack traces of this SevenZipException and of all thrown 'caused by' exceptions.
     *
     * @since 9.20-2.00
     */
    public IOutUpdateArchive<IOutItemAllFormats> getConnectedOutArchive() throws SevenZipException;

    /**
     * Get an instance of {@link IOutUpdateArchive7z} connected to the current archive. This is a part of the archive-format-specific API. The new instance only allows modification of the currently opened 7z archive. Multiple calls of this method return the same instance. Closing the returned instance of {@link IOutUpdateArchive7z} isn't
     * necessary, since it will be closed automatically. This happens when the parent instance of the {@link IInArchive}
     * gets closed. Calls to the {@link IOutArchive#close()} methods of such connected instances will be ignored.
     * 
     * @return an instance of the {@link IOutUpdateArchive} interface
     * 
     * @throws SevenZipException
     *             7-Zip or 7-Zip-JBinding error occurs. Use {@link SevenZipException#printStackTraceExtended()} to get
     *             stack traces of this SevenZipException and of all thrown 'caused by' exceptions.
     *
     * @since 9.20-2.00
     */
    public IOutUpdateArchive7z getConnectedOutArchive7z() throws SevenZipException;

    /**
     * Get an instance of {@link IOutUpdateArchiveZip} connected to the current archive. This is a part of the archive-format-specific API. The new instance only allows modification of the currently opened Zip archive. Multiple calls of this method return the same instance. Closing the returned instance of {@link IOutUpdateArchiveZip} isn't
     * necessary, since it will be closed automatically. This happens when the parent instance of the {@link IInArchive}
     * gets closed. Calls to the {@link IOutArchive#close()} methods of such connected instances will be ignored.
     * 
     * @return an instance of the {@link IOutUpdateArchive} interface
     * 
     * @throws SevenZipException
     *             7-Zip or 7-Zip-JBinding error occurs. Use {@link SevenZipException#printStackTraceExtended()} to get
     *             stack traces of this SevenZipException and of all thrown 'caused by' exceptions.
     *
     * @since 9.20-2.00
     */
    public IOutUpdateArchiveZip getConnectedOutArchiveZip() throws SevenZipException;

    /**
     * Get an instance of {@link IOutUpdateArchiveTar} connected to the current archive. This is a part of the archive-format-specific API. The new instance only allows modification of the currently opened Tar archive. Multiple calls of this method return the same instance. Closing the returned instance of {@link IOutUpdateArchiveTar} isn't
     * necessary, since it will be closed automatically. This happens when the parent instance of the {@link IInArchive}
     * gets closed. Calls to the {@link IOutArchive#close()} methods of such connected instances will be ignored.
     * 
     * @return an instance of the {@link IOutUpdateArchive} interface
     * 
     * @throws SevenZipException
     *             7-Zip or 7-Zip-JBinding error occurs. Use {@link SevenZipException#printStackTraceExtended()} to get
     *             stack traces of this SevenZipException and of all thrown 'caused by' exceptions.
     *
     * @since 9.20-2.00
     */
    public IOutUpdateArchiveTar getConnectedOutArchiveTar() throws SevenZipException;

    /**
     * Get an instance of {@link IOutUpdateArchiveGZip} connected to the current archive. This is a part of the archive-format-specific API. The new instance only allows modification of the currently opened GZip archive. Multiple calls of this method return the same instance. Closing the returned instance of {@link IOutUpdateArchiveGZip} 
     * isn't necessary, since it will be closed automatically. This happens when the parent instance of the
     * {@link IInArchive} gets closed. Calls to the {@link IOutArchive#close()} methods of such connected instances will
     * be ignored.
     * 
     * @return an instance of the {@link IOutUpdateArchive} interface
     * 
     * @throws SevenZipException
     *             7-Zip or 7-Zip-JBinding error occurs. Use {@link SevenZipException#printStackTraceExtended()} to get
     *             stack traces of this SevenZipException and of all thrown 'caused by' exceptions.
     *
     * @since 9.20-2.00
     */
    public IOutUpdateArchiveGZip getConnectedOutArchiveGZip() throws SevenZipException;

    /**
     * Get an instance of {@link IOutUpdateArchiveBZip2} connected to the current archive. This is a part of the archive-format-specific API. The new instance only allows modification of the currently opened BZip2 archive. Multiple calls of this method return the same instance. Closing the returned instance of {@link IOutUpdateArchiveBZip2}
     * isn't necessary, since it will be closed automatically. This happens when the parent instance of the
     * {@link IInArchive} gets closed. Calls to the {@link IOutArchive#close()} methods of such connected instances will
     * be ignored.
     * 
     * @return an instance of the {@link IOutUpdateArchive} interface
     * 
     * @throws SevenZipException
     *             7-Zip or 7-Zip-JBinding error occurs. Use {@link SevenZipException#printStackTraceExtended()} to get
     *             stack traces of this SevenZipException and of all thrown 'caused by' exceptions.
     *
     * @since 9.20-2.00
     */
    public IOutUpdateArchiveBZip2 getConnectedOutArchiveBZip2() throws SevenZipException;

    /**
     * Get an instance of {@link IOutUpdateArchiveXz} connected to the current archive. This is a part of the archive-format-specific API. The new instance only allows modification of the currently opened Xz archive. Multiple calls of this method return the same instance. Closing the returned instance of {@link IOutUpdateArchiveXz}
     * isn't necessary, since it will be closed automatically. This happens when the parent instance of the
     * {@link IInArchive} gets closed. Calls to the {@link IOutArchive#close()} methods of such connected instances will
     * be ignored.
     *
     * @return an instance of the {@link IOutUpdateArchive} interface
     *
     * @throws SevenZipException
     *             7-Zip or 7-Zip-JBinding error occurs. Use {@link SevenZipException#printStackTraceExtended()} to get
     *             stack traces of this SevenZipException and of all thrown 'caused by' exceptions.
     *
     * @since 23.01-2.2
     */
    public IOutUpdateArchiveXz getConnectedOutArchiveXz() throws SevenZipException;
}
