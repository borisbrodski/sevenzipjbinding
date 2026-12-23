/*
 * JBindingTools.h
 *
 *  Created on: Jan 29, 2010
 *      Author: boris
 */

#ifndef JBINDINGTOOLS_H_
#define JBINDINGTOOLS_H_

#include <cstdlib>

#include "Debug.h"
#include "BaseSystem.h"
#include "JObjectList.h"

#define NO_HRESULT -1

/**
 * Resolve every Java class and interface the native code uses (jni:: namespace) while still on the Java thread that
 * initializes the binding. Called once from nativeInitSevenZipLibrary(). See jni::findClass() for why.
 */
void initializeJavaClasses(JNIEnv * env);

class JNINativeCallContext;
class JBindingSession;
class JNIEnvInstance;

template<typename T>
struct CMyComPtrWrapper {
    CMyComPtr<T> _ptr;
    CMyComPtrWrapper() {
    }
    CMyComPtrWrapper(T * ptr) :
        _ptr(ptr) {
    }

    T* operator->() const {
        return (T*) _ptr;
    }
};

class ThreadContext {
public:
    JNIEnv * _env;
    int _attachedThreadCount;
    bool _wasAttached;
    std::list<JNINativeCallContext*> _javaNativeContext;

    ThreadContext() :
        _attachedThreadCount(0), _env(NULL), _wasAttached(false) {
    }
};

/*
 * Represents a single session of 7-Zip-JBinding.
 * For example OpenArchive->QueryArchiveItems->ExtractItems->CloseArchive.
 */
class JBindingSession {
    friend class JNINativeCallContext;
    friend class JNIEnvInstance;
    typedef std::map<ThreadId, ThreadContext> ThreadContextMap;

    std::list<CMyComPtrWrapper<IUnknown> > _objectList; // TODO REMOVE unused list
    ThreadContextMap _threadContextMap;
    PlatformCriticalSection _threadContextMapCriticalSection;
    static JavaVM * _vm;

#ifdef USE_MY_ASSERTS
public:
    static int _attachedThreadCount;
    static PlatformCriticalSection _attachedThreadCountCriticalSection;
private:
#endif

    /**
     * The context class loader captured by a running native call of this session (see
     * JNINativeCallContext::captureContextClassLoader()), or NULL. Call under _threadContextMapCriticalSection.
     */
    jobject findContextClassLoader();

    void registerNativeContext(JNIEnv * initEnv, JNINativeCallContext * jniNativeCallContext) {
        ThreadId threadId = PlatformGetCurrentThreadId();
        _threadContextMapCriticalSection.Enter();
        ThreadContext & threadContext = _threadContextMap[threadId];
        // Under the lock: findContextClassLoader() walks the contexts of all threads (from 7-Zip's threads)
        threadContext._javaNativeContext.push_front(jniNativeCallContext);
        _threadContextMapCriticalSection.Leave();
        TRACE("JNINativeCallContext=" << jniNativeCallContext)
    }

    void unregisterNativeContext(JNINativeCallContext & javaNativeContext) {
        ThreadId threadId = PlatformGetCurrentThreadId();

        _threadContextMapCriticalSection.Enter();
        ThreadContext & threadContext = _threadContextMap[threadId];
        MY_ASSERT(*(threadContext._javaNativeContext.begin()) == &javaNativeContext);

        threadContext._javaNativeContext.pop_front();
        if (!threadContext._javaNativeContext.size() && !threadContext._attachedThreadCount) {
            MY_ASSERT(!threadContext._wasAttached);
            _threadContextMap.erase(threadId);
        }
        _threadContextMapCriticalSection.Leave();
    }

    void handleThrownException(jthrowable exceptionLocalRef);

    void reportError(const char * fmt, ...) {
        va_list args;
        va_start(args, fmt);
        vReportError(NO_HRESULT, fmt, args);
        va_end(args);
    }

    void reportError(const int hresult, const char * fmt, ...) {
        va_list args;
        va_start(args, fmt);
        vReportError(hresult, fmt, args);
        va_end(args);
    }

    void vReportError(const int hresult, const char * fmt, va_list args);

    /**
     * Returns the JNIEnv of the current thread, attaching it if necessary. Returns NULL with
     * *jniNativeCallContext == NULL if the thread can't be attached (out of memory): no endCallback() then.
     */
    JNIEnv * beginCallback(JNINativeCallContext ** jniNativeCallContext) {
        _threadContextMapCriticalSection.Enter();
        ThreadContext & threadContext = _threadContextMap[PlatformGetCurrentThreadId()];
        bool attach = !threadContext._javaNativeContext.size() && !threadContext._env;
        jobject contextClassLoader = attach ? findContextClassLoader() : NULL;
        _threadContextMapCriticalSection.Leave();
        if (attach) {
            // Attach new thread
            TRACE("Attaching current thread to VM.")
#ifdef USE_MY_ASSERTS
            _attachedThreadCountCriticalSection.Enter();
            _attachedThreadCount++;
            _attachedThreadCountCriticalSection.Leave();
#endif
            jint result;
#ifdef __ANDROID__
            // The NDK's jni.h declares AttachCurrentThread(JNIEnv **, void *), the JDK's (void **, void *)
            if ((result = _vm->AttachCurrentThread(&threadContext._env, NULL))
#else
            if ((result = _vm->AttachCurrentThread((void**) &threadContext._env, NULL))
#endif
                    || threadContext._env == NULL) {
                // Attaching creates a java.lang.Thread: fails if the Java heap is full. Don't abort the JVM:
                // the callback returns E_OUTOFMEMORY to 7-Zip (JNIEnvInstance::isValid()) and the Java thread
                // that started the operation gets the error.
                TRACE("New thread couldn't be attached: " << result)
                threadContext._env = NULL;
#ifdef USE_MY_ASSERTS
                _attachedThreadCountCriticalSection.Enter();
                _attachedThreadCount--;
                _attachedThreadCountCriticalSection.Leave();
#endif
                reportError(E_OUTOFMEMORY, "Can't attach a 7-Zip thread to the Java VM (out of memory?)");
                _threadContextMapCriticalSection.Enter();
                _threadContextMap.erase(PlatformGetCurrentThreadId());
                _threadContextMapCriticalSection.Leave();
                *jniNativeCallContext = NULL;
                return NULL;
            }
            threadContext._wasAttached = true;
            TRACE("Thread attached. New env=" << (void *)threadContext._env);
            if (contextClassLoader) {
                // A thread 7-Zip created: give the user's callbacks the class loader of the calling Java thread
                jni::setContextClassLoader(threadContext._env, contextClassLoader);
            }
        }
        if (threadContext._javaNativeContext.size()) {
            *jniNativeCallContext = *threadContext._javaNativeContext.begin();
        }
        threadContext._attachedThreadCount++;
        if (threadContext._env) {
            return threadContext._env;
        }
        MY_ASSERT(*jniNativeCallContext)
        return NULL;
    }

    void endCallback() {
        ThreadId threadId = PlatformGetCurrentThreadId();

        _threadContextMapCriticalSection.Enter();
        ThreadContext & threadContext = _threadContextMap[threadId];
        if (!--threadContext._attachedThreadCount && threadContext._wasAttached) {
            MY_ASSERT(threadContext._javaNativeContext.size() == 0);
#ifdef USE_MY_ASSERTS
            _attachedThreadCountCriticalSection.Enter();
            _attachedThreadCount--;
            _attachedThreadCountCriticalSection.Leave();
#endif
            _vm->DetachCurrentThread();
            _threadContextMap.erase(threadId);
        }
        _threadContextMapCriticalSection.Leave();
    }

public:
    JBindingSession(JNIEnv * initEnv) {
        if (!_vm && initEnv->GetJavaVM(&_vm)) {
            fatal("Can't get JavaVM from JNIEnv");
        }
        MY_ASSERT(_vm);
#ifdef TRACE_OBJECTS_ON
        TraceJBindingSessionCreation();
#endif
    }

    bool exceptionCheck(JNIEnv * env) {
        jni::prepareExceptionCheck(env);
        jthrowable exceptionLocalRef = env->ExceptionOccurred();
        if (exceptionLocalRef) {
            env->ExceptionClear();
            handleThrownException(exceptionLocalRef);
            env->DeleteLocalRef(exceptionLocalRef);
            return true;
        }
        return false;
    }

    void addObject(IUnknown * object) {
        _objectList.push_back(CMyComPtrWrapper<IUnknown> (object));
    }

    void closeSession(JNIEnv * initEnv) {
        _objectList.clear();
    }

    ~JBindingSession() {
        MY_ASSERT(_objectList.size() == 0);
        //        ThreadContextMap::iterator i = _threadContextMap.begin();
        //        while (i != _threadContextMap.end()) {
        //            printf("Thread Id: %i, attached threads: %i, native contexts: %i\n", i->first,
        //                    i->second._attachedThreadCount, i->second._javaNativeContext.size());
        //            fflush(stdout);
        //            i++;
        //        }
        MY_ASSERT(_threadContextMap.size() == 0);
#ifdef TRACE_OBJECTS_ON
        TraceJBindingSessionDestruction();
#endif
    }
};

class JNINativeCallContext {
    friend class JBindingSession;
    friend class JNIEnvInstance;

    jthrowable _firstThrownException;
    jthrowable _lastThrownException;
    jthrowable _firstThrownExceptionInOtherThread;
    jthrowable _lastThrownExceptionInOtherThread;

    JBindingSession & _jbindingSession;
    JNIEnv * _jniCallOriginalEnv;
    char * _errorMessage;
    jobject _contextClassLoader; // Global reference or NULL, see captureContextClassLoader()

    JNINativeCallContext(JNINativeCallContext const &);
    void * operator new(size_t i);

    void exceptionThrown(JNIEnv * env, jthrowable throwableLocalRef) {
        jthrowable throwableGlobalRef = static_cast<jthrowable> (env->NewGlobalRef(
                throwableLocalRef));
        if (!_firstThrownException) {
            _firstThrownException = throwableGlobalRef;
        } else {
            if (_lastThrownException) {
                env->DeleteGlobalRef(_lastThrownException);
            }
            _lastThrownException = throwableGlobalRef;
        }
    }
    void exceptionThrownInOtherThread(JNIEnv * env, jthrowable throwableLocalRef) {
        jthrowable throwableGlobalRef = static_cast<jthrowable> (env->NewGlobalRef(
                throwableLocalRef));
        if (!_firstThrownExceptionInOtherThread) {
            _firstThrownExceptionInOtherThread = throwableGlobalRef;
        } else {
            if (_lastThrownExceptionInOtherThread) {
                env->DeleteGlobalRef(_lastThrownExceptionInOtherThread);
            }
            _lastThrownExceptionInOtherThread = throwableGlobalRef;
        }
    }

    bool exceptionPendingOnJniCallOriginalEnv() {
        jni::prepareExceptionCheck(_jniCallOriginalEnv);
        return _jniCallOriginalEnv->ExceptionCheck();
    }
    void throwSevenZipException();
public:

    JNINativeCallContext(JBindingSession & _jbindingSession, JNIEnv * initEnv) :
        _jbindingSession(_jbindingSession), _jniCallOriginalEnv(initEnv), _firstThrownException(
                NULL), _lastThrownException(NULL), _firstThrownExceptionInOtherThread(NULL),
                _lastThrownExceptionInOtherThread(NULL), _errorMessage(NULL), _contextClassLoader(NULL) {
        _jbindingSession.registerNativeContext(initEnv, this);
    }

    ~JNINativeCallContext();

    /**
     * Remember the context class loader of the calling Java thread, to pass it on to the threads 7-Zip creates during
     * this native call (JBindingSession::beginCallback()). Called by the native methods during which 7-Zip may create
     * threads: open, extract and update. It costs two JNI calls, which the small property getters don't need to pay.
     */
    void captureContextClassLoader() {
        MY_ASSERT(!_contextClassLoader);
        _contextClassLoader = jni::newContextClassLoaderGlobalRef(_jniCallOriginalEnv);
    }

    bool exceptionCheck(JNIEnv * env) {
        jni::prepareExceptionCheck(env);

        jthrowable exceptionLocalRef = env->ExceptionOccurred();
        if (exceptionLocalRef) {
            env->ExceptionClear();
            exceptionThrown(env, exceptionLocalRef);
            env->DeleteLocalRef(exceptionLocalRef);
            return true;
        }

        // if (_errorMessage) {
        //     free(_errorMessage);
        // }
        return false;
    }

    void reportError(const char * fmt, ...) {
        va_list args;
        va_start(args, fmt);
        vReportError(NO_HRESULT, fmt, args);
        va_end(args);
    }

    void reportError(const int hresult, const char * fmt, ...) {
        va_list args;
        va_start(args, fmt);
        vReportError(hresult, fmt, args);
        va_end(args);
    }

    void vReportError(const int hresult, const char * fmt, va_list args);

    bool willExceptionBeThrown();
};

class JNIEnvInstance {
    JBindingSession & _jbindingSession;
    JNINativeCallContext * _jniNativeCallContext;
    JNIEnv * _env;
    bool _isCallback;

    void * operator new(size_t i);

    void initCallback() {
        MY_ASSERT(_isCallback);

        _env = _jbindingSession.beginCallback(&_jniNativeCallContext);
        if (!_env && !_jniNativeCallContext) {
            // The thread couldn't be attached to the VM (out of memory): isValid() == false
            _isCallback = false;
            return;
        }
        if (!_env) {
            _env = _jniNativeCallContext->_jniCallOriginalEnv;
            MY_ASSERT(_env);
        }
    }
public:
    JNIEnvInstance(JBindingSession & jbindingSession, JNINativeCallContext & jniNativeCallContext,
                   JNIEnv * env) :
        _env(env), _jniNativeCallContext(&jniNativeCallContext), _jbindingSession(jbindingSession),
                _isCallback(false) {
        MY_ASSERT(env);
    }
    JNIEnvInstance(JBindingSession & jbindingSession) :
        _env(NULL), _jniNativeCallContext(NULL), _jbindingSession(jbindingSession), _isCallback(
                true) {
        initCallback();
    }
    ~JNIEnvInstance() {
        if (_isCallback) {
            _jbindingSession.endCallback();
            MY_ASSERT(_env);
        }
    }

    /**
     * False if the current (7-Zip) thread couldn't be attached to the Java VM, because the Java heap is full. The
     * error is already reported to the Java thread that started the operation. Callbacks must return
     * E_OUTOFMEMORY without any JNI call; destructors skip their JNI cleanup.
     */
    bool isValid() {
        return _env != NULL;
    }

    bool exceptionCheck() {
        if (_jniNativeCallContext) {
            return _jniNativeCallContext->exceptionCheck(_env);
        }

        return _jbindingSession.exceptionCheck(_env);
    }

    operator JNIEnv*() {
        MY_ASSERT(_env);
        return _env;
    }
    JNIEnv * operator->() {
        return (JNIEnv *) *this;
    }

    void reportError(const char * fmt, ...) {
        va_list args;
        va_start(args, fmt);
        vReportError(NO_HRESULT, fmt, args);
        va_end(args);
    }

    void reportError(const int hresult, const char * fmt, ...) {
        va_list args;
        va_start(args, fmt);
        vReportError(hresult, fmt, args);
        va_end(args);
    }

    void vReportError(const int hresult, const char * fmt, va_list args) {
        if (_jniNativeCallContext) {
            return _jniNativeCallContext->vReportError(hresult, fmt, args);
        }

        return _jbindingSession.vReportError(hresult, fmt, args);
    }
};

// TODO Remove this (used by a test only)
template<class T>
class AbstractJavaCallback : public Object {
protected:
    const jobject _implementation;
    T * _javaClass;
    JBindingSession & _jbindingSession;

    AbstractJavaCallback(JBindingSession & jbindingSession, JNIEnv * initEnv,
                         jobject implementation) :
        _jbindingSession(jbindingSession), _implementation(initEnv->NewGlobalRef(implementation)), /**/
        _javaClass(T::_getInstanceFromObject(initEnv, implementation)) {
        TRACE_OBJECT_CREATION("CPPToJavaAbstract");
    }

    ~AbstractJavaCallback() {
        JNIEnvInstance jniEnvInstance(_jbindingSession);
        if (jniEnvInstance.isValid()) {
            jniEnvInstance->DeleteGlobalRef(_implementation);
        }
    }

};

template<class T>
class DeleteInErrorCase {
private:
    T & _object;
    bool _errorCase;
public:
    DeleteInErrorCase(T & object) :
        _object(object), _errorCase(false) {
    }

    ~DeleteInErrorCase() {
        if (_errorCase) {
            delete &_object;
        }
    }

    void setErrorCase() {
        _errorCase = true;
    }
};

#endif /* JBINDINGTOOLS_H_ */
