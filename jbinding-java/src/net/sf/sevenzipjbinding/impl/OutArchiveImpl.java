package net.sf.sevenzipjbinding.impl;

import java.io.IOException;
import java.io.PrintStream;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;

import net.sf.sevenzipjbinding.ArchiveFormat;
import net.sf.sevenzipjbinding.IInArchive;
import net.sf.sevenzipjbinding.IOutArchive;
import net.sf.sevenzipjbinding.IOutCreateCallback;
import net.sf.sevenzipjbinding.IOutItemBase;
import net.sf.sevenzipjbinding.ISequentialOutStream;
import net.sf.sevenzipjbinding.SevenZipException;

/**
 * Common archive create and update class.
 *
 * @param <T>
 *            the type of the item callback implementation
 *
 * @see OutArchive7zImpl
 * @see OutArchiveZipImpl
 * @see OutArchiveGZipImpl
 * @see OutArchiveBZip2Impl
 * @see OutArchiveTarImpl
 * @see OutArchiveXzImpl
 *
 * @author Boris Brodski
 * @since 9.20-2.00
 */
// TODO null check all parameters: If null slips through into native code there will be no NPE :(
public class OutArchiveImpl<T extends IOutItemBase> implements IOutArchive<T> {

    private long jbindingSession;
    private long sevenZipArchiveInstance;

    /**
     * Instance of {@link IInArchive} for connected OutArchives.
     */
    private IInArchive inArchive;

    /**
     * Archive format enum value.
     */
    private ArchiveFormat archiveFormat;

    private Boolean headerEncryption;
    private int compressionLevel = -1;
    private int threadCount = -1;
    private long dictionarySize = -1;
    private boolean propertiesApplied;
    private PrintStream tracePrintStream;
    private boolean trace; // Read by native code

    /**
     * See {@link InArchiveImpl}: read lock around every native call, write lock in {@link #close()}. A connected
     * out-archive uses the lock of its in-archive, since it shares the native session with it.
     */
    private ReentrantReadWriteLock lock = new ReentrantReadWriteLock();
    private boolean closed; // Guarded by lock

    /**
     * See {@link InArchiveImpl}: serializes the updates (and, for a connected out-archive, the extractions of its
     * in-archive, which read the same archive stream). Taken before the read lock.
     */
    private ReentrantLock operationLock = new ReentrantLock();

    protected void setInArchive(IInArchive inArchive) {
        this.inArchive = inArchive;
        lock = ((InArchiveImpl) inArchive).getLock();
        operationLock = ((InArchiveImpl) inArchive).getOperationLock();
    }

    /**
     * Properties set by name ({@link #setProperty(String, String)}): upper case name -&gt; {name, value}, in the order
     * they were first set.
     */
    private final Map<String, String[]> properties = new LinkedHashMap<String, String[]>();

    /**
     * {@inheritDoc}
     */
    public void setProperty(String name, String value) {
        if (name == null || name.length() == 0 || name.indexOf('=') != -1) {
            throw new IllegalArgumentException("Invalid property name: '" + name + "'");
        }
        String key = name.toUpperCase(Locale.ROOT);
        if (value == null) {
            properties.remove(key);
        } else if (properties.containsKey(key)) {
            properties.get(key)[1] = value; // Keeps its place
            properties.get(key)[0] = name;
        } else {
            properties.put(key, new String[] { name, value });
        }
    }

    protected void featureSetHeaderEncryption(boolean enabled) {
        this.headerEncryption = Boolean.valueOf(enabled);
    }

    protected void featureSetLevel(int compressionLevel) {
        this.compressionLevel = compressionLevel;
    }

    protected void featureSetThreadCount(int threadCount) {
        this.threadCount = threadCount;
    }

    protected void featureSetDictionarySize(long dictionarySize) {
        if (dictionarySize != -1 && dictionarySize <= 0) {
            throw new IllegalArgumentException("Dictionary size must be positive or -1 (default): " + dictionarySize);
        }
        this.dictionarySize = dictionarySize;
    }

    protected void applyFeatures() throws SevenZipException {
        applyFeatures(null, false);
    }

    /**
     * Apply all configured output properties in one native call. 7-Zip resets
     * its complete property set on every ISetProperties.setProperties() call,
     * so applying these settings separately makes each setting erase the ones
     * that preceded it.
     */
    protected final void applyFeatures(String solidBlockSpec, boolean solidBlockSpecDefined)
            throws SevenZipException {
        lockForCall();
        Throwable thrown = null;
        try {
            int headerEncryptionValue = -1;
            if (headerEncryption != null) {
                headerEncryptionValue = headerEncryption.booleanValue() ? 1 : 0;
            }
            String dictionarySizeSpec = null;
            // Level 0 means no compression (Copy). With a dictionary size 7-Zip would compress with LZMA2 instead.
            if (dictionarySize != -1 && compressionLevel != 0) {
                // The 'b' suffix makes 7-Zip read the value as bytes. A plain number would be read as a power of two.
                dictionarySizeSpec = dictionarySize + "b";
            }
            // In 7-Zip one thread count serves extraction and compression of an archive object. Without an own one,
            // a connected out-archive keeps the one set for extraction (IInArchive.setThreadCount()).
            int effectiveThreadCount = threadCount;
            if (effectiveThreadCount < 0 && inArchive != null) {
                effectiveThreadCount = ((InArchiveImpl) inArchive).getThreadCount();
            }
            String[] propertyNames = new String[properties.size()];
            String[] propertyValues = new String[properties.size()];
            int i = 0;
            for (String[] property : properties.values()) {
                propertyNames[i] = property[0];
                propertyValues[i++] = property[1];
            }
            boolean anyPropertySet = compressionLevel != -1 || headerEncryptionValue != -1 || effectiveThreadCount >= 0
                    || solidBlockSpecDefined || dictionarySizeSpec != null || propertyNames.length > 0;
            // 7-Zip keeps the properties until the next call. If an earlier operation on this archive object sent some,
            // an empty property list is still needed to reset them to the defaults.
            if (anyPropertySet || propertiesApplied) {
                // A failing call may still have applied the properties before the rejected one
                propertiesApplied = true;
                if (inArchive != null) {
                    // Also a failing call replaces the property set the in-archive sent for extraction
                    ((InArchiveImpl) inArchive).outArchivePropertiesApplied(effectiveThreadCount);
                }
                nativeSetProperties(compressionLevel, headerEncryptionValue, effectiveThreadCount, solidBlockSpec,
                        solidBlockSpecDefined, dictionarySizeSpec, propertyNames, propertyValues);
                propertiesApplied = anyPropertySet;
            }
        } catch (Throwable t) {
            thrown = t;
            throw t;
        } finally {
            unlockAfterCall(thrown);
        }
    }

    /**
     * {@inheritDoc}
     */
    public ArchiveFormat getArchiveFormat() {
        return archiveFormat;
    }

    protected void setArchiveFormat(ArchiveFormat archiveFormat) {
        this.archiveFormat = archiveFormat;
    }

    private native void nativeSetProperties(int compressionLevel, int headerEncryption, int threadCount,
            String solidBlockSpec, boolean solidBlockSpecDefined, String dictionarySizeSpec, String[] propertyNames,
            String[] propertyValues) throws SevenZipException;

    private native void nativeUpdateItems(ISequentialOutStream outStream, int numberOfItems,
            Object archiveUpdateCallback) throws SevenZipException;

    /**
     * {@inheritDoc}
     */
    public void close() throws IOException {
        if (lock.getReadHoldCount() > 0) {
            // A read-to-write upgrade would deadlock
            throw new SevenZipException("OutArchive can't be closed from within a callback of this archive");
        }
        lock.writeLock().lock();
        Throwable thrown = null;
        try {
            if (closed) {
                return;
            }
            closed = true;
            if (inArchive != null) {
                return; // In case of connected OutArchive no explicit closing necessary.
            }
            nativeClose();
        } catch (Throwable t) {
            thrown = t;
            throw t;
        } finally {
            InArchiveImpl.unlock(lock.writeLock(), thrown);
        }
    }

    private native void nativeClose() throws SevenZipException;

    /**
     * {@inheritDoc}
     */
    public void updateItems(ISequentialOutStream outStream, int numberOfItems, IOutCreateCallback<T> outUpdateCallback)
            throws SevenZipException {
        lockForOperation();
        Throwable thrown = null;
        try {
            doUpdateItems(outStream, numberOfItems, outUpdateCallback);
        } catch (Throwable t) {
            thrown = t;
            throw t;
        } finally {
            unlockAfterOperation(thrown);
        }
    }

    private void doUpdateItems(ISequentialOutStream outStream, int numberOfItems,
            IOutCreateCallback<?> archiveCreateCallback) throws SevenZipException {
        applyFeatures();
        nativeUpdateItems(outStream, numberOfItems, archiveCreateCallback);
    }

    /**
     * {@inheritDoc}
     */
    public void createArchive(ISequentialOutStream outStream, int numberOfItems,
            IOutCreateCallback<? extends T> outCreateCallback) throws SevenZipException {
        lockForOperation();
        Throwable thrown = null;
        try {
            doUpdateItems(outStream, numberOfItems, outCreateCallback);
        } catch (Throwable t) {
            thrown = t;
            throw t;
        } finally {
            unlockAfterOperation(thrown);
        }
    }

    /**
     * {@inheritDoc}
     */
    public IInArchive getConnectedInArchive() {
        return inArchive;
    }

    // Called by native code
    private final void traceMessage(String message) {
        if (trace) {
            if (tracePrintStream == null) {
                System.out.println(message);
            } else {
                tracePrintStream.println(message);
            }
        }
    }

    /**
     * {@inheritDoc}
     */
    public void setTracePrintStream(PrintStream tracePrintStream) {
        this.tracePrintStream = tracePrintStream;
    }

    /**
     * {@inheritDoc}
     */
    public PrintStream getTracePrintStream() {
        return tracePrintStream;
    }

    /**
     * {@inheritDoc}
     */
    public void setTrace(boolean trace) {
        this.trace = trace;
    }

    /**
     * {@inheritDoc}
     */
    public boolean isTrace() {
        return trace;
    }

    /**
     * Take the read lock for a call into the native code and check that this archive and, for a connected out-archive,
     * the in-archive are still open. On return the read lock is held and {@link #unlockAfterCall(Throwable)} must be called
     * (<code>finally</code>).
     */
    private void lockForCall() throws SevenZipException {
        if (inArchive != null) {
            ((InArchiveImpl) inArchive).lockForCall(); // Same lock
        } else {
            lock.readLock().lock();
        }
        if (closed) {
            lock.readLock().unlock();
            throw new SevenZipException("OutArchive closed");
        }
    }

    /**
     * Take the operation lock, then the read lock as {@link #lockForCall()}. On return both locks are held and
     * {@link #unlockAfterOperation(Throwable)} must be called (<code>finally</code>).
     */
    private void lockForOperation() throws SevenZipException {
        operationLock.lock();
        boolean locked = false;
        try {
            lockForCall();
            locked = true;
        } finally {
            if (!locked) {
                operationLock.unlock();
            }
        }
    }

    /**
     * Release the locks taken by {@link #lockForOperation()}.
     */
    private void unlockAfterOperation(Throwable thrown) {
        try {
            unlockAfterCall(thrown);
        } finally {
            InArchiveImpl.unlock(operationLock, thrown);
        }
    }

    /**
     * Release the read lock taken by {@link #lockForCall()}; <code>thrown</code> is the exception leaving the native
     * call or <code>null</code>, see {@link InArchiveImpl#unlock(java.util.concurrent.locks.Lock, Throwable)}.
     */
    private void unlockAfterCall(Throwable thrown) {
        InArchiveImpl.unlock(lock.readLock(), thrown);
    }
}
