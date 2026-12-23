#ifndef REUSABLEBYTEARRAY_H_
#define REUSABLEBYTEARRAY_H_

#include "JBindingTools.h"

/**
 * One Java byte[] kept by a stream for its chunks instead of a new array per call (issues #69, #104).
 * <p>
 * Thread-safe without holding a lock while Java code runs: a call takes the array out of the cache (take()), uses it
 * and puts it back (giveBack()). A call running at the same time (two extract() calls on one archive read the same
 * archive stream) finds the cache empty and gets an array of its own. So an array is never used by two calls at once
 * and never deleted while in use.
 */
class ReusableByteArray {
    PlatformCriticalSection _criticalSection;
    jbyteArray _cached; // Global reference or NULL
    jsize _cachedLength;

    ReusableByteArray(ReusableByteArray const &);
    ReusableByteArray & operator=(ReusableByteArray const &);
public:
    ReusableByteArray() :
        _cached(NULL), _cachedLength(0) {
    }

    /** Whether an array is cached: only then the owner needs a JNIEnv to release() it */
    bool isEmpty() const {
        return _cached == NULL;
    }

    /**
     * Release the cached array. Call from the destructor of the owning stream (the destructor of this class can't:
     * it would need a JNIEnv).
     */
    void release(JNIEnvInstance & jniEnvInstance) {
        if (_cached) {
            if (jniEnvInstance.isValid()) { // else: thread not attached (heap full), leak the global reference
                jniEnvInstance->DeleteGlobalRef(_cached);
            }
            _cached = NULL;
            _cachedLength = 0;
        }
    }

    /**
     * Take an array of at least (exactLength: exactly) <code>length</code> bytes: the cached one, if it fits, or a new
     * one. Returns a global reference to give back with giveBack(), or NULL with a pending OutOfMemoryError handled
     * by jniEnvInstance.exceptionCheck().
     *
     * @param arrayLength set to the length of the returned array
     */
    jbyteArray take(JNIEnvInstance & jniEnvInstance, jsize length, bool exactLength, jsize * arrayLength) {
        _criticalSection.Enter();
        jbyteArray array = _cached;
        jsize cachedLength = _cachedLength;
        _cached = NULL;
        _cachedLength = 0;
        _criticalSection.Leave();

        if (array && (exactLength ? cachedLength == length : cachedLength >= length)) {
            *arrayLength = cachedLength;
            return array;
        }
        if (array) {
            jniEnvInstance->DeleteGlobalRef(array); // Doesn't fit: 7-Zip's chunk size changed
        }
        jbyteArray localArray = jniEnvInstance->NewByteArray(length);
        if (localArray == NULL) {
            jniEnvInstance.exceptionCheck(); // OutOfMemoryError
            return NULL;
        }
        array = (jbyteArray) jniEnvInstance->NewGlobalRef(localArray);
        jniEnvInstance->DeleteLocalRef(localArray);
        if (array == NULL) {
            jniEnvInstance.exceptionCheck();
            return NULL;
        }
        *arrayLength = length;
        return array;
    }

    /**
     * Put an array taken with take() back into the cache. The most recent array wins: it has the size of the latest
     * chunk, the best guess for the next one. (Replaces an array a concurrent call put back first.)
     */
    void giveBack(JNIEnvInstance & jniEnvInstance, jbyteArray array, jsize arrayLength) {
        _criticalSection.Enter();
        jbyteArray toDelete = _cached;
        _cached = array;
        _cachedLength = arrayLength;
        _criticalSection.Leave();
        if (toDelete) {
            jniEnvInstance->DeleteGlobalRef(toDelete);
        }
    }
};

#endif /* REUSABLEBYTEARRAY_H_ */
