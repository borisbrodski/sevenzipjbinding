#include "SevenZipJBinding.h"
#include "NativeFileStreamSupport.h"

#include "JNITools.h"
#include "UnicodeHelper.h"
#include "JavaStatInfos/JavaPackageSevenZip.h"

/**
 * Read the path out of a NativeFileInStream / NativeFileOutStream and convert it to a 7-Zip FString. Returns false and
 * reports an error (or leaves a pending Java exception) if the path can't be obtained; otherwise fills {@code path}.
 */
static bool getNativeFilePath(JNIEnvInstance & jniEnvInstance, jstring jpath, const char * nullMessage,
        FString & path) {
    if (jniEnvInstance.exceptionCheck()) {
        return false; // getPath() threw: the pending exception fails the operation
    }
    if (!jpath) {
        jniEnvInstance.reportError(nullMessage);
        return false;
    }
    UString pathU(FromJChar(jniEnvInstance, jpath));
    jniEnvInstance->DeleteLocalRef(jpath);
    path = us2fs(pathU.Ptr());
    return true;
}

bool openNativeFileInStreamIfApplicable(JNIEnvInstance & jniEnvInstance, jobject javaStream,
        CMyComPtr<IInStream> & result) {
    if (!jni::NativeFileInStream::_isInstance(jniEnvInstance, javaStream)) {
        return false;
    }

    jni::NativeFileInStream * nativeFileInStream =
            jni::NativeFileInStream::_getInstanceFromObject(jniEnvInstance, javaStream);
    jstring jpath = nativeFileInStream->getPath(jniEnvInstance, javaStream);

    FString path;
    if (!getNativeFilePath(jniEnvInstance, jpath, "NativeFileInStream.getPath() returned null", path)) {
        result = NULL;
        return true;
    }

    CInFileStream * fileInStream = new CInFileStream();
    CMyComPtr<IInStream> fileInStreamPtr = fileInStream;
    if (!fileInStream->Open(path)) {
        result = NULL;
        jniEnvInstance.reportError("Can't open file '%s' for reading", toUtf8(fs2us(path)).Ptr());
        return true;
    }

    result = fileInStreamPtr;
    return true;
}

bool openNativeFileOutStreamIfApplicable(JNIEnvInstance & jniEnvInstance, jobject javaStream,
        CMyComPtr<ISequentialOutStream> & result) {
    if (!jni::NativeFileOutStream::_isInstance(jniEnvInstance, javaStream)) {
        return false;
    }

    jni::NativeFileOutStream * nativeFileOutStream =
            jni::NativeFileOutStream::_getInstanceFromObject(jniEnvInstance, javaStream);
    jstring jpath = nativeFileOutStream->getPath(jniEnvInstance, javaStream);

    FString path;
    if (!getNativeFilePath(jniEnvInstance, jpath, "NativeFileOutStream.getPath() returned null", path)) {
        result = NULL;
        return true;
    }

    COutFileStream * fileOutStream = new COutFileStream();
    CMyComPtr<ISequentialOutStream> fileOutStreamPtr = fileOutStream;
    if (!fileOutStream->Create_ALWAYS(path)) {
        result = NULL;
        jniEnvInstance.reportError("Can't create file '%s' for writing", toUtf8(fs2us(path)).Ptr());
        return true;
    }

    result = fileOutStreamPtr;
    return true;
}
