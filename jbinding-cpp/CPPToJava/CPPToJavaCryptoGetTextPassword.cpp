#include "SevenZipJBinding.h"

#include "JNITools.h"
#include "CPPToJavaCryptoGetTextPassword.h"
#include "UnicodeHelper.h"

STDMETHODIMP CPPToJavaCryptoGetTextPassword::CryptoGetTextPassword(BSTR * password) noexcept {
    TRACE_OBJECT_CALL("CryptoGetTextPassword");

    JNIEnvInstance jniEnvInstance(_jbindingSession);
    if (!jniEnvInstance.isValid()) {
        return E_OUTOFMEMORY; // 7-Zip thread not attached to the VM: Java heap full
    }

    if (password) {
        *password = NULL;
    }

    jstring passwordString = (jstring) _iCryptoGetTextPassword->cryptoGetTextPassword(
            jniEnvInstance, _javaImplementation);
    if (jniEnvInstance.exceptionCheck()) {
        return S_FALSE;
    }

    if (!passwordString) {
        jniEnvInstance.reportError("Password is 'null'");
        return S_FALSE;
    }

    if (password) {
        StringToBstr(UString(FromJChar(jniEnvInstance, passwordString)), password);
    }

    if (passwordString) {
        jniEnvInstance->DeleteLocalRef(passwordString);
    }

    return S_OK;
}
