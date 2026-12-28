// The upstream ZIP handler always declares its IOutArchive methods. Keep
// the input handler without linking its filesystem, update or writer paths.
#include "7zip/Archive/Zip/ZipHandler.h"

namespace NArchive::NZip {
Z7_COM7F_IMF(CHandler::GetFileTimeType(UInt32 *type)) {
    *type = TimeOptions.Prec;
    return S_OK;
}

Z7_COM7F_IMF(CHandler::UpdateItems(ISequentialOutStream *, UInt32, IArchiveUpdateCallback *)) {
    return E_NOTIMPL;
}

Z7_COM7F_IMF(CHandler::SetProperties(const wchar_t * const *, const PROPVARIANT *, UInt32)) {
    return E_NOTIMPL;
}
} // namespace NArchive::NZip
