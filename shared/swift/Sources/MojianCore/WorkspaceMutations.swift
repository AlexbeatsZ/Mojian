import Foundation
import Darwin

/// The editor and sync engine share one coordinator for each canonical root. Hashing and
/// transfers use a snapshot token; only local publication excludes another mutation.
public final class WorkspaceMutations: @unchecked Sendable {
    private final class WeakReference {
        weak var value: WorkspaceMutations?
        init(_ value: WorkspaceMutations) { self.value = value }
    }

    private static let registryLock = NSLock()
    private static var roots = [String: WeakReference]()
    private let publication = NSRecursiveLock()
    private let state = NSLock()
    private var revision: UInt64 = 0
    private var depth = 0

    private init() {}

    public static func forRoot(_ root: URL) -> WorkspaceMutations {
        let path = (try? WorkspacePaths.root(root))?.path ?? root.standardizedFileURL.resolvingSymlinksInPath().path
        registryLock.lock(); defer { registryLock.unlock() }
        if let existing = roots[path]?.value { return existing }
        roots = roots.filter { $0.value.value != nil }
        let coordinator = WorkspaceMutations()
        roots[path] = WeakReference(coordinator)
        return coordinator
    }

    public var epoch: UInt64? {
        state.lock(); defer { state.unlock() }
        return depth == 0 ? revision : nil
    }

    func withStableAccess<T>(_ operation: () throws -> T) rethrows -> T {
        publication.lock(); defer { publication.unlock() }
        return try operation()
    }

    public func withMutation<T>(_ operation: () throws -> T) rethrows -> T {
        publication.lock(); defer { publication.unlock() }
        state.lock(); depth += 1; state.unlock()
        defer {
            state.lock()
            depth -= 1
            if depth == 0 { revision &+= 1 }
            state.unlock()
        }
        return try operation()
    }

    public func publish<T>(ifUnchanged expected: UInt64, _ operation: () throws -> T) throws -> T {
        guard publication.try() else { throw StaleSnapshot() }
        defer { publication.unlock() }
        guard epoch == expected else { throw StaleSnapshot() }
        return try withMutation(operation)
    }

    public struct StaleSnapshot: LocalizedError, Sendable {
        public var errorDescription: String? { "笔记库在同步期间有修改，将重新扫描" }
    }
}

/// Device authorization is checked against the receipt persisted by the explicitly activated
/// sync client and against the current directory's path and filesystem identity.
public struct MacWorkspaceAuthorization: Codable, Equatable, Sendable {
    public let rootPath: String
    public let volume: UInt64
    public let inode: UInt64
    public let endpoint: String
    public let workspaceId: String
    public let deviceId: String

    public init(root: URL, endpoint: String, workspaceId: String, deviceId: String) throws {
        let root = try CanonicalStore.validateSynchronizedRoot(root)
        guard !endpoint.isEmpty, !workspaceId.isEmpty, !deviceId.isEmpty,
              let identity = try WorkspacePaths.identity(root), identity.isDirectory else {
            throw MojianError.invalid("同步笔记库授权无效")
        }
        rootPath = root.path
        volume = identity.volume
        inode = identity.inode
        self.endpoint = endpoint
        self.workspaceId = workspaceId
        self.deviceId = deviceId
    }
}

enum WorkspacePaths {
    struct Identity: Codable, Equatable {
        let volume: UInt64, inode: UInt64, mode: UInt16, size: Int64, modified: Int, nanos: Int
        var isDirectory: Bool { mode == S_IFDIR }
        var isRegular: Bool { mode == S_IFREG }
        var isLink: Bool { mode == S_IFLNK }
    }

    static func identity(_ url: URL) throws -> Identity? {
        var info = stat()
        guard lstat(url.path, &info) == 0 else {
            if errno == ENOENT || errno == ENOTDIR { return nil }
            throw error()
        }
        let kind = info.st_mode & S_IFMT
        return Identity(volume: UInt64(bitPattern: Int64(info.st_dev)), inode: info.st_ino, mode: kind,
                        size: kind == S_IFREG ? info.st_size : 0, modified: kind == S_IFREG ? info.st_mtimespec.tv_sec : 0,
                        nanos: kind == S_IFREG ? info.st_mtimespec.tv_nsec : 0)
    }

    static func error() -> POSIXError { POSIXError(POSIXErrorCode(rawValue: errno) ?? .EIO) }

    static func root(_ supplied: URL) throws -> URL {
        guard supplied.isFileURL else { throw MojianError.invalid("请选择本机文件夹") }
        let path = supplied.standardizedFileURL.path
        // Darwin's /tmp and /var are system aliases. User-created links are never writable roots.
        let alias = ["/tmp", "/var"].first { path == $0 || path.hasPrefix($0 + "/") }
        let realPath = alias == nil ? path : "/private" + path
        var result = URL(fileURLWithPath: "/")
        for component in realPath.split(separator: "/") {
            result.appendPathComponent(String(component), isDirectory: true)
            if let status = try identity(result), !status.isDirectory { throw MojianError.invalid("笔记库不允许符号链接或非文件夹") }
        }
        return result
    }

    static func checked(_ relative: String, in root: URL) throws -> URL {
        let parts = relative.split(separator: "/", omittingEmptySubsequences: false)
        guard !parts.isEmpty, !relative.contains("\\") else { throw MojianError.invalid("无效路径") }
        if let identity = try identity(root), !identity.isDirectory { throw MojianError.invalid("笔记库路径无效") }
        var target = root
        for (index, part) in parts.enumerated() {
            guard !part.isEmpty, part != ".", part != "..", !part.contains("\0"), part.utf8.count < 256 else {
                throw MojianError.invalid("无效路径")
            }
            target.appendPathComponent(String(part))
            if let info = try identity(target), info.isLink || (index < parts.count - 1 && !info.isDirectory) {
                throw MojianError.invalid("笔记库路径包含符号链接或非文件夹：\(relative)")
            }
        }
        return target
    }

    static func checked(_ target: URL, in root: URL) throws -> URL {
        let prefix = root.path + "/"
        guard target.path.hasPrefix(prefix) else { throw MojianError.invalid("路径位于笔记库之外") }
        return try checked(String(target.path.dropFirst(prefix.count)), in: root)
    }
}
