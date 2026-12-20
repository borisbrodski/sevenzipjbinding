#include "SevenZipJBinding.h"

#include "JNITools.h"
#include "CPPToJavaArchiveOpenCallback.h"

STDMETHODIMP CPPToJavaArchiveOpenCallback::SetCompleted(const UInt64 *files, const UInt64 *bytes) noexcept {
    TRACE_OBJECT_CALL("SetCompleted");

    JNIEnvInstance jniEnvInstance(_jbindingSession);
    if (!jniEnvInstance.isValid()) {
        return E_OUTOFMEMORY; // 7-Zip thread not attached to the VM: Java heap full
    }

    jobject filesLongObject = NULL;
    jobject bytesLongObject = NULL;

    if (files) {
        filesLongObject = LongToObject(jniEnvInstance, *files);
    }

    if (bytes) {
        bytesLongObject = LongToObject(jniEnvInstance, *bytes);
    }

    if (jniEnvInstance.exceptionCheck()) { // boxing failed (e.g. OutOfMemoryError)
        if (filesLongObject) {
            jniEnvInstance->DeleteLocalRef(filesLongObject);
        }
        return S_FALSE;
    }

    _iArchiveOpenCallback->setCompleted(jniEnvInstance, _javaImplementation, filesLongObject,
            bytesLongObject);

    if (filesLongObject) {
        jniEnvInstance->DeleteLocalRef(filesLongObject);
    }

    if (bytesLongObject) {
        jniEnvInstance->DeleteLocalRef(bytesLongObject);
    }

    return jniEnvInstance.exceptionCheck() ? S_FALSE : S_OK;
}

STDMETHODIMP CPPToJavaArchiveOpenCallback::SetTotal(const UInt64 *files, const UInt64 *bytes) noexcept {
    TRACE_OBJECT_CALL("SetTotal");

    JNIEnvInstance jniEnvInstance(_jbindingSession);
    if (!jniEnvInstance.isValid()) {
        return E_OUTOFMEMORY; // 7-Zip thread not attached to the VM: Java heap full
    }

    jobject filesLongObject = NULL;
    jobject bytesLongObject = NULL;

    if (files) {
        filesLongObject = LongToObject(jniEnvInstance, *files);
    }

    if (bytes) {
        bytesLongObject = LongToObject(jniEnvInstance, *bytes);
    }

    if (jniEnvInstance.exceptionCheck()) { // boxing failed (e.g. OutOfMemoryError)
        if (filesLongObject) {
            jniEnvInstance->DeleteLocalRef(filesLongObject);
        }
        return S_FALSE;
    }

    _iArchiveOpenCallback->setTotal(jniEnvInstance, _javaImplementation, filesLongObject, bytesLongObject);

    if (filesLongObject) {
        jniEnvInstance->DeleteLocalRef(filesLongObject);
    }

    if (bytesLongObject) {
        jniEnvInstance->DeleteLocalRef(bytesLongObject);
    }

    return jniEnvInstance.exceptionCheck() ? S_FALSE : S_OK;
}

