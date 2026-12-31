import XCTest
@testable import MojianCore

final class WritableWorkspaceTests: XCTestCase {
    private let fm = FileManager.default

    private func scratch() throws -> URL {
        let root = URL(fileURLWithPath: "/private/tmp/.agents/mojian-writable-\(UUID().uuidString)")
        try fm.createDirectory(at: root, withIntermediateDirectories: true)
        addTeardownBlock { try? FileManager.default.removeItem(at: root) }
        return root
    }

    private func folder(_ title: String, pages: [Page] = [], children: [Section] = []) -> Notebook {
        let top = Notebook(title: title, sections: children)
        if !pages.isEmpty { top.sections.insert(Section(id: top.id, title: title, pages: pages), at: 0) }
        return top
    }

    func testStartsEmptyAndFinalDeleteReopensWithoutInventingAFolder() throws {
        let root = try scratch().appendingPathComponent("library")
        let marker = root.appendingPathComponent(".mojian/empty-library")
        var writer: CanonicalStore? = try CanonicalStore(root: root, create: true)
        XCTAssertTrue(try writer!.loadLibrary().isEmpty)
        XCTAssertEqual(try Data(contentsOf: marker), Data("empty-v3\n".utf8))
        let page = CanonicalStore.newPage(title: "页")
        let top = folder("根", pages: [page])
        let bytes = Data([1, 2, 3])
        try writer!.saveLibrary([top], newPages: [PageDocument(notebook: top.id, page: page.id)], newAssets: [page.id: ["sample.bin": bytes]])
        XCTAssertFalse(fm.fileExists(atPath: marker.path))
        XCTAssertEqual(try Data(contentsOf: writer!.assetDirectory(page: page.id).appendingPathComponent("sample.bin")), bytes)
        writer!.discard = { try FileManager.default.removeItem(at: $0) }
        try writer!.saveLibrary([])
        XCTAssertFalse(fm.fileExists(atPath: root.appendingPathComponent("根").path))
        XCTAssertFalse(fm.fileExists(atPath: try writer!.assetDirectory(page: page.id).path))
        XCTAssertEqual(try Data(contentsOf: marker), Data("empty-v3\n".utf8))
        writer = nil
        let reopened = try CanonicalStore(root: root, writable: true)
        XCTAssertTrue(try reopened.loadLibrary().isEmpty)
        try fm.removeItem(at: marker)
        XCTAssertThrowsError(try reopened.loadLibrary())
        XCTAssertThrowsError(try CanonicalStore.validateWritableFolderTree(root))
    }

    func testCrossTopLevelReparentPreservesIDsPreviousAndSharedPDFAssets() throws {
        let root = try scratch().appendingPathComponent("library")
        let store = try CanonicalStore(root: root, create: true)
        store.discard = { try FileManager.default.removeItem(at: $0) }
        let source = CanonicalStore.newPage(title: "来源"), shared = CanonicalStore.newPage(title: "PDF")
        shared.json["pdfPage"] = .object(["sourceOwnerPageId": .string(source.id), "sourceAssetName": .string("source.pdf")])
        let first = folder("甲", pages: [shared, source]), second = folder("乙")
        try store.saveLibrary([first, second], newAssets: [source.id: ["source.pdf": Data([1, 2, 3])]])
        var document = try store.loadPage(notebook: first.id, page: shared.id)
        document.texts = [.object(["id": .string("keep"), "text": .string("正文")])]
        try store.writePage(document)
        let old = try store.pageURL(notebook: first.id, page: shared.id)
        let previous = try Data(contentsOf: store.folder.previousURL(old))
        second.sections = [Section(id: first.id, title: first.title, pages: [shared])]
        try store.saveLibrary([second])
        let moved = try store.pageURL(notebook: second.id, page: shared.id)
        XCTAssertEqual(store.folder.relative(moved), "乙/甲/PDF.mojian")
        XCTAssertEqual(try Data(contentsOf: store.folder.previousURL(moved)), previous,
                       String(describing: fm.enumerator(atPath: root.path)?.allObjects))
        let loaded = try store.loadPage(notebook: second.id, page: shared.id)
        XCTAssertEqual(loaded.texts, document.texts)
        XCTAssertEqual(try Data(contentsOf: store.assetURL("source.pdf", document: loaded, owner: source.id)), Data([1, 2, 3]))
        XCTAssertEqual(try CanonicalStore(root: root).loadLibrary()[0].sections[0].id, first.id)
        try store.saveLibrary([])
        XCTAssertFalse(fm.fileExists(atPath: try store.assetDirectory(page: source.id).path))
    }

    func testFailureAfterStagingRollsBackDeletionOrMoveAndEveryNewAttachment() throws {
        let root = try scratch().appendingPathComponent("library")
        var store: CanonicalStore? = try CanonicalStore(root: root, create: true)
        let page = CanonicalStore.newPage(title: "original"), top = folder("original-folder", pages: [page])
        let originalBytes = Data([4, 5, 6])
        try store!.saveLibrary([top], newAssets: [page.id: ["keep.bin": originalBytes]])
        let original = try store!.pageURL(notebook: top.id, page: page.id)
        let bytes = try Data(contentsOf: original)
        let replacement = CanonicalStore.newPage(title: "replacement"), new = folder("new-folder", pages: [replacement])
        // The first asset publishes. The second fails validation, after the old folder was staged away.
        XCTAssertThrowsError(try store!.saveLibrary([new], newAssets: [replacement.id: ["a.bin": Data([1]), "z/invalid": Data([2])]]))
        XCTAssertFalse(store!.hasPendingStructure)
        XCTAssertEqual(try Data(contentsOf: original), bytes)
        XCTAssertEqual(try Data(contentsOf: store!.assetDirectory(page: page.id).appendingPathComponent("keep.bin")), originalBytes)
        XCTAssertFalse(fm.fileExists(atPath: try store!.assetDirectory(page: replacement.id).path))
        XCTAssertFalse(fm.fileExists(atPath: root.appendingPathComponent("new-folder").path))
        store = nil
        store = try CanonicalStore(root: root, writable: true)
        XCTAssertEqual(try store!.loadLibrary()[0].pages.map(\.id), [page.id])
    }

    func testOfflineReopenReversesInterruptedJournalAndRefusesAnOccupiedRecoveryPath() throws {
        let root = try scratch().appendingPathComponent("library")
        var store: CanonicalStore? = try CanonicalStore(root: root, create: true)
        let page = CanonicalStore.newPage(title: "old"), top = folder("root", pages: [page])
        try store!.saveLibrary([top])
        let original = try store!.pageURL(notebook: top.id, page: page.id)
        let bytes = try Data(contentsOf: original)
        let transaction = try FolderTransaction(root: root)
        let staged = try transaction.stage()
        try transaction.move(original, to: staged)
        let renamed = root.appendingPathComponent("root/new.mojian")
        try transaction.move(staged, to: renamed)
        XCTAssertThrowsError(try CanonicalStore.requireStructureReady(root))
        XCTAssertThrowsError(try store!.loadLibrary())
        store = nil
        try Data([7]).write(to: original)
        XCTAssertThrowsError(try CanonicalStore(root: root, writable: true))
        XCTAssertEqual(try Data(contentsOf: original), Data([7]))
        XCTAssertThrowsError(try CanonicalStore.requireStructureReady(root))
        try fm.removeItem(at: original)
        store = try CanonicalStore(root: root, writable: true)
        XCTAssertEqual(try Data(contentsOf: original), bytes)
        XCTAssertFalse(fm.fileExists(atPath: renamed.path))
        XCTAssertEqual(try store!.loadLibrary()[0].pages.map(\.id), [page.id])
    }

    func testMalformedCandidateAndMissingDescriptorCannotBecomeADeletion() throws {
        let root = try scratch().appendingPathComponent("library")
        let store = try CanonicalStore(root: root, create: true)
        let page = CanonicalStore.newPage(title: "x"), top = folder("root", pages: [page])
        try store.saveLibrary([top])
        XCTAssertThrowsError(try store.saveLibrarySnapshot(.object([:])))
        XCTAssertEqual(try store.loadLibrary()[0].pages.map(\.id), [page.id])
        try fm.removeItem(at: root.appendingPathComponent("root/.mojian-folder.json"))
        XCTAssertThrowsError(try store.loadLibrary())
        XCTAssertThrowsError(try CanonicalStore.validateWritableFolderTree(root))
        XCTAssertThrowsError(try store.saveLibrary([]))
        XCTAssertTrue(fm.fileExists(atPath: root.appendingPathComponent("root/x.mojian").path))
    }

    func testEditorSnapshotSavesBodyHeadAndAttachmentTogether() throws {
        let root = try scratch().appendingPathComponent("library")
        let store = try CanonicalStore(root: root, create: true)
        let page = CanonicalStore.newPage(title: "old"), top = folder("root", pages: [page])
        try store.saveLibrary([top])
        var doc = try store.loadPage(notebook: top.id, page: page.id)
        doc.texts = [.object(["id": .string("text"), "text": .string("saved")])]
        page.title = "new"
        page.json["appearance"]["sheetCount"] = .number(3)
        let before = try store.pageURL(notebook: top.id, page: page.id)
        let library = JSON.array([top.json])
        XCTAssertThrowsError(try store.saveEditorSnapshot(doc, library: library, newAssets: ["invalid/name": Data([1])]))
        XCTAssertTrue(fm.fileExists(atPath: before.path))
        XCTAssertTrue(try store.loadPage(notebook: top.id, page: page.id).texts.isEmpty)
        let written = try store.saveEditorSnapshot(doc, library: library, newAssets: ["file.bin": Data([2])])
        XCTAssertEqual(written.json["revision"], .number(1))
        let updated = try store.pageURL(notebook: top.id, page: page.id)
        XCTAssertEqual(updated.lastPathComponent, "new.mojian")
        XCTAssertEqual(try PageFileFormat.readHead(updated).page["appearance"]["sheetCount"], .number(3))
        XCTAssertEqual(try store.loadPage(notebook: top.id, page: page.id).texts, doc.texts)
        XCTAssertEqual(try Data(contentsOf: store.assetURL("file.bin", document: written)), Data([2]))
    }

    func testActivationFollowsPersistedDeviceAcrossCopiesAndRejectsSymlinks() throws {
        let base = try scratch(), root = base.appendingPathComponent("library")
        do { _ = try CanonicalStore(root: root, create: true) }
        try fm.removeItem(at: root.appendingPathComponent(".mojian-macos-library"))
        let authorization = try MacWorkspaceAuthorization(root: root, endpoint: "https://example.invalid", workspaceId: "workspace", deviceId: "device")
        XCTAssertThrowsError(try CanonicalStore(root: root, writable: true))
        XCTAssertThrowsError(try CanonicalStore(root: root, writable: true, synchronization: authorization))
        let metadata = root.appendingPathComponent(CanonicalStore.syncMetadata)
        try fm.createDirectory(at: metadata, withIntermediateDirectories: true)
        try JSONEncoder().encode(authorization).write(to: metadata.appendingPathComponent("device.json"))
        let synced = try CanonicalStore(root: root, writable: true, synchronization: authorization)
        try synced.saveLibrary([folder("编辑")])
        let copy = base.appendingPathComponent("copy")
        try fm.copyItem(at: root, to: copy)
        let other = try MacWorkspaceAuthorization(root: copy, endpoint: authorization.endpoint,
                                                  workspaceId: authorization.workspaceId, deviceId: "other")
        XCTAssertThrowsError(try CanonicalStore(root: copy, writable: true, synchronization: other))
        let copied = try CanonicalStore(root: copy, writable: true, synchronization: authorization)
        XCTAssertFalse(copied.readOnly)
        let alias = base.appendingPathComponent("link")
        try fm.createSymbolicLink(at: alias, withDestinationURL: root)
        XCTAssertThrowsError(try CanonicalStore(root: alias, writable: true, synchronization: authorization))
        try Data().write(to: base.appendingPathComponent(".stfolder"))
        XCTAssertThrowsError(try synced.saveLibrary([]))
        XCTAssertThrowsError(try CanonicalStore.validateSynchronizedRoot(root))
    }

    func testCoordinatorSharesRootAndRejectsSnapshotsAcrossFailedOrSuccessfulWrites() throws {
        let root = try scratch(), coordinator = WorkspaceMutations.forRoot(root)
        let alias = URL(fileURLWithPath: root.path.replacingOccurrences(of: "/private/tmp/", with: "/tmp/"))
        XCTAssertTrue(coordinator === WorkspaceMutations.forRoot(alias))
        let start = try XCTUnwrap(coordinator.epoch)
        XCTAssertThrowsError(try coordinator.withMutation {
            XCTAssertNil(coordinator.epoch)
            try coordinator.withMutation {
                XCTAssertNil(coordinator.epoch)
                throw MojianError.invalid("isolated failure")
            }
        })
        XCTAssertThrowsError(try coordinator.publish(ifUnchanged: start) { XCTFail("stale publication ran") })
        let next = try XCTUnwrap(coordinator.epoch)
        XCTAssertEqual(try coordinator.publish(ifUnchanged: next) { 9 }, 9)
        XCTAssertNotEqual(coordinator.epoch, next)
    }
}
