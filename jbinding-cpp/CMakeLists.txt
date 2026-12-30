PROJECT(SevenZipJBindingCPP)

GET_PROPERTY(SEVENZIPJBINDING_JAR  GLOBAL PROPERTY SEVENZIPJBINDING_JAR) 
GET_PROPERTY(MINGW                  GLOBAL PROPERTY MINGW) 
GET_PROPERTY(WINDOWS                GLOBAL PROPERTY WINDOWS) 

IF(NOT WINDOWS)
    SET(HAVE_PTHREADS No)
    FIND_PACKAGE(Threads)
    IF(CMAKE_USE_PTHREADS_INIT)
        SET(HAVE_PTHREADS Yes)
    ENDIF()
ENDIF()

IF (CMAKE_SYSTEM_NAME MATCHES "CYGWIN.*")
    MESSAGE(FATAL_ERROR "Cygwin build support using -mnocyg (MinGW mode) was cancelled.")
ELSE()
    IF(CMAKE_SYSTEM_NAME MATCHES "Windows.*")
        SET(MINGW 1)
        MESSAGE("-- Compiling on windows (MinGW)")
    ELSE()
        MESSAGE("-- Compiling on posix system: ${CMAKE_SYSTEM_NAME}")
    ENDIF()
ENDIF()

IF(RUNTIME_LIB)
    INCLUDE(../cmake/FindRuntimeLibrary.cmake)
ENDIF()


IF(HAVE_WCHAR_H)
  OPTION(HAVE_UNICODE_WCHAR "Enable Unicode Support" YES)
  MARK_AS_ADVANCED(HAVE_UNICODE_WCHAR)
ELSE(HAVE_WCHAR_H)
  SET(HAVE_UNICODE_WCHAR 0)
ENDIF(HAVE_WCHAR_H)

SET(SEVEN_ZIP_SRC ../7zip)

SET(JBINDING_PLATFORM_CPP_FILES)
IF(MINGW)
    add_definitions(-include PlatformMinGW/StdAfx.h)
    include_directories(PlatformMinGW/)
    IF(MINGW64 OR MINGWARM64)
        set_source_files_properties(PlatformMinGW/MyUser32.cpp PROPERTIES COMPILE_FLAGS -DNO_MY_STDAFX)
        SET(JBINDING_PLATFORM_CPP_FILES
            #PlatformMinGW/MyWindows.cpp
            #PlatformMinGW/MyUser32.cpp
        )
    ENDIF()
ELSE(MINGW)
    ###include_directories(PlatformUnix/)
ENDIF(MINGW)

###include_directories(/usr/include)
###include_directories(/usr/include/c++/4.3)
include_directories(${JAVA_INCLUDE_PATH})
include_directories(${JAVA_INCLUDE_PATH2})

IF(MINGW)
    include_directories(${SEVEN_ZIP_SRC})
    include_directories(${SEVEN_ZIP_SRC}/CPP)
    include_directories(${SEVEN_ZIP_SRC}/C)
ELSE(MINGW)
    include_directories(${SEVEN_ZIP_SRC})
    include_directories(${SEVEN_ZIP_SRC}/CPP)
    include_directories(${SEVEN_ZIP_SRC}/C)
    include_directories(${SEVEN_ZIP_SRC}/CPP/Windows)
    # include_directories(${SEVEN_ZIP_SRC}/CPP/include_windows)
ENDIF(MINGW)
include_directories(${PROJECT_BINARY_DIR}/javah)
include_directories(.)

IF(MINGW32)
    add_definitions(-DMINGW -mthreads -D_JNI_IMPLEMENTATION_)
ENDIF()
IF(MINGW64)
    add_definitions(-DMINGW -mthreads -D_JNI_IMPLEMENTATION_ -D_OLEAUT32_ -D_USER32_)
ENDIF()
IF(MINGWARM64)
    # Windows on Arm (aarch64), built with llvm-mingw (clang). Same JNI/Windows defines as the 64-bit
    # MinGW build. _JNI_IMPLEMENTATION_ makes JNIEXPORT expand to __declspec(dllexport) so the JNI
    # entry points are exported from the DLL. (-mthreads is a no-op flavour thing on clang/arm64.)
    add_definitions(-DMINGW -D_JNI_IMPLEMENTATION_ -D_OLEAUT32_ -D_USER32_)
ENDIF()

IF(CMAKE_BUILD_TYPE STREQUAL "Debug")
    MESSAGE("---------- DEBUG MODE ---------------")
    add_definitions(
        -DTRACE_OBJECTS_ON
        -D_DEBUG
        -ggdb3 -O0
    )
ELSE()
    add_definitions(
        -DNDEBUG
    )

    IF(APPLE)
        add_definitions( -O )
    ELSE()
        add_definitions( -O2 )
    ENDIF()
ENDIF()

add_definitions(
#    -DTRACE_ON
    -fPIC
    -fexceptions
    # Disable 7-Zip's 256-bit VAES AES path (x86/x64 only; see 7zip/C/AesOpt.c). Old MinGW binutils
    # can't assemble the vaes* opcodes, and VAES faulted under QEMU x86_64 in CI. AES-NI stays on.
    -DZ7_JB_DISABLE_VAES
    # Atomic AddRef()/Release() for 7-Zip's COM-like objects (7-Zip's own switch, see CPP/Common/MyCom.h).
    # Java threads reference the same archive object concurrently (property reads while another thread extracts
    # or closes); with the plain ++/-- reference count two concurrent calls lost an update, the count hit zero
    # early and the archive handler was deleted while in use (issue #70).
    -DZ7_COM_USE_ATOMIC
)

IF(MINGW)
    add_definitions(
        -D_FILE_OFFSET_BITS=64
        -D_LARGEFILE_SOURCE
        -D_REENTRANT
        #-DENV_UNIX
        -DUNICODE      # since 9.13
        -D_UNICODE     # since 9.13
        -DBREAK_HANDLER
        -DBENCH_MT
        # Opt out of 7-Zip's NTFS security-descriptor/privilege code (EnumDirItems.cpp ->
        # InitLocalPrivileges(), defined only in 7-Zip's ArchiveExtractCallback.cpp/UpdateCallback.cpp
        # which jbinding does NOT link - it uses its own CPPToJava*Callback). On a *nix build this code
        # is never compiled (no _WIN32); defining this makes the Windows/MinGW build match and avoids
        # 'undefined symbol: InitLocalPrivileges()' at link time. jbinding never exposes this feature.
        -DZ7_JB_NO_SECURITY_CODE
    )
ELSE(MINGW)
#  -s 
    add_definitions(
        -pipe
        -D_FILE_OFFSET_BITS=64
        -D_LARGEFILE_SOURCE
        -D_REENTRANT
        -DENV_UNIX
        -D_7ZIP_LARGE_PAGES
        -DENV_HAVE_GCCVISIBILITYPATCH
        #-fvisibility=hidden
        #-fvisibility-inlines-hidden
        
        -DBREAK_HANDLER
        -DUNICODE
        -D_UNICODE
        -DUNIX_USE_WIN_FILE
    )
ENDIF(MINGW)

IF(MINGW)
    SET(SEVEN_ZIP_PLATFORM_SOURCE_FILES
        ${SEVEN_ZIP_SRC}/C/AesOpt.c
        ${SEVEN_ZIP_SRC}/CPP/Windows/FileLink.cpp
        ${SEVEN_ZIP_SRC}/CPP/Common/NewHandler.cpp
    )
ELSE(MINGW)
    # SET(SEVEN_ZIP_PLATFORM_SOURCE_FILES
    #     ${SEVEN_ZIP_SRC}/CPP/myWindows/wine_date_and_time.cpp
    # )
ENDIF(MINGW)

SET(SEVEN_ZIP_SOURCE_FILES
    ${SEVEN_ZIP_SRC}/CPP/Common/CommandLineParser.cpp
    ${SEVEN_ZIP_SRC}/CPP/Common/CRC.cpp
    # Static initializer that calls Crc64GenerateTable() at library load. Without it, the CRC64
    # function pointer (g_Crc64Update in XzCrc64.c) stays NULL and extracting an Xz archive (whose
    # default integrity check is CRC64) calls through NULL -> SIGSEGV. CRC.cpp is the CRC32 equivalent.
    ${SEVEN_ZIP_SRC}/CPP/Common/XzCrc64Init.cpp
    ${SEVEN_ZIP_SRC}/CPP/Common/IntToString.cpp
    ${SEVEN_ZIP_SRC}/CPP/Common/ListFileUtils.cpp
    ####${SEVEN_ZIP_SRC}/CPP/Common/StdInStream.cpp TODO check on Linux, remove it not needed
    ${SEVEN_ZIP_SRC}/CPP/Common/MyString.cpp
    ${SEVEN_ZIP_SRC}/CPP/Common/MyWindows.cpp
    ${SEVEN_ZIP_SRC}/CPP/Common/StringConvert.cpp
    ${SEVEN_ZIP_SRC}/CPP/Common/StringToInt.cpp
    ${SEVEN_ZIP_SRC}/CPP/Common/UTFConvert.cpp
    ${SEVEN_ZIP_SRC}/CPP/Common/MyVector.cpp
    ${SEVEN_ZIP_SRC}/CPP/Common/MyMap.cpp
    ${SEVEN_ZIP_SRC}/CPP/Common/MyXml.cpp
    ${SEVEN_ZIP_SRC}/CPP/Common/Wildcard.cpp

    ${SEVEN_ZIP_SRC}/CPP/Windows/FileDir.cpp
    ${SEVEN_ZIP_SRC}/CPP/Windows/FileFind.cpp
    ${SEVEN_ZIP_SRC}/CPP/Windows/FileIO.cpp
    ${SEVEN_ZIP_SRC}/CPP/Windows/FileLink.cpp
    ${SEVEN_ZIP_SRC}/CPP/Windows/FileName.cpp
    ${SEVEN_ZIP_SRC}/CPP/Windows/PropVariant.cpp
    ${SEVEN_ZIP_SRC}/CPP/Windows/PropVariantConv.cpp
    ${SEVEN_ZIP_SRC}/CPP/Windows/PropVariantUtils.cpp
    ${SEVEN_ZIP_SRC}/CPP/Windows/Synchronization.cpp
    ${SEVEN_ZIP_SRC}/CPP/Windows/System.cpp
    ${SEVEN_ZIP_SRC}/CPP/Windows/TimeUtils.cpp

    ${SEVEN_ZIP_SRC}/CPP/7zip/Common/CreateCoder.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Common/CWrappers.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Common/FilePathAutoRename.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Common/FileStreams.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Common/FilterCoder.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Common/InBuffer.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Common/InOutTempBuffer.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Common/LimitedStreams.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Common/MemBlocks.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Common/MethodId.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Common/MethodProps.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Common/OffsetStream.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Common/OutBuffer.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Common/OutMemStream.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Common/ProgressMt.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Common/ProgressUtils.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Common/PropId.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Common/StreamBinder.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Common/StreamObjects.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Common/StreamUtils.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Common/UniqBlocks.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Common/VirtThread.cpp

    ${SEVEN_ZIP_SRC}/CPP/7zip/UI/Common/LoadCodecs.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/UI/Common/PropIDUtils.cpp
    # 7-Zip 23.01: the core open/property path references NHash::CHandler (hash-archive handler).
    # Newer GCC dead-code-eliminated it; older toolchains (old-glibc compat) need it linked.
    # These provide its vtable + deps; --gc-sections drops what stays unreachable at link time.
    ${SEVEN_ZIP_SRC}/CPP/7zip/UI/Common/HashCalc.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/UI/Common/EnumDirItems.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/UI/Common/SortUtils.cpp
    ${SEVEN_ZIP_SRC}/CPP/Common/DynLimBuf.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/UI/Console/ConsoleClose.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Archive/ZHandler.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Archive/Bz2Handler.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Archive/DeflateProps.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Archive/GzHandler.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Archive/FatHandler.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Archive/HandlerCont.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Archive/ExtHandler.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Archive/HfsHandler.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Archive/LzmaHandler.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Archive/NtfsHandler.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Archive/PpmdHandler.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Archive/SplitHandler.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Archive/XzHandler.cpp

    ${SEVEN_ZIP_SRC}/CPP/7zip/Archive/Common/CoderMixer2.cpp
    ####${SEVEN_ZIP_SRC}/CPP/7zip/Archive/Common/CrossThreadProgress.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Archive/Common/DummyOutStream.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Archive/Common/FindSignature.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Archive/Common/HandlerOut.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Archive/Common/InStreamWithCRC.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Archive/Common/ItemNameUtils.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Archive/Common/MultiStream.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Archive/Common/OutStreamWithCRC.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Archive/Common/OutStreamWithSha1.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Archive/Common/ParseProperties.cpp

    ${SEVEN_ZIP_SRC}/CPP/7zip/Archive/7z/7zCompressionMode.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Archive/7z/7zDecode.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Archive/7z/7zEncode.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Archive/7z/7zExtract.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Archive/7z/7zFolderInStream.cpp
    ####${SEVEN_ZIP_SRC}/CPP/7zip/Archive/7z/7zFolderOutStream.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Archive/7z/7zHandler.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Archive/7z/7zHandlerOut.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Archive/7z/7zHeader.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Archive/7z/7zIn.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Archive/7z/7zOut.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Archive/7z/7zProperties.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Archive/7z/7zSpecStream.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Archive/7z/7zUpdate.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Archive/7z/7zRegister.cpp

    ${SEVEN_ZIP_SRC}/CPP/7zip/Archive/Cab/CabBlockInStream.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Archive/Cab/CabHandler.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Archive/Cab/CabHeader.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Archive/Cab/CabIn.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Archive/Cab/CabRegister.cpp

    ${SEVEN_ZIP_SRC}/CPP/7zip/Archive/LzhHandler.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Compress/LzhDecoder.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Compress/LzmsDecoder.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Compress/LzfseDecoder.cpp
    # New in 7-Zip 26.03: Zstandard decoder (used by ZipHandler + the .zst archive handler).
    ${SEVEN_ZIP_SRC}/CPP/7zip/Compress/ZstdDecoder.cpp

    ${SEVEN_ZIP_SRC}/CPP/7zip/Archive/Chm/ChmHandler.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Archive/Chm/ChmIn.cpp

    ${SEVEN_ZIP_SRC}/CPP/7zip/Archive/Udf/UdfHandler.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Archive/Udf/UdfIn.cpp

    ${SEVEN_ZIP_SRC}/CPP/7zip/Archive/Wim/WimHandler.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Archive/Wim/WimHandlerOut.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Archive/Wim/WimIn.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Archive/Wim/WimRegister.cpp

    # # Com ??


    ${SEVEN_ZIP_SRC}/CPP/7zip/Archive/ArHandler.cpp

    ${SEVEN_ZIP_SRC}/CPP/7zip/Archive/RpmHandler.cpp

    ${SEVEN_ZIP_SRC}/CPP/7zip/Archive/XarHandler.cpp

    ${SEVEN_ZIP_SRC}/CPP/7zip/Archive/ArjHandler.cpp

    ${SEVEN_ZIP_SRC}/CPP/7zip/Archive/CpioHandler.cpp


    ${SEVEN_ZIP_SRC}/CPP/7zip/Archive/Iso/IsoHandler.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Archive/Iso/IsoHeader.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Archive/Iso/IsoIn.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Archive/Iso/IsoRegister.cpp

    ${SEVEN_ZIP_SRC}/CPP/7zip/Archive/Nsis/NsisDecode.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Archive/Nsis/NsisHandler.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Archive/Nsis/NsisIn.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Archive/Nsis/NsisRegister.cpp

    ${SEVEN_ZIP_SRC}/CPP/7zip/Archive/Rar/RarHandler.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Archive/Rar/Rar5Handler.cpp

    ${SEVEN_ZIP_SRC}/CPP/7zip/Archive/Tar/TarHandler.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Archive/Tar/TarHandlerOut.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Archive/Tar/TarHeader.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Archive/Tar/TarIn.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Archive/Tar/TarOut.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Archive/Tar/TarRegister.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Archive/Tar/TarUpdate.cpp

    # # Udf

    # # Wim

    ${SEVEN_ZIP_SRC}/CPP/7zip/Archive/Zip/ZipAddCommon.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Archive/Zip/ZipHandler.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Archive/Zip/ZipHandlerOut.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Archive/Zip/ZipIn.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Archive/Zip/ZipItem.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Archive/Zip/ZipOut.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Archive/Zip/ZipUpdate.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Archive/Zip/ZipRegister.cpp

    ${SEVEN_ZIP_SRC}/CPP/7zip/Compress/Bcj2Coder.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Compress/Bcj2Register.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Compress/BcjCoder.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Compress/BcjRegister.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Compress/BitlDecoder.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Compress/BranchMisc.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Compress/BranchRegister.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Compress/ByteSwap.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Compress/BZip2Crc.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Compress/BZip2Decoder.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Compress/BZip2Encoder.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Compress/BZip2Register.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Compress/CopyCoder.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Compress/CopyRegister.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Compress/Deflate64Register.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Compress/DeflateDecoder.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Compress/DeflateEncoder.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Compress/DeflateRegister.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Compress/DeltaFilter.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Compress/Lzma2Decoder.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Compress/Lzma2Encoder.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Compress/Lzma2Register.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Compress/ImplodeDecoder.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Compress/ImplodeHuffmanDecoder.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Compress/LzmaDecoder.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Compress/LzmaEncoder.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Compress/LzmaRegister.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Compress/LzOutWindow.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Compress/LzxDecoder.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Compress/PpmdDecoder.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Compress/PpmdEncoder.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Compress/PpmdRegister.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Compress/PpmdZip.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Compress/QuantumDecoder.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Compress/Rar1Decoder.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Compress/Rar2Decoder.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Compress/Rar3Decoder.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Compress/Rar3Vm.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Compress/Rar5Decoder.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Compress/RarCodecsRegister.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Compress/ShrinkDecoder.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Compress/ZDecoder.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Compress/XpressDecoder.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Compress/XzEncoder.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Compress/XzDecoder.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Compress/ZlibDecoder.cpp


    ${SEVEN_ZIP_SRC}/CPP/7zip/Crypto/7zAes.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Crypto/7zAesRegister.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Crypto/HmacSha1.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Crypto/HmacSha256.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Crypto/MyAes.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Crypto/Pbkdf2HmacSha1.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Crypto/RandGen.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Crypto/Rar20Crypto.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Crypto/Rar5Aes.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Crypto/RarAes.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Crypto/WzAes.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Crypto/ZipCrypto.cpp
    ${SEVEN_ZIP_SRC}/CPP/7zip/Crypto/ZipStrong.cpp
    ${SEVEN_ZIP_SRC}/C/Bcj2.c
    ${SEVEN_ZIP_SRC}/C/Bcj2Enc.c
    ${SEVEN_ZIP_SRC}/C/Blake2s.c
    ${SEVEN_ZIP_SRC}/C/Bra.c
    ${SEVEN_ZIP_SRC}/C/Bra86.c
    ${SEVEN_ZIP_SRC}/C/BraIA64.c
    ${SEVEN_ZIP_SRC}/C/BwtSort.c
    ${SEVEN_ZIP_SRC}/C/CpuArch.c
    ${SEVEN_ZIP_SRC}/C/HuffEnc.c
    ${SEVEN_ZIP_SRC}/C/LzFind.c
    ${SEVEN_ZIP_SRC}/C/LzFindMt.c
    ${SEVEN_ZIP_SRC}/C/LzmaDec.c
    ${SEVEN_ZIP_SRC}/C/LzmaEnc.c
    ${SEVEN_ZIP_SRC}/C/Sort.c
    ${SEVEN_ZIP_SRC}/C/Sha1.c
    ${SEVEN_ZIP_SRC}/C/Threads.c
    ${SEVEN_ZIP_SRC}/C/Aes.c
    ${SEVEN_ZIP_SRC}/C/Alloc.c
    ${SEVEN_ZIP_SRC}/C/Sha256.c
    ${SEVEN_ZIP_SRC}/C/7zCrc.c
    ${SEVEN_ZIP_SRC}/C/7zCrcOpt.c
    ${SEVEN_ZIP_SRC}/C/SwapBytes.c
    ${SEVEN_ZIP_SRC}/C/Lzma2DecMt
    ${SEVEN_ZIP_SRC}/C/AesOpt.c
    ${SEVEN_ZIP_SRC}/C/LzFindOpt.c
    ${SEVEN_ZIP_SRC}/C/Sha1Opt.c
    ${SEVEN_ZIP_SRC}/C/Sha256Opt.c
    ${SEVEN_ZIP_SRC}/C/MtDec.c

    ${SEVEN_ZIP_SRC}/C/7zStream.c
    ${SEVEN_ZIP_SRC}/C/Delta.c
    ${SEVEN_ZIP_SRC}/C/Lzma2Dec.c
    ${SEVEN_ZIP_SRC}/C/Lzma2Enc.c
    ${SEVEN_ZIP_SRC}/C/MtCoder.c
    ${SEVEN_ZIP_SRC}/C/Ppmd7.c
    ${SEVEN_ZIP_SRC}/C/Ppmd7Dec.c
    ${SEVEN_ZIP_SRC}/C/Ppmd7aDec.c
    ${SEVEN_ZIP_SRC}/C/Ppmd7Enc.c
    ${SEVEN_ZIP_SRC}/C/Ppmd8.c
    ${SEVEN_ZIP_SRC}/C/Ppmd8Dec.c
    ${SEVEN_ZIP_SRC}/C/Ppmd8Enc.c
    ${SEVEN_ZIP_SRC}/C/Xz.c
    ${SEVEN_ZIP_SRC}/C/XzCrc64.c
    ${SEVEN_ZIP_SRC}/C/XzCrc64Opt.c
    ${SEVEN_ZIP_SRC}/C/XzDec.c
    ${SEVEN_ZIP_SRC}/C/XzEnc.c
    ${SEVEN_ZIP_SRC}/C/XzIn.c
    # New in 7-Zip 26.03: SHA-512 (Xar hashing) and the Zstandard decoder (Zip/.zst).
    ${SEVEN_ZIP_SRC}/C/Sha512.c
    ${SEVEN_ZIP_SRC}/C/Sha512Opt.c
    ${SEVEN_ZIP_SRC}/C/Xxh64.c
    ${SEVEN_ZIP_SRC}/C/ZstdDec.c
)

SET(JBINDING_CPP_FILES
    Debug.cpp
#    idd_def.cpp
    JNITools.cpp
    JavaStaticInfo.cpp
    SevenZipJBinding.cpp
    UniversalArchiveOpenCallback.cpp
    UserTrace.cpp
    CodecTools.cpp
    JBindingTools.cpp
    CHeadCacheInStream.cpp
    NativeFileStreamSupport.cpp
    JavaToCPP/JavaToCPPSevenZip.cpp
    JavaToCPP/JavaToCPPInArchiveImpl.cpp
    JavaToCPP/JavaToCPPOutArchiveImpl.cpp
    CPPToJava/CPPToJavaArchiveUpdateCallback.cpp
    CPPToJava/CPPToJavaCryptoGetTextPassword.cpp
    CPPToJava/CPPToJavaArchiveExtractCallback.cpp
    CPPToJava/CPPToJavaArchiveOpenCallback.cpp
    CPPToJava/CPPToJavaArchiveOpenVolumeCallback.cpp
    CPPToJava/CPPToJavaProgress.cpp
    CPPToJava/CPPToJavaSequentialInStream.cpp
    CPPToJava/CPPToJavaInStream.cpp
    CPPToJava/CPPToJavaSequentialOutStream.cpp
    CPPToJava/CPPToJavaOutStream.cpp

    ../test/CTests/JniToolsTest.cpp
    ../test/CTests/JBindingTest.cpp
    ../test/CTests/EnumTest.cpp
    ../test/CTests/CHeadCacheInStreamTest.cpp
)

SET(JBINDING_JAVAH_H_FILES
    ${PROJECT_SOURCE_DIR}/JavaToCPP/Java/net_sf_sevenzipjbinding_impl_InArchiveImpl.h
    ${PROJECT_SOURCE_DIR}/JavaToCPP/Java/net_sf_sevenzipjbinding_SevenZip.h
)

#SET(CMAKE_C_FLAGS "${CMAKE_C_FLAGS} -fvisibility=hidden -fvisibility-inlines-hidden")

SET(CMAKE_VERBOSE_MAKEFILE OFF)
IF(CMAKE_COMPILER_IS_GNUCC)
    # -ffunction-sections/-fdata-sections + --gc-sections lets the linker drop unreferenced
    # code/data (e.g. 7-Zip 23.01 hash-on-extract paths that this binding never calls). Newer
    # GCC removed them via -O DCE; older toolchains (old-glibc compat) need explicit section GC
    # so -Wl,--no-undefined does not trip over their unused symbols. Also shrinks the binary.
    SET(CMAKE_C_FLAGS "${CMAKE_C_FLAGS} -fmessage-length=0 -ffunction-sections -fdata-sections")
ENDIF(CMAKE_COMPILER_IS_GNUCC)
IF(CMAKE_COMPILER_IS_GNUCXX)
    SET(CMAKE_CXX_FLAGS "${CMAKE_CXX_FLAGS} -fmessage-length=0 -ffunction-sections -fdata-sections")
    # Old cross toolchains (e.g. ARMv5 dockcross = GCC 4.9) default to C++98, but the binding uses
    # C++11 (noexcept / Z7_override). Newer toolchains already default to >= C++14, so only bump the
    # old ones (set here, in CMakeLists, so it survives the dockcross toolchain file's flag override).
    IF(CMAKE_CXX_COMPILER_VERSION VERSION_LESS "6.0")
        SET(CMAKE_CXX_FLAGS "${CMAKE_CXX_FLAGS} -std=gnu++11")
    ENDIF()
ENDIF(CMAKE_COMPILER_IS_GNUCXX)
# Same for old Clang (e.g. the macOS cross toolchain multiarch/crossbuild = Clang 3.8, which defaults
# to C++03): the binding needs C++11 (noexcept / Z7_override), else "expected ';'" on those keywords.
IF(CMAKE_CXX_COMPILER_ID MATCHES "Clang")
    # The binding uses C++11 (noexcept / Z7_override). Clang can default to an older standard:
    #  - AppleClang notably defaults to gnu++98 (so "expected ';'" on noexcept/override) on ALL
    #    versions, including AppleClang 15 -> set -std explicitly for every Apple build;
    #  - old non-Apple Clang (< 6.0) also defaults pre-C++11.
    # On macOS also select libc++ (has C++11 <chrono> etc.; the osxcross default otherwise can't
    # find them: "'chrono' file not found").
    IF(APPLE)
        SET(CMAKE_CXX_FLAGS "${CMAKE_CXX_FLAGS} -std=c++11 -stdlib=libc++")
    ELSEIF(CMAKE_CXX_COMPILER_VERSION VERSION_LESS "6.0")
        SET(CMAKE_CXX_FLAGS "${CMAKE_CXX_FLAGS} -std=c++11")
    ENDIF()
ENDIF()

#ADD_EXECUTABLE(Client7z Client7z.cpp ${P7ZIP_SOURCE_FILES})
#TARGET_LINK_LIBRARIES(Client7z dl)

#<exec executable="${javah}">                                                                                 
#                        <arg value="-jni" />                                                                                 
#                        <arg value="-d" />                                                                                   
#                        <arg path="${workspace}/${sevenzip.javaheaders}" />                                                  
#                        <arg value="-force" />                                                                               
#                        <arg value="-classpath" />                                                                           
#                        <arg path="${basedir}/bin" />                                                                        
#                        <arg value="net.sf.sevenzip.SevenZip" />                                                             
#                        <arg value="net.sf.sevenzip.impl.InArchiveImpl" />                                                   
#                </exec>
SET(JAVAH_OUTPUT_DIR ${PROJECT_BINARY_DIR}/javah)
FILE(MAKE_DIRECTORY ${JAVAH_OUTPUT_DIR})
SET(JAVAH_JAVA_CLASS_LIST
    net.sf.sevenzipjbinding.SevenZip
    net.sf.sevenzipjbinding.impl.InArchiveImpl
    net.sf.sevenzipjbinding.impl.OutArchiveImpl
)

# The same three classes as source files, for the 'javac -h' fallback (JDK 10+ has no 'javah').
SET(JAVAH_JAVA_SRC_LIST
    ${JAVA_SOURCE_DIR}/net/sf/sevenzipjbinding/SevenZip.java
    ${JAVA_SOURCE_DIR}/net/sf/sevenzipjbinding/impl/InArchiveImpl.java
    ${JAVA_SOURCE_DIR}/net/sf/sevenzipjbinding/impl/OutArchiveImpl.java
)

IF(JAVA_HEADER_USE_JAVAC)
    # 'javac -h <dir>' emits the JNI headers as a side effect of compiling the given sources; the full
    # (already built) jar on the classpath resolves every dependency, and -d discards the .class files.
    add_custom_command(OUTPUT ${JBINDING_JAVAH_H_FILES}
                       COMMAND ${JAVA_HEADER_COMPILE} -h ${JAVAH_OUTPUT_DIR} -d ${JAVAH_OUTPUT_DIR}/classes
                                                      -classpath ${SEVENZIPJBINDING_JAR} ${JAVAH_JAVA_SRC_LIST}
                       DEPENDS ${SEVENZIPJBINDING_JAR}
                       WORKING_DIRECTORY ${JAVAH_OUTPUT_DIR}
                       COMMENT "javac -h: generating JNI h-files from ${JAVAH_JAVA_CLASS_LIST}"
    )
ELSE()
    add_custom_command(OUTPUT ${JBINDING_JAVAH_H_FILES}
                       COMMAND ${JAVA_HEADER_COMPILE} -jni -d . -classpath ${SEVENZIPJBINDING_JAR} ${JAVAH_JAVA_CLASS_LIST}
                       DEPENDS ${SEVENZIPJBINDING_JAR}
                       WORKING_DIRECTORY ${JAVAH_OUTPUT_DIR}
                       COMMENT "javah: generating h-files from java classes ${JAVAH_JAVA_CLASS_LIST}"
    )
ENDIF()

add_library(7-Zip-JBinding
            SHARED
            ${JBINDING_CPP_FILES}
            # ${JBINDING_PLATFORM_CPP_FILES}
            ${SEVEN_ZIP_SOURCE_FILES}
            ${SEVEN_ZIP_PLATFORM_SOURCE_FILES}
            ${JBINDING_JAVAH_H_FILES})

#GET_TARGET_PROPERTY(SEVENZIP_JBINDING_LIB 7-Zip-JBinding LOCATION)
#SET_PROPERTY(GLOBAL PROPERTY SEVENZIP_JBINDING_LIB ${SEVENZIP_JBINDING_LIB}) 

IF(STATIC_BUILD)
    SET_PROPERTY(TARGET 7-Zip-JBinding APPEND_STRING PROPERTY LINK_FLAGS " -static-libgcc -static-libstdc++ ")
    IF(MINGWARM64)
        # llvm-mingw: also statically link libc++ / libunwind / libwinpthread so the produced arm64
        # DLL is fully self-contained (no runtime DLLs to ship alongside it, like the other platforms).
        SET_PROPERTY(TARGET 7-Zip-JBinding APPEND_STRING PROPERTY LINK_FLAGS " -static ")
    ENDIF()
ENDIF()

IF(MINGW)
#   TARGET_LINK_LIBRARIES(7-Zip-JBinding c)
ELSEIF(ANDROID)
    # Bionic has pthread and clock_gettime in libc: there is no libpthread or librt. The NDK links the C++
    # runtime statically by default (ANDROID_STL=c++_static) and, from NDK r28, aligns for 16 KB pages.
    TARGET_LINK_LIBRARIES(7-Zip-JBinding dl c)
ELSE(MINGW)
    TARGET_LINK_LIBRARIES(7-Zip-JBinding dl c pthread)
    IF(NOT APPLE)
        # 7-Zip 26.03's TimeUtils.cpp calls clock_gettime(); on old glibc (<2.17, e.g. manylinux2010
        # and the old-glibc ARM cross toolchains) that symbol lives in librt, so link -lrt on Linux.
        # Harmless on modern glibc (librt is a stub there); librt doesn't exist on macOS (NOT APPLE).
        TARGET_LINK_LIBRARIES(7-Zip-JBinding rt)
    ENDIF()
ENDIF(MINGW)



IF(MINGW)

    SET_PROPERTY(TARGET 7-Zip-JBinding APPEND_STRING PROPERTY LINK_FLAGS " -Wall -Wl,--kill-at -mthreads ")

    # Remove default libraries 
    #SET(CMAKE_CXX_STANDARD_LIBRARIES "-g") #-luser32 -loleaut32 -lole32 -lshell32 -lgdi32 -lwinspool -luuid -lcomdlg32 -ladvapi32 -lkernel32 
    #SET(CMAKE_C_STANDARD_LIBRARIES "-g") #-luser32 -loleaut32 -lole32 -lshell32 -lgdi32 -lwinspool -luuid -lcomdlg32 -ladvapi32 -lkernel32 

    # TODO This is from RW branch. Remove later on.
    #        SET_TARGET_PROPERTIES(7-Zip-JBinding PROPERTIES LINK_FLAGS "-Wl,--add-stdcall-alias -mthreads -Wl,--enable-auto-import") # -lpthread -lstdc++ -lws2_32") #-Wl,--add-stdcall-alias
    #    ELSE(MINGW)
    #	TARGET_LINK_LIBRARIES(7-Zip-JBinding ${CMAKE_THREAD_LIBS_INIT})
    #        SET_TARGET_PROPERTIES(7-Zip-JBinding PROPERTIES LINK_FLAGS "-Wl,--add-stdcall-alias -mthreads") # -lpthread -lstdc++ -lws2_32") #-Wl,--add-stdcall-alias
ELSE(MINGW)
    IF(NOT APPLE)
        SET_PROPERTY(TARGET 7-Zip-JBinding APPEND_STRING PROPERTY LINK_FLAGS " -Wl,--gc-sections -Wl,-z,defs -Wl,--no-undefined ") # GC dead sections, then check for missing symbols
        # Export only the JNI entry points. With STATIC_BUILD the C++ runtime is linked in, and exported
        # it collides with the host's libstdc++ (GNU_UNIQUE locale ids bind process-wide): any C++ code
        # loaded after the binding that formats a number through std::ostream then crashes.
        SET(JBINDING_VERSION_SCRIPT ${CMAKE_CURRENT_SOURCE_DIR}/PlatformUnix/lib7-Zip-JBinding.map)
        SET_PROPERTY(TARGET 7-Zip-JBinding APPEND_STRING PROPERTY LINK_FLAGS " -Wl,--version-script=${JBINDING_VERSION_SCRIPT} ")
        SET_PROPERTY(TARGET 7-Zip-JBinding APPEND PROPERTY LINK_DEPENDS ${JBINDING_VERSION_SCRIPT})
    ENDIF()
ENDIF(MINGW)

#TARGET_LINK_LIBRARIES(7-Zip-JBinding duma)
#FILE(WRITE "link.sh" "${CMAKE_CXX_CREATE_SHARED_LIBRARY}")
#IF(CMAKE_COMPILER_IS_GNUCXX)
#  IF(CMAKE_COMPILER_IS_GNUCC)
#    SET(CMAKE_CXX_CREATE_SHARED_LIBRARY
#        "gcc <CMAKE_SHARED_LIBRARY_CXX_FLAGS> <LANGUAGE_COMPILE_FLAGS> <LINK_FLAGS> <CMAKE_SHARED_LIBRARY_CREATE_CXX_FLAGS> <CMAKE_SHARED_LIBRARY_SONAME_CXX_FLAG><TARGET_SONAME> -o <TARGET> <OBJECTS> <LINK_LIBRARIES>")
#  ENDIF()
#ENDIF()

# vim: ts=4 sts=4 sw=4 expandtab
