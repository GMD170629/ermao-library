import CryptoKit
import Foundation
import XCTest
@testable import ErmaoLibrary

@MainActor
final class UpdateArchivesTests: XCTestCase {
    private let owner = UpdateArchives.digest("test account")

    private func job(_ bytes: Data, _ pieces: [IpaPiece], version: String = "2.0.0") -> IpaJob {
        let digest = SHA256.hash(data: bytes).map { String(format: "%02x", $0) }.joined()
        return IpaJob(
            id: UUID(), owner: owner,
            release: IpaRelease(version: version, size: Int64(bytes.count), sha256: digest, notes: ""),
            pieces: pieces, manual: false, insecureOrigin: nil
        )
    }

    func testFirstFullDownloadAndSubsequentDeltaReuseTheUnsignedArchive() async throws {
        let root = URL.temporaryDirectory.appending(path: UUID().uuidString)
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: root) }
        let storage = UpdateArchives(root: root)
        let old = Data(repeating: 2, count: 170_000) + Data(repeating: 1, count: 120_000)
        let first = job(old, [IpaPiece(offset: -1, size: Int64(old.count))], version: "1.0.0")
        let payload = root.appending(path: "payload")
        try old.write(to: payload)
        let archive = try await storage.finish(first, payload: payload)
        XCTAssertEqual(try Data(contentsOf: archive), old)
        XCTAssertFalse(FileManager.default.fileExists(atPath: payload.path))
        let source = try await storage.source(owner: owner)
        XCTAssertEqual(source?.sha256, first.release.sha256)
        let new = old.suffix(120_000) + Data("new".utf8) + old.prefix(170_000)
        let delta = job(new, [
            IpaPiece(offset: 170_000, size: 120_000), IpaPiece(offset: -1, size: 3), IpaPiece(offset: 0, size: 170_000)
        ])
        XCTAssertEqual(delta.downloadSize, 3)
        try Data("new".utf8).write(to: payload)
        let result = try await storage.finish(delta, payload: payload)
        XCTAssertEqual(try Data(contentsOf: result), new)
        let other = try await storage.source(owner: UpdateArchives.digest("other account"))
        XCTAssertNil(other)
    }

    func testWrongOrTruncatedPayloadNeverReplacesTheSource() async throws {
        let root = URL.temporaryDirectory.appending(path: UUID().uuidString)
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: root) }
        let storage = UpdateArchives(root: root)
        let payload = root.appending(path: "download")
        let original = root.appending(path: "old.ipa")
        try Data("abc".utf8).write(to: original)
        try await storage.importOriginal(original, owner: owner)
        let delta = job(Data("abcDEF".utf8), [IpaPiece(offset: 0, size: 3), IpaPiece(offset: -1, size: 3)])
        for invalid in ["DE", "XYZ", "DEFG"] {
            try Data(invalid.utf8).write(to: payload)
            do {
                _ = try await storage.finish(delta, payload: payload)
                XCTFail("corrupt update accepted")
            } catch is IpaError {}
            let saved = try await storage.source(owner: owner)
            XCTAssertEqual(saved?.sha256, UpdateArchives.digest("abc"))
            XCTAssertFalse(FileManager.default.fileExists(atPath: payload.path))
        }
    }
}
