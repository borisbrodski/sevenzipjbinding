#include "SevenZipJBinding.h"
#include "JNITools.h"
#include "UnicodeHelper.h"

#include <cstring>

// Set once by initializeJNITools() during the initialization of 7-Zip-JBinding (single-threaded, before any archive
// exists). Lazily initializing on first use raced: threads converting their first property at the same moment stored
// their local class references in the shared globals and passed each other's local references to NewGlobalRef()
// ("Bad global or local ref passed to JNI" with -Xcheck:jni, a crash without).
static bool initialized = 0;

//static jclass g_NumberClass;

static jclass g_IntegerClass;
static jmethodID g_IntegerValueOf;
static jmethodID g_IntegerIntValue;

static jclass g_LongClass;
static jmethodID g_LongValueOf;
static jmethodID g_LongLongValue;

static jclass g_DoubleClass;
static jmethodID g_DoubleValueOf;

static jclass g_BooleanClass;
static jmethodID g_BooleanValueOf;
static jmethodID g_BooleanBooleanValue;

static jclass g_StringClass;

static jclass g_DateClass;
static jmethodID g_DateConstructor;

static jclass globalClass(JNIEnv * env, const char * name) {
    jclass localClass = env->FindClass(name);
    FATALIF1(localClass == NULL, "Can't find class %s", name);
    jclass globalClassRef = (jclass) env->NewGlobalRef(localClass);
    FATALIF1(globalClassRef == NULL, "Can't create a global reference to class %s", name);
    env->DeleteLocalRef(localClass);
    return globalClassRef;
}

static jmethodID methodID(JNIEnv * env, jclass clazz, bool isStatic, const char * name, const char * signature) {
    jmethodID result = isStatic ? env->GetStaticMethodID(clazz, name, signature)
            : env->GetMethodID(clazz, name, signature);
    FATALIF2(result == NULL, "Can't find method %s%s", name, signature);
    return result;
}

void initializeJNITools(JNIEnv * env) {
    if (initialized) {
        return;
    }
    g_IntegerClass = globalClass(env, JAVA_INTEGER);
    g_IntegerValueOf = methodID(env, g_IntegerClass, true, "valueOf", "(I)Ljava/lang/Integer;");
    g_IntegerIntValue = methodID(env, g_IntegerClass, false, "intValue", "()I");

    g_LongClass = globalClass(env, JAVA_LONG);
    g_LongValueOf = methodID(env, g_LongClass, true, "valueOf", "(J)L" JAVA_LONG ";");
    g_LongLongValue = methodID(env, g_LongClass, false, "longValue", "()J"); // was looked up on Integer

    g_DoubleClass = globalClass(env, JAVA_DOUBLE);
    g_DoubleValueOf = methodID(env, g_DoubleClass, true, "valueOf", "(D)Ljava/lang/Double;");

    g_BooleanClass = globalClass(env, JAVA_BOOLEAN);
    g_BooleanValueOf = methodID(env, g_BooleanClass, true, "valueOf", "(Z)Ljava/lang/Boolean;");
    g_BooleanBooleanValue = methodID(env, g_BooleanClass, false, "booleanValue", "()Z");

    g_StringClass = globalClass(env, JAVA_STRING);

    g_DateClass = globalClass(env, "java/util/Date");
    g_DateConstructor = methodID(env, g_DateClass, false, "<init>", "(J)V");

    initialized = 1;
}

/** Every user runs after initializeJNITools() (the native methods require an initialized 7-Zip-JBinding) */
static void localinit(JNIEnv * env) {
    MY_ASSERT(initialized);
}

/**
 * Put name of the java class 'clazz'into the buffer 'buffer'
 * Return: buffer
 */
char * GetJavaClassName(JNIEnv * env, jclass clazz, char * buffer, size_t size) {
    jclass reflectionClass = env->GetObjectClass(clazz);
    jmethodID id = env->GetMethodID(reflectionClass, "getName", "()Ljava/lang/String;");
    FATALIF(id == NULL, "Method Class.getName() can't be found");

    jstring string = (jstring) env->CallNonvirtualObjectMethod(clazz, reflectionClass, id);
    FATALIF(string == NULL, "CallNonvirtualObjectMethod() returns NULL");

    const char * cstr = env->GetStringUTFChars(string, NULL);
    strncpy(buffer, cstr, size);
    env->ReleaseStringUTFChars(string, cstr);

    return buffer;
}

/**
 * Create instance of class 'clazz' using default constructor.
 */
jobject GetSimpleInstance(JNIEnv * env, jclass clazz) {
    jmethodID defaultConstructor = env->GetMethodID(clazz, "<init>", "()V");

    char classname[256];
    FATALIF1(defaultConstructor == NULL, "Class '%s' has no default constructor",
            GetJavaClassName(env, clazz, classname, sizeof(classname)));

    return env->NewObject(clazz, defaultConstructor);
}

/**
 * Set long attribute "attribute" of object "object" with value "value"
 */
void SetLongAttribute(JNIEnv * env, jobject object, const char * attribute, jlong value) {
    char classname[256];

    jclass clazz = env->GetObjectClass(object);
    FATALIF(clazz == NULL, "Can't get class from object");

    jfieldID fieldID = env->GetFieldID(clazz, attribute, "J");
    FATALIF2(fieldID == NULL, "Field '%s' in the class '%s' was not found", attribute,
            GetJavaClassName(env, clazz, classname, sizeof(classname)));

    env->SetLongField(object, fieldID, value);
}

/**
 * Get java.lang.Boolean object from boolean value
 */
jobject BooleanToObject(JNIEnv * env, bool value) {
    localinit(env);

    jobject result = env->CallStaticObjectMethod(g_BooleanClass, g_BooleanValueOf,
            (jboolean) (value != VARIANT_FALSE));
    if (env->ExceptionCheck()) {
        return NULL; // pending exception (e.g. OutOfMemoryError) propagates to the caller
    }
    FATALIF1(result == NULL, "Error getting Boolean object for value %i", value);
    return result;
}

/**
 * Get java.lang.Integer object from int value
 */
jobject IntToObject(JNIEnv * env, jint value) {
    localinit(env);

    jobject result = env->CallStaticObjectMethod(g_IntegerClass, g_IntegerValueOf, value);
    if (env->ExceptionCheck()) {
        return NULL; // pending exception (e.g. OutOfMemoryError) propagates to the caller
    }
    FATALIF1(result == NULL, "Error getting Integer object for value %i", value);
    return result;
}

/**
 * Get java.lang.Long object from long value
 */
jobject LongToObject(JNIEnv * env, LONGLONG value) {
    localinit(env);

    jobject result = env->CallStaticObjectMethod(g_LongClass, g_LongValueOf, (jlong) value);
    if (env->ExceptionCheck()) {
        return NULL; // pending exception (e.g. OutOfMemoryError) propagates to the caller
    }
    FATALIF1(result == NULL, "Error getting Long object for value %li", value);
    return result;
}

/**
 * Get java.lang.Double object from double value
 */
jobject DoubleToObject(JNIEnv * env, double value) {
    localinit(env);

    jobject result = env->CallStaticObjectMethod(g_DoubleClass, g_DoubleValueOf, (jdouble) value);
    if (env->ExceptionCheck()) {
        return NULL; // pending exception (e.g. OutOfMemoryError) propagates to the caller
    }
    FATALIF1(result == NULL, "Error getting Double object for value %f", value);
    return result;
}

/**
 * Get java.lang.String object from BSTR string
 */
jobject BSTRToObject(JNIEnv * env, BSTR value) {
    localinit(env);

    return ToJChar(value).toNewString(env);
}

jobject ByteStringToByteArray(JNIEnv * env, BSTR value) {
    if (value == NULL) {
        return NULL;
    }
    jsize length = (jsize) SysStringLen(value);
    jbyteArray result = env->NewByteArray(length);
    if (result == NULL) {
        return NULL; // OutOfMemoryError pending
    }
    if (length > 0) {
        jbyte * bytes = env->GetByteArrayElements(result, NULL);
        if (bytes == NULL) {
            return NULL; // Exception pending
        }
        for (jsize i = 0; i < length; i++) {
            bytes[i] = (jbyte) value[i]; // Each character is one byte (0..255)
        }
        env->ReleaseByteArrayElements(result, bytes, 0);
    }
    return result;
}

/**
 * Get java.util.Date object from date in FILETIME format
 */
jobject FILETIMEToObject(JNIEnv * env, FILETIME filetime) {
    localinit(env);


    LONGLONG time = (((LONGLONG) filetime.dwHighDateTime) << 32) | filetime.dwLowDateTime;
    LONGLONG javaTime = (time - FILETIME_TO_JAVATIME_SHIFT) / FILETIME_TO_JAVATIME_FACTOR;

    jobject dateObject = env->NewObject(g_DateClass, g_DateConstructor, (jlong) javaTime);
    FATALIF(dateObject == NULL, "Error creating instance of java.util.Date using Date(long) constructor");
    return dateObject;
}

bool ObjectToFILETIME(JNIEnvInstance & jniEnvInstance, jobject obj, FILETIME & filetime) {
    LONGLONG javaTime = (LONGLONG)(jni::Date::getTime(jniEnvInstance, obj));
    if (jniEnvInstance.exceptionCheck()) {
        return false;
    }
    LONGLONG time = javaTime * FILETIME_TO_JAVATIME_FACTOR + FILETIME_TO_JAVATIME_SHIFT;

    filetime.dwHighDateTime = (DWORD)(time >> 32);
    filetime.dwLowDateTime = (DWORD)(time);

    return true;
}

/**
 * Convert PropVariant into java string
 */
jstring PropVariantToString(JNIEnv * env, PROPID propID, const PROPVARIANT &propVariant) {

    UString string;
    ConvertPropertyToString2(string, propVariant, propID, 5);
    return ToJChar(string).toNewString(env);
}

void ObjectToPropVariant(JNIEnvInstance & jniEnvInstance, jobject object, PROPVARIANT * propVariant) {

    localinit(jniEnvInstance);
    NWindows::NCOM::CPropVariant cPropVariant;
    if (object) {
        if (jniEnvInstance->IsInstanceOf(object, g_IntegerClass)) {
            jint value = jniEnvInstance->CallIntMethod(object, g_IntegerIntValue);
            cPropVariant.Set_Int32(value);
        } else if (jniEnvInstance->IsInstanceOf(object, g_StringClass)) {
            cPropVariant = UString(FromJChar(jniEnvInstance, (jstring)object));
        } else if (jniEnvInstance->IsInstanceOf(object, g_BooleanClass)) {
            jboolean value = jniEnvInstance->CallBooleanMethod(object, g_BooleanBooleanValue);
            cPropVariant = (bool) value;
        } else if (jniEnvInstance->IsInstanceOf(object, g_LongClass)) {
            jlong value = jniEnvInstance->CallLongMethod(object, g_LongLongValue);
            cPropVariant = (UInt64) value;
        } else if (jniEnvInstance->IsInstanceOf(object, g_DateClass)) {
            FILETIME filetime;
            ObjectToFILETIME(jniEnvInstance, object, filetime);
            cPropVariant = filetime;
        } else {
            jniEnvInstance.reportError("Can't convert object to PropVariant"); // TODO Improve error message by giving name of the class
        }

    }

    cPropVariant.Detach(propVariant);
}

/**
 * Convert PropVariant into java object: Integer, Double, String and Date
 */
jobject PropVariantToObject(JNIEnvInstance & jniEnvInstance, NWindows::NCOM::CPropVariant * propVariant) {
    localinit(jniEnvInstance);

    switch (propVariant->vt) {
    case VT_EMPTY:
    case VT_NULL:
    case VT_VOID:
        return NULL;

    case VT_I1:
        return IntToObject(jniEnvInstance, propVariant->cVal);

    case VT_I2:
        return IntToObject(jniEnvInstance, propVariant->iVal);

    case VT_INT: // TODO Check this: Variant 'VT_INT'
    case VT_I4:
        return IntToObject(jniEnvInstance, propVariant->lVal);

    case VT_I8:
        return LongToObject(jniEnvInstance, propVariant->hVal.QuadPart);

    case VT_UI8:
        return LongToObject(jniEnvInstance, propVariant->uhVal.QuadPart);

    case VT_UI1:
        return IntToObject(jniEnvInstance, propVariant->bVal);

    case VT_UI2:
        return IntToObject(jniEnvInstance, propVariant->uiVal);

    case VT_UINT: // TODO Check this: Variant 'VT_UINT'
    case VT_UI4:
        return IntToObject(jniEnvInstance, propVariant->ulVal);

    case VT_BOOL:
        return BooleanToObject(jniEnvInstance, propVariant->boolVal);

    case VT_BSTR:
        return BSTRToObject(jniEnvInstance, propVariant->bstrVal);

    case VT_DATE:
    case VT_FILETIME:
        return FILETIMEToObject(jniEnvInstance, propVariant->filetime);

    case VT_R4:
        // Not supported by MyWindows.cpp yet
        //		 return DoubleToObject(env, (double) propVariant->fltVal);
    case VT_R8:
        // Not supported by MyWindows.cpp yet
        //		 return DoubleToObject(env, propVariant->dblVal);
    case VT_CY:
    case VT_DISPATCH:
    case VT_DECIMAL:
    case VT_HRESULT:
    case VT_ERROR:
    case VT_VARIANT:
    case VT_UNKNOWN:

    default:
        jniEnvInstance.reportError("Unsupported PropVariant type. VarType: %i",
                propVariant->vt);

    };

    return NULL;
}

/**
 * Return Java-Class corresponding to the PropVariant Type 'vt'
 */
jclass VarTypeToJavaType(JNIEnvInstance & jniEnvInstance, VARTYPE vt) {
    localinit(jniEnvInstance);

    switch (vt) {

    case VT_EMPTY:
    case VT_NULL:
    case VT_VOID:
        return NULL;

    case VT_I2:
    case VT_I4:
    case VT_I1:
    case VT_UI1:
    case VT_UI2:
    case VT_UI4:
    case VT_INT:
    case VT_UINT:
        return g_IntegerClass;

    case VT_I8:
    case VT_UI8:
        return g_LongClass;

    case VT_BOOL:
        return g_BooleanClass;

    case VT_BSTR:
        return g_StringClass;

    case VT_DATE:
    case VT_FILETIME:
        return g_DateClass;

    case VT_R4:
    case VT_R8:
        // Not supported by MyWindows.cpp yet
        //		return g_DoubleClass;
    case VT_CY:
    case VT_DISPATCH:
    case VT_DECIMAL:
    case VT_HRESULT:
    case VT_ERROR:
    case VT_VARIANT:
    case VT_UNKNOWN:

    default:
        jniEnvInstance.reportError("Unsupported PropVariant type. VarType: %i", vt);

    };

    return NULL;
}

