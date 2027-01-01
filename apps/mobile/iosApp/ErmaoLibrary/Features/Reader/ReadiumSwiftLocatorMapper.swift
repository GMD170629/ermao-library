import Foundation
@preconcurrency import ErmaoShared
import ReadiumShared

struct ReadiumSwiftLocatorMapper {
    func viewport(_ locator: Locator) -> ErmaoShared.ReflowReaderLocation {
        ErmaoShared.ReflowReaderLocation(
            resourceKey: locator.href.normalized.string,
            progression: locator.locations.progression.flatMap { (0 ... 1).contains($0) ? KotlinDouble(double: $0) : nil },
            totalProgression: nil,
            position: locator.locations.position.flatMap {
                guard let value = Int32(exactly: $0), value > 0 else { return nil }
                return KotlinInt(int: value)
            }
        )
    }

    func opaqueLocator(from locator: Locator) throws -> ErmaoShared.ReaderOpaqueLocator {
        try ErmaoShared.ReaderOpaqueLocator.companion.parse(json: locator.jsonString())
    }

    func locator(from opaque: ErmaoShared.ReaderOpaqueLocator) throws -> Locator? {
        try Locator(jsonString: opaque.canonicalJson)
    }
}
