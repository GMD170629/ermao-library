# The release tarball is kept intact for reproducible Android/iOS builds.
set(seven_zip_package "${CMAKE_CURRENT_LIST_DIR}/vendor/7z2606-src.tar.xz")
file(SHA256 "${seven_zip_package}" package_digest)
if(NOT package_digest STREQUAL "a4e374c8f864f51df48c2cfd0e1413ec3b2ea030deae852d6a655402ebb61ac4")
    message(FATAL_ERROR "7-Zip source does not match the upstream lock")
endif()
set(seven_zip_root "${CMAKE_CURRENT_BINARY_DIR}/7zip-26.06")
if(NOT EXISTS "${seven_zip_root}/.ready")
    file(ARCHIVE_EXTRACT INPUT "${seven_zip_package}" DESTINATION "${seven_zip_root}")
    file(WRITE "${seven_zip_root}/.ready" "${package_digest}")
endif()

# Keep the upstream password-derived caches local to one call. With Z7_ST
# process-global entries would also race when two books open concurrently.
function(local_archive_cache unit declaration method)
    set(path "${seven_zip_root}/CPP/7zip/Crypto/${unit}.cpp")
    file(READ "${path}" source)
    string(FIND "${source}" "static ${declaration}" found)
    if(NOT found EQUAL -1)
        string(REPLACE "static ${declaration}" "" source "${source}")
        string(REPLACE "${method}\n{" "${method}\n{\n  ${declaration}" source "${source}")
        file(WRITE "${path}" "${source}")
    endif()
endfunction()
local_archive_cache("7zAes" "CKeyInfoCache g_GlobalKeyCache(32);" "void CBase::PrepareKey()")
local_archive_cache("Rar5Aes" "CKey g_Key;" "bool CDecoder::CalcKey_and_CheckPassword()")

add_library(ermao_archive_codecs STATIC)
set_target_properties(ermao_archive_codecs PROPERTIES
    CXX_STANDARD 17 CXX_STANDARD_REQUIRED YES
    POSITION_INDEPENDENT_CODE YES C_VISIBILITY_PRESET hidden CXX_VISIBILITY_PRESET hidden)
# ZIP's input handler needs CMultiMethodProps even in a reader. Make just
# those declarations and definitions available. Mixing Z7_EXTRACT_ONLY
# between translation units changes the layout of CFilterCoder.
foreach(extension IN ITEMS h cpp)
    set(handler "${seven_zip_root}/CPP/7zip/Archive/Common/HandlerOut.${extension}")
    file(READ "${handler}" source)
    if(source MATCHES "#ifndef Z7_EXTRACT_ONLY")
        string(REPLACE "#ifndef Z7_EXTRACT_ONLY" "#if 1" source "${source}")
        file(WRITE "${handler}" "${source}")
    endif()
endforeach()
target_compile_definitions(ermao_archive_codecs PRIVATE Z7_ST Z7_EXTRACT_ONLY)
target_include_directories(ermao_archive_codecs PRIVATE "${seven_zip_root}/CPP")
function(archive_sources directory extension)
    foreach(name IN LISTS ARGN)
        set(unit "${seven_zip_root}/${directory}/${name}.${extension}")
        target_sources(ermao_archive_codecs PRIVATE "${unit}")
    endforeach()
endfunction()
archive_sources(C c
    7zBuf2 7zCrc 7zCrcOpt 7zStream Aes AesOpt Alloc Bcj2 Blake2s Bra Bra86 BraIA64
    CpuArch Delta Lzma2Dec Lzma2DecMt MtDec LzmaDec Ppmd7 Ppmd7Dec Ppmd7aDec Ppmd8 Ppmd8Dec Ppmd8Enc
    Sha1 Sha1Opt Sha256 Sha256Opt SwapBytes Xxh64 Xz XzDec XzCrc64 XzCrc64Opt ZstdDec)
archive_sources(CPP/Common cpp CRC CrcReg DynLimBuf IntToString MyMap MyString MyVector
    Sha1Prepare Sha256Prepare StringConvert StringToInt UTFConvert Wildcard XzCrc64Init)
if(NOT WIN32)
    archive_sources(CPP/Common cpp MyWindows)
endif()
archive_sources(CPP/Windows cpp PropVariant PropVariantConv PropVariantUtils System TimeUtils)
archive_sources(CPP/7zip/Common cpp CreateCoder CWrappers InBuffer FilterCoder LimitedStreams
    MethodId MethodProps OffsetStream OutBuffer ProgressUtils PropId StreamObjects StreamUtils UniqBlocks)
archive_sources(CPP/7zip/Archive/Common cpp CoderMixer2 DummyOutStream FindSignature
    InStreamWithCRC ItemNameUtils MultiStream OutStreamWithCRC HandlerOut ParseProperties)
archive_sources(CPP/7zip/Archive/7z cpp 7zCompressionMode 7zDecode 7zExtract 7zHandler
    7zHeader 7zIn 7zProperties 7zSpecStream 7zRegister)
archive_sources(CPP/7zip/Archive/Zip cpp ZipHandler ZipIn ZipItem ZipRegister)
target_sources(ermao_archive_codecs PRIVATE src/zip_read_only.cpp)
archive_sources(CPP/7zip/Archive/Rar cpp RarHandler Rar5Handler)
archive_sources(CPP/7zip/Compress cpp Bcj2Coder Bcj2Register BcjCoder BcjRegister
    BitlDecoder BranchMisc BranchRegister ByteSwap BZip2Crc BZip2Decoder BZip2Register
    CopyCoder CopyRegister Deflate64Register DeflateDecoder DeflateRegister DeltaFilter
    ImplodeDecoder LzfseDecoder Lzma2Decoder Lzma2Register LzmaDecoder LzmaRegister
    LzOutWindow PpmdDecoder PpmdRegister PpmdZip Rar1Decoder Rar2Decoder Rar3Decoder
    Rar3Vm Rar5Decoder RarCodecsRegister ShrinkDecoder XzDecoder ZstdDecoder)
archive_sources(CPP/7zip/Crypto cpp 7zAes 7zAesRegister HmacSha1 HmacSha256 MyAes MyAesReg
    Pbkdf2HmacSha1 RandGen WzAes ZipCrypto ZipStrong Rar20Crypto Rar5Aes RarAes)
