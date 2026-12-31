import CryptoKit
import Foundation

struct IpaRelease: Codable, Equatable, Sendable {
    let version: String
    let size: Int64
    let sha256: String
    let notes: String
}

struct IpaPiece: Codable, Sendable {
    let offset: Int64
    let size: Int64
}

/// The background task is described without cookies or server credentials.
struct IpaJob: Codable, Sendable {
    let id: UUID
    let owner: String
    let release: IpaRelease
    let pieces: [IpaPiece]
    let manual: Bool
    let insecureOrigin: String?

    var downloadSize: Int64 {
        pieces.reduce(0) { $0 + ($1.offset == -1 ? $1.size : 0) }
    }
}

struct IpaSource: Sendable {
    let size: Int64
    let sha256: String
}

enum IpaError: Error { case invalidPackage, interrupted }

/// Only a byte-identical unsigned IPA can be used as the next delta source.
/// The operating system may have re-signed and unpacked the installed application.
actor UpdateArchives {
    static let shared = UpdateArchives()
    private let root: URL

    init(root: URL = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        .appending(path: "AppUpdates")) {
        self.root = root
    }

    nonisolated static func digest(_ value: String) -> String {
        hex(SHA256.hash(data: Data(value.utf8)))
    }

    private nonisolated static func hex(_ hash: SHA256.Digest) -> String {
        hash.map { String(format: "%02x", $0) }.joined()
    }

    private func folder(_ owner: String) throws -> URL {
        guard owner.count == 64, owner.allSatisfy(\.isHexDigit) else { throw IpaError.invalidPackage }
        var url = root.appending(path: owner, directoryHint: .isDirectory)
        try FileManager.default.createDirectory(at: url, withIntermediateDirectories: true)
        var values = URLResourceValues()
        values.isExcludedFromBackup = true
        try url.setResourceValues(values)
        return url
    }

    private func destination(_ owner: String, _ release: IpaRelease) throws -> URL {
        guard release.version.allSatisfy({ $0.isNumber || $0 == "." }) else { throw IpaError.invalidPackage }
        return try folder(owner).appending(path: "ermao-library-v\(release.version)-ios-unsigned.ipa")
    }

    private func inspect(_ url: URL) throws -> IpaSource {
        let input = try FileHandle(forReadingFrom: url)
        defer { try? input.close() }
        var hash = SHA256()
        var count: Int64 = 0
        while let data = try input.read(upToCount: 64 * 1024), !data.isEmpty {
            try Task.checkCancellation()
            hash.update(data: data)
            count += Int64(data.count)
        }
        return IpaSource(size: count, sha256: Self.hex(hash.finalize()))
    }

    func verified(_ release: IpaRelease, owner: String) throws -> URL? {
        let url = try destination(owner, release)
        guard FileManager.default.fileExists(atPath: url.path) else { return nil }
        let file = try inspect(url)
        guard file.size == release.size, file.sha256 == release.sha256 else {
            try FileManager.default.removeItem(at: url)
            return nil
        }
        return url
    }

    private func original(_ owner: String) throws -> URL? {
        let files = try FileManager.default.contentsOfDirectory(
            at: folder(owner), includingPropertiesForKeys: nil
        )
        return files.first { $0.pathExtension == "ipa" }
    }

    func source(owner: String) throws -> IpaSource? {
        guard let url = try original(owner) else { return nil }
        let source = try inspect(url)
        return source.size > 0 ? source : nil
    }

    func importOriginal(_ url: URL, owner: String) throws {
        let scoped = url.startAccessingSecurityScopedResource()
        defer { if scoped { url.stopAccessingSecurityScopedResource() } }
        let dir = try folder(owner)
        let scratch = dir.appending(path: UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: scratch) }
        try FileManager.default.copyItem(at: url, to: scratch)
        guard try inspect(scratch).size > 0 else { throw IpaError.invalidPackage }
        try publish(scratch, as: dir.appending(path: "source.ipa"), in: dir)
    }

    /// Called synchronously by URLSession, before its temporary file is removed.
    nonisolated static func takeDownload(_ location: URL, id: UUID) throws -> URL {
        let file = URL.temporaryDirectory.appending(path: "update-\(id.uuidString).payload")
        if FileManager.default.fileExists(atPath: file.path) { try FileManager.default.removeItem(at: file) }
        try FileManager.default.moveItem(at: location, to: file)
        return file
    }

    func finish(_ job: IpaJob, payload: URL) throws -> URL {
        defer { try? FileManager.default.removeItem(at: payload) }
        let dir = try folder(job.owner)
        let target = try destination(job.owner, job.release)
        if job.downloadSize == job.release.size {
            let result = try inspect(payload)
            guard result.size == job.release.size, result.sha256 == job.release.sha256 else {
                throw IpaError.invalidPackage
            }
            try publish(payload, as: target, in: dir)
            return target
        }
        guard let source = try original(job.owner) else { throw IpaError.invalidPackage }
        let old = try FileHandle(forReadingFrom: source)
        defer { try? old.close() }
        let literals = try FileHandle(forReadingFrom: payload)
        defer { try? literals.close() }
        guard try literals.seekToEnd() == UInt64(job.downloadSize) else { throw IpaError.interrupted }
        try literals.seek(toOffset: 0)
        let scratch = dir.appending(path: job.id.uuidString)
        defer { try? FileManager.default.removeItem(at: scratch) }
        try Data().write(to: scratch)
        let output = try FileHandle(forWritingTo: scratch)
        defer { try? output.close() }
        var hash = SHA256()
        var remaining = job.release.size
        for piece in job.pieces {
            guard piece.offset >= -1, piece.size > 0, piece.size <= remaining else { throw IpaError.invalidPackage }
            let input = piece.offset == -1 ? literals : old
            if piece.offset >= 0 { try input.seek(toOffset: UInt64(piece.offset)) }
            var left = piece.size
            while left > 0 {
                try Task.checkCancellation()
                guard let data = try input.read(upToCount: Int(min(left, 64 * 1024))), !data.isEmpty else {
                    throw IpaError.interrupted
                }
                hash.update(data: data)
                try output.write(contentsOf: data)
                left -= Int64(data.count)
            }
            remaining -= piece.size
        }
        guard remaining == 0, Self.hex(hash.finalize()) == job.release.sha256 else { throw IpaError.invalidPackage }
        try output.synchronize()
        try output.close()
        try publish(scratch, as: target, in: dir)
        return target
    }

    private func publish(_ file: URL, as destination: URL, in dir: URL) throws {
        let storage = FileManager.default
        try Task.checkCancellation()
        if storage.fileExists(atPath: destination.path) {
            _ = try storage.replaceItemAt(destination, withItemAt: file)
        } else {
            try storage.moveItem(at: file, to: destination)
        }
        for other in try storage.contentsOfDirectory(at: dir, includingPropertiesForKeys: nil)
            where other.pathExtension == "ipa" && other.lastPathComponent != destination.lastPathComponent {
            try storage.removeItem(at: other)
        }
    }
}
