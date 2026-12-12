import Foundation
import Darwin

/// One recoverable set of same-volume renames. The recorded identities distinguish a rename
/// that never ran, one that needs undoing, and a path that another writer has occupied.
final class FolderTransaction {
    static let directory = ".mojian/structure-transaction"
    static let pending = directory + "/pending"
    static let emptyLibrary = ".mojian/empty-library"
    static let emptyLibraryData = Data("empty-v3\n".utf8)

    private struct Move: Codable {
        let source: String
        let destination: String
        let identity: WorkspacePaths.Identity
        let createdDirectory: Bool
    }

    private let root: URL
    private let operation = UUID().uuidString.lowercased()
    private let fm = FileManager.default
    private var count = 0
    private var disposable = [URL]()

    init(root: URL) throws {
        self.root = root
        try Self.requireReady(root)
        let ledger = try WorkspacePaths.checked(Self.directory, in: root)
        try fm.createDirectory(at: ledger, withIntermediateDirectories: true)
        let pending = try WorkspacePaths.checked(Self.pending, in: root)
        try fm.createDirectory(at: pending, withIntermediateDirectories: false)
        try Self.flush(ledger)
    }

    static func requireReady(_ root: URL) throws {
        let pending = try WorkspacePaths.checked(Self.pending, in: root)
        guard try WorkspacePaths.identity(pending) == nil else {
            throw MojianError.invalid("笔记库有未完成的目录事务，请先恢复")
        }
    }

    static func recover(_ root: URL) throws {
        let fm = FileManager.default
        let pending = try WorkspacePaths.checked(Self.pending, in: root)
        if let status = try WorkspacePaths.identity(pending) {
            guard status.isDirectory else { throw MojianError.invalid("目录事务日志无效") }
            let entries = try fm.contentsOfDirectory(atPath: pending.path)
            let records = entries.compactMap(Int.init).sorted(by: >)
            guard records.reversed().enumerated().allSatisfy({ $0.offset == $0.element }) else {
                throw MojianError.invalid("目录事务日志缺少记录")
            }
            for index in records {
                let record = try WorkspacePaths.checked(Self.pending + "/\(index)", in: root)
                guard try WorkspacePaths.identity(record)?.isRegular == true else { throw MojianError.invalid("目录事务记录无效") }
                let move = try JSONDecoder().decode(Move.self, from: Data(contentsOf: record))
                let source = try checked(move.source, root: root)
                let destination = try checked(move.destination, root: root)
                if try WorkspacePaths.identity(source) != move.identity {
                    guard try WorkspacePaths.identity(source) == nil, try WorkspacePaths.identity(destination) == move.identity else {
                        throw MojianError.invalid("目录恢复路径已修改，已保留事务：\(move.source)")
                    }
                    if move.createdDirectory, !(try fm.contentsOfDirectory(atPath: destination.path)).isEmpty {
                        throw MojianError.invalid("目录恢复发现其他文件，已保留事务：\(move.destination)")
                    }
                    try rename(destination, to: source)
                }
                // Later steps may have used an earlier step's target as their source. Retire each
                // reversal before starting its predecessor so a second recovery can resume here.
                try fm.removeItem(at: record)
                try flush(pending)
            }
            // Reversal is complete before the pending marker disappears. Cleanup is retryable.
            let restored = pending.deletingLastPathComponent().appendingPathComponent("settled-" + UUID().uuidString)
            try rename(pending, to: restored)
        }
        let ledger = pending.deletingLastPathComponent()
        if try WorkspacePaths.identity(ledger)?.isDirectory == true {
            for name in try fm.contentsOfDirectory(atPath: ledger.path) where name.hasPrefix("settled-") {
                let path = try WorkspacePaths.checked(Self.directory + "/" + name, in: root)
                if try WorkspacePaths.identity(path)?.isDirectory == true { try? fm.removeItem(at: path) }
            }
        }
    }

    func commit() throws {
        let pending = try WorkspacePaths.checked(Self.pending, in: root)
        let settled = pending.deletingLastPathComponent().appendingPathComponent("settled-" + operation)
        guard renamex_np(pending.path, settled.path, UInt32(RENAME_EXCL)) == 0 else { throw WorkspacePaths.error() }
        try? Self.flush(settled.deletingLastPathComponent())
        try? fm.removeItem(at: settled)
    }

    func move(_ source: URL, to destination: URL, createdDirectory: Bool = false) throws {
        let from = try relative(source)
        let to = try relative(destination)
        let source = try Self.checked(from, root: root)
        let destination = try Self.checked(to, root: root)
        guard let identity = try WorkspacePaths.identity(source), identity.isDirectory || identity.isRegular,
              try WorkspacePaths.identity(destination) == nil else {
            throw MojianError.invalid("无法移动文件，源文件不存在或目标已占用：\(to)")
        }
        let record = try WorkspacePaths.checked(Self.pending + "/\(count)", in: root)
        let temp = try stage()
        try Self.write(JSONEncoder().encode(Move(source: from, destination: to, identity: identity, createdDirectory: createdDirectory)), to: temp)
        try Self.rename(temp, to: record)
        count += 1
        try Self.rename(source, to: destination)
    }

    func stage() throws -> URL {
        try WorkspacePaths.checked(Self.pending + "/work-" + UUID().uuidString.lowercased(), in: root)
    }

    func ensureDirectory(_ target: URL) throws {
        if target.path == root.path { return }
        if target.path == root.appendingPathComponent(FolderNames.hiddenRoot).path {
            guard try WorkspacePaths.identity(WorkspacePaths.checked(FolderNames.hiddenRoot, in: root))?.isDirectory == true else {
                throw MojianError.invalid("笔记库元数据目录不存在")
            }
            return
        }
        let target = try Self.checked(relative(target), root: root)
        if let identity = try WorkspacePaths.identity(target) {
            guard identity.isDirectory else { throw MojianError.invalid("文件夹路径已占用：\(target.lastPathComponent)") }
            return
        }
        try ensureDirectory(target.deletingLastPathComponent())
        let source = try stage()
        try fm.createDirectory(at: source, withIntermediateDirectories: false)
        try move(source, to: target, createdDirectory: true)
    }

    func replace(_ data: Data, at file: URL, previous: URL? = nil) throws {
        let file = try Self.checked(relative(file), root: root)
        try ensureDirectory(file.deletingLastPathComponent())
        let source = try stage()
        try Self.write(data, to: source)
        if let identity = try WorkspacePaths.identity(file) {
            guard identity.isRegular else { throw MojianError.invalid("无法覆盖非普通文件：\(file.lastPathComponent)") }
            if let previous {
                try ensureDirectory(previous.deletingLastPathComponent())
                if try WorkspacePaths.identity(previous) != nil { try move(previous, to: stage()) }
                try move(file, to: previous)
            } else { try move(file, to: stage()) }
        }
        try move(source, to: file)
    }

    func retainDeleted(_ file: URL, offerToTrash: Bool = true) throws {
        guard try WorkspacePaths.identity(file) != nil else { return }
        let recovery = ".mojian/structure-recovery/" + operation + "/" + UUID().uuidString + "/" + file.lastPathComponent
        let target = try WorkspacePaths.checked(recovery, in: root)
        try ensureDirectory(target.deletingLastPathComponent())
        try move(file, to: target)
        if offerToTrash { disposable.append(target) }
    }

    func cleanDeleted(using discard: (URL) throws -> Void) {
        for file in disposable {
            do {
                try discard(file)
                try? fm.removeItem(at: file.deletingLastPathComponent())
            } catch { continue }
        }
        let recovery = root.appendingPathComponent(".mojian/structure-recovery/" + operation)
        if (try? fm.contentsOfDirectory(atPath: recovery.path).isEmpty) == true { try? fm.removeItem(at: recovery) }
    }

    private func relative(_ url: URL) throws -> String {
        let prefix = root.path + "/"
        guard url.path.hasPrefix(prefix) else { throw MojianError.invalid("目录事务不能移动库外路径") }
        return String(url.path.dropFirst(prefix.count))
    }

    private static func checked(_ relative: String, root: URL) throws -> URL {
        let components = relative.split(separator: "/")
        let privatePrefixes = [".mojian/assets/", ".mojian/pending/", ".mojian/previous/", ".mojian/structure-recovery/"]
        let privateDirectory = privatePrefixes.contains { relative == String($0.dropLast()) || relative.hasPrefix($0) }
        let work = relative.hasPrefix(pending + "/work-") && components.count == 4
        guard components.first?.first != "." || privateDirectory || relative == emptyLibrary || work else {
            throw MojianError.invalid("目录事务路径无效：\(relative)")
        }
        return try WorkspacePaths.checked(relative, in: root)
    }

    private static func rename(_ source: URL, to destination: URL) throws {
        guard renamex_np(source.path, destination.path, UInt32(RENAME_EXCL)) == 0 else { throw WorkspacePaths.error() }
        let sourceParent = source.deletingLastPathComponent(), destinationParent = destination.deletingLastPathComponent()
        try flush(destinationParent)
        if sourceParent.path != destinationParent.path { try flush(sourceParent) }
    }

    static func write(_ data: Data, to file: URL) throws {
        let descriptor = Darwin.open(file.path, O_CREAT | O_EXCL | O_RDWR | O_NOFOLLOW, S_IRUSR | S_IWUSR)
        guard descriptor >= 0 else { throw WorkspacePaths.error() }
        let handle = FileHandle(fileDescriptor: descriptor, closeOnDealloc: true)
        do { try handle.write(contentsOf: data); try handle.synchronize(); try handle.close() }
        catch { try? handle.close(); throw error }
    }

    private static func flush(_ directory: URL) throws {
        let descriptor = Darwin.open(directory.path, O_RDONLY | O_DIRECTORY | O_NOFOLLOW)
        guard descriptor >= 0 else { throw WorkspacePaths.error() }
        defer { Darwin.close(descriptor) }
        if fsync(descriptor) != 0 && errno != EINVAL && errno != ENOTSUP { throw WorkspacePaths.error() }
    }
}
