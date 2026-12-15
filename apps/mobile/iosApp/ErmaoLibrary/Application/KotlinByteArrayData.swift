import Foundation
@preconcurrency import ErmaoShared

extension KotlinByteArray {
    nonisolated func foundationData() -> Data {
        IosBinaryData.shared.data(bytes: self)
    }
}
