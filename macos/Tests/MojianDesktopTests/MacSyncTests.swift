import Foundation
import XCTest
import MojianCore
@testable import MojianDesktop

private final class ServerFixture: @unchecked Sendable {
    let configuration: MacSyncConfiguration
    private let process = Process()
    private let output = Pipe(), input = Pipe()
    private let lock = NSLock()

    init(root: URL) throws {
        let script = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent()
            .deletingLastPathComponent().appendingPathComponent("tools/mac-sync-fixture.mjs")
        process.executableURL = URL(fileURLWithPath: "/usr/bin/env")
        process.arguments = ["node", script.path, root.path]
        process.standardOutput = output
        process.standardInput = input
        try process.run()
        do { configuration = try Self.read(MacSyncConfiguration.self, from: output) }
        catch {
            try? input.fileHandleForWriting.close()
            if process.isRunning { process.terminate() }
            throw error
        }
    }

    deinit {
        try? send("close")
        try? input.fileHandleForWriting.close()
        // The fixture acknowledges shutdown after it has closed its listening socket and data root.
        // Process.waitUntilExit() can wait on an executor thread's run loop after the child has exited.
        _ = try? Self.read(Bool.self, from: output)
    }

    private func send(_ action: String, text: String? = nil) throws {
        var request = ["action": action]
        request["text"] = text
        try input.fileHandleForWriting.write(contentsOf: JSONEncoder().encode(request) + Data([10]))
    }

    func request<T: Decodable>(_ type: T.Type, _ action: String, text: String? = nil) throws -> T {
        lock.lock()
        defer { lock.unlock() }
        try send(action, text: text)
        return try Self.read(type, from: output)
    }

    private static func read<T: Decodable>(_ type: T.Type, from output: Pipe) throws -> T {
        var line = Data()
        while let byte = try output.fileHandleForReading.read(upToCount: 1), !byte.isEmpty {
            if byte[0] == 10 { return try JSONDecoder().decode(type, from: line) }
            line += byte
        }
        throw URLError(.cannotConnectToHost)
    }
}

private final class CommitInterruption: @unchecked Sendable {
    enum Kind { case none, offline, loseReceipt, race, newLocalEdit }
    let server: ServerFixture
    let lock = NSLock()
    var operationIDs = [String]()
    var interruption: Kind = .none
    var onCommit: (() throws -> Void)?

    init(server: ServerFixture) { self.server = server }

    func fetch() throws {
        lock.lock()
        defer { lock.unlock() }
        if interruption == .offline { throw URLError(.cannotConnectToHost) }
    }

    func begin(_ operation: MacSyncOperation) -> Kind {
        lock.lock()
        defer { lock.unlock() }
        operationIDs.append(operation.operationId)
        let result = interruption
        interruption = .none
        return result
    }
}

private final class InterruptedTransport: MacSyncTransport, @unchecked Sendable {
    let http: MacSyncHTTP
    let control: CommitInterruption

    init(url: URL, configuration: MacSyncConfiguration, control: CommitInterruption) {
        http = MacSyncHTTP(base: url, configuration: configuration)
        self.control = control
    }
    deinit { http.close() }
    func manifest() async throws -> MacSyncManifest { try control.fetch(); return try await http.manifest() }
    func download(_ hash: String) async throws -> URL { try await http.download(hash) }
    func upload(_ hash: String, file: URL) async throws { try await http.upload(hash, file: file) }
    func commit(_ operation: MacSyncOperation) async throws -> MacSyncReceipt {
        let failure = control.begin(operation)
        if failure == .race { _ = try control.server.request(Bool.self, "update", text: "concurrent remote") }
        if failure == .newLocalEdit { try control.onCommit?() }
        let receipt = try await http.commit(operation)
        if failure == .loseReceipt { throw URLError(.networkConnectionLost) }
        return receipt
    }
}

private actor DownloadGate: MacSyncTransport {
    let http: MacSyncHTTP
    var blocked: String?
    private(set) var waiting = false
    private(set) var downloaded = [String]()
    init(_ configuration: MacSyncConfiguration) throws {
        http = MacSyncHTTP(base: try configuration.routes()[0], configuration: configuration)
    }
    deinit { http.close() }
    func block(_ hash: String?) { blocked = hash }
    func manifest() async throws -> MacSyncManifest { try await http.manifest() }
    func download(_ hash: String) async throws -> URL {
        downloaded.append(hash)
        if hash == blocked {
            waiting = true
            defer { waiting = false }
            for _ in 0..<400 where blocked != nil { try await Task.sleep(nanoseconds: 5_000_000) }
            if blocked != nil { throw URLError(.timedOut) }
        }
        return try await http.download(hash)
    }
    func upload(_ hash: String, file: URL) async throws { throw URLError(.unsupportedURL) }
    func commit(_ operation: MacSyncOperation) async throws -> MacSyncReceipt { throw URLError(.unsupportedURL) }
}

private actor SyncEvents {
    var messages = [String]()
    func record(_ value: String) { messages.append(value) }
}

final class MacSyncTests: XCTestCase {
    private var temp: URL!
    private let folder = "测试本"
    private let page = "测试本/页面.mojian"
    private let descriptor = "测试本/.mojian-folder.json"
    private let metadata = ".mojian-sync/macos-readonly"
    private let fm = FileManager.default

    override func setUpWithError() throws {
        temp = URL(fileURLWithPath: "/tmp/.agents/mojian-mac-sync-tests-" + UUID().uuidString).resolvingSymlinksInPath()
        try fm.createDirectory(at: temp, withIntermediateDirectories: true)
    }

    override func tearDownWithError() throws { try fm.removeItem(at: temp) }

    private func setup(_ names: [String] = ["device"]) throws -> (ServerFixture, [URL]) {
        let server = try ServerFixture(root: temp.appendingPathComponent("server"))
        let roots = try names.map { name in
            let root = temp.appendingPathComponent(name)
            try fm.createDirectory(at: root.appendingPathComponent(".mojian"), withIntermediateDirectories: true)
            return root
        }
        return (server, roots)
    }

    private func engine(_ server: ServerFixture, root: URL, control: CommitInterruption? = nil, restart: Bool = false) throws -> MacSync {
        var config = server.configuration
        if restart { config.mode = .twoWay }
        if let control {
            return try MacSync(root: root, configuration: config, factory: { url, config in
                InterruptedTransport(url: url, configuration: config, control: control)
            })
        }
        return try MacSync(root: root, configuration: config)
    }

    private func setPage(_ text: String, root: URL) throws {
        try Self.setPage(text, at: root.appendingPathComponent(page))
    }

    private static func setPage(_ text: String, at location: URL, id: String = "fixture-page") throws {
        let content = try JSON.object(["version": .number(2), "revision": .number(1), "text": .string(text), "strokes": .array([])]).data()
        let page = try PageFileFormat.compose(id: id, sortKey: "a0", page: .object([:]), content: content)
        try page.write(to: location, options: .atomic)
    }

    private func pageText(_ root: URL) throws -> String {
        try JSON.read(Data(contentsOf: root.appendingPathComponent(page)))["content"]["text"].string
    }

    private func fail(_ message: String, _ operation: () async throws -> Void, file: StaticString = #filePath, line: UInt = #line) async {
        do { try await operation(); XCTFail(message, file: file, line: line) } catch {}
    }

    func testIndependentPageAvailableDuringSlowDownloadAndResumeAfterInterruption() async throws {
        let (server, roots) = try setup()
        let root = roots[0], config = server.configuration
        let gate = try DownloadGate(config)
        let sync = try MacSync(root: root, configuration: config, factory: { _, _ in gate })
        try await sync.activate()
        _ = try server.request(Bool.self, "update", text: "slow")
        _ = try server.request(Bool.self, "add-independent", text: "fast")
        let remote = try server.request(MacSyncManifest.self, "manifest")
        let fast = folder + "/远端独立.mojian"
        await gate.block(try XCTUnwrap(remote.files[page]?.hash))
        let task = Task { try await sync.synchronize() }
        for _ in 0..<300 {
            if await gate.waiting, fm.fileExists(atPath: root.appendingPathComponent(fast).path) { break }
            try await Task.sleep(nanoseconds: 5_000_000)
        }
        let waiting = await gate.waiting
        XCTAssertTrue(waiting)
        XCTAssertEqual(try pageText(root), "initial")
        XCTAssertEqual(try MacSyncFiles.hash(root.appendingPathComponent(fast)), remote.files[fast]?.hash)
        let state = root.appendingPathComponent(metadata + "/state.json")
        let partial = try JSONDecoder().decode(MacSyncState.self, from: Data(contentsOf: state))
        XCTAssertEqual(partial.receiptOnly, true)
        XCTAssertNotEqual(partial.manifest.files[page], remote.files[page])
        task.cancel()
        await fail("Slow transfer should have been interrupted") { _ = try await task.value }
        await gate.block(nil)
        let resumed = try await sync.synchronize()
        XCTAssertEqual(resumed.changed, 1)
        XCTAssertEqual(try pageText(root), "slow")
        let final = try JSONDecoder().decode(MacSyncState.self, from: Data(contentsOf: state))
        XCTAssertNil(final.receiptOnly)
        XCTAssertEqual(final.manifest, remote)
        let downloads = await gate.downloaded
        XCTAssertEqual(downloads.filter { $0 == remote.files[fast]?.hash }.count, 1)
    }

    func testSameCommitPagesPublishTogetherAndNoOpDoesNotDownload() async throws {
        let (server, roots) = try setup()
        let sync = try engine(server, root: roots[0])
        try await sync.activate()
        _ = try server.request(Bool.self, "atomic-pages")
        let events = SyncEvents()
        let result = try await sync.synchronize(apply: { action in
            try action()
            await events.record("publish")
        }, progress: { await events.record($0) })
        let messages = await events.messages
        XCTAssertEqual(result.changed, 2)
        XCTAssertEqual(messages.filter { $0 == "publish" }.count, 1)
        XCTAssertTrue(messages.contains("下载并校验笔记 2/2"))
        let before = try server.request([[String]].self, "requests").count
        _ = try await sync.synchronize()
        XCTAssertEqual(try server.request([[String]].self, "requests").dropFirst(before).map { $0.last },
                       ["/mojian-sync/v1/manifest"])
    }

    func testValidatedFallbackReusedWithoutRepeatingFailedProbe() async throws {
        let (server, roots) = try setup()
        var config = server.configuration
        config.addresses = ["http://127.0.0.1:1/mojian-sync/v1/", config.endpoint]
        let sync = try MacSync(root: roots[0], configuration: config)
        try await sync.activate()
        let events = SyncEvents()
        _ = try await sync.synchronize(progress: { await events.record($0) })
        let messages = await events.messages
        XCTAssertEqual(messages.first, "正在连接同步线路 2/2")
        XCTAssertFalse(messages.contains("正在连接同步线路 1/2"))
    }

    func testExplicitActivationAndBidirectionalRealServerRoundTrip() async throws {
        let (server, roots) = try setup(["mac-a", "mac-b"])
        let a = try engine(server, root: roots[0]), b = try engine(server, root: roots[1])
        XCTAssertEqual(server.configuration.mode, .pendingActivation)
        await fail("legacy enabled triggered network sync") { _ = try await a.synchronize() }
        XCTAssertTrue(try server.request([[String]].self, "requests").isEmpty)
        try await a.activate()
        try await b.activate()
        XCTAssertEqual(try pageText(roots[0]), "initial")
        XCTAssertEqual(try pageText(roots[1]), "initial")
        let enrollmentRequests = try server.request([[String]].self, "requests")
        XCTAssertTrue(enrollmentRequests.allSatisfy { $0[0] == "GET" })
        try setPage("Mac edit", root: roots[0])
        let outgoing = try await a.synchronize(apply: { _ in XCTFail("upload-only pass reloaded") })
        XCTAssertEqual(outgoing.uploaded, 1)
        let received = try await b.synchronize()
        XCTAssertEqual(received.changed, 1)
        XCTAssertEqual(try pageText(roots[1]), "Mac edit")
        _ = try server.request(Bool.self, "update", text: "remote edit")
        _ = try await a.synchronize()
        XCTAssertEqual(try pageText(roots[0]), "remote edit")
        let noOp = try await a.synchronize(apply: { _ in XCTFail("no-op reloaded") })
        XCTAssertEqual(noOp.changed, 0)
        XCTAssertEqual(noOp.uploaded, 0)
        _ = try server.request(Bool.self, "delete-library")
        _ = try await a.synchronize()
        XCTAssertFalse(fm.fileExists(atPath: roots[0].appendingPathComponent(folder).path))
        XCTAssertEqual(try Data(contentsOf: roots[0].appendingPathComponent(".mojian/empty-library")), Data("empty-v3\n".utf8))
        let authorization = await a.authorization
        let store = try CanonicalStore(root: roots[0], writable: true, synchronization: authorization)
        XCTAssertTrue(try store.loadLibrary().isEmpty)
    }

    func testUnverifiedInitialContentIsNeverUploadedOrOverwritten() async throws {
        let (server, roots) = try setup()
        let root = roots[0], receiver = try engine(server, root: root)
        try fm.createDirectory(at: root.appendingPathComponent(folder), withIntermediateDirectories: true)
        try setPage("unknown local", root: root)
        await fail("replaced an unverified library") { try await receiver.activate() }
        XCTAssertEqual(try pageText(root), "unknown local")
        XCTAssertFalse(fm.fileExists(atPath: root.appendingPathComponent(metadata + "/device.json").path))
        XCTAssertTrue(try server.request([[String]].self, "requests").allSatisfy { $0[0] == "GET" })
    }

    func testOldCheckpointOnlyEnablesAfterExplicitCleanCatchUp() async throws {
        let (server, roots) = try setup(["clean", "edited"])
        for root in roots {
            do {
                let bootstrap = try engine(server, root: root)
                try await bootstrap.activate()
            }
            try fm.removeItem(at: root.appendingPathComponent(metadata + "/device.json"))
        }
        try setPage("unsynchronized local change", root: roots[1])
        _ = try server.request(Bool.self, "update", text: "updated before activation")
        let edited = try engine(server, root: roots[1])
        await fail("dirty legacy replica was activated") { try await edited.activate() }
        XCTAssertEqual(try pageText(roots[1]), "unsynchronized local change")

        let clean = try engine(server, root: roots[0])
        let wasActive = await clean.isActivated
        XCTAssertFalse(wasActive)
        try await clean.activate()
        let isActive = await clean.isActivated
        XCTAssertTrue(isActive)
        XCTAssertEqual(try pageText(roots[0]), "updated before activation")
    }

    func testCanonicalStorePageAssetAndFolderRenamePublishAcrossDevices() async throws {
        let (server, roots) = try setup(["editor", "receiver"])
        let a = try engine(server, root: roots[0]), b = try engine(server, root: roots[1])
        try await a.activate()
        try await b.activate()
        let aAuth = await a.authorization, bAuth = await b.authorization
        let editor = try CanonicalStore(root: roots[0], writable: true, synchronization: aAuth)
        let notebooks = try editor.loadLibrary()
        let notebook = try XCTUnwrap(notebooks.first), page = try XCTUnwrap(notebook.pages.first)
        var document = try editor.loadPage(notebook: notebook.id, page: page.id)
        document.strokes = [Settings().stroke([InkSample(x: 21, y: 34)])]
        let bytes = Data("isolated attachment".utf8)
        _ = try editor.saveEditorSnapshot(document, library: nil, newAssets: ["asset.bin": bytes])
        let first = try await a.synchronize(apply: { _ in XCTFail("upload-only storage did not need a reload") })
        XCTAssertEqual(first.uploaded, 4)
        _ = try await b.synchronize()
        let receiver = try CanonicalStore(root: roots[1], writable: true, synchronization: bAuth)
        let restored = try XCTUnwrap(receiver.loadLibrary().first)
        XCTAssertEqual(restored.pages.first?.id, page.id)
        XCTAssertEqual(try receiver.loadPage(notebook: restored.id, page: page.id).strokes.count, 1)
        XCTAssertEqual(try Data(contentsOf: receiver.assetDirectory(page: page.id).appendingPathComponent("asset.bin")), bytes)

        notebook.title = "新目录"
        try editor.saveLibrary(notebooks)
        _ = try await a.synchronize()
        let remote = try server.request(MacSyncManifest.self, "manifest")
        XCTAssertNil(remote.files[self.descriptor]?.identity)
        XCTAssertNil(remote.files[self.page]?.identity)
        _ = try await b.synchronize()
        let renamed = try XCTUnwrap(receiver.loadLibrary().first)
        XCTAssertEqual(renamed.title, "新目录")
        XCTAssertEqual(renamed.id, notebook.id)
        XCTAssertEqual(renamed.pages.first?.id, page.id)
        XCTAssertEqual(try Data(contentsOf: receiver.assetDirectory(page: page.id).appendingPathComponent("asset.bin")), bytes)
    }

    func testOfflineOutboxAndLostReceiptAreReplayedWithSameOperation() async throws {
        let (server, roots) = try setup()
        let root = roots[0], control = CommitInterruption(server: server)
        let baseline: Int64
        do {
            let sync = try engine(server, root: root, control: control)
            try await sync.activate()
            baseline = try server.request(MacSyncManifest.self, "manifest").revision
            control.interruption = .offline
            try setPage("offline edit", root: root)
            await fail("offline sync succeeded") { _ = try await sync.synchronize() }
            XCTAssertEqual(try pageText(root), "offline edit")
            control.interruption = .loseReceipt
            await fail("the first real commit response should be lost") { _ = try await sync.synchronize() }
        }
        let outbox = root.appendingPathComponent(metadata + "/outbox.json")
        XCTAssertTrue(fm.fileExists(atPath: outbox.path))
        XCTAssertEqual(try server.request(MacSyncManifest.self, "manifest").revision, baseline + 1)
        let restart = try engine(server, root: root, control: control, restart: true)
        let recovered = try await restart.synchronize()
        XCTAssertEqual(recovered.uploaded, 1)
        XCTAssertEqual(control.operationIDs.count, 2)
        XCTAssertEqual(Set(control.operationIDs).count, 1)
        XCTAssertEqual(try server.request(MacSyncManifest.self, "manifest").revision, baseline + 1)
        XCTAssertFalse(fm.fileExists(atPath: outbox.path))
    }

    func testCASConflictKeepsBothVersionsAndRefreshesStaleReview() async throws {
        let (server, roots) = try setup()
        let root = roots[0], control = CommitInterruption(server: server)
        let sync = try engine(server, root: root, control: control)
        try await sync.activate()
        try setPage("local edit", root: root)
        control.interruption = .race
        await fail("stale CAS unexpectedly published") { _ = try await sync.synchronize() }
        let firstReview = try await sync.conflictReview()
        let first = try XCTUnwrap(firstReview)
        for (side, expected) in [("local", "local edit"), ("remote", "concurrent remote")] {
            let captured = try JSON.read(Data(contentsOf: first.directory.appendingPathComponent(side + "/" + page)))
            XCTAssertEqual(captured["content"]["text"].string, expected)
        }
        _ = try server.request(Bool.self, "update", text: "newer remote")
        await fail("unreviewed newer remote was applied") { try await sync.resolveConflict(.useRemote, reviewID: first.id) }
        let refreshed = try await sync.conflictReview()
        let next = try XCTUnwrap(refreshed)
        XCTAssertNotEqual(first.id, next.id)
        try await sync.resolveConflict(.useRemote, reviewID: next.id)
        XCTAssertEqual(try pageText(root), "newer remote")
        XCTAssertTrue(fm.fileExists(atPath: first.directory.path))
        let settled = try await sync.synchronize()
        XCTAssertEqual(settled.uploaded, 0)
        XCTAssertEqual(settled.changed, 0)
    }

    func testLocalMoveAgainstRemoteDeleteBlocksAndKeepLocalCommitsReviewedBatch() async throws {
        let (server, roots) = try setup()
        let root = roots[0], sync = try engine(server, root: root)
        try await sync.activate()
        let moved = folder + "/改名.mojian"
        try fm.moveItem(at: root.appendingPathComponent(page), to: root.appendingPathComponent(moved))
        _ = try server.request(Bool.self, "delete-page")
        await fail("moved page silently resurrected a remotely deleted page") { _ = try await sync.synchronize() }
        let pendingReview = try await sync.conflictReview()
        let review = try XCTUnwrap(pendingReview)
        XCTAssertEqual(Set(review.paths), [page, moved])
        try await sync.resolveConflict(.keepLocal, reviewID: review.id)
        let remote = try server.request(MacSyncManifest.self, "manifest")
        XCTAssertNil(remote.files[page]?.hash)
        XCTAssertNotNil(remote.files[moved]?.hash)
    }

    func testConflictChoicesPreserveBothIndependentAdditions() async throws {
        for (index, choice, expected) in [(0, MacSyncConflictChoice.keepLocal, "conflicting local"), (1, .useRemote, "conflicting remote")] {
            let scratch = temp.appendingPathComponent("choice-\(index)")
            let server = try ServerFixture(root: scratch.appendingPathComponent("server"))
            let root = scratch.appendingPathComponent("device")
            try fm.createDirectory(at: root.appendingPathComponent(".mojian"), withIntermediateDirectories: true)
            let sync = try engine(server, root: root)
            try await sync.activate()
            let localNew = folder + "/本机独立.mojian", remoteNew = folder + "/远端独立.mojian"
            try setPage("conflicting local", root: root)
            try Self.setPage("independent local", at: root.appendingPathComponent(localNew), id: "fixture-local-independent")
            _ = try server.request(Bool.self, "update", text: "conflicting remote")
            _ = try server.request(Bool.self, "add-independent", text: "independent remote")
            await fail("both sides changed the same page") { _ = try await sync.synchronize() }
            let savedReview = try await sync.conflictReview()
            let review = try XCTUnwrap(savedReview)
            XCTAssertEqual(review.paths, [page])
            try await sync.resolveConflict(choice, reviewID: review.id)
            _ = try await sync.synchronize()
            XCTAssertEqual(try pageText(root), expected)
            XCTAssertTrue(fm.fileExists(atPath: root.appendingPathComponent(localNew).path))
            XCTAssertTrue(fm.fileExists(atPath: root.appendingPathComponent(remoteNew).path))
            let finalRemote = try server.request(MacSyncManifest.self, "manifest")
            XCTAssertNotNil(finalRemote.files[localNew]?.hash)
            XCTAssertNotNil(finalRemote.files[remoteNew]?.hash)
        }
    }

    func testLateLocalWriteRemainsPendingAndDoesNotReload() async throws {
        let (server, roots) = try setup()
        let root = roots[0], control = CommitInterruption(server: server)
        let sync = try engine(server, root: root, control: control)
        try await sync.activate()
        try setPage("first", root: root)
        let location = root.appendingPathComponent(page)
        control.onCommit = { try Self.setPage("second", at: location) }
        control.interruption = .newLocalEdit
        let first = try await sync.synchronize(apply: { _ in XCTFail("a newer local edit was overwritten") })
        XCTAssertEqual(first.uploaded, 1)
        XCTAssertEqual(first.pending, 1)
        XCTAssertEqual(try pageText(root), "second")
        let second = try await sync.synchronize()
        XCTAssertEqual(second.uploaded, 1)
        XCTAssertEqual(second.pending, 0)
    }

    func testUnprovenEmptyAndLocalPrivateDataNeverUpload() async throws {
        let (server, roots) = try setup()
        let root = roots[0], sync = try engine(server, root: root)
        try await sync.activate()
        for name in ["pending", "previous", "structure-recovery"] {
            let directory = root.appendingPathComponent(".mojian/" + name)
            try fm.createDirectory(at: directory, withIntermediateDirectories: true)
            try Data("private".utf8).write(to: directory.appendingPathComponent("private.mojian"))
        }
        try setPage("changed", root: root)
        _ = try await sync.synchronize()
        let before = try server.request(MacSyncManifest.self, "manifest")
        XCTAssertFalse(before.files.keys.contains { $0.hasPrefix(".") })
        try fm.removeItem(at: root.appendingPathComponent(folder))
        await fail("unproven empty was published") { _ = try await sync.synchronize() }
        let after = try server.request(MacSyncManifest.self, "manifest")
        XCTAssertEqual(after.revision, before.revision)
    }

    func testOfflineRecoveryReplaysDurableIncomingWithoutNetwork() async throws {
        let (server, roots) = try setup()
        let root = roots[0], control = CommitInterruption(server: server)
        let incomingPath = root.appendingPathComponent(metadata + "/incoming.json")
        do {
            let sync = try engine(server, root: root, control: control)
            try await sync.activate()
            _ = try server.request(Bool.self, "update", text: "incoming")
            let manifest = try server.request(MacSyncManifest.self, "manifest")
            let old = try MacSyncFiles.hash(root.appendingPathComponent(page))
            let next = manifest.files[page]?.hash
            let journal = MacSyncIncoming(operationId: UUID().uuidString, endpoint: server.configuration.endpoint,
                                          manifest: manifest, changes: [page: .init(expectedHash: old, targetHash: next)], format: 3)
            await fail("host refusal was acknowledged") {
                _ = try await sync.synchronize(apply: { _ in
                    // Simulate a process loss immediately after durable journal publication.
                    try MacSyncFiles.write(journal, to: incomingPath)
                    throw URLError(.cancelled)
                })
            }
            XCTAssertTrue(fm.fileExists(atPath: incomingPath.path))
        }
        control.interruption = .offline
        let reopened = try engine(server, root: root, control: control, restart: true)
        let recovered = try await reopened.recover()
        XCTAssertEqual(recovered?.changed, 1)
        XCTAssertEqual(try pageText(root), "incoming")
        XCTAssertFalse(fm.fileExists(atPath: incomingPath.path))
    }

    func testLegacyReceiptReopensAfterRemountWithoutRewritingDevice() async throws {
        let (server, roots) = try setup()
        let root = roots[0], receipt = root.appendingPathComponent(metadata + "/device.json")
        do {
            let sync = try engine(server, root: root)
            try await sync.activate()
        }
        var saved = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(contentsOf: receipt)) as? [String: Any])
        XCTAssertEqual(Set(saved.keys), ["endpoint", "workspaceId", "deviceId"])
        saved["rootPath"] = root.path
        saved["volume"] = 0
        saved["inode"] = try fm.attributesOfItem(atPath: root.path)[.systemFileNumber]
        let legacy = try JSONSerialization.data(withJSONObject: saved)
        try legacy.write(to: receipt, options: .atomic)
        try setPage("offline edit", root: root)
        let reopened = try engine(server, root: root, restart: true)
        let auth = await reopened.authorization
        XCTAssertEqual(auth?.deviceId, saved["deviceId"] as? String)
        let store = try CanonicalStore(root: root, synchronization: try XCTUnwrap(auth))
        XCTAssertFalse(store.readOnly)
        let result = try await reopened.synchronize()
        XCTAssertEqual(result.uploaded, 1)
        XCTAssertEqual(try Data(contentsOf: receipt), legacy)
    }

    func testConfiguredCopySyncsAndDuplicateWriterIsRejected() async throws {
        let (server, roots) = try setup()
        let root = roots[0]
        let sync = try engine(server, root: root)
        try await sync.activate()
        XCTAssertThrowsError(try engine(server, root: root))
        let clone = temp.appendingPathComponent("clone")
        try fm.copyItem(at: root, to: clone)
        let copy = try engine(server, root: clone, restart: true)
        let originalDevice = await sync.authorization, copiedDevice = await copy.authorization
        XCTAssertEqual(originalDevice, copiedDevice)
        _ = try server.request(Bool.self, "update", text: "server edit")
        _ = try await copy.synchronize()
        XCTAssertEqual(try pageText(clone), "server edit")
        XCTAssertEqual(try pageText(root), "initial")
    }

    func testSharedJsonMergeFixturesMatchContract() throws {
        let fixtureURL = URL(fileURLWithPath: #filePath)
            .deletingLastPathComponent().deletingLastPathComponent()
            .deletingLastPathComponent().deletingLastPathComponent()
            .appendingPathComponent("shared/fixtures/json-merge.json")
        let cases = try JSON.read(Data(contentsOf: fixtureURL)).array
        XCTAssertFalse(cases.isEmpty)
        for entry in cases {
            let name = entry["name"].string
            let outcome = MacSyncMerge.merge(base: entry["base"], local: entry["local"], remote: entry["remote"])
            let expected = entry["result"]
            if expected == .null {
                XCTAssertEqual(outcome, .conflict, name)
            } else if expected == .string("remote") {
                XCTAssertEqual(outcome, .remote, name)
            } else {
                switch outcome {
                case .merged(let actual):
                    XCTAssertTrue(MacSyncMerge.equivalent(actual, expected), "\(name): \(actual) != \(expected)")
                case .local:
                    XCTAssertTrue(MacSyncMerge.equivalent(entry["local"], expected), "\(name): local != \(expected)")
                default:
                    XCTFail("Expected merged/local for '\(name)', got \(outcome)")
                }
            }
        }
    }

    func testFinderDSStoreChurnDoesNotFailPreflight() async throws {
        let (server, roots) = try setup()
        let root = roots[0], sync = try engine(server, root: root)
        try await sync.activate()
        try Data("finder".utf8).write(to: root.appendingPathComponent(".DS_Store"))
        try Data("finder".utf8).write(to: root.appendingPathComponent(folder + "/.DS_Store"))
        try setPage("edit with ds store", root: root)
        let uploaded = try await sync.synchronize()
        XCTAssertEqual(uploaded.uploaded, 1)
        let manifest = try server.request(MacSyncManifest.self, "manifest")
        XCTAssertFalse(manifest.files.keys.contains { $0.contains(".DS_Store") })
    }

    func testConcurrentIndependentStrokeEditsAutoMergeWithoutConflict() async throws {
        let (server, roots) = try setup(["mac-a", "mac-b"])
        let a = try engine(server, root: roots[0]), b = try engine(server, root: roots[1])
        try await a.activate()
        try await b.activate()
        let aAuth = await a.authorization, bAuth = await b.authorization
        let storeA = try CanonicalStore(root: roots[0], writable: true, synchronization: aAuth)
        let storeB = try CanonicalStore(root: roots[1], writable: true, synchronization: bAuth)
        let nbA = try XCTUnwrap(storeA.loadLibrary().first), pA = try XCTUnwrap(nbA.pages.first)
        let nbB = try XCTUnwrap(storeB.loadLibrary().first), pB = try XCTUnwrap(nbB.pages.first)
        var docA = try storeA.loadPage(notebook: nbA.id, page: pA.id)
        var docB = try storeB.loadPage(notebook: nbB.id, page: pB.id)
        var sA = Settings().stroke([InkSample(x: 10, y: 10), InkSample(x: 50, y: 50)])
        sA["id"] = .string("stroke-from-a")
        var sB = Settings().stroke([InkSample(x: 100, y: 100), InkSample(x: 150, y: 150)])
        sB["id"] = .string("stroke-from-b")
        docA.strokes.append(sA)
        docB.strokes.append(sB)
        _ = try storeA.writePage(docA)
        _ = try storeB.writePage(docB)
        // Device A pushes first, then device B syncs and should auto-merge both strokes with zero conflict!
        _ = try await a.synchronize()
        let merged = try await b.synchronize()
        XCTAssertEqual(merged.uploaded, 1)
        let pendingReview = try await b.conflictReview()
        XCTAssertNil(pendingReview)
        _ = try await a.synchronize()
        let finalA = try storeA.loadPage(notebook: nbA.id, page: pA.id)
        let finalB = try storeB.loadPage(notebook: nbB.id, page: pB.id)
        XCTAssertEqual(Set(finalA.strokes.map { $0["id"].string }), ["stroke-from-a", "stroke-from-b"])
        XCTAssertEqual(Set(finalB.strokes.map { $0["id"].string }), ["stroke-from-a", "stroke-from-b"])
    }
}
