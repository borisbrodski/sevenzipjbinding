#include "SevenZipJBinding.h"

#include "JNITools.h"
#include "CPPToJavaInStream.h"

STDMETHODIMP CPPToJavaInStream::Read(void *data, UInt32 size, UInt32 *processedSize) noexcept {
    return this->_sequentialInStream.Read(data, size, processedSize);
}

STDMETHODIMP CPPToJavaInStream::Seek(Int64 offset, UInt32 seekOrigin, UInt64 *newPosition) noexcept {
    TRACE_OBJECT_CALL("Seek");

    TRACE("SEEK(offset=" << offset << ", origin=" << seekOrigin << ")");

    JNIEnvInstance jniEnvInstance(_jbindingSession);
    if (!jniEnvInstance.isValid()) {
        return E_OUTOFMEMORY; // 7-Zip thread not attached to the VM: Java heap full
    }

    if (newPosition) {
        *newPosition = 0;
    }

    jlong returnedNewPosition = _iSeekableStream->seek(jniEnvInstance, _javaImplementation,
            (jlong) offset, (jint) seekOrigin);

    if (jniEnvInstance.exceptionCheck()) {
        return S_FALSE;
    }

    if (newPosition) {
        *newPosition = (UInt64) returnedNewPosition;
    }

    TRACE("SEEK: New Pos: " << (UInt64)returnedNewPosition)

    return S_OK;
}

// STDMETHODIMP CPPToJavaInStream::Read(void* data, UInt32 size, UInt32* processedSize) noexcept
// {
//     return CPPToJavaSequentialInStream::Read(data, size, processedSize);
// }

