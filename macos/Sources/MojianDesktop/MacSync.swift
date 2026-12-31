import Foundation
import Darwin
import OSLog
import MojianCore

struct MacSyncState: Codable, Sendable {
    var endpoint: String
    var manifest: MacSyncManifest
    var stamps: [String: MacSyncStamp]
    // Receipts and early page publication acknowledge only covered paths until a full pass.
    var receiptOnly: Bool? = nil
}
struct MacSyncChange: Codable, Sendable {
    /// A blob hash, a directory, or an absent item.
    var expectedHash: String?
    var targetHash: String?
}
struct MacSyncIncoming: Codable, Sendable {
    var operationId: String
    var endpoint: String
    var manifest: MacSyncManifest
    var changes: [String: MacSyncChange]
    var format: Int? = nil
    var conflictResolution: Bool? = nil
    var independentPage: Bool? = nil
}
struct MacSyncResult: Codable, Sendable {
    var revision: Int64
    var changed: Int
    var liveFiles: Int
    var skipped: [String: String] = [:]
    var uploaded: Int = 0
    var pending: Int = 0
}

enum MacSyncError: LocalizedError {
    case conflict(URL)
    case busy

    var errorDescription: String? {
        switch self {
        case .conflict(let directory): return "同步冲突已保留两端版本：\(directory.path)"
        case .busy: return "本地笔记正在保存或恢复，稍后同步"
        }
    }
}

/// A v3 workspace can publish only after explicitly confirming its local baseline and device identity.
actor MacSync {
    typealias Prepare = @Sendable () async throws -> Void
    typealias Apply = @Sendable (@escaping @Sendable () throws -> Void) async throws -> Void
    typealias Progress = @Sendable (String) async -> Void

    static let logger = Logger(subsystem: "com.meta.mojian.macos", category: "Sync")
    private static let metadataPath = ".mojian-sync/macos-readonly"
    let root: URL
    private let directory: URL
    private let configuration: MacSyncConfiguration
    private let mutations: WorkspaceMutations
    private let fm = FileManager.default
    private var descriptor: Int32 = -1
    private var busy = false
    private var preferredRoute: (url: URL, retryOrderAt: ContinuousClock.Instant)?
    private var state: MacSyncState?
    private(set) var authorization: MacWorkspaceAuthorization?
    private var activated = false
    private var enabled: Bool
    private let factory: @Sendable (URL, MacSyncConfiguration) -> any MacSyncTransport

    init(root: URL, configuration: MacSyncConfiguration,
         factory: @escaping @Sendable (URL, MacSyncConfiguration) -> any MacSyncTransport = { MacSyncHTTP(base: $0, configuration: $1) }) throws {
        self.root = try CanonicalStore.validateSynchronizedRoot(root)
        self.configuration = configuration
        enabled = configuration.enabled
        self.factory = factory
        mutations = WorkspaceMutations.forRoot(root)
        _ = try configuration.routes()
        directory = try MacSyncFiles.checked(Self.metadataPath, root: self.root)
        try fm.createDirectory(at: directory, withIntermediateDirectories: true)
        let lock = directory.appendingPathComponent("lock")
        let opened = Darwin.open(lock.path, O_CREAT | O_RDWR | O_NOFOLLOW, S_IRUSR | S_IWUSR)
        guard opened >= 0 else { throw MojianError.invalid("无法锁定同步笔记库") }
        guard flock(opened, LOCK_EX | LOCK_NB) == 0 else {
            Darwin.close(opened)
            throw MojianError.invalid("另一个墨笺进程正在同步此笔记库")
        }
        do {
            var checkpoint: MacSyncState?
            var deviceAuthorization: MacWorkspaceAuthorization?
            let file = try MacSyncFiles.checked(Self.metadataPath + "/state.json", root: self.root)
            if fm.fileExists(atPath: file.path) {
                guard try MacSyncStamp(file).size <= 48 * 1024 * 1024 else { throw MojianError.invalid("同步检查点过大") }
                let loaded = try JSONDecoder().decode(MacSyncState.self, from: Data(contentsOf: file))
                guard loaded.endpoint == configuration.endpoint else { throw MojianError.invalid("同步检查点地址不符") }
                try loaded.manifest.validate(expectedWorkspace: configuration.workspaceId, previous: nil, checkpoint: true,
                                             partialCheckpoint: loaded.receiptOnly == true)
                checkpoint = loaded
            }
            let deviceURL = try MacSyncFiles.checked(Self.metadataPath + "/device.json", root: self.root)
            if fm.fileExists(atPath: deviceURL.path) {
                guard try MacSyncStamp(deviceURL).size <= 4096 else { throw MojianError.invalid("同步设备记录过大") }
                let device = try JSONDecoder().decode(MacWorkspaceAuthorization.self, from: Data(contentsOf: deviceURL))
                let expected = try MacWorkspaceAuthorization(root: self.root, endpoint: configuration.endpoint,
                                                             workspaceId: configuration.workspaceId, deviceId: device.deviceId)
                guard device == expected, MacSyncFiles.validID(device.deviceId), checkpoint != nil else {
                    throw MojianError.invalid("同步设备记录与连接配置不一致，或缺少同步检查点")
                }
                deviceAuthorization = device
            }
            if configuration.mode == .twoWay && deviceAuthorization == nil {
                throw MojianError.invalid("此笔记库尚未确认启用双向同步")
            }
            self.state = checkpoint
            authorization = deviceAuthorization
            activated = configuration.mode == .twoWay
            descriptor = opened
        } catch {
            flock(opened, LOCK_UN)
            Darwin.close(opened)
            throw error
        }
    }

    deinit { if descriptor >= 0 { flock(descriptor, LOCK_UN); Darwin.close(descriptor) } }

    nonisolated static func incomingExists(root: URL) -> Bool {
        var info = stat()
        return lstat(root.appendingPathComponent(metadataPath + "/incoming.json").path, &info) == 0
    }
    private var incomingURL: URL { directory.appendingPathComponent("incoming.json") }
    var hasPendingIncoming: Bool { Self.incomingExists(root: root) }
    var isActivated: Bool { activated }
    func setEnabled(_ enabled: Bool) { self.enabled = enabled }

    func activate(apply: Apply = { try $0() }) async throws {
        guard !busy else { throw MacSyncError.busy }
        busy = true
        defer {
            clearUnusedTransfers()
            busy = false
        }
        _ = try await recoverPending(apply: apply)
        try rejectConflict()
        guard !fm.fileExists(atPath: try localURL("outbox.json").path) else {
            throw MojianError.invalid("笔记库还有待确认的上传，须由原同步身份恢复")
        }
        if authorization != nil {
            activated = true
            enabled = true
            return
        }
        let snapshot = try scan(verifyAll: true)
        if let state {
            try CanonicalStore.validateWritableFolderTree(root)
            guard state.receiptOnly != true, snapshot.identities == state.manifest.identities,
                  !snapshot.containsUnverifiedContent else {
                throw MojianError.invalid("本地笔记与同步检查点不一致，请先核对本地文件")
            }
        }
        let (transport, remote) = try await connect()
        defer { (transport as? MacSyncHTTP)?.close() }
        if state == nil {
            if snapshot.identities.isEmpty && !snapshot.containsUnverifiedContent {
                let changes = remote.identities.mapValues { MacSyncChange(expectedHash: nil, targetHash: $0) }
                _ = try await receive(remote, changes: changes, snapshot: snapshot, through: transport, apply: apply)
            } else if snapshot.identities == remote.identities && !snapshot.containsUnverifiedContent {
                try acknowledge(remote, snapshot: snapshot)
            } else {
                throw MojianError.invalid("首次启用需要空的本地副本，或与服务器完全一致的笔记库")
            }
        } else {
            let local = snapshot.identities, target = remote.identities
            let changes = Self.replacements(from: local, to: target)
            if changes.isEmpty { try acknowledge(remote, snapshot: snapshot) }
            else { _ = try await receive(remote, changes: changes, snapshot: snapshot, through: transport, apply: apply) }
        }
        let device = try MacWorkspaceAuthorization(root: root, endpoint: configuration.endpoint,
                                                   workspaceId: configuration.workspaceId, deviceId: UUID().uuidString.lowercased())
        // For a first download the incoming publication already advanced the epoch.
        let verified = try scan(verifyAll: true)
        guard verified.identities == state?.manifest.identities, !verified.containsUnverifiedContent else {
            throw MojianError.invalid("启用期间本地笔记发生变化")
        }
        try CanonicalStore.validateWritableFolderTree(root)
        let target = try localURL("device.json")
        try mutations.publish(ifUnchanged: verified.epoch) {
            try Self.preflight(verified, root: root)
            try MacSyncFiles.write(device, to: target)
        }
        authorization = device
        activated = true
        enabled = true
    }

    func recover(apply: Apply = { try $0() }) async throws -> MacSyncResult? {
        guard !busy else { throw MacSyncError.busy }
        busy = true
        defer { busy = false }
        return try await recoverPending(apply: apply)
    }

    private func recoverPending(apply: Apply) async throws -> MacSyncResult? {
        guard hasPendingIncoming else { return nil }
        let journal = try read(MacSyncIncoming.self, at: "incoming.json")
        let snapshot = try scan(verifyAll: true)
        let incoming = try validated(journal, snapshot: snapshot)
        return try await publish(incoming, snapshot: snapshot, apply: apply, replay: true)
    }

    func synchronize(prepare: Prepare = {}, apply: Apply = { try $0() },
                     progress: Progress = { _ in }) async throws -> MacSyncResult {
        guard activated, enabled, let device = authorization else {
            throw MojianError.invalid("双向同步尚未启用或已暂停")
        }
        guard !busy else { throw MacSyncError.busy }
        busy = true
        defer { busy = false }
        _ = try await recoverPending(apply: apply)
        let savedOutbox = try readOutbox()
        if let conflict = try readConflict(), savedOutbox?.resolvesConflict != conflict.id {
            throw MacSyncError.conflict(try localURL("conflicts/" + conflict.id))
        }
        try await prepare()
        try verify(device)
        let (transport, firstRemote) = try await connect(progress: progress)
        await progress("正在核对本地笔记")
        defer {
            (transport as? MacSyncHTTP)?.close()
            clearUnusedTransfers()
        }
        var remote = firstRemote
        var uploaded = 0
        if let outbox = savedOutbox {
            uploaded += try await submit(outbox, through: transport, observed: remote, device: device)
            remote = try await nextManifest(through: transport)
        }
        guard let state else { throw MojianError.invalid("双向同步丢失了本地检查点") }
        var snapshot = try scan()
        try CanonicalStore.validateWritableFolderTree(root)
        var plan = try await plan(snapshot: snapshot, baseline: state.manifest, remote: remote, through: transport)
        if !plan.merged.isEmpty && plan.conflicts.isEmpty {
            let mergedHashes = plan.merged.mapValues { MacSyncFiles.digest($0) }
            try await applyMerged(plan.merged, snapshot: snapshot, apply: apply)
            snapshot = try scan()
            try CanonicalStore.validateWritableFolderTree(root)
            plan = try await self.plan(snapshot: snapshot, baseline: state.manifest, remote: remote,
                                       through: transport, autoMergedHashes: mergedHashes)
        }
        if !plan.conflicts.isEmpty {
            try await saveConflict(paths: plan.conflicts, snapshot: snapshot, outbox: nil, remote: remote, through: transport)
        }
        if !plan.outgoing.isEmpty {
            await progress("正在上传笔记")
            let outbox = try stage(plan.outgoing, snapshot: snapshot, remote: remote, device: device)
            uploaded += try await submit(outbox, through: transport, observed: remote, device: device)

            // Local edits made after staging remain on disk. Only acknowledged bytes are marked
            // synchronized. A bounded second pass picks up independent remote changes.
            remote = try await nextManifest(through: transport)
            let current = try scan()
            try CanonicalStore.validateWritableFolderTree(root)
            let after = try await self.plan(snapshot: current, baseline: self.state!.manifest, remote: remote, through: transport)
            if !after.conflicts.isEmpty {
                try await saveConflict(paths: after.conflicts, snapshot: current, outbox: nil, remote: remote, through: transport)
            }
            if !after.outgoing.isEmpty {
                var pending = result(remote, snapshot: current, uploaded: uploaded)
                pending.pending = after.outgoing.count + after.incoming.count
                return pending
            }
            return try await finish(remote, changes: after.incoming, snapshot: current, uploaded: uploaded, through: transport, apply: apply, progress: progress)
        }
        return try await finish(remote, changes: plan.incoming, snapshot: snapshot, uploaded: uploaded, through: transport, apply: apply, progress: progress)
    }

    private func connect(progress: Progress = { _ in }) async throws -> (any MacSyncTransport, MacSyncManifest) {
        let routes = try configuration.routes()
        var order = Array(routes.indices)
        if let preferredRoute, preferredRoute.retryOrderAt > .now, let index = routes.firstIndex(of: preferredRoute.url) {
            order.remove(at: index)
            order.insert(index, at: 0)
        } else {
            preferredRoute = nil
        }
        for index in order {
            let address = routes[index]
            await progress("正在连接同步线路 \(index + 1)/\(routes.count)")
            try Task.checkCancellation()
            let candidate = factory(address, configuration)
            do {
                let manifest = try await nextManifest(through: candidate)
                // A healthy fallback must not indefinitely mask a recovered earlier route.
                if preferredRoute?.url != address {
                    preferredRoute = (address, .now.advanced(by: .seconds(600)))
                }
                Self.logger.info("Validated manifest on route \(index + 1, privacy: .public)")
                return (candidate, manifest)
            } catch {
                (candidate as? MacSyncHTTP)?.close()
                try Task.checkCancellation()
                if error is URLError { continue }
                if let service = error as? MacSyncTransportError, service.canTryAnotherRoute { continue }
                throw error
            }
        }
        throw URLError(.cannotConnectToHost)
    }

    private func nextManifest(through transport: any MacSyncTransport) async throws -> MacSyncManifest {
        let remote = try await transport.manifest()
        try remote.validate(expectedWorkspace: configuration.workspaceId, previous: state?.manifest, previousReceiptOnly: state?.receiptOnly == true)
        return remote
    }

    private func localURL(_ relative: String) throws -> URL {
        try MacSyncFiles.checked(Self.metadataPath + "/" + relative, root: root)
    }

    private func verify(_ device: MacWorkspaceAuthorization) throws {
        let actual = try MacWorkspaceAuthorization(root: root, endpoint: configuration.endpoint,
                                                   workspaceId: configuration.workspaceId, deviceId: device.deviceId)
        guard actual == device, try read(MacWorkspaceAuthorization.self, at: "device.json") == device else {
            throw MojianError.invalid("同步笔记库或设备身份在运行期间发生变化")
        }
    }
    private func read<T: Decodable>(_ type: T.Type, at path: String) throws -> T {
        let url = try localURL(path)
        guard try MacSyncStamp(url).size <= 48 * 1024 * 1024 else { throw MojianError.invalid("同步记录过大") }
        return try JSONDecoder().decode(type, from: Data(contentsOf: url))
    }

    private func finish(_ remote: MacSyncManifest, changes: [String: MacSyncChange], snapshot: MacSyncSnapshot,
                        uploaded: Int, through transport: any MacSyncTransport, apply: Apply, progress: Progress) async throws -> MacSyncResult {
        if changes.isEmpty {
            try acknowledge(remote, snapshot: snapshot)
            return result(remote, snapshot: snapshot, uploaded: uploaded)
        }
        var received = try await receive(remote, changes: changes, snapshot: snapshot, through: transport,
                                         apply: apply, allowEarlyPage: true, progress: progress)
        received.uploaded = uploaded
        return received
    }

    private func acknowledge(_ manifest: MacSyncManifest, snapshot: MacSyncSnapshot) throws {
        let stamps = snapshot.files.mapValues(\.stamp)
        let next = MacSyncState(endpoint: configuration.endpoint, manifest: manifest, stamps: stamps)
        let target = try localURL("state.json")
        if state?.manifest == next.manifest, state?.stamps == stamps, state?.receiptOnly != true { return }
        let stage = try localURL("state.next.json")
        try MacSyncFiles.write(next, to: stage)
        try mutations.publish(ifUnchanged: snapshot.epoch) {
            try Self.preflight(snapshot, root: root)
            try MacSyncFiles.rename(stage, to: target)
        }
        state = next
    }

    private func result(_ manifest: MacSyncManifest, snapshot: MacSyncSnapshot, changed: Int = 0, uploaded: Int = 0) -> MacSyncResult {
        MacSyncResult(revision: manifest.revision, changed: changed,
                      liveFiles: manifest.files.values.filter { $0.hash != nil }.count, skipped: snapshot.skipped, uploaded: uploaded)
    }

    private static func replacements(from local: [String: String], to remote: [String: String]) -> [String: MacSyncChange] {
        var changes = [String: MacSyncChange]()
        for path in Set(local.keys).union(remote.keys) where local[path] != remote[path] {
            changes[path] = MacSyncChange(expectedHash: local[path], targetHash: remote[path])
        }
        return changes
    }
}

private struct MacSyncSnapshot: Sendable {
    struct File: Sendable { var hash: String; var stamp: MacSyncStamp }

    var epoch: UInt64
    var rootListing: Set<String>
    var files: [String: File] = [:]
    var directories: [String: Set<String>] = [:]
    var skipped: [String: String] = [:]
    var containsUnverifiedContent: Bool { !skipped.isEmpty }

    var identities: [String: String] {
        var all = files.mapValues(\.hash)
        for path in directories.keys where path != FolderNames.hiddenRoot { all[path] = MacSyncFiles.directory }
        return all
    }

    func isBlocked(_ path: String) -> Bool {
        if skipped[path] != nil { return true }
        return MacSyncFiles.parents(of: path).contains { skipped[$0] != nil }
    }
}

extension MacSyncManifest {
    /// Old clients sometimes omitted an asset's container entries. A live child still requires
    /// its parents. The device-local .mojian root and its marker never become outgoing changes.
    var identities: [String: String] {
        var live = [String: String]()
        for (path, entry) in files where !MacSyncFiles.legacyPath(path) && path != FolderNames.hiddenRoot {
            if let identity = entry.identity { live[path] = identity }
        }
        for path in Array(live.keys) {
            for parent in MacSyncFiles.parents(of: path) where parent != FolderNames.hiddenRoot && live[parent] == nil {
                live[parent] = MacSyncFiles.directory
            }
        }
        return live
    }
}

private extension MacSyncFiles {
    static func parents(of path: String) -> [String] {
        var parts = path.split(separator: "/")
        parts.removeLast()
        var parents = [String]()
        while !parts.isEmpty {
            parents.append(parts.joined(separator: "/"))
            parts.removeLast()
        }
        return parents
    }
}

private extension MacSync {
    func scan(verifyAll: Bool = false) throws -> MacSyncSnapshot {
        try CanonicalStore.requireStructureReady(root)
        guard let epoch = mutations.epoch else { throw MacSyncError.busy }
        var snapshot = MacSyncSnapshot(epoch: epoch, rootListing: try MacSyncFiles.trackedListing(root, relative: ""))
        var folded = [String: String]()

        func walk(_ relative: String, depth: Int) throws {
            try Task.checkCancellation()
            guard depth < 64 else { throw MojianError.invalid("笔记文件夹层级过深：\(relative)") }
            let folder = relative.isEmpty ? root : try MacSyncFiles.checked(relative, root: root)
            for rawName in try fm.contentsOfDirectory(atPath: folder.path) {
                try Task.checkCancellation()
                let name = rawName.precomposedStringWithCanonicalMapping
                guard name != ".stfolder" else { throw MojianError.invalid("同步文件夹含 Syncthing 标记") }
                let path = relative.isEmpty ? name : relative + "/" + name
                if MacSyncFiles.ignored(path) { continue }
                let url = folder.appendingPathComponent(rawName)
                let type = try fm.attributesOfItem(atPath: url.path)[.type] as? FileAttributeType
                if type == .typeSymbolicLink {
                    throw MojianError.invalid("同步文件夹含符号链接：\(path)")
                }
                let directory = type == .typeDirectory
                if MacSyncFiles.legacyPath(path) {
                    snapshot.skipped[path] = "已退役的笔记库文件"
                    continue
                }
                guard directory || type == .typeRegular else {
                    snapshot.skipped[path] = "不是普通文件"
                    continue
                }
                if let reason = MacSyncFiles.failure(path, directory: directory) {
                    snapshot.skipped[path] = reason
                    continue
                }
                let key = MacSyncFiles.folded(path)
                guard folded.updateValue(path, forKey: key) == nil else {
                    throw MojianError.invalid("本地笔记库含仅大小写或组合方式不同的同名项目：\(path)")
                }
                if directory {
                    snapshot.directories[path] = try MacSyncFiles.trackedListing(url, relative: path)
                    try walk(path, depth: depth + 1)
                } else {
                    let stamp = try MacSyncStamp(url, directory: false)
                    let known = verifyAll || state?.stamps[path] != stamp ? nil : state?.manifest.files[path]?.hash
                    snapshot.files[path] = .init(hash: try known ?? MacSyncFiles.hash(url), stamp: stamp)
                }
            }
        }

        try walk("", depth: 0)
        guard mutations.epoch == epoch else { throw MacSyncError.busy }
        try CanonicalStore.requireStructureReady(root)
        return snapshot
    }

    nonisolated static func preflight(_ snapshot: MacSyncSnapshot, root: URL) throws {
        try CanonicalStore.requireStructureReady(root)
        guard try MacSyncFiles.trackedListing(root, relative: "") == snapshot.rootListing else { throw MacSyncError.busy }
        for (path, listing) in snapshot.directories {
            let target = try MacSyncFiles.checked(path, root: root)
            guard try MacSyncFiles.trackedListing(target, relative: path) == listing else { throw MacSyncError.busy }
        }
        for (path, file) in snapshot.files {
            let target = try MacSyncFiles.checked(path, root: root)
            guard try MacSyncStamp(target) == file.stamp else { throw MacSyncError.busy }
        }
    }

    struct Plan {
        var outgoing: [String: String?] = [:]
        var incoming: [String: MacSyncChange] = [:]
        var merged: [String: Data] = [:]
        var conflicts = Set<String>()
    }

    func applyMerged(_ merged: [String: Data], snapshot: MacSyncSnapshot, apply: Apply) async throws {
        let root = root, mutations = mutations
        let staged: [(URL, Data)] = try merged.keys.sorted().map { path in
            (try MacSyncFiles.checked(path, root: root), merged[path]!)
        }
        let action: @Sendable () throws -> Void = {
            try Task.checkCancellation()
            try mutations.publish(ifUnchanged: snapshot.epoch) {
                try Self.preflight(snapshot, root: root)
                for (target, data) in staged {
                    try MacSyncFiles.atomic(data, to: target)
                }
            }
        }
        try await apply(action)
    }

    func plan(snapshot: MacSyncSnapshot, baseline: MacSyncManifest, remote: MacSyncManifest,
              through transport: any MacSyncTransport, autoMergedHashes: [String: String] = [:]) async throws -> Plan {
        let local = snapshot.identities, base = baseline.identities, target = remote.identities
        var plan = Plan()
        var sharedDeletions = Set<String>()
        for path in Set(local.keys).union(base.keys).union(target.keys) {
            let current = local[path], previous = base[path], next = target[path]
            if snapshot.isBlocked(path) {
                if previous != nil || next != nil {
                    throw MojianError.invalid("无法核对仍在同步范围内的本地项目：\(path)")
                }
                continue
            }
            if current == next {
                if current == nil, previous != nil { sharedDeletions.insert(path) }
                continue
            }
            if let mergedHash = autoMergedHashes[path], current == mergedHash {
                plan.outgoing[path] = .some(current)
                continue
            }
            if current == previous {
                plan.incoming[path] = .init(expectedHash: current, targetHash: next)
            } else if next == previous && remote.files[path]?.version == baseline.files[path]?.version {
                // A directory inferred from child paths has never been explicitly committed.
                if current != nil || remote.files[path]?.identity != nil { plan.outgoing[path] = .some(current) }
            } else if let prevHash = previous, prevHash != MacSyncFiles.directory,
                      let curHash = current, curHash != MacSyncFiles.directory,
                      let nextHash = next, nextHash != MacSyncFiles.directory,
                      trackedID(at: path) {
                // Attempt 3-way structural JSON merge before declaring a conflict.
                let baseURL = try await download(prevHash, through: transport)
                let remoteURL = try await download(nextHash, through: transport)
                let localURL = try MacSyncFiles.checked(path, root: root)
                if let baseData = try? Data(contentsOf: baseURL),
                   let localData = try? Data(contentsOf: localURL),
                   let remoteData = try? Data(contentsOf: remoteURL) {
                    let result = MacSyncMerge.mergeFile(base: baseData, local: localData, remote: remoteData, path: path)
                    switch result.outcome {
                    case .remote:
                        plan.incoming[path] = .init(expectedHash: current, targetHash: next)
                        continue
                    case .local:
                        plan.outgoing[path] = .some(current)
                        continue
                    case .merged:
                        if let data = result.data {
                            plan.merged[path] = data
                            continue
                        }
                    case .conflict:
                        break
                    }
                }
                plan.conflicts.insert(path)
            } else {
                plan.conflicts.insert(path)
            }
        }

        // Cross-path changes around a moving/removed folder must not be split into independent batches.
        let incomingPaths = Set(plan.incoming.keys)
        let outgoingPaths = Set(plan.outgoing.keys)
        let incomingFolders = incomingPaths.filter { base[$0] == MacSyncFiles.directory || target[$0] == MacSyncFiles.directory }
        let outgoingFolders = outgoingPaths.filter { base[$0] == MacSyncFiles.directory || local[$0] == MacSyncFiles.directory }

        func structuralConflicts(paths: Set<String>, oppositeFolders: Set<String>) -> Set<String> {
            let foldedFolders = Dictionary(grouping: oppositeFolders, by: MacSyncFiles.folded)
            var conflicts = Set<String>()
            for path in paths {
                for ancestor in [path] + MacSyncFiles.parents(of: path) {
                    if let folder = foldedFolders[MacSyncFiles.folded(ancestor)] {
                        conflicts.insert(path)
                        conflicts.formUnion(folder)
                    }
                }
            }
            return conflicts
        }
        plan.conflicts.formUnion(structuralConflicts(paths: incomingPaths, oppositeFolders: outgoingFolders))
        plan.conflicts.formUnion(structuralConflicts(paths: outgoingPaths, oppositeFolders: incomingFolders))
        let remoteNames = Dictionary(grouping: incomingPaths, by: MacSyncFiles.folded)
        for path in outgoingPaths {
            if let otherNames = remoteNames[MacSyncFiles.folded(path)] {
                plan.conflicts.insert(path)
                plan.conflicts.formUnion(otherNames)
            }
        }

        // The page file and files under its stable asset-owner ID are a single conflict domain.
        if !incomingPaths.isEmpty && !outgoingPaths.isEmpty {
            let incomingOwners = try await pageOwners(incomingPaths, primary: target, fallback: base, through: transport)
            let outgoingOwners = try await pageOwners(outgoingPaths, primary: local, fallback: base, through: transport, fromLocal: true)
            for owner in Set(incomingOwners.keys).intersection(outgoingOwners.keys) {
                plan.conflicts.formUnion(incomingOwners[owner] ?? [])
                plan.conflicts.formUnion(outgoingOwners[owner] ?? [])
            }
        }

        // A rename on one device and a delete on the other both remove the old path.
        // The stable page/folder ID reveals that the new path is a move of the old item.
        let knownDeletions = sharedDeletions.filter { trackedID(at: $0) && base[$0] != MacSyncFiles.directory }
        if !knownDeletions.isEmpty {
            let localAdds = outgoingPaths.filter { base[$0] == nil && local[$0] != nil && trackedID(at: $0) }
            let remoteAdds = incomingPaths.filter { base[$0] == nil && target[$0] != nil && trackedID(at: $0) }
            if !localAdds.isEmpty || !remoteAdds.isEmpty {
                var removed = [String: Set<String>]()
                for path in knownDeletions {
                    guard let hash = base[path] else { continue }
                    let url = try await download(hash, through: transport)
                    removed[logicalID(at: path, file: url) ?? hash, default: []].insert(path)
                }
                for path in localAdds {
                    let url = try MacSyncFiles.checked(path, root: root)
                    guard let hash = local[path], let old = removed[logicalID(at: path, file: url) ?? hash] else { continue }
                    plan.conflicts.formUnion(old)
                    plan.conflicts.insert(path)
                }
                for path in remoteAdds {
                    guard let hash = target[path] else { continue }
                    let url = try await download(hash, through: transport)
                    guard let old = removed[logicalID(at: path, file: url) ?? hash] else { continue }
                    plan.conflicts.formUnion(old)
                    plan.conflicts.insert(path)
                }
            }
        }
        return plan
    }

    func pageOwners(_ paths: Set<String>, primary: [String: String], fallback: [String: String],
                    through transport: any MacSyncTransport, fromLocal: Bool = false) async throws -> [String: Set<String>] {
        var owners = [String: Set<String>]()
        for path in paths {
            if path.hasPrefix(".mojian/assets/") {
                let parts = path.split(separator: "/")
                if parts.count > 2 { owners[String(parts[2]), default: []].insert(path) }
                continue
            }
            guard path.hasSuffix(FolderNames.pageExtension),
                  let hash = primary[path] ?? fallback[path], hash != MacSyncFiles.directory else { continue }
            let url: URL
            if fromLocal && primary[path] != nil { url = try MacSyncFiles.checked(path, root: root) }
            else { url = try await download(hash, through: transport) }
            guard let head = try? PageFileFormat.readHead(url), let id = head.id else { continue }
            owners[id, default: []].insert(path)
            let pdfOwner = head.page["pdfPage"]["sourceOwnerPageId"].string
            if !pdfOwner.isEmpty { owners[pdfOwner, default: []].insert(path) }
        }
        return owners
    }

    func trackedID(at path: String) -> Bool {
        !path.hasPrefix(".mojian/") && (path.hasSuffix(FolderNames.pageExtension) || path.hasSuffix("/" + FolderNames.descriptor))
    }

    func logicalID(at path: String, file: URL) -> String? {
        if path.hasSuffix("/" + FolderNames.descriptor) {
            guard let stamp = try? MacSyncStamp(file), stamp.size <= 1024 * 1024,
                  let data = try? Data(contentsOf: file), let json = try? JSON.read(data), !json["id"].string.isEmpty else { return nil }
            return "folder:" + json["id"].string
        }
        return (try? PageFileFormat.readHead(file))?.id.map { "page:" + $0 }
    }
}

private struct MacSyncOutbox: Codable, Sendable {
    var operation: MacSyncOperation
    var observedRevision: Int64
    var resolvesConflict: String? = nil
}

enum MacSyncConflictChoice: Sendable {
    case keepLocal, useRemote
}

struct MacSyncConflictReview: Sendable {
    let id: String
    let directory: URL
    let paths: [String]
}

private struct MacSyncConflict: Codable, Sendable {
    struct Item: Codable, Sendable {
        var path: String
        var localIdentity: String?
        var localDeleted: Bool
        var remote: MacSyncEntry?
        var remoteIdentity: String?
    }
    var id: String
    var workspaceId: String
    var revision: Int64
    var outboxId: String?
    var items: [Item]
}

private extension MacSync {
    func stage(_ outgoing: [String: String?], snapshot: MacSyncSnapshot, remote: MacSyncManifest,
               device: MacWorkspaceAuthorization, resolution: MacSyncConflict? = nil) throws -> MacSyncOutbox {
        try CanonicalStore.validateWritableFolderTree(root)
        let changes = outgoing.keys.sorted().map { path in
            let identity = outgoing[path] ?? nil
            let isDirectory = identity == MacSyncFiles.directory
            return MacSyncOperation.Change(path: path, expectedVersion: remote.files[path]?.version ?? 0,
                                           hash: isDirectory ? nil : identity, directory: isDirectory ? true : nil)
        }
        let operation = MacSyncOperation(workspaceId: device.workspaceId, deviceId: device.deviceId,
                                         operationId: UUID().uuidString.lowercased(), changes: changes)
        try validate(operation, device: device)
        var proposed = remote
        proposed.revision += 1
        for change in changes {
            proposed.files[change.path] = .init(hash: change.hash, version: proposed.revision, directory: change.directory)
        }
        try proposed.validate(expectedWorkspace: device.workspaceId, previous: remote)
        if snapshot.identities.keys.allSatisfy({ $0.hasPrefix(".") }),
           state?.manifest.representsEmptyLibrary != true {
            let marker = try MacSyncFiles.checked(".mojian/empty-library", root: root)
            guard (try? Data(contentsOf: marker)) == Data("empty-v3\n".utf8) else {
                throw MojianError.invalid("本地缺少已提交的清空笔记库记录")
            }
        }
        for change in changes {
            try Task.checkCancellation()
            if let hash = change.hash {
                let source = try MacSyncFiles.checked(change.path, root: root)
                if trackedID(at: change.path) { try validateCanonicalFile(change.path, file: source) }
                let target = try localURL("blobs/" + hash)
                if (try? MacSyncFiles.hash(target)) != hash { try MacSyncFiles.copyVerified(source, to: target, hash: hash) }
            }
        }
        let outbox = MacSyncOutbox(operation: operation, observedRevision: remote.revision, resolvesConflict: resolution?.id)
        let staged = try localURL("outbox.next.json")
        let target = try localURL("outbox.json")
        try MacSyncFiles.write(outbox, to: staged)
        try Task.checkCancellation()
        try mutations.publish(ifUnchanged: snapshot.epoch) {
            try Self.preflight(snapshot, root: root)
            try MacSyncFiles.rename(staged, to: target)
        }
        return outbox
    }

    func validate(_ operation: MacSyncOperation, device: MacWorkspaceAuthorization) throws {
        guard operation.workspaceId == device.workspaceId,
              operation.deviceId == device.deviceId,
              MacSyncFiles.validID(operation.operationId),
              (1...20_000).contains(operation.changes.count),
              Set(operation.changes.map(\.path)).count == operation.changes.count,
              try JSONEncoder().encode(operation).count <= 4 * 1024 * 1024 else {
            throw MojianError.invalid("同步上传记录无效或更改过多")
        }
        for change in operation.changes {
            guard (0...9_007_199_254_740_991).contains(change.expectedVersion),
                  change.path != FolderNames.hiddenRoot, !MacSyncFiles.ignored(change.path),
                  !MacSyncFiles.legacyPath(change.path), MacSyncFiles.validPath(change.path),
                  change.directory == nil || (change.directory == true && change.hash == nil),
                  change.hash == nil || (MacSyncFiles.validHash(change.hash!) && MacSyncFiles.isLibraryFile(change.path)),
                  change.directory != true || MacSyncFiles.failure(change.path, directory: true) == nil else {
                throw MojianError.invalid("同步上传记录含无效路径")
            }
        }
    }

    func submit(_ outbox: MacSyncOutbox, through transport: any MacSyncTransport,
                observed remote: MacSyncManifest, device: MacWorkspaceAuthorization) async throws -> Int {
        try verify(device)
        let operation = outbox.operation
        try validate(operation, device: device)
        guard outbox.observedRevision >= 0, remote.revision >= outbox.observedRevision else {
            throw MojianError.invalid("服务器版本早于待确认批次")
        }
        let hashes = Set(operation.changes.compactMap(\.hash))
        for hash in hashes.sorted() {
            try Task.checkCancellation()
            let file = try localURL("blobs/" + hash)
            guard try MacSyncStamp(file).size <= 1_073_741_824, try MacSyncFiles.hash(file) == hash else {
                throw MojianError.invalid("暂存上传文件缺失或损坏")
            }
            try await transport.upload(hash, file: file)
        }
        let receipt: MacSyncReceipt
        do { receipt = try await transport.commit(operation) }
        catch MacSyncTransportError.versionConflict(let paths) {
            guard Set(paths).isSubset(of: Set(operation.changes.map(\.path))) else {
                throw MojianError.invalid("服务器冲突响应与上传批次不符")
            }
            let newest = try await nextManifest(through: transport)
            guard newest.revision >= remote.revision else { throw MojianError.invalid("服务器版本在提交后回退") }
            let snapshot = try scan()
            // Preserve the complete indivisible local operation when any expected version was rejected.
            try await saveConflict(paths: Set(paths), snapshot: snapshot, outbox: outbox, remote: newest, through: transport)
        }
        let paths = Set(operation.changes.map(\.path))
        guard receipt.workspaceId == operation.workspaceId, receipt.operationId == operation.operationId,
              receipt.revision > outbox.observedRevision, receipt.revision <= 9_007_199_254_740_991,
              Set(receipt.files.keys) == paths, var next = state else {
            throw MojianError.invalid("同步服务返回无效的提交收据")
        }
        for change in operation.changes {
            guard let entry = receipt.files[change.path], entry.hash == change.hash, entry.directory == change.directory,
                  entry.version == receipt.revision, entry.version > change.expectedVersion else {
                throw MojianError.invalid("提交收据与暂存批次不符")
            }
            if let old = next.manifest.files[change.path], old.version > entry.version || (old.version == entry.version && old != entry) {
                throw MojianError.invalid("提交收据早于本地检查点")
            }
            next.manifest.files[change.path] = entry
            next.stamps.removeValue(forKey: change.path)
        }
        next.manifest.revision = max(next.manifest.revision, receipt.revision)
        next.receiptOnly = true
        try MacSyncFiles.write(next, to: localURL("state.json"))
        state = next
        if let resolution = outbox.resolvesConflict, let conflict = try readConflict(), conflict.id == resolution {
            try finishReview(conflict)
        }
        try fm.removeItem(at: localURL("outbox.json"))
        return operation.changes.count
    }

    func download(_ hash: String, through transport: any MacSyncTransport) async throws -> URL {
        guard MacSyncFiles.validHash(hash) else { throw MojianError.invalid("同步文件校验值无效") }
        let target = try localURL("blobs/" + hash)
        if (try? MacSyncFiles.hash(target)) == hash { return target }
        let file = try await transport.download(hash)
        defer { try? fm.removeItem(at: file) }
        try MacSyncFiles.copyVerified(file, to: target, hash: hash)
        return target
    }

    func validateCanonicalFile(_ path: String, file: URL) throws {
        if path.hasSuffix("/" + FolderNames.descriptor) {
            guard try MacSyncStamp(file).size <= 1024 * 1024,
                  let json = try? JSON.read(Data(contentsOf: file)), json["version"].number() == 3,
                  let id = try? WorkspaceStore.safe(json["id"].string), !id.isEmpty else {
                throw MojianError.invalid("目录描述文件无效：\(path)")
            }
        } else {
            guard let head = try? PageFileFormat.readHead(file), head.version == 3, let id = head.id,
                  (try? WorkspaceStore.safe(id)) != nil else {
                throw MojianError.invalid("页面标识或头部无效：\(path)")
            }
        }
    }

    func clearUnusedTransfers() {
        if hasPendingIncoming { return }
        let paths = ["outbox.json", "conflict.json"].compactMap { try? localURL($0) }
        if paths.contains(where: { fm.fileExists(atPath: $0.path) }) { return }
        for name in ["blobs", "prepared", "state.next.json", "incoming.next.json", "outbox.next.json"] {
            if let target = try? localURL(name), fm.fileExists(atPath: target.path) { try? fm.removeItem(at: target) }
        }
    }

    func readConflict() throws -> MacSyncConflict? {
        guard fm.fileExists(atPath: try localURL("conflict.json").path) else { return nil }
        let record = try read(MacSyncConflict.self, at: "conflict.json")
        guard UUID(uuidString: record.id) != nil, record.workspaceId == configuration.workspaceId,
              record.revision > 0, !record.items.isEmpty,
              record.items.allSatisfy({ MacSyncFiles.validPath($0.path) && !MacSyncFiles.legacyPath($0.path) }) else {
            throw MojianError.invalid("同步冲突记录无效")
        }
        return record
    }

    func readOutbox() throws -> MacSyncOutbox? {
        guard fm.fileExists(atPath: try localURL("outbox.json").path) else { return nil }
        return try read(MacSyncOutbox.self, at: "outbox.json")
    }

    func rejectConflict() throws {
        if let record = try readConflict() { throw MacSyncError.conflict(try localURL("conflicts/" + record.id)) }
    }

    func saveConflict(paths seeds: Set<String>, snapshot: MacSyncSnapshot, outbox: MacSyncOutbox?,
                      remote: MacSyncManifest, through transport: any MacSyncTransport) async throws -> Never {
        let id = UUID().uuidString
        let relative = "conflicts/" + id
        let location = try localURL(relative)
        let outgoing = Dictionary(uniqueKeysWithValues: (outbox?.operation.changes ?? []).map { ($0.path, $0) })
        let local = snapshot.identities
        let remoteItems = remote.identities
        let paths = try await conflictScope(seeds, snapshot: snapshot, remote: remote, through: transport)
        let items = paths.sorted().map { path in
            let identity = local[path]
            return MacSyncConflict.Item(path: path, localIdentity: identity, localDeleted: identity == nil,
                                        remote: remote.files[path], remoteIdentity: remoteItems[path])
        }
        for item in items {
            try Task.checkCancellation()
            if let hash = item.localIdentity, hash != MacSyncFiles.directory {
                let source = try MacSyncFiles.checked(item.path, root: root)
                try MacSyncFiles.copyVerified(source, to: localURL(relative + "/local/" + item.path), hash: hash)
            }
            if let hash = item.remoteIdentity, hash != MacSyncFiles.directory {
                let source = try await download(hash, through: transport)
                try MacSyncFiles.copyVerified(source, to: localURL(relative + "/remote/" + item.path), hash: hash)
            }
        }
        for (path, change) in outgoing {
            if let submitted = change.hash {
                let source = try localURL("blobs/" + submitted)
                try MacSyncFiles.copyVerified(source, to: localURL(relative + "/submitted/" + path), hash: submitted)
            }
        }
        let record = MacSyncConflict(id: id, workspaceId: remote.workspaceId, revision: remote.revision,
                                     outboxId: outbox?.operation.operationId, items: items)
        try MacSyncFiles.write(record, to: localURL(relative + "/versions.json"))
        if let outbox { try MacSyncFiles.write(outbox, to: localURL(relative + "/rejected-outbox.json")) }
        let marker = try localURL("conflict.json")
        try mutations.publish(ifUnchanged: snapshot.epoch) {
            try Self.preflight(snapshot, root: root)
            try MacSyncFiles.write(record, to: marker)
        }
        throw MacSyncError.conflict(location)
    }

    func conflictScope(_ seeds: Set<String>, snapshot: MacSyncSnapshot, remote: MacSyncManifest,
                       through transport: any MacSyncTransport) async throws -> Set<String> {
        let local = snapshot.identities, remoteItems = remote.identities, base = state?.manifest.identities ?? [:]
        let candidates = Set(Self.replacements(from: local, to: remoteItems).keys).union(seeds)
        let leftOwners = try await pageOwners(candidates, primary: local, fallback: base, through: transport, fromLocal: true)
        let rightOwners = try await pageOwners(candidates, primary: remoteItems, fallback: base, through: transport)
        var groups = leftOwners.merging(rightOwners, uniquingKeysWith: { $0.union($1) })
        // A directory move connects the old and new descriptor paths by their persistent identity.
        for path in candidates where path.hasSuffix("/" + FolderNames.descriptor) {
            if local[path] != nil, let id = logicalID(at: path, file: try MacSyncFiles.checked(path, root: root)) {
                groups[id, default: []].insert(path)
            }
            if let hash = remoteItems[path] ?? base[path], hash != MacSyncFiles.directory,
               let id = logicalID(at: path, file: try await download(hash, through: transport)) {
                groups[id, default: []].insert(path)
            }
        }
        var folded = Dictionary(grouping: candidates, by: MacSyncFiles.folded)
        for path in candidates {
            for ancestor in MacSyncFiles.parents(of: path) where candidates.contains(ancestor) &&
                [local[ancestor], remoteItems[ancestor], base[ancestor]].contains(MacSyncFiles.directory) {
                folded[MacSyncFiles.folded(ancestor), default: []].append(path)
            }
        }
        let relations = Array(groups.values) + folded.values.map(Set.init)
        var scope = seeds
        while true {
            let size = scope.count
            for relation in relations where !relation.isDisjoint(with: scope) { scope.formUnion(relation) }
            if size == scope.count { return scope }
        }
    }

    func finishReview(_ conflict: MacSyncConflict) throws {
        try MacSyncFiles.rename(localURL("conflict.json"), to: localURL("conflicts/" + conflict.id + "/reviewed.json"))
    }
}

extension MacSync {
    func conflictReview() throws -> MacSyncConflictReview? {
        guard let conflict = try readConflict() else { return nil }
        return MacSyncConflictReview(id: conflict.id, directory: try localURL("conflicts/" + conflict.id),
                                     paths: conflict.items.map(\.path))
    }

    func resolveConflict(_ choice: MacSyncConflictChoice, reviewID: String,
                         prepare: Prepare = {}, apply: Apply = { try $0() }) async throws {
        guard !busy else { throw MacSyncError.busy }
        busy = true
        defer { busy = false }
        guard activated, let device = authorization, let record = try readConflict() else { return }
        guard reviewID == record.id else { throw MacSyncError.conflict(try localURL("conflicts/" + record.id)) }
        _ = try await recoverPending(apply: apply)
        try await prepare()
        try verify(device)
        let (transport, remote) = try await connect()
        defer { (transport as? MacSyncHTTP)?.close() }
        let local = try scan(verifyAll: true)
        let localItems = local.identities
        let remoteItems = remote.identities
        let reviewed = Set(record.items.map(\.path))
        let pending = try readOutbox()
        if let pending, pending.resolvesConflict == record.id {
            // A previous explicit selection has an uncertain receipt; the original operation still owns this batch.
            _ = try await submit(pending, through: transport, observed: remote, device: device)
            clearUnusedTransfers()
            return
        }
        guard pending == nil || pending?.operation.operationId == record.outboxId else {
            throw MojianError.invalid("当前待确认上传批次与冲突记录不符")
        }
        let scope = try await conflictScope(reviewed, snapshot: local, remote: remote, through: transport)
        let stale = scope != reviewed || record.items.contains {
            local.isBlocked($0.path) || localItems[$0.path] != $0.localIdentity ||
                remoteItems[$0.path] != $0.remoteIdentity || remote.files[$0.path] != $0.remote
        }
        if stale {
            try await saveConflict(paths: scope, snapshot: local, outbox: pending,
                                   remote: remote, through: transport)
        }
        let changes = Self.replacements(from: localItems, to: remoteItems).filter { reviewed.contains($0.key) }
        switch choice {
        case .keepLocal where !changes.isEmpty:
            let outgoing = changes.mapValues(\.expectedHash)
            let outbox = try stage(outgoing, snapshot: local, remote: remote, device: device, resolution: record)
            _ = try await submit(outbox, through: transport, observed: remote, device: device)
        case .useRemote where !changes.isEmpty:
            _ = try await receive(remote, changes: changes, snapshot: local, through: transport, apply: apply, conflictResolution: true)
            if pending != nil { try fm.removeItem(at: localURL("outbox.json")) }
            try finishReview(record)
        default:
            if pending != nil { try fm.removeItem(at: localURL("outbox.json")) }
            try finishReview(record)
        }
        clearUnusedTransfers()
    }
}

private extension MacSync {
    func validated(_ incoming: MacSyncIncoming, snapshot: MacSyncSnapshot) throws -> MacSyncIncoming {
        guard incoming.endpoint == configuration.endpoint, UUID(uuidString: incoming.operationId) != nil,
              incoming.format == nil || incoming.format == 3 else {
            throw MojianError.invalid("同步恢复记录不属于此笔记库")
        }
        try incoming.manifest.validate(expectedWorkspace: configuration.workspaceId, previous: state?.manifest,
                                       checkpoint: state == nil, previousReceiptOnly: state?.receiptOnly == true)
        let remote = incoming.manifest.identities
        var changes = incoming.changes
        for (path, change) in incoming.changes {
            guard MacSyncFiles.validPath(path),
                  change.expectedHash == nil || change.expectedHash == MacSyncFiles.directory || MacSyncFiles.validHash(change.expectedHash!),
                  change.targetHash == nil || change.targetHash == MacSyncFiles.directory || MacSyncFiles.validHash(change.targetHash!) else {
                throw MojianError.invalid("同步恢复记录含无效项目")
            }
            if incoming.format == nil && MacSyncFiles.legacyPath(path) && change.targetHash == nil {
                changes.removeValue(forKey: path)
                continue
            }
            guard !MacSyncFiles.legacyPath(path), path != FolderNames.hiddenRoot,
                  change.targetHash == remote[path] else { throw MojianError.invalid("同步恢复记录与清单不一致") }
        }
        // A pending journal from the old receiver listed only file operations. Recover its
        // v3 folder publications once using the retained target manifest.
        if incoming.format == nil {
            let local = snapshot.identities
            for path in Set(local.keys).union(remote.keys) where local[path] != remote[path] &&
                (local[path] == MacSyncFiles.directory || remote[path] == MacSyncFiles.directory) {
                changes[path] = .init(expectedHash: local[path], targetHash: remote[path])
            }
        }
        var result = incoming
        result.changes = changes
        return result
    }

    func receive(_ remote: MacSyncManifest, changes: [String: MacSyncChange], snapshot: MacSyncSnapshot,
                 through transport: any MacSyncTransport, apply: Apply, conflictResolution: Bool = false,
                 allowEarlyPage: Bool = false, progress: Progress = { _ in }) async throws -> MacSyncResult {
        let hashes = Set(changes.values.compactMap(\.targetHash)).subtracting([MacSyncFiles.directory])
        var remaining = changes
        var current = snapshot
        // Only ordinary, clean, page-only receives may publish a first result early.
        // Never split an atomic remote version or a page from assets, moves or deletions.
        let independent = allowEarlyPage && hashes.count > 1 && hashes.count == changes.count &&
            state?.receiptOnly != true && state?.manifest.identities == snapshot.identities &&
            changes.keys.allSatisfy { $0.hasSuffix(FolderNames.pageExtension) && !$0.hasPrefix(".") }
        let versions = Dictionary(grouping: changes.keys, by: { remote.files[$0]?.version })
        var queue = hashes.sorted().makeIterator()
        let total = hashes.count
        if total > 0 { await progress("正在下载笔记 0/\(total)") }
        try await withThrowingTaskGroup(of: String.self) { group in
            func enqueue(_ hash: String) {
                group.addTask {
                    try Task.checkCancellation()
                    _ = try await self.download(hash, through: transport)
                    return hash
                }
            }
            for _ in 0..<min(3, total) {
                if let hash = queue.next() { enqueue(hash) }
            }
            var completed = 0
            while let hash = try await group.next() {
                try Task.checkCancellation()
                if let next = queue.next() { enqueue(next) }
                completed += 1
                await progress("下载并校验笔记 \(completed)/\(total)")
                guard independent, completed == 1,
                      let (path, change) = changes.first(where: { $0.value.targetHash == hash }),
                      let version = remote.files[path]?.version, versions[version]?.count == 1 else { continue }
                if change.expectedHash != nil {
                    let prior = try MacSyncFiles.checked(path, root: root)
                    let incoming = try localURL("blobs/" + hash)
                    guard let id = logicalID(at: path, file: prior),
                          id == logicalID(at: path, file: incoming) else { continue }
                }
                let first = MacSyncIncoming(operationId: UUID().uuidString, endpoint: configuration.endpoint,
                                            manifest: remote, changes: [path: change], format: 3, independentPage: true)
                await progress("正在应用笔记 1/\(total)")
                _ = try await publish(first, snapshot: current, apply: apply, replay: false)
                remaining.removeValue(forKey: path)
                current = try scan()
                guard current.identities == state?.manifest.identities else { throw MacSyncError.busy }
                await progress("已更新 1 篇 · 正在下载其余笔记")
            }
        }
        let incoming = MacSyncIncoming(operationId: UUID().uuidString, endpoint: configuration.endpoint,
                                       manifest: remote, changes: remaining, format: 3, conflictResolution: conflictResolution ? true : nil)
        await progress("正在核验并应用 \(remaining.count) 项更新")
        var result = try await publish(incoming, snapshot: current, apply: apply, replay: false)
        result.changed = changes.count
        return result
    }

    struct Prepared: Sendable {
        var path: String
        var target: URL
        var current: String?
        var desired: String?
        var replacement: URL?
        var retiredDirectory: URL?
    }

    func publish(_ incoming: MacSyncIncoming, snapshot: MacSyncSnapshot, apply: Apply, replay: Bool) async throws -> MacSyncResult {
        let local = snapshot.identities
        let desired = incoming.manifest.identities
        let affected = Set(incoming.changes.keys)
        var remote = desired
        var acknowledged = incoming.manifest
        let partial = incoming.conflictResolution == true || incoming.independentPage == true
        if partial {
            guard let base = state?.manifest else { throw MojianError.invalid("缺少分批同步所需的检查点") }
            for path in Set(local.keys).union(desired.keys) where !affected.contains(path) && local[path] != desired[path] {
                remote[path] = local[path]
                acknowledged.files[path] = base.files[path]
            }
        }
        for path in Set(local.keys).union(remote.keys).union(affected) {
            let current = local[path], next = remote[path], change = incoming.changes[path]
            guard !snapshot.isBlocked(path), current == next || (change != nil && change?.expectedHash == current && change?.targetHash == next) else {
                throw MojianError.invalid("本地笔记在恢复期间发生变化，已保留恢复记录：\(path)")
            }
        }

        // Verify readable v3 headers and stable IDs on the projected tree before canonical renames.
        var logical = Set<String>()
        for (path, hash) in remote where hash != MacSyncFiles.directory && trackedID(at: path) {
            let source = try local[path] == hash ? MacSyncFiles.checked(path, root: root) : localURL("blobs/" + hash)
            try validateCanonicalFile(path, file: source)
            guard let id = logicalID(at: path, file: source), logical.insert(id).inserted else {
                throw MojianError.invalid("接收内容含重复页面或文件夹标识：\(path)")
            }
            guard MacSyncFiles.parents(of: path).allSatisfy({ remote[$0 + "/" + FolderNames.descriptor] != nil }) else {
                throw MojianError.invalid("接收内容缺少目录描述文件：\(path)")
            }
        }

        var operations = [Prepared]()
        var stamps = snapshot.files.mapValues(\.stamp)
        let recovery = "recovery/" + incoming.operationId
        for path in incoming.changes.keys.sorted() {
            try Task.checkCancellation()
            let current = local[path], desired = remote[path]
            if current == desired { continue }
            let target = try MacSyncFiles.checked(path, root: root)
            if let current, current != MacSyncFiles.directory {
                let backup = try localURL(recovery + "/" + path)
                if (try? MacSyncFiles.hash(backup)) != current {
                    try MacSyncFiles.copyVerified(target, to: backup, hash: current)
                }
            }
            var replacement: URL?
            if let desired, desired != MacSyncFiles.directory {
                let blob = try localURL("blobs/" + desired)
                let stage = try localURL("prepared/" + MacSyncFiles.digest(Data(path.utf8)))
                try MacSyncFiles.copyVerified(blob, to: stage, hash: desired)
                stamps[path] = try MacSyncStamp(stage)
                replacement = stage
            } else {
                stamps.removeValue(forKey: path)
            }
            var retirement: URL?
            if current == MacSyncFiles.directory {
                let file = try localURL(recovery + "/retired-folders/" + MacSyncFiles.digest(Data(path.utf8)))
                try fm.createDirectory(at: file.deletingLastPathComponent(), withIntermediateDirectories: true)
                retirement = file
            }
            operations.append(Prepared(path: path, target: target, current: current, desired: desired,
                                       replacement: replacement, retiredDirectory: retirement))
        }
        stamps = stamps.filter { acknowledged.files[$0.key]?.hash == remote[$0.key] }
        let next = MacSyncState(endpoint: configuration.endpoint, manifest: acknowledged, stamps: stamps,
                                receiptOnly: partial ? true : nil)
        let stateStage = try localURL("state.next.json"), stateTarget = try localURL("state.json")
        try MacSyncFiles.write(next, to: stateStage)
        let journalStage = try localURL("incoming.next.json"), journalTarget = try localURL("incoming.json")
        if !replay { try MacSyncFiles.write(incoming, to: journalStage) }

        let root = root, mutations = mutations
        let marker = try MacSyncFiles.checked(".mojian/empty-library", root: root)
        let receivedLastFolderDeletion = affected.contains {
            !$0.contains("/") && !$0.hasPrefix(".") && incoming.manifest.files[$0]?.identity == nil && local[$0] == MacSyncFiles.directory
        }
        let empty = remote.keys.allSatisfy { $0.hasPrefix(".") } && (incoming.manifest.representsEmptyLibrary || receivedLastFolderDeletion)
        let removals = operations.sorted { $0.path.count > $1.path.count }
        let additions = operations.sorted { $0.path.count < $1.path.count }
        let replacements = operations.filter { $0.replacement != nil }.sorted {
            let lhs = Self.publicationOrder($0.path), rhs = Self.publicationOrder($1.path)
            return lhs == rhs ? $0.path < $1.path : lhs < rhs
        }
        let action: @Sendable () throws -> Void = {
            try Task.checkCancellation()
            try mutations.publish(ifUnchanged: snapshot.epoch) {
                try Self.preflight(snapshot, root: root)
                // From this point the local step runs to completion or leaves a replayable journal.
                if !replay { try MacSyncFiles.rename(journalStage, to: journalTarget) }
                let fm = FileManager.default
                if empty { try MacSyncFiles.atomic(Data("empty-v3\n".utf8), to: marker) }

                // Delete deepest first. Retain device-local or unrelated children rather than deleting
                // them with a no-longer-synchronized folder.
                for item in removals {
                    if let retirement = item.retiredDirectory {
                        if Darwin.rmdir(item.target.path) != 0 {
                            guard errno == ENOTEMPTY, !fm.fileExists(atPath: retirement.path) else {
                                throw POSIXError(POSIXErrorCode(rawValue: errno) ?? .EIO)
                            }
                            try MacSyncFiles.rename(item.target, to: retirement)
                        }
                    } else if item.current != nil && item.replacement == nil {
                        try fm.removeItem(at: item.target)
                    }
                }
                for item in additions where item.desired == MacSyncFiles.directory {
                    try fm.createDirectory(at: item.target, withIntermediateDirectories: true)
                }
                for item in replacements {
                    guard let source = item.replacement else { continue }
                    try fm.createDirectory(at: item.target.deletingLastPathComponent(), withIntermediateDirectories: true)
                    try MacSyncFiles.rename(source, to: item.target)
                }
                if !empty && fm.fileExists(atPath: marker.path) { try fm.removeItem(at: marker) }
                try MacSyncFiles.rename(stateStage, to: stateTarget)
                try fm.removeItem(at: journalTarget)
            }
        }
        do {
            try await apply(action)
        } catch {
            // A view reload can fail after durable publication. Keep the engine's baseline in
            // step with disk; the host owns restoration of its suspended repository.
            if !fm.fileExists(atPath: stateStage.path) { state = next }
            throw error
        }
        guard !fm.fileExists(atPath: stateStage.path) else { throw MojianError.invalid("同步尚未完成发布") }
        state = next
        if incoming.independentPage != true || replay { clearUnusedTransfers() }
        return result(incoming.manifest, snapshot: snapshot, changed: incoming.changes.count)
    }

    nonisolated static func publicationOrder(_ path: String) -> Int {
        if path.hasPrefix(".mojian/assets/") { return 0 }
        if path.hasSuffix("/" + FolderNames.descriptor) { return 2 }
        return 1
    }
}
