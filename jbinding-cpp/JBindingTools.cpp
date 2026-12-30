/*
 * JBindingTools.cpp
 *
 *  Created on: Jan 31, 2010
 *      Author: boris
 */

#include "SevenZipJBinding.h"

#include <cstdlib>
#include <cstring>

#include "JBindingTools.h"
#include "JavaStatInfos/JavaPackageSevenZip.h"

JT_BEGIN_CLASS("net/sf/sevenzipjbinding", SevenZipException)
/*    */JT_CLASS_VIRTUAL_METHOD_OBJECT("Ljava/lang/Throwable;", initCause, JT_THROWABLE(cause,_))
/*    */JT_CLASS_CONSTRUCTOR(JT_STRING(message, _))
/*    */JT_CLASS_FINAL_METHOD(Void, setCauseLastThrown, JT_THROWABLE(causeLastThrown,_))
/*    */JT_CLASS_FINAL_METHOD(Void, setCauseFirstPotentialThrown, JT_THROWABLE(causeFirstPotentialThrown,_))
/*    */JT_CLASS_FINAL_METHOD(Void, setCauseLastPotentialThrown, JT_THROWABLE(causeLastPotentialThrown,_))
JT_END_CLASS

static const char * outOfMemory = "Out of memory";

static struct {
    HRESULT errCode;
    const char * message;
} SevenZipErrorMessages[] = { {S_OK, "OK"}, // ((HRESULT)0x00000000L)
                              {S_FALSE, "FALSE"}, // ((HRESULT)0x00000001L)
                              {E_NOTIMPL, "Not implemented"}, // ((HRESULT)0x80004001L)
                              {E_NOINTERFACE, "No interface"}, // ((HRESULT)0x80004002L)
                              {E_ABORT, "Abort"}, // ((HRESULT)0x80004004L)
                              {E_FAIL, "Fail"}, // ((HRESULT)0x80004005L)
                              {STG_E_INVALIDFUNCTION, "Invalid function"}, // ((HRESULT)0x80030001L)
                              {E_OUTOFMEMORY, "Out of memory"}, // ((HRESULT)0x8007000EL)
                              {E_INVALIDARG, "Invalid argument"}, // ((HRESULT)0x80070057L)
                              {0, NULL}, };

/*
 * Return error message from error code
 */
static const char * GetSevenZipErrorMessage(HRESULT hresult) {
    for (int i = 0; SevenZipErrorMessages[i].message != NULL; i++) {
        if (SevenZipErrorMessages[i].errCode == hresult) {
            return SevenZipErrorMessages[i].message;
        }
    }
    return "Unknown error code";
}

JavaVM * JBindingSession::_vm = NULL;

void JBindingSession::handleThrownException(jthrowable exceptionLocalRef) {
    ThreadId threadId = PlatformGetCurrentThreadId();

    _threadContextMapCriticalSection.Enter();
    ThreadContext & threadContext = _threadContextMap[threadId];
    MY_ASSERT(!threadContext._javaNativeContext.size())

    // All active JNINativeCallContext objects should be notified
    ThreadContextMap::iterator threadContextIterator = _threadContextMap.begin();
    while (threadContextIterator != _threadContextMap.end()) {
        std::list<JNINativeCallContext *> & jniNativeCallContextList =
                threadContextIterator->second._javaNativeContext;
        if (jniNativeCallContextList.size()) {
            (*jniNativeCallContextList.begin())->exceptionThrownInOtherThread(threadContext._env,
                    exceptionLocalRef);
        }
        threadContextIterator++;
    }
    _threadContextMapCriticalSection.Leave();
}

void JBindingSession::vReportError(const int hresult, const char * fmt, va_list args) {
    ThreadId threadId = PlatformGetCurrentThreadId();

    _threadContextMapCriticalSection.Enter();
    ThreadContext & threadContext = _threadContextMap[threadId];
    MY_ASSERT(!threadContext._javaNativeContext.size())

    // All active JNINativeCallContext objects should be notified
    ThreadContextMap::iterator threadContextIterator = _threadContextMap.begin();
    while (threadContextIterator != _threadContextMap.end()) {
        std::list<JNINativeCallContext *> & jniNativeCallContextList =
                threadContextIterator->second._javaNativeContext;
        if (jniNativeCallContextList.size()) {
            (*jniNativeCallContextList.begin())->vReportError(hresult, fmt, args);
        }
        threadContextIterator++;
    }
    _threadContextMapCriticalSection.Leave();
}

void JNINativeCallContext::vReportError(const int hresult, const char * fmt, va_list args) {
    if (_errorMessage) {
        TRACE("Ignoring error message: '" << fmt << "'. Keeping last error message: '" << _errorMessage);
        return;
    }

    char buffer[64 * 1024];
    if (hresult != NO_HRESULT) {
        snprintf(buffer, sizeof(buffer), "HRESULT: 0x%X (%s). ", (int) hresult,
                GetSevenZipErrorMessage(hresult));
        size_t beginIndex = strlen(buffer);
        vsnprintf(&buffer[beginIndex], sizeof(buffer) - beginIndex, fmt, args);
    } else {
        vsnprintf(buffer, sizeof(buffer), fmt, args);
    }
    buffer[sizeof(buffer) - 1] = '\0';
    int length = strlen(buffer);

    _errorMessage = (char *) malloc(length + 1);
    if (!_errorMessage) {
        _errorMessage = const_cast<char*> (outOfMemory);
    } else {
        memcpy(_errorMessage, buffer, length + 1);
    }
}

bool JNINativeCallContext::willExceptionBeThrown() {
    return _errorMessage || _firstThrownException || _lastThrownException
            || _firstThrownExceptionInOtherThread || _lastThrownExceptionInOtherThread; // TODO Test it
}

jobject JBindingSession::findContextClassLoader() {
    ThreadContextMap::iterator threadContextIterator = _threadContextMap.begin();
    while (threadContextIterator != _threadContextMap.end()) {
        std::list<JNINativeCallContext *> & jniNativeCallContextList =
                threadContextIterator->second._javaNativeContext;
        if (jniNativeCallContextList.size() && (*jniNativeCallContextList.begin())->_contextClassLoader) {
            return (*jniNativeCallContextList.begin())->_contextClassLoader;
        }
        threadContextIterator++;
    }
    return NULL;
}

/**
 * Throw a SevenZipException with the error message and the thrown exceptions as causes. This may run with a full
 * Java heap (the reason the operation failed): if building the SevenZipException fails, throw the first exception
 * that was thrown during the call instead, or the OutOfMemoryError itself. Never abort the JVM here.
 */
void JNINativeCallContext::throwSevenZipException() {
    JNIEnv * env = _jniCallOriginalEnv;
    jthrowable sevenZipException = NULL;
    jstring message;
    if (_errorMessage) {
        message = env->NewStringUTF(_errorMessage);
    } else {
        message = env->NewStringUTF("One or multiple exceptions without specific error message were thrown. "
                "See multiple 'caused by' exceptions for more information.");
    }
    if (message && !exceptionPendingOnJniCallOriginalEnv()) {
        sevenZipException = static_cast<jthrowable> (jni::SevenZipException::newInstance(env, message));
        env->DeleteLocalRef(message);
    }
    bool ok = sevenZipException && !exceptionPendingOnJniCallOriginalEnv();
    if (ok && _firstThrownException) {
        jobject result = jni::SevenZipException::initCause(env, sevenZipException, _firstThrownException);
        ok = !exceptionPendingOnJniCallOriginalEnv();
        if (result) {
            env->DeleteLocalRef(result);
        }
    }
    if (ok && _lastThrownException) {
        jni::SevenZipException::setCauseLastThrown(env, sevenZipException, _lastThrownException);
        ok = !exceptionPendingOnJniCallOriginalEnv();
    }
    if (ok && _firstThrownExceptionInOtherThread) {
        jni::SevenZipException::setCauseFirstPotentialThrown(env, sevenZipException,
                _firstThrownExceptionInOtherThread);
        ok = !exceptionPendingOnJniCallOriginalEnv();
    }
    if (ok && _lastThrownExceptionInOtherThread) {
        jni::SevenZipException::setCauseLastPotentialThrown(env, sevenZipException,
                _lastThrownExceptionInOtherThread);
        ok = !exceptionPendingOnJniCallOriginalEnv();
    }
    if (ok) {
        env->Throw(sevenZipException);
        env->DeleteLocalRef(sevenZipException);
        return;
    }

    // Out of memory (JNI functions fail only for that here): keep it pending unless there is a better exception
    jthrowable fallback = _firstThrownException ? _firstThrownException : _firstThrownExceptionInOtherThread;
    if (fallback) {
        env->ExceptionClear();
        env->Throw(fallback);
    }
    if (sevenZipException) {
        env->DeleteLocalRef(sevenZipException);
    }
}

JNINativeCallContext::~JNINativeCallContext() {
    _jbindingSession.unregisterNativeContext(*this);
    if (_contextClassLoader) {
        _jniCallOriginalEnv->DeleteGlobalRef(_contextClassLoader);
        _contextClassLoader = NULL;
    }

    //jthrowable firstThrownException = NULL;
    //jthrowable lastThrownException = NULL;
    //jthrowable firstThrownExceptionInOtherThread = NULL;
    //jthrowable lastThrownExceptionInOtherThread = NULL;
    if (!_errorMessage && _firstThrownException && !_lastThrownException
            && !_firstThrownExceptionInOtherThread && !_lastThrownExceptionInOtherThread) {
        TRACE("Rethrowing exception " << _lastThrownException)
        _jniCallOriginalEnv->Throw(_firstThrownException);
    } else {
        if (_errorMessage || _firstThrownException || _lastThrownException
                || _firstThrownExceptionInOtherThread || _lastThrownExceptionInOtherThread) {
            throwSevenZipException();
        }
    }

    if (_firstThrownException) {
        //firstThrownException = _jniCallOriginalEnv->NewLocalRef(_firstThrownException);
        _jniCallOriginalEnv->DeleteGlobalRef(_firstThrownException);
    }
    if (_lastThrownException) {
        //lastThrownException = _jniCallOriginalEnv->NewLocalRef(_lastThrownException);
        _jniCallOriginalEnv->DeleteGlobalRef(_lastThrownException);
    }
    if (_firstThrownExceptionInOtherThread) {
        //firstThrownExceptionInOtherThread = _jniCallOriginalEnv->NewLocalRef(_firstThrownExceptionInOtherThread);
        _jniCallOriginalEnv->DeleteGlobalRef(_firstThrownExceptionInOtherThread);
    }
    if (_lastThrownExceptionInOtherThread) {
        //lastThrownExceptionInOtherThread = _jniCallOriginalEnv->NewLocalRef(_lastThrownExceptionInOtherThread);
        _jniCallOriginalEnv->DeleteGlobalRef(_lastThrownExceptionInOtherThread);
    }

    if (_errorMessage && _errorMessage != outOfMemory) {
        free(_errorMessage);
    }
    // Throw Exceptions
    // - throw SevenZipException directly
    // - throw all other exceptions wrapped in SevenZipException
    // - set lastThrownException
}

void initializeJavaClasses(JNIEnv * env) {
    // Keep this list complete: every JT_BEGIN_CLASS / JT_BEGIN_INTERFACE declaration. A missing entry is resolved
    // lazily on first use, which Debug builds report (jni::findClass() asserts when that happens on a 7-Zip thread).

    // JavaStandardLibrary.h
    jni::Date::_initialize(env);
    jni::Integer::_initialize(env);
    jni::Long::_initialize(env);
    jni::Boolean::_initialize(env);
    jni::NoSuchMethodError::_initialize(env);
    jni::ExceptionInInitializerError::_initialize(env);
    jni::OutOfMemoryError::_initialize(env);

    // JavaPackageSevenZip.h
    jni::ISequentialInStream::_initialize(env);
    jni::IInStream::_initialize(env);
    jni::IArchiveOpenCallback::_initialize(env);
    jni::IArchiveOpenVolumeCallback::_initialize(env);
    jni::ICryptoGetTextPassword::_initialize(env);
    jni::IProgress::_initialize(env);
    jni::IArchiveExtractCallback::_initialize(env);
    jni::ISequentialOutStream::_initialize(env);
    jni::IReusableBufferOutStream::_initialize(env);
    jni::IOutStream::_initialize(env);
    jni::ISeekableStream::_initialize(env);
    jni::NativeFileInStream::_initialize(env);
    jni::NativeFileOutStream::_initialize(env);
    jni::IOutCreateCallback::_initialize(env);
    jni::OutItemFactory::_initialize(env);
    jni::OutItem::_initialize(env);
    jni::InArchiveImpl::_initialize(env);
    jni::OutArchiveImpl::_initialize(env);
    jni::PropertyInfo::_initialize(env);
    jni::PropID::_initialize(env);
    jni::ExtractAskMode::_initialize(env);
    jni::ExtractOperationResult::_initialize(env);
    jni::ReportExtractResultIndexType::_initialize(env);
    jni::ArchiveFormat::_initialize(env);

    // JBindingTools.cpp
    jni::SevenZipException::_initialize(env);

    jni::classInitializationDone();
}

#ifdef USE_MY_ASSERTS
int JBindingSession::_attachedThreadCount = 0;
PlatformCriticalSection JBindingSession::_attachedThreadCountCriticalSection;

extern "C" JNIEXPORT jint JNICALL Java_net_sf_sevenzipjbinding_junit_tools_SevenZipDebug_nativeGetAttachedThreadCount(
                                                                                                                      JNIEnv * env,
                                                                                                                      jclass clazz) {

    return JBindingSession::_attachedThreadCount;
}
#endif
