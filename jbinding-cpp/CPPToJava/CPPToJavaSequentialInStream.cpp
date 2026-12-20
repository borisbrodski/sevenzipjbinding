#include "SevenZipJBinding.h"

#include "JBindingTools.h"
#include "CPPToJavaSequentialInStream.h"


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

	jbyteArray byteArray = jniEnvInstance->NewByteArray(size);

	if (!byteArray) {
	    jniEnvInstance.exceptionCheck(); // OutOfMemoryError
	    return S_FALSE;
	}

	jint wasRead = _iSequentialInStream->read(jniEnvInstance, _javaImplementation, byteArray);
	if (jniEnvInstance.exceptionCheck())
	{
	    jniEnvInstance->DeleteLocalRef(byteArray);
		return S_FALSE;
	}

	// Never trust the returned value: 7-Zip uses it as the size of 'data' (CRC, match finder, ...).
	// A typical mistake is returning -1 at the end of stream like java.io.InputStream does (issue #103).
	if (wasRead < 0 || (UInt32)wasRead > size)
	{
	    jniEnvInstance->DeleteLocalRef(byteArray);
	    jniEnvInstance.reportError("Implementation of 'int ISequentialInStream.read(byte[])' "
	        "should return the number of bytes read (0 to data.length=%u, 0 means end of stream). "
	        "Returned: %i", (unsigned int)size, (int)wasRead);
	    return S_FALSE;
	}

	if (wasRead > 0)
	{
	    jniEnvInstance->GetByteArrayRegion(byteArray, 0, wasRead, (jbyte *)data);
	}
	jniEnvInstance->DeleteLocalRef(byteArray);

	if (processedSize)
	{
		*processedSize = (UInt32)wasRead;
	}

	return S_OK;
}

