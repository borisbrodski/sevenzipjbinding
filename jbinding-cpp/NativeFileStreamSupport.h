#ifndef NATIVEFILESTREAMSUPPORT_H_
#define NATIVEFILESTREAMSUPPORT_H_

#include "SevenZipJBinding.h"
#include "JBindingTools.h"

/**
 * Native file streams (issue #109). A net.sf.sevenzipjbinding.impl.NativeFileInStream / NativeFileOutStream carries
 * only a path; where the binding would otherwise wrap a Java stream in a CPPToJavaInStream / CPPToJavaOutStream, it
 * opens the file with 7-Zip's own CInFileStream / COutFileStream instead, so the engine reads and writes the file in
 * C++ with no JNI call and no byte[] per chunk.
 */

/**
 * If {@code javaStream} is a NativeFileInStream, open its file with a native CInFileStream and return {@code true}:
 * {@code result} then holds the opened stream, or is NULL if the file couldn't be opened (an error was reported on
 * {@code jniEnvInstance}, so the calling operation fails). If {@code javaStream} is any other object, return
 * {@code false} and leave {@code result} untouched - the caller wraps it the usual way.
 */
bool openNativeFileInStreamIfApplicable(JNIEnvInstance & jniEnvInstance, jobject javaStream,
        CMyComPtr<IInStream> & result);

/**
 * Output counterpart of {@link openNativeFileInStreamIfApplicable}: a NativeFileOutStream is created/truncated with a
 * native COutFileStream. The result is a seekable stream (IOutStream), so it works for every archive format.
 */
bool openNativeFileOutStreamIfApplicable(JNIEnvInstance & jniEnvInstance, jobject javaStream,
        CMyComPtr<ISequentialOutStream> & result);

#endif /* NATIVEFILESTREAMSUPPORT_H_ */
