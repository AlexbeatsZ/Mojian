import Foundation
import CryptoKit
import Darwin
import MojianCore

struct MacSyncStamp: Codable, Equatable, Sendable {
    var size: UInt64
    var modified: Date
    var inode: UInt64
    init(_ url: URL, directory: Bool = false) throws {
        let attributes = try FileManager.default.attributesOfItem(atPath: url.path)
        let expected: FileAttributeType = directory ? .typeDirectory : .typeRegular
        guard attributes[.type] as? FileAttributeType == expected else { throw MojianError.invalid("笔记库文件类型无效") }
        size = (attributes[.size] as? NSNumber)?.uint64Value ?? 0
        modified = attributes[.modificationDate] as? Date ?? .distantPast
        inode = (attributes[.systemFileNumber] as? NSNumber)?.uint64Value ?? 0
    }
}

enum MacSyncFiles {
    static func validID(_ value: String) -> Bool { value.range(of: "^[A-Za-z0-9_-]{16,80}\\z", options: .regularExpression) != nil }
    static func folded(_ path: String) -> String { path.precomposedStringWithCanonicalMapping.lowercased() }
    static func validHash(_ hash: String) -> Bool { hash.range(of: "^[0-9a-f]{64}\\z", options: .regularExpression) != nil }
    static func digest(_ data: Data) -> String { SHA256.hash(data: data).map { String(format: "%02x", $0) }.joined() }
    static func hash(_ url: URL) throws -> String {
        let before = try MacSyncStamp(url), handle = try FileHandle(forReadingFrom: url)
        defer { try? handle.close() }
        var digest = SHA256()
        while let bytes = try handle.read(upToCount: 1_048_576), !bytes.isEmpty { digest.update(data: bytes) }
        guard try MacSyncStamp(url) == before else { throw MojianError.invalid("读取时文件发生变化，已停止接收") }
        return digest.finalize().map { String(format: "%02x", $0) }.joined()
    }
    /// The internal identity of a folder.
    static let directory = "directory"
    private static func storableName(_ part: String) -> Bool {
        !part.isEmpty && part.utf16.count <= 240 && part.utf8.count <= 255 && part != "." && part != ".." &&
            !part.unicodeScalars.contains { $0.value < 0x20 || $0.value == 0x7f || "\\:*?\"<>|".unicodeScalars.contains($0) } &&
            !part.hasSuffix(".") && !part.hasSuffix(" ") &&
            part.range(of: "^(con|prn|aux|nul|com[0-9¹²³]|lpt[0-9¹²³])(\\.|$)", options: [.regularExpression, .caseInsensitive]) == nil
    }
    /// Retired v2 paths whose tombstones stay in the server manifest.
    static func legacyPath(_ path: String) -> Bool {
        path.range(of: "^(library\\.json|notebooks/[A-Za-z0-9_-][A-Za-z0-9._-]*/(pages/[A-Za-z0-9_-][A-Za-z0-9._-]*\\.json|assets/[A-Za-z0-9_-][A-Za-z0-9._-]*/[A-Za-z0-9_-][A-Za-z0-9._-]*))\\z",
                   options: .regularExpression) != nil
    }
    /// The folder-library v3 path policy, identical to sync-server/protocol.mjs.
    static func validPath(_ path: String) -> Bool {
        guard !path.isEmpty, path == path.precomposedStringWithCanonicalMapping, path.utf16.count < 1000,
              !path.contains("\r"), !path.contains("\n"), !path.hasSuffix(".previous"),
              !path.hasSuffix(".tmp"), !path.contains(".tmp-"), !path.contains("-sync-conflict-") else { return false }
        let parts = path.split(separator: "/", omittingEmptySubsequences: false).map(String.init)
        guard parts.allSatisfy(storableName) else { return false }
        if legacyPath(path) { return true }
        if parts[0] == ".mojian" { return parts.count <= 4 && (parts.count < 2 || parts[1] == "assets") }
        return parts.dropLast().allSatisfy { !$0.hasPrefix(".") && $0 != FolderNames.descriptor } &&
            (parts.last?.hasPrefix(".") != true || parts.last == FolderNames.descriptor)
    }
    /// Canonical v3 files that may exist on the server.
    static func isLibraryFile(_ path: String) -> Bool {
        if path.hasPrefix(".mojian/") { return path.hasPrefix(".mojian/assets/") && path.split(separator: "/").count == 4 }
        return path.contains("/") && (path.hasSuffix(FolderNames.pageExtension) || path.hasSuffix("/" + FolderNames.descriptor))
    }
    /// Device-local or temporary names that never synchronize and are not reported.
    static func ignored(_ path: String) -> Bool {
        let parts = path.split(separator: "/", omittingEmptySubsequences: false).map(String.init)
        if parts[0] == ".mojian" && (parts.count < 2 || parts[1] != "assets") { return parts.count > 1 }
        return parts.contains { part in
            [".mojian-sync", "_migration", "_backup", "_backups", ".recovery", ".DS_Store", "desktop.ini", "Thumbs.db"].contains(part) ||
                (part.hasPrefix(".") && part != FolderNames.descriptor && part != ".mojian") ||
                part.hasSuffix(".previous") || part.hasSuffix(".tmp") || part.contains(".tmp-") || part.contains("-sync-conflict-")
        }
    }
    /// Returns the NFC-normalized set of non-ignored direct child names of a directory so Finder `.DS_Store`
    /// or device-local `.mojian/*` churn never triggers false preflight `busy` errors.
    static func trackedListing(_ url: URL, relative: String) throws -> Set<String> {
        let names = try FileManager.default.contentsOfDirectory(atPath: url.path)
        var result = Set<String>()
        for raw in names {
            let name = raw.precomposedStringWithCanonicalMapping
            let childPath = relative.isEmpty ? name : relative + "/" + name
            if ignored(childPath) { continue }
            result.insert(name)
        }
        return result
    }
    /// Why a local item that is neither ignored nor valid cannot be received over, or nil when it can.
    static func failure(_ path: String, directory: Bool) -> String? {
        if ignored(path) { return nil }
        if !validPath(path) { return "名称含有 \\ : * ? \" < > | 或以空格、句点结尾，其他设备无法保存" }
        if !directory && !isLibraryFile(path) { return "不是墨笺页面或附件，未同步" }
        if directory && (path == FolderNames.descriptor || path.hasSuffix("/" + FolderNames.descriptor) ||
                         path.hasPrefix(".mojian/assets/") && path.split(separator: "/").count > 3) {
            return "目录位置不符合墨笺格式"
        }
        return nil
    }
    static func checked(_ relative: String, root: URL) throws -> URL {
        guard !relative.isEmpty, !relative.hasPrefix("/"), !relative.contains("\\") else { throw MojianError.invalid("同步路径无效") }
        var result = root
        for part in relative.split(separator: "/", omittingEmptySubsequences: false) {
            guard !part.isEmpty, part != ".", part != "..", !part.contains("\0"), part.utf8.count <= 255 else {
                throw MojianError.invalid("同步路径无效")
            }
            result.appendPathComponent(String(part))
            var info = stat()
            if lstat(result.path, &info) == 0 {
                guard info.st_mode & S_IFMT != S_IFLNK else { throw MojianError.invalid("同步路径不允许符号链接") }
            } else if errno != ENOENT && errno != ENOTDIR {
                throw POSIXError(POSIXErrorCode(rawValue: errno) ?? .EIO)
            }
        }
        return result
    }
    /// Copy to the same volume and verify the immutable bytes before publishing the staging name.
    static func copyVerified(_ source: URL, to target: URL, hash expected: String) throws {
        let fm = FileManager.default
        let parent = target.deletingLastPathComponent()
        try fm.createDirectory(at: parent, withIntermediateDirectories: true)
        let temporary = parent.appendingPathComponent(".mac-sync-\(UUID().uuidString).tmp")
        defer { try? fm.removeItem(at: temporary) }
        try fm.copyItem(at: source, to: temporary)
        guard try hash(temporary) == expected else { throw MojianError.invalid("同步文件校验失败，已保留笔记") }
        let handle = try FileHandle(forReadingFrom: temporary)
        defer { try? handle.close() }
        try handle.synchronize()
        try rename(temporary, to: target)
    }
    static func atomic(_ data: Data, to url: URL) throws {
        let fm = FileManager.default
        try fm.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
        let temp = url.deletingLastPathComponent().appendingPathComponent(".mac-sync-\(UUID().uuidString).tmp")
        defer { try? fm.removeItem(at: temp) }
        guard fm.createFile(atPath: temp.path, contents: nil, attributes: [.posixPermissions: 0o600]) else { throw MojianError.invalid("无法写入同步状态") }
        let handle = try FileHandle(forWritingTo: temp)
        do { try handle.write(contentsOf: data); try handle.synchronize(); try handle.close() }
        catch { try? handle.close(); throw error }
        try rename(temp, to: url)
    }
    static func rename(_ source: URL, to target: URL) throws {
        guard Darwin.rename(source.path, target.path) == 0 else { throw POSIXError(POSIXErrorCode(rawValue: errno) ?? .EIO) }
    }
    static func write<T: Encodable>(_ value: T, to url: URL) throws { try atomic(JSONEncoder().encode(value), to: url) }
}
