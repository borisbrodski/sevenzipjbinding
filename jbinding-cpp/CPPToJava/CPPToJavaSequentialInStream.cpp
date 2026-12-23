#include "SevenZipJBinding.h"

#include "JBindingTools.h"
#include "CPPToJavaSequentialInStream.h"


CPPToJavaSequentialInStream::~CPPToJavaSequentialInStream() {
    if (!_buffer.isEmpty()) {
        JNIEnvInstance jniEnvInstance(_jbindingSession);
        _buffer.release(jniEnvInstance);
    }
}

STDMETHODIMP CPPToJavaSequentialInStream::Read(void *data, UInt32 size, UInt32 *processedSize) noexcept
{
    TRACE_OBJECT_CALL("Read");

    JNIEnvInstance jniEnvInstance(_jbindingSession);
    if (!jniEnvInstance.isValid()) {
        return E_OUTOFMEMORY; // 7-Zip thread not attached to the VM: Java heap full
    }

    if (processedSize) {
    	*processedSize = 0;
    }

    if (size == 0) {
        return S_OK; // Java contract: read(byte[0]) returns 0, which means nothing
    }

    // The same byte[] for every chunk instead of a new one per call (issue #104): read(byte[]) takes the number of
    // bytes wanted from the array length, so the array must have exactly 'size' bytes. 7-Zip's chunk size is constant
    // per coder (128 KiB for stored data), so the array is replaced only when it changes.
    jsize arrayLength;
    jbyteArray byteArray = _buffer.take(jniEnvInstance, (jsize) size, true, &arrayLength);
    if (!byteArray) {
        return S_FALSE; // OutOfMemoryError, reported
    }

    jint wasRead = _iSequentialInStream->read(jniEnvInstance, _javaImplementation, byteArray);
    if (jniEnvInstance.exceptionCheck())
    {
        _buffer.giveBack(jniEnvInstance, byteArray, arrayLength);
        return S_FALSE;
    }

    // Never trust the returned value: 7-Zip uses it as the size of 'data' (CRC, match finder, ...).
    // A typical mistake is returning -1 at the end of stream like java.io.InputStream does (issue #103).
    if (wasRead < 0 || (UInt32)wasRead > size)
    {
        _buffer.giveBack(jniEnvInstance, byteArray, arrayLength);
        jniEnvInstance.reportError("Implementation of 'int ISequentialInStream.read(byte[])' "
            "should return the number of bytes read (0 to data.length=%u, 0 means end of stream). "
            "Returned: %i", (unsigned int)size, (int)wasRead);
        return S_FALSE;
    }

    if (wasRead > 0)
    {
        jniEnvInstance->GetByteArrayRegion(byteArray, 0, wasRead, (jbyte *)data);
    }
    _buffer.giveBack(jniEnvInstance, byteArray, arrayLength);

	if (processedSize)
	{
		*processedSize = (UInt32)wasRead;
	}

	return S_OK;
}

