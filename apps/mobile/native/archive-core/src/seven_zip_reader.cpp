#include "seven_zip_reader.h"

#include <cstdio>
#include <cstring>
#include <cwchar>
#include <memory>
#include <sys/stat.h>

#include "Common/MyWindows.h"
#include "Common/MyInitGuid.h"
#include "Common/MyCom.h"
#include "Common/UTFConvert.h"
#include "Windows/PropVariant.h"
#include "7zip/Common/RegisterArc.h"
#include "7zip/Common/StreamObjects.h"
#include "7zip/ICoder.h"
#include "7zip/IPassword.h"

using NWindows::NCOM::CPropVariant;

// Only the four compiled format handlers can register. The table is immutable
// after static initialization. It contains no publication or password state.
static const CArcInfo *formats[256] = {};

void RegisterArc(const CArcInfo *info) throw() {
    formats[info->Id] = info;
}

namespace {
void failure(ermao_archive_error *error, const char *code, const char *message) {
    if (!error) return;
    std::snprintf(error->code, sizeof(error->code), "%s", code);
    std::snprintf(error->message, sizeof(error->message), "%s", message);
}

void locked(ermao_archive_error *error, bool supplied) {
    failure(error, supplied ? "COMIC_PASSWORD_INVALID" : "COMIC_PASSWORD_REQUIRED",
            "A matching archive password is required");
}

Z7_CLASS_IMP_IInStream(ArchiveFile)
public:
    FILE *file = nullptr;
    ~ArchiveFile() { if (file) std::fclose(file); }
};

Z7_COM7F_IMF(ArchiveFile::Read(void *data, UInt32 size, UInt32 *processed)) {
    size_t n = std::fread(data, 1, size, file);
    if (processed) *processed = static_cast<UInt32>(n);
    return std::ferror(file) ? E_FAIL : S_OK;
}

Z7_COM7F_IMF(ArchiveFile::Seek(Int64 offset, UInt32 origin, UInt64 *position)) {
    if (origin > STREAM_SEEK_END) return E_INVALIDARG;
#ifdef _WIN32
    if (_fseeki64(file, offset, origin)) return E_FAIL;
    const auto pos = _ftelli64(file);
#else
    if (fseeko(file, offset, origin)) return E_FAIL;
    const auto pos = ftello(file);
#endif
    if (pos < 0) return E_FAIL;
    if (position) *position = static_cast<UInt64>(pos);
    return S_OK;
}

HRESULT providePassword(const char *password, BSTR *out) {
    *out = nullptr;
    if (!password || !*password) return E_ABORT;
    UString_Wipe converted;
    if (!ConvertUTF8ToUnicode(AString(password), converted)) return E_INVALIDARG;
    return StringToBstr(converted, out);
}

class OpenCallback final : public IArchiveOpenCallback, public ICryptoGetTextPassword, public CMyUnknownImp {
    Z7_IFACES_IMP_UNK_2(IArchiveOpenCallback, ICryptoGetTextPassword)
public:
    const char *password = nullptr;
    bool asked = false;
};
Z7_COM7F_IMF(OpenCallback::SetTotal(const UInt64 *, const UInt64 *)) { return S_OK; }
Z7_COM7F_IMF(OpenCallback::SetCompleted(const UInt64 *, const UInt64 *)) { return S_OK; }
Z7_COM7F_IMF(OpenCallback::CryptoGetTextPassword(BSTR *out)) {
    asked = true;
    return providePassword(password, out);
}

class ExtractCallback final : public IArchiveExtractCallback, public ICryptoGetTextPassword, public CMyUnknownImp {
    Z7_IFACES_IMP_UNK_2(IArchiveExtractCallback, ICryptoGetTextPassword)
    Z7_IFACE_COM7_IMP(IProgress)
public:
    const char *password = nullptr;
    UInt32 target = 0;
    bool selected = false;
    bool asked = false;
    Int32 result = NArchive::NExtract::NOperationResult::kUnavailable;
    CMyComPtr<ISequentialOutStream> stream;
};
Z7_COM7F_IMF(ExtractCallback::SetTotal(UInt64)) { return S_OK; }
Z7_COM7F_IMF(ExtractCallback::SetCompleted(const UInt64 *)) { return S_OK; }
Z7_COM7F_IMF(ExtractCallback::PrepareOperation(Int32)) { return S_OK; }
Z7_COM7F_IMF(ExtractCallback::GetStream(UInt32 index, ISequentialOutStream **out, Int32 mode)) {
    *out = nullptr;
    selected = index == target && mode == NArchive::NExtract::NAskMode::kExtract;
    if (selected) {
        *out = stream;
        (*out)->AddRef();
    }
    return S_OK;
}
Z7_COM7F_IMF(ExtractCallback::SetOperationResult(Int32 status)) {
    if (selected) result = status;
    return S_OK;
}
Z7_COM7F_IMF(ExtractCallback::CryptoGetTextPassword(BSTR *out)) {
    asked = true;
    return providePassword(password, out);
}

bool flag(IInArchive *archive, UInt32 index, PROPID id) {
    CPropVariant property;
    return archive->GetProperty(index, id, &property) == S_OK &&
        property.vt == VT_BOOL && property.boolVal != VARIANT_FALSE;
}
bool link(IInArchive *archive, UInt32 index) {
    CPropVariant sym, hard, attrs;
    if (archive->GetProperty(index, kpidSymLink, &sym) == S_OK && sym.vt == VT_BSTR) return true;
    if (archive->GetProperty(index, kpidHardLink, &hard) == S_OK && hard.vt == VT_BSTR) return true;
    return archive->GetProperty(index, kpidPosixAttrib, &attrs) == S_OK &&
           attrs.vt == VT_UI4 && (attrs.ulVal & 0170000U) == 0120000U;
}
} // namespace

struct ermao_seven_reader {
    CMyComPtr<IInArchive> archive;
    AString name;
    const char *password;
    UInt32 count = 0;
    UInt32 next = 0;
    ~ermao_seven_reader() { if (archive) archive->Close(); }
};

ermao_seven_reader *ermao_seven_open(const char *path, const unsigned char *memory, size_t size,
                                     const char *password, ermao_archive_error *error) try {
    CMyComPtr<IInStream> input;
    if (memory) {
        auto *stream = new CBufInStream();
        input = stream;
        stream->Init(memory, size);
    } else {
        auto *stream = new ArchiveFile();
        input = stream;
        stream->file = std::fopen(path, "rb");
        if (!stream->file) {
            failure(error, "ARCHIVE_OPEN_FAILED", "Cannot open archive");
            return nullptr;
        }
    }
    Byte sig[8] = {};
    UInt32 n = 0;
    if (input->Read(sig, sizeof(sig), &n) != S_OK || n != sizeof(sig) ||
        input->Seek(0, STREAM_SEEK_SET, nullptr) != S_OK) {
        failure(error, "ARCHIVE_HEADER_INVALID", "Archive header is missing");
        return nullptr;
    }
    const unsigned id = !std::memcmp(sig, "7z", 2) ? 7 :
                        !std::memcmp(sig, "Rar!", 4) ? (sig[6] == 1 ? 0xcc : 3) : 1;
    if (!formats[id]) {
        failure(error, "ARCHIVE_FORMAT_SETUP_FAILED", "Required archive codec is unavailable");
        return nullptr;
    }
    auto reader = std::make_unique<ermao_seven_reader>();
    reader->archive = formats[id]->CreateInArchive();
    reader->password = password;
    auto *callback = new OpenCallback();
    CMyComPtr<IArchiveOpenCallback> holder = callback;
    callback->password = password;
    if (reader->archive->Open(input, nullptr, holder) != S_OK ||
        reader->archive->GetNumberOfItems(&reader->count) != S_OK) {
        if (callback->asked) locked(error, password != nullptr);
        else failure(error, "ARCHIVE_HEADER_INVALID", "Cannot read archive directory");
        return nullptr;
    }
    return reader.release();
} catch (...) {
    failure(error, "ARCHIVE_OPEN_FAILED", "Cannot initialize the archive reader");
    return nullptr;
}

void ermao_seven_close(ermao_seven_reader *reader) { delete reader; }

int ermao_seven_next(ermao_seven_reader *reader, const char **path, int64_t *size,
                     int *encrypted, ermao_archive_error *error) try {
    if (reader->next >= reader->count) return 0;
    UInt32 i = reader->next++;
    IInArchive *archive = reader->archive;
    *path = nullptr;
    *size = 0;
    *encrypted = 0;
    CPropVariant name, length;
    if (archive->GetProperty(i, kpidSize, &length) != S_OK || length.vt != VT_UI8 ||
        length.uhVal.QuadPart > INT64_MAX) return 1;
    *size = static_cast<int64_t>(length.uhVal.QuadPart);
    if (flag(archive, i, kpidIsDir) || flag(archive, i, kpidIsAnti) || link(archive, i) ||
        archive->GetProperty(i, kpidPath, &name) != S_OK || name.vt != VT_BSTR ||
        !name.bstrVal || SysStringLen(name.bstrVal) != std::wcslen(name.bstrVal)) return 1;
    ConvertUnicodeToUTF8(UString(name.bstrVal), reader->name);
    *path = reader->name.Ptr();
    *encrypted = flag(archive, i, kpidEncrypted);
    return 1;
} catch (...) {
    failure(error, "ARCHIVE_HEADER_INVALID", "Cannot read archive item");
    return -1;
}

int ermao_seven_read(ermao_seven_reader *reader, unsigned char *output,
                     size_t capacity, ermao_archive_error *error) try {
    auto *callback = new ExtractCallback();
    CMyComPtr<IArchiveExtractCallback> holder = callback;
    callback->target = reader->next - 1;
    callback->password = reader->password;
    auto *stream = new CBufPtrSeqOutStream();
    callback->stream = stream;
    stream->Init(output, capacity);
    const auto status = reader->archive->Extract(&callback->target, 1, 0, holder);
    if (status != S_OK || callback->result != NArchive::NExtract::NOperationResult::kOK ||
        stream->GetPos() != capacity) {
        if (callback->result == NArchive::NExtract::NOperationResult::kWrongPassword ||
            (callback->asked && !reader->password)) locked(error, reader->password != nullptr);
        else failure(error, "ARCHIVE_DATA_INVALID", "Cannot decode archive item");
        return 0;
    }
    return 1;
} catch (...) {
    failure(error, "ARCHIVE_DATA_INVALID", "Archive item decoding failed");
    return 0;
}
