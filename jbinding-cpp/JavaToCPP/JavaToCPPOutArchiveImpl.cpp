#include "SevenZipJBinding.h"

#include "JNITools.h"

#include "net_sf_sevenzipjbinding_impl_OutArchiveImpl.h"
#include "CodecTools.h"

#include "CPPToJava/CPPToJavaOutStream.h"
#include "CPPToJava/CPPToJavaSequentialOutStream.h"
#include "NativeFileStreamSupport.h"
#include "CPPToJava/CPPToJavaArchiveUpdateCallback.h"

#include "UnicodeHelper.h"
#include "UserTrace.h"

#include "Common/StringToInt.h"

// void updateItemsNative(int archiveFormatIndex, IOutStream outStream, int numberOfItems,
//                        IArchiveUpdateCallback archiveUpdateCallback)

static JBindingSession & GetJBindingSession(JNIEnv * env, jobject thiz) {
    jlong pointer = jni::OutArchiveImpl::jbindingSession_Get(env, thiz);
    FATALIF(!pointer, "GetJBindingSession() : pointer == NULL");

    return *((JBindingSession *) (void *) (size_t) pointer);
}

static IOutArchive * GetArchive(JNIEnv * env, jobject thiz) {
    jlong pointer = jni::OutArchiveImpl::sevenZipArchiveInstance_Get(env, thiz);
    FATALIF(!pointer, "GetArchive() : pointer == NULL");

    return (IOutArchive *) (void *) (size_t) pointer;
}

/*
 * Class:     net_sf_sevenzipjbinding_impl_OutArchiveImpl
 * Method:    updateItemsNative
 * Signature: (ILnet/sf/sevenzipjbinding/ISequentialOutStream;ILnet/sf/sevenzipjbinding/IArchiveUpdateCallback;Z)V
 */
JBINDING_JNIEXPORT void JNICALL Java_net_sf_sevenzipjbinding_impl_OutArchiveImpl_nativeUpdateItems(
                                                                                                   JNIEnv * env,
                                                                                                   jobject thiz,
                                                                                                   jobject outStream,
                                                                                                   jint numberOfItems,
                                                                                                   jobject archiveUpdateCallback) {
    TRACE("OutArchiveImpl.updateItemsNative()");

    JBindingSession & jbindingSession = GetJBindingSession(env, thiz);
    JNINativeCallContext jniNativeCallContext(jbindingSession, env);
    jniNativeCallContext.captureContextClassLoader();
    JNIEnvInstance jniEnvInstance(jbindingSession, jniNativeCallContext, env);

	CMyComPtr<IOutArchive> outArchive(GetArchive(env, thiz));

    jobject archiveFormat = jni::OutArchiveImpl::archiveFormat_Get(env, thiz);
    int archiveFormatIndex = codecTools.getArchiveFormatIndex(jniEnvInstance, archiveFormat);
    jboolean isInArchiveAttached = jni::OutArchiveImpl::inArchive_Get(env, thiz) != NULL;

	if (isUserTraceEnabled(jniEnvInstance, thiz)) {
	    if (isInArchiveAttached) {
	        userTrace(jniEnvInstance, thiz, UString(L"Updating ") << (UInt32)numberOfItems << L" items");
	    } else {
	        userTrace(jniEnvInstance, thiz, UString(L"Compressing ") << (UInt32)numberOfItems << L" items");
	    }
	}

	// Only a Java IOutStream gets the seekable wrapper. A plain ISequentialOutStream used to be wrapped as
	// IOutStream too, so 7-Zip's first Seek() looked up a seek() method the object doesn't have and aborted
	// the JVM ("Method not found: seek()"). Without IOutStream 7-Zip writes zip, tar, gzip, bzip2 and xz
	// sequentially and fails 7z with E_NOTIMPL, which is reported below.
	CMyComPtr<ISequentialOutStream> cppToJavaOutStream;
	bool isSeekableOutStream;
	if (openNativeFileOutStreamIfApplicable(jniEnvInstance, outStream, cppToJavaOutStream)) {
		// A NativeFileOutStream (#109): write the archive to the file natively. A COutFileStream is seekable,
		// so every format (7z included) works.
		if (!cppToJavaOutStream) {
			return; // the file couldn't be created; error already reported
		}
		isSeekableOutStream = true;
	} else {
		isSeekableOutStream = jni::IOutStream::_isInstance(env, outStream);
		if (isSeekableOutStream) {
			cppToJavaOutStream = new CPPToJavaOutStream(jbindingSession, env, outStream);
		} else {
			cppToJavaOutStream = new CPPToJavaSequentialOutStream(jbindingSession, env, outStream);
		}
	}

	CPPToJavaArchiveUpdateCallback * cppToJavaArchiveUpdateCallback = new CPPToJavaArchiveUpdateCallback(
	        jbindingSession, env,
	        archiveUpdateCallback,
	        isInArchiveAttached,
	        archiveFormatIndex,
	        thiz);

	CMyComPtr<IArchiveUpdateCallback> cppToJavaArchiveUpdateCallbackPtr = cppToJavaArchiveUpdateCallback;

	HRESULT hresult  = outArchive->UpdateItems(cppToJavaOutStream, numberOfItems,
			cppToJavaArchiveUpdateCallback);
	if (hresult == E_NOTIMPL && !isSeekableOutStream) {
		jniEnvInstance.reportError(hresult, "Error creating '%s' archive with %i items: this archive format "
				"needs a seekable output stream. Pass an IOutStream (for example RandomAccessFileOutStream or "
				"ByteArrayStream) instead of a plain ISequentialOutStream",
				toUtf8(codecTools.codecs.Formats[archiveFormatIndex].Name).Ptr(),
				(int) numberOfItems);
	} else if (hresult) {
		jniEnvInstance.reportError(hresult, "Error creating '%s' archive with %i items",
				toUtf8(codecTools.codecs.Formats[archiveFormatIndex].Name).Ptr(),
				(int) numberOfItems);
	}

	cppToJavaArchiveUpdateCallback->freeOutItem(jniEnvInstance);
}

/**
 * Convert a property given as name and value strings into the name and value 7-Zip expects, the way the -m switch of
 * the 7-Zip command line does (CPP/7zip/UI/Common/SetProperties.cpp): a number becomes VT_UI4 (VT_UI8 if larger),
 * other text stays a string; an empty value means the switch without a value ('-mqs'): a name ending in '+' or '-'
 * is cut and becomes true or false, otherwise the value is VT_EMPTY.
 */
static void convertProperty(const UString & valueString, UString & name, NWindows::NCOM::CPropVariant & value) {
    value.Clear();
    if (valueString.IsEmpty()) {
        if (!name.IsEmpty()) {
            const wchar_t c = name.Back();
            if (c == L'-') {
                value = false;
            } else if (c == L'+') {
                value = true;
            }
            if (value.vt != VT_EMPTY) {
                name.DeleteBack();
            }
        }
        return;
    }
    const wchar_t * end;
    const UInt64 number = ConvertStringToUInt64(valueString, &end);
    if (*end != 0) {
        value = valueString;
    } else if (number <= (UInt32) 0xFFFFFFFF) {
        value = (UInt32) number;
    } else {
        value = number;
    }
}

static void appendProperty(UString & description, const UString & name, const UString & value) {
    description.Add_Space_if_NotEmpty();
    description += name;
    if (!value.IsEmpty()) {
        description += L'=';
        description += value;
    }
}

/*
 * Class:     net_sf_sevenzipjbinding_impl_OutArchiveImpl
 * Method:    nativeSetProperties
 * Signature: (IIILjava/lang/String;ZLjava/lang/String;[Ljava/lang/String;[Ljava/lang/String;)V
 */
JNIEXPORT void JNICALL Java_net_sf_sevenzipjbinding_impl_OutArchiveImpl_nativeSetProperties
  (JNIEnv * env, jobject thiz, jint compressionLevel, jint headerEncryption, jint threadCount,
   jstring solidSpec, jboolean solidSpecDefined, jstring dictionarySizeSpec, jobjectArray propertyNames,
   jobjectArray propertyValues) {
    TRACE("OutArchiveImpl::nativeSetProperties(). ThreadID=" << PlatformGetCurrentThreadId());

    JBindingSession & jbindingSession = GetJBindingSession(env, thiz);
    JNINativeCallContext jniNativeCallContext(jbindingSession, env);
    JNIEnvInstance jniEnvInstance(jbindingSession, jniNativeCallContext, env);

    CMyComPtr<IOutArchive> outArchive(GetArchive(env, thiz));
    // TODO Delete this and all other such ifs, also in J2CppInArchive.cpp, since this is already tested in GetArchive()
    if (outArchive == NULL) {
        TRACE("Archive==NULL. Do nothing...");
        return;
    }

    // TODO Move query interface to the central location in J2C+SevenZip.cpp
    CMyComPtr<ISetProperties> setProperties;
    HRESULT result = outArchive->QueryInterface(IID_ISetProperties, (void**)&setProperties);
    if (result != S_OK) {
        TRACE("Error getting IID_ISetProperties interface. Result: 0x" << std::hex << result)
        jniNativeCallContext.reportError(result, "Error getting IID_ISetProperties interface.");
        return;
    }

    // The typed settings first, then the properties set by name (IOutFeatureSetProperty): 7-Zip applies them in
    // this order, so a property set by name overrides a typed setting of the same property.
    UStringVector names;
    CObjectVector<NWindows::NCOM::CPropVariant> values;
    UStringVector valueStrings; // As given, for the error message
    unsigned typedCount;

    if (compressionLevel != -1) {
        names.Add(UString(L"X"));
        values.AddNew() = (UInt32) compressionLevel;
        UString value;
        value.Add_UInt32((UInt32) compressionLevel);
        valueStrings.Add(value);
    }
    if (headerEncryption != -1) {
        names.Add(UString(L"HE"));
        values.AddNew() = (headerEncryption != 0);
        valueStrings.Add(UString(headerEncryption ? L"on" : L"off"));
    }
    if (threadCount >= 0) {
        names.Add(UString(L"MT"));
        // Zero means to use the count of available processors.
        if (threadCount == 0) {
            values.AddNew() = true;
            valueStrings.Add(UString(L"on"));
        } else {
            values.AddNew() = (UInt32) threadCount;
            UString value;
            value.Add_UInt32((UInt32) threadCount);
            valueStrings.Add(value);
        }
    }
    if (solidSpecDefined) {
        names.Add(UString(L"S"));
        if (solidSpec == NULL) {
            values.AddNew() = false;
            valueStrings.Add(UString(L"off"));
        } else {
            UString solidSpecString(FromJChar(env, solidSpec));
            values.AddNew() = solidSpecString;
            valueStrings.Add(solidSpecString);
        }
    }
    if (dictionarySizeSpec != NULL) {
        // "0d": dictionary size of the first (main) compression method.
        names.Add(UString(L"0d"));
        UString dictionarySizeString(FromJChar(env, dictionarySizeSpec));
        values.AddNew() = dictionarySizeString;
        valueStrings.Add(dictionarySizeString);
    }
    typedCount = names.Size();

    jsize propertyCount = propertyNames == NULL ? 0 : env->GetArrayLength(propertyNames);
    for (jsize i = 0; i < propertyCount; i++) {
        jstring nameString = (jstring) env->GetObjectArrayElement(propertyNames, i);
        jstring valueString = (jstring) env->GetObjectArrayElement(propertyValues, i);
        if (jniEnvInstance.exceptionCheck()) {
            return;
        }
        UString name(FromJChar(env, nameString));
        UString value(FromJChar(env, valueString));
        env->DeleteLocalRef(nameString);
        env->DeleteLocalRef(valueString);
        valueStrings.Add(value);
        convertProperty(value, name, values.AddNew());
        names.Add(name);
    }

    CRecordVector<const wchar_t *> namePointers;
    UString description; // The properties as sent, to tell in the error message which one 7-Zip rejected
    for (unsigned i = 0; i < names.Size(); i++) {
        namePointers.Add((const wchar_t *) names[i]);
        appendProperty(description, names[i], valueStrings[i]);
    }
    CRecordVector<PROPVARIANT> propValues;
    for (unsigned i = 0; i < values.Size(); i++) {
        propValues.Add(values[i]);
    }

    result = setProperties->SetProperties(namePointers.ConstData(), propValues.ConstData(), names.Size());
    if (result) {
        // 7-Zip doesn't tell which property it rejected. Find the first property set by name that 7-Zip rejects on
        // its own. The archive object keeps the properties of the last call, but this operation fails anyway, and
        // the next one sends its complete set again.
        UString rejected;
        for (unsigned i = typedCount; i < names.Size() && rejected.IsEmpty(); i++) {
            if (setProperties->SetProperties(&namePointers[i], &propValues[i], 1) != S_OK) {
                appendProperty(rejected, names[i], valueStrings[i]);
            }
        }
        AString descriptionUtf8 = toUtf8(description);
        TRACE("Error setting archive properties (" << descriptionUtf8.Ptr() << "). Result: 0x" << std::hex << result)
        if (rejected.IsEmpty()) {
            jniNativeCallContext.reportError(result, "Error setting archive properties: %s", descriptionUtf8.Ptr());
        } else {
            jniNativeCallContext.reportError(result, "Error setting archive properties: %s. Rejected: %s",
                    descriptionUtf8.Ptr(), toUtf8(rejected).Ptr());
        }
        return;
    }
}

/*
 * Class:     net_sf_sevenzipjbinding_impl_OutArchiveImpl
 * Method:    nativeClose
 * Signature: ()V
 */
JNIEXPORT void JNICALL Java_net_sf_sevenzipjbinding_impl_OutArchiveImpl_nativeClose
  (JNIEnv * env, jobject thiz) {

    TRACE("InArchiveImpl::nativeClose(). ThreadID=" << PlatformGetCurrentThreadId());

    JBindingSession & jbindingSession = GetJBindingSession(env, thiz);
    {
        JNINativeCallContext jniNativeCallContext(jbindingSession, env);
        JNIEnvInstance jniEnvInstance(jbindingSession, jniNativeCallContext, env);

        CMyComPtr<IOutArchive> outArchive(GetArchive(env, thiz));

        outArchive->Release();

        jni::OutArchiveImpl::sevenZipArchiveInstance_Set(env, thiz, 0);
        jni::OutArchiveImpl::jbindingSession_Set(env, thiz, 0);

        TRACE("sevenZipArchiveInstance and jbindingSession references cleared, outArchive released")
    }
    delete &jbindingSession;

    TRACE("OutArchive closed")
}
