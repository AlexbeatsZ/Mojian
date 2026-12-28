import XCTest
import AppKit
import MojianCore
@testable import MojianDesktop

/// Hierarchy lifecycle, device-local UI state and generated icon resources behind the 0.2 desktop UI.
final class WorkspaceUITests: XCTestCase {
    var temp: URL!
    var prefsName = ""
    var prefs: UserDefaults!
    override func setUpWithError() throws {
        temp = URL(fileURLWithPath: "/tmp/.agents/mojian-macos-ui-tests-\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: temp, withIntermediateDirectories: true)
        prefsName = "com.meta.mojian.tests.\(UUID().uuidString)"; prefs = UserDefaults(suiteName: prefsName)!
    }
    override func tearDownWithError() throws {
        prefs.removePersistentDomain(forName: prefsName)
        try FileManager.default.removeItem(at: temp)
    }
    /// Deleted files go to a private folder instead of the user's Trash.
    @MainActor func session() throws -> DesktopSession {
        let store = try CanonicalStore(root: temp.appendingPathComponent("workspace"), create: true)
        let trash = temp.appendingPathComponent("trash")
        try FileManager.default.createDirectory(at: trash, withIntermediateDirectories: true)
        store.discard = { try FileManager.default.moveItem(at: $0, to: trash.appendingPathComponent(UUID().uuidString)) }
        return try DesktopSession(store: store, preferences: prefs)
    }

    @MainActor func seededSession() throws -> DesktopSession {
        let session = try session()
        let folder = try session.addFolder(title: "化学")
        try session.addPage(title: "反应", paper: "A4", in: folder)
        return session
    }

    @MainActor func row(_ title: String, in list: PaneList) throws -> PaneRowView {
        for index in 0..<list.table.numberOfRows {
            let row = try XCTUnwrap(list.tableView(list.table, viewFor: nil, row: index) as? PaneRowView)
            if row.model.title == title { return row }
        }
        throw MojianError.invalid("找不到测试行：\(title)")
    }

    @MainActor func testFolderNamingAndLastDeletionStayCanonical() async throws {
        let s = try session()
        XCTAssertTrue(s.notebooks.isEmpty); XCTAssertNil(s.page)
        let owner = try s.addFolder(title: "主文件夹"), child = try s.addFolder(title: "化学", parentID: owner)
        let page = try s.addPage(title: "反应", paper: "A4", in: child)
        s.mutate { $0.strokes.append(Settings().stroke([InkSample(x: 10, y: 10), InkSample(x: 40, y: 40)])) }
        try s.rename(.folder(child), to: "无机化学")
        try s.rename(.page(page), to: "速率")
        let url = try s.store.pageURL(notebook: owner, page: page)
        XCTAssertTrue(url.path.hasSuffix("主文件夹/无机化学/速率.mojian"), url.path)
        XCTAssertEqual(s.document?.strokes.count, 1)
        try s.delete(.folder(owner))
        XCTAssertFalse(FileManager.default.fileExists(atPath: url.path))
        XCTAssertNil(s.page); XCTAssertNil(s.selectedFolder); XCTAssertFalse(s.canUndo)
        let reopened = try DesktopSession(store: CanonicalStore(root: s.store.root), preferences: prefs)
        XCTAssertTrue(reopened.notebooks.isEmpty); XCTAssertNil(reopened.page)
    }

    @MainActor func testWritableAndProtectedFolderRowsKeepCanvasAndFollowStableID() async throws {
        _ = NSApplication.shared
        let writer = try seededSession()
        let first = try XCTUnwrap(writer.selectedFolder?.id), firstPage = try XCTUnwrap(writer.page?.id)
        let second = try writer.addFolder(title: "另一组")
        let child = try writer.addFolder(title: "子文件夹", parentID: second)
        let secondPage = try writer.addPage(title: "第二页", paper: "A4", in: child)
        try writer.addPage(title: "顶层页", paper: "A4", in: second)
        try writer.openPage(firstPage)

        let win = MacWindow(session: writer, persistWindowFrame: false)
        let view = Viewport(scale: 2, x: 22, y: -11)
        win.canvas.viewport = view; win.canvas.selected = ["active-selection"]
        writer.mutate { $0.texts.append(.object(["id": .string("active"), "text": .string("未保存编辑")])) }
        let firstDoc = writer.document
        XCTAssertFalse(win.keyed["addSection"]?.isHidden == true)
        XCTAssertTrue(try row("另一组", in: win.sectionList).accessibilityPerformPress())
        XCTAssertEqual(writer.selectedFolder?.id, second)
        XCTAssertTrue(try row("另一组", in: win.sectionList).model.hasChildren)
        try row("另一组", in: win.sectionList).onClick?(true, false)
        XCTAssertEqual(writer.selectedFolder?.id, second); XCTAssertTrue(writer.isCollapsed(second))
        XCTAssertEqual(writer.page?.id, firstPage); XCTAssertEqual(writer.document, firstDoc); XCTAssertTrue(writer.dirty)
        XCTAssertEqual(win.canvas.viewport, view); XCTAssertEqual(win.canvas.selected, ["active-selection"])
        try row("另一组", in: win.sectionList).onClick?(true, false)
        XCTAssertEqual(try row("顶层页", in: win.sectionList).model.title, "顶层页")
        XCTAssertTrue(try row("子文件夹", in: win.sectionList).accessibilityPerformPress())
        XCTAssertTrue(try row("第二页", in: win.sectionList).accessibilityPerformPress())
        XCTAssertEqual(writer.page?.id, secondPage); XCTAssertEqual(writer.selectedFolder?.id, child)

        let reader = try DesktopSession(store: CanonicalStore(root: writer.store.root), preferences: prefs)
        let protectedWindow = MacWindow(session: reader, persistWindowFrame: false)
        let root = writer.store.root, files = librarySnapshot(root)
        XCTAssertTrue(protectedWindow.keyed["addSection"]?.isHidden == true)
        XCTAssertEqual(try row("子文件夹", in: protectedWindow.sectionList).onMenu?()?.items.map(\.title), ["导出文件夹 (.mjn)…"])
        XCTAssertThrowsError(try reader.rename(.folder(child), to: "无权写入"))
        XCTAssertEqual(files, librarySnapshot(root))
        protectedWindow.canvas.viewport = view
        try protectedWindow.applySync {
            try writer.transfer(.folder(child), operation: .move, to: first)
            try writer.rename(.folder(child), to: "移动改名后")
        }
        XCTAssertEqual(reader.selectedFolder?.owner.id, first); XCTAssertEqual(reader.selectedFolder?.id, child)
        XCTAssertTrue(try row("移动改名后", in: protectedWindow.sectionList).model.selected)
        XCTAssertEqual(reader.page?.id, secondPage); XCTAssertEqual(reader.document?.notebookID, first)
        XCTAssertEqual(protectedWindow.canvas.viewport, view)
        let reopened = try DesktopSession(store: CanonicalStore(root: root), preferences: prefs)
        XCTAssertEqual(reopened.selectedFolder?.id, child); XCTAssertEqual(reopened.page?.id, secondPage)
    }

    @MainActor func testNativeFolderAndPageTransfersKeepAttachmentsAndViewport() async throws {
        _ = NSApplication.shared
        let s = try seededSession(), win = MacWindow(session: s, persistWindowFrame: false)
        let source = try XCTUnwrap(s.selectedFolder?.id), sourcePage = try XCTUnwrap(s.page?.id)
        let child = try s.addFolder(title: "子文件夹", parentID: source)
        let destination = try s.addFolder(title: "另一组")
        s.selectFolder(source)
        XCTAssertFalse(s.canTransfer(.folder(source), operation: .copy, to: child))
        XCTAssertFalse(s.canTransfer(.folder(child), operation: .move, to: source))
        XCTAssertFalse(s.canTransfer(.page(sourcePage), operation: .move, to: source))
        XCTAssertFalse(s.canTransfer(.page(sourcePage), operation: .copy, to: nil))
        let bytes = Data([2, 3, 5, 7])
        s.mutate(assets: ["fixture.bin": bytes]) { $0.objects.append(.object(["id": .string("asset"), "assetName": .string("fixture.bin")])) }
        let view = Viewport(scale: 2, x: 22, y: -11); win.canvas.viewport = view
        win.run { try s.transfer(.page(sourcePage), operation: .copy, to: destination) }
        let copied = try XCTUnwrap(DesktopSession.folderLocation(destination, in: s.notebooks)?.directPages?.pages.first)
        XCTAssertNotEqual(copied.id, sourcePage)
        XCTAssertEqual(try Data(contentsOf: s.store.assetDirectory(page: copied.id).appendingPathComponent("fixture.bin")), bytes)
        win.run { try s.transfer(.folder(source), operation: .move, to: destination) }
        XCTAssertEqual(s.page?.id, sourcePage); XCTAssertEqual(s.document?.notebookID, destination)
        XCTAssertEqual(win.canvas.viewport, view); XCTAssertTrue(s.canUndo)
        win.run { try s.transfer(.folder(source), operation: .merge, to: destination) }
        XCTAssertEqual(s.selectedFolder?.id, destination); XCTAssertEqual(s.page?.id, sourcePage)
        XCTAssertNil(DesktopSession.folderLocation(source, in: s.notebooks))
        XCTAssertNotNil(DesktopSession.folderLocation(child, in: s.notebooks))
        XCTAssertEqual(win.canvas.viewport, view)
    }

    @MainActor func testApplyDefersNewEditorChangesAndInvalidatesInactiveUndoAfterRemoteContent() async throws {
        _ = NSApplication.shared
        let s = try seededSession(), win = MacWindow(session: s, persistWindowFrame: false)
        let first = try XCTUnwrap(s.page?.id), owner = try XCTUnwrap(s.notebook?.id)
        s.mutate { $0.texts.append(.object(["id": .string("first"), "text": .string("笔记")])) }
        var published = false
        XCTAssertThrowsError(try win.applySync { published = true }) { XCTAssertTrue($0 is SyncEditorBusy) }
        XCTAssertFalse(published); XCTAssertTrue(s.dirty); XCTAssertFalse(s.needsSyncRecovery)
        let second = try s.addPage(title: "其他页面", paper: "A4")
        XCTAssertEqual(s.page?.id, second)
        let url = try s.store.pageURL(notebook: owner, page: first)
        let prior = try s.store.loadPage(notebook: owner, page: first)
        try win.applySync {
            var remote = prior; remote.texts.append(.object(["id": .string("remote"), "text": .string("远程修改")]))
            let original = try Data(contentsOf: url), prefix = try XCTUnwrap(PageFileFormat.headPrefix(original))
            try PageFileFormat.recompose(prefix: prefix, content: remote.json.data()).write(to: url, options: .atomic)
        }
        try s.openPage(first)
        XCTAssertEqual(s.document?.texts.count, 2); XCTAssertFalse(s.canUndo)
    }

    @MainActor func testFailedActivationKeepsOwnedLibraryWritable() async throws {
        _ = NSApplication.shared
        var writer: DesktopSession? = try seededSession()
        let root = try XCTUnwrap(writer?.store.root), pageID = try XCTUnwrap(writer?.page?.id)
        let configuration = MacSyncConfiguration(endpoint: "http://127.0.0.1/mojian-sync/v1", token: "isolated",
                                                  enabled: false, workspaceId: "isolated-workspace")
        let transport = UITransport(root: temp, manifest: nil)
        let engine = try MacSync(root: root, configuration: configuration, factory: { _, _ in transport })
        var window: MacWindow? = MacWindow(session: try XCTUnwrap(writer), persistWindowFrame: false)
        let controller = MacSyncController(window: try XCTUnwrap(window), engine: engine, configuration: configuration) { _ in
            XCTFail("Failed activation must not persist a write authorization")
        }
        controller.activate()
        for _ in 0..<100 where !controller.canActivate { try await Task.sleep(nanoseconds: 10_000_000) }
        XCTAssertTrue(controller.canActivate)
        XCTAssertTrue(writer?.canEdit == true); XCTAssertEqual(writer?.page?.id, pageID)
        XCTAssertTrue(CanonicalStore.canOpenLocalWritable(root))
        let requests = await transport.requests
        XCTAssertEqual(requests, 1)
        controller.close()
        try writer?.replaceStore(CanonicalStore(root: root))
        window?.canvas.rebind()
        window = nil; writer = nil
        XCTAssertNoThrow(try CanonicalStore(root: root, writable: true))
    }

    @MainActor func testConfirmedActivationEnablesTheExistingAppKitWindow() async throws {
        _ = NSApplication.shared
        let session = try seededSession()
        let root = session.store.root, owner = try XCTUnwrap(session.notebook?.id), page = try XCTUnwrap(session.page?.id)
        let file = try session.store.pageURL(notebook: owner, page: page)
        let name = file.deletingLastPathComponent().lastPathComponent
        let pagePath = name + "/" + file.lastPathComponent, folderPath = name + "/" + FolderNames.descriptor
        let manifest = MacSyncManifest(workspaceId: "isolated-workspace", revision: 1, files: [
            name: .init(hash: nil, version: 1, directory: true),
            pagePath: .init(hash: try MacSyncFiles.digest(Data(contentsOf: file)), version: 1),
            folderPath: .init(hash: try MacSyncFiles.digest(Data(contentsOf: root.appendingPathComponent(folderPath))), version: 1)
        ])
        let config = MacSyncConfiguration(endpoint: "http://127.0.0.1/mojian-sync/v1", token: "isolated",
                                           enabled: false, workspaceId: manifest.workspaceId)
        let transport = UITransport(root: temp, manifest: manifest)
        let engine = try MacSync(root: root, configuration: config, factory: { _, _ in transport })
        let window = MacWindow(session: session, persistWindowFrame: false)
        let viewport = Viewport(scale: 1.8, x: 30, y: -12); window.canvas.viewport = viewport
        var saved: MacSyncMode?
        let controller = MacSyncController(window: window, engine: engine, configuration: config) { saved = $0.mode }
        defer { controller.close() }
        controller.activate()
        for _ in 0..<100 where !controller.canRequest { try await Task.sleep(nanoseconds: 10_000_000) }
        XCTAssertEqual(saved, .twoWay); XCTAssertTrue(controller.isActivated)
        XCTAssertTrue(session.canEdit); XCTAssertEqual(session.page?.id, page); XCTAssertEqual(window.canvas.viewport, viewport)
        // An open but hidden window must poll just like the foreground window.
        XCTAssertFalse(window.window?.isVisible == true)
        controller.request()
        controller.request()
        for _ in 0..<100 where !controller.canRequest { try await Task.sleep(nanoseconds: 10_000_000) }
        let count = await transport.requests
        XCTAssertEqual(count, 2)
        XCTAssertEqual(session.syncRevision, 1)
        controller.togglePause()
        controller.request()
        try await Task.sleep(nanoseconds: 30_000_000)
        let pausedCount = await transport.requests
        XCTAssertEqual(pausedCount, count)
        session.mutate { $0.texts.append(.object(["id": .string("after"), "text": .string("启用后编辑")])) }
        try session.flush()
        XCTAssertEqual(try session.store.loadPage(notebook: owner, page: page).texts.first?["text"].string, "启用后编辑")
    }

    @MainActor func testDownloadRejectsPublicationWhileCurrentPageBecomesDirty() async throws {
        _ = NSApplication.shared
        var local: DesktopSession? = try seededSession()
        let root = try XCTUnwrap(local?.store.root), id = try XCTUnwrap(local?.page?.id)
        let owner = try XCTUnwrap(local?.notebook?.id)
        let pageURL = try XCTUnwrap(local?.store.pageURL(notebook: owner, page: id))
        let descriptorURL = pageURL.deletingLastPathComponent().appendingPathComponent(FolderNames.descriptor)
        let original = try Data(contentsOf: pageURL), folderData = try Data(contentsOf: descriptorURL)
        let directory = pageURL.deletingLastPathComponent().lastPathComponent
        let pagePath = directory + "/" + pageURL.lastPathComponent
        let descriptorPath = directory + "/" + FolderNames.descriptor
        let originals: [String: MacSyncEntry] = [
            directory: .init(hash: nil, version: 1, directory: true),
            pagePath: .init(hash: MacSyncFiles.digest(original), version: 1),
            descriptorPath: .init(hash: MacSyncFiles.digest(folderData), version: 1)
        ]
        let workspace = "isolated-workspace"
        let baseline = MacSyncManifest(workspaceId: workspace, revision: 1, files: originals)
        let transport = UITransport(root: temp, manifest: baseline)
        let config = MacSyncConfiguration(endpoint: "http://127.0.0.1/mojian-sync/v1", token: "isolated",
                                           enabled: true, workspaceId: workspace)
        let engine = try MacSync(root: root, configuration: config, factory: { _, _ in transport })
        try await engine.activate()
        let authorization = await engine.authorization
        local = nil
        let store = try CanonicalStore(root: root, writable: true, synchronization: try XCTUnwrap(authorization))
        let session = try DesktopSession(store: store, preferences: prefs)
        let window = MacWindow(session: session, persistWindowFrame: false)
        let edited = try XCTUnwrap(session.document)
        var remote = edited
        remote.texts.append(.object(["id": .string("remote"), "text": .string("服务器修改")]))
        let bytes = try PageFileFormat.recompose(prefix: XCTUnwrap(PageFileFormat.headPrefix(original)), content: remote.json.data())
        let hash = MacSyncFiles.digest(bytes)
        var manifest = baseline
        manifest.revision = 2; manifest.files[pagePath] = .init(hash: hash, version: 2)
        await transport.serve(manifest: manifest, content: bytes, hash: hash)
        let sync = Task {
            try await engine.synchronize(apply: { action in try await window.applySync(action) })
        }
        for _ in 0..<100 {
            if await transport.downloading { break }
            try await Task.sleep(nanoseconds: 5_000_000)
        }
        let downloading = await transport.downloading
        XCTAssertTrue(downloading)
        session.mutate { $0.texts.append(.object(["id": .string("local"), "text": .string("下载期间输入")])) }
        await transport.finishDownload()
        do { _ = try await sync.value; XCTFail("Apply proceeded with a newly dirty editor") }
        catch { XCTAssertTrue(error is SyncEditorBusy, error.localizedDescription) }
        XCTAssertFalse(MacSync.incomingExists(root: root)); XCTAssertFalse(session.needsSyncRecovery)
        XCTAssertEqual(try Data(contentsOf: pageURL), original)
        XCTAssertEqual(session.document?.texts.first?["text"].string, "下载期间输入")
        try session.flush()
        XCTAssertEqual(try store.loadPage(notebook: owner, page: id).texts.first?["text"].string, "下载期间输入")
    }

    @MainActor func testExportUsesSelectedSubtreeAndKeepsCanvas() async throws {
        let writer = try seededSession(), root = writer.store.root
        let original = try XCTUnwrap(writer.page?.id), owner = try XCTUnwrap(writer.selectedFolder?.id)
        let selection = try writer.addFolder(title: "选中分支", parentID: owner)
        let direct = try writer.addPage(title: "直属页", paper: "A4", in: selection)
        let child = try writer.addFolder(title: "后代文件夹", parentID: selection)
        try writer.addPage(title: "后代页", paper: "A4", in: child)
        try writer.openPage(original); XCTAssertTrue(writer.selectFolder(selection))
        try writer.store.writeAsset(Data("fixture".utf8), notebook: owner, page: direct, name: "fixture.txt")
        let reader = try DesktopSession(store: CanonicalStore(root: root), preferences: prefs)
        let before = librarySnapshot(root)
        let archive = temp.appendingPathComponent("subtree.mjn")
        try reader.exportFolder(try XCTUnwrap(reader.selectedFolder?.id), to: archive)
        let importedStore = try WorkspaceStore(root: temp.appendingPathComponent("imported"))
        let imported = try NotebookArchive.importNotebook(from: archive, store: importedStore)
        XCTAssertEqual(imported.title, "选中分支")
        XCTAssertEqual(imported.pages.map(\.title), ["直属页", "后代页"])
        XCTAssertEqual(imported.sections.first?.children.map(\.title), ["后代文件夹"])
        let assets = try importedStore.assets(notebook: imported.id, page: XCTUnwrap(imported.pages.first?.id))
        XCTAssertEqual(try Data(contentsOf: assets.appendingPathComponent("fixture.txt")), Data("fixture".utf8))
        XCTAssertEqual(reader.page?.id, original)
        XCTAssertEqual(librarySnapshot(root), before)
    }

    @MainActor func testSubtreeExportRetainsSharedPDFWhenOwnerIsElsewhere() async throws {
        let writer = try seededSession(), top = try XCTUnwrap(writer.selectedFolder?.id)
        let owner = try XCTUnwrap(writer.page?.id), child = try writer.addFolder(title: "选中的文件夹", parentID: top)
        let id = try writer.addPage(title: "共享 PDF", paper: "A4", in: child)
        let pdf = Data("shared test asset".utf8), file = "source.pdf"
        try writer.store.writeAsset(pdf, notebook: top, page: owner, name: file)
        try writer.editTree { tree in
            let (_, _, page) = try tree.page(id)
            page.json["pdfPage"] = .object(["sourceOwnerPageId": .string(owner), "sourceAssetName": .string(file)])
        }
        writer.mutate { $0.objects.append(.object(["id": .string("pdf"), "sourceAssetName": .string(file)])) }
        let archive = temp.appendingPathComponent("selected-folder.mjn")
        try writer.exportFolder(child, to: archive)
        let importedStore = try WorkspaceStore(root: temp.appendingPathComponent("import-pdf"))
        let imported = try NotebookArchive.importNotebook(from: archive, store: importedStore)
        let copy = try XCTUnwrap(imported.pages.first)
        XCTAssertEqual(copy.json["pdfPage"]["sourceOwnerPageId"].string, copy.id)
        let destination = try importedStore.assets(notebook: imported.id, page: copy.id)
        XCTAssertEqual(try Data(contentsOf: destination.appendingPathComponent(file)), pdf)
        XCTAssertEqual(writer.page?.id, id)
    }

    @MainActor func testPresetsAreAddOnlyAndDeviceLocal() async throws {
        let s = try seededSession(), count = s.presets.count
        s.addPreset(.pen)
        XCTAssertEqual(s.presets.count, count + 1); XCTAssertEqual(s.active.tool, .pen); XCTAssertTrue(s.mouseWriting)
        var p = s.active; p.color = 2; p.widthMM = 1.2; s.update(p)
        XCTAssertEqual(s.settings.color, 2); XCTAssertEqual(s.settings.widthMM, 1.2)
        let highlighter = s.presets.first { $0.tool == .highlighter }!
        s.apply(highlighter); XCTAssertEqual(s.settings.tool, .highlighter); XCTAssertEqual(s.settings.highlighterWidthMM, highlighter.widthMM)
        let restored = try DesktopSession(store: CanonicalStore(root: s.store.root), preferences: prefs)
        XCTAssertEqual(restored.presets, s.presets); XCTAssertEqual(restored.active.id, highlighter.id)
        // Pens added later stay inside the pen group, before shape and hand.
        XCTAssertEqual(s.presets.lastIndex { $0.tool == .pen }! + 1, s.presets.firstIndex { $0.tool == .shape }!)
    }
    @MainActor func testExpansionAndAppearanceEdits() async throws {
        let s = try seededSession(), n = s.notebook!
        let before = librarySnapshot(s.store.root)
        s.toggleCollapsed(n.sections[0].id)
        XCTAssertEqual(before, librarySnapshot(s.store.root))
        XCTAssertTrue(try DesktopSession(store: CanonicalStore(root: s.store.root), preferences: prefs).isCollapsed(n.sections[0].id))
        try s.setPaper("A4"); try s.setTitleVisible(false); try s.setBackground("DOTS_WIDE")
        let page = AppearanceBridge.display(try CanonicalStore(root: s.store.root).loadLibrary()[0].pages[0])
        XCTAssertEqual(page.paper, "A4"); XCTAssertEqual(page.view["pageTitleVisible"], .bool(false)); XCTAssertEqual(page.view["backgroundFormat"], .string("DOTS_WIDE"))
    }
    @MainActor func testTextFormattingAndClearPageKeepBackgrounds() async throws {
        let s = try seededSession()
        s.mutate { d in
            d.texts.append(.object(["id": .string("t1"), "text": .string("a"), "x": .number(0), "y": .number(0), "width": .number(100), "height": .number(40), "fontSize": .number(16)]))
            d.objects.append(.object(["id": .string("pdf-bg"), "kind": .number(2), "isPageBackground": .bool(true), "x": .number(0), "y": .number(0), "width": .number(10), "height": .number(10)]))
        }
        s.formatTexts(["t1"]) { $0["bold"] = .bool(true); $0["alignment"] = .string("Center") }
        XCTAssertEqual(s.document?.texts[0]["bold"], .bool(true)); XCTAssertEqual(s.document?.texts[0]["alignment"], .string("Center"))
        s.clearPage()
        XCTAssertTrue(s.document?.texts.isEmpty ?? false); XCTAssertEqual(s.document?.objects.count, 1)
        s.undo(); XCTAssertEqual(s.document?.texts.count, 1)
    }
    @MainActor func testGeneratedFluentIconsMatchAndroidSources() async throws {
        let names = ["pen", "highlight", "eraser", "lasso", "notebook", "chevron_right", "caret_down", "rule_lines", "arrow_redo"]
        for name in names { XCTAssertFalse(FluentIcon.catalog[name]["paths"].array.isEmpty, name) }
        // The redo vector is the mirrored undo group; its first point must be on the right side.
        XCTAssertTrue(FluentIcon.catalog["arrow_redo"]["paths"].array[0]["d"].string.hasPrefix("M 19.25 2"))
        XCTAssertFalse(FluentIcon.catalog["rule_lines"]["paths"].array.allSatisfy { $0["color"].string.isEmpty })
        let box = FluentIcon.path("M 2 3 L 10 3 C 12 3 12 9 10 9 Z").boundingBoxOfPath
        XCTAssertEqual(box.minX, 2, accuracy: 0.01); XCTAssertEqual(box.minY, 3, accuracy: 0.01)
    }
    @MainActor func testScrollWheelAndPenPanKeepIndependentDirections() async throws {
        var viewport = Viewport(scale: 1, x: 100, y: 200)
        // With Natural Scrolling off on macOS, wheel down and two-finger down produce negative scrollingDeltaY:
        // viewport.y decreases so the document moves upward and lower content comes into view.
        NoteCanvas.applyScroll(to: &viewport, deltaX: 0, deltaY: -3, hasPreciseDeltas: false, commandPressed: false, shiftPressed: false, anchor: .zero)
        XCTAssertEqual(viewport.y, 164, accuracy: 0.001)
        NoteCanvas.applyScroll(to: &viewport, deltaX: -15, deltaY: -20, hasPreciseDeltas: true, commandPressed: false, shiftPressed: false, anchor: .zero)
        XCTAssertEqual(viewport.x, 85, accuracy: 0.001)
        XCTAssertEqual(viewport.y, 144, accuracy: 0.001)
        // Shift + vertical wheel down scrolls right (viewport.x decreases).
        NoteCanvas.applyScroll(to: &viewport, deltaX: 0, deltaY: -2, hasPreciseDeltas: false, commandPressed: false, shiftPressed: true, anchor: .zero)
        XCTAssertEqual(viewport.x, 61, accuracy: 0.001)
        XCTAssertEqual(viewport.y, 144, accuracy: 0.001)
        // Command + wheel up zooms in around the anchor; wheel down zooms out.
        let anchor = CGPoint(x: 240, y: 180)
        let beforeDoc = viewport.document(anchor)
        NoteCanvas.applyScroll(to: &viewport, deltaX: 0, deltaY: 2, hasPreciseDeltas: false, commandPressed: true, shiftPressed: false, anchor: anchor)
        XCTAssertGreaterThan(viewport.scale, 1.0)
        XCTAssertEqual(viewport.document(anchor).x, beforeDoc.x, accuracy: 0.01)
        XCTAssertEqual(viewport.document(anchor).y, beforeDoc.y, accuracy: 0.01)
        let zoomedIn = viewport.scale
        NoteCanvas.applyScroll(to: &viewport, deltaX: 0, deltaY: -2, hasPreciseDeltas: false, commandPressed: true, shiftPressed: false, anchor: anchor)
        XCTAssertLessThan(viewport.scale, zoomedIn)
    }

    @MainActor func testTitleHitBoundsStayTightAroundRenderedText() async throws {
        _ = NSApplication.shared
        let s = try seededSession()
        let win = MacWindow(session: s, persistWindowFrame: false)
        let page = try XCTUnwrap(s.displayPage)
        let bounds = win.canvas.renderer.titleDocumentBounds(for: page)
        XCTAssertEqual(bounds.minX, 24, accuracy: 0.1)
        XCTAssertEqual(bounds.minY, 20, accuracy: 0.1)
        XCTAssertLessThan(bounds.width, 160) // Tight around "反应", never full page width
        XCTAssertLessThan(bounds.height, 44)
        win.canvas.beginInlineTitleEdit()
        XCTAssertTrue(win.canvas.isEditingTitle)
        XCTAssertTrue(win.canvas.hasActiveEdit)
        win.canvas.cancelOperation(nil)
        XCTAssertFalse(win.canvas.isEditingTitle)
    }
}

private actor UITransport: MacSyncTransport {
    let root: URL
    private var value: MacSyncManifest?
    private var content = Data()
    private var hash: String?
    private var authorizedDownload = false
    private(set) var requests = 0
    private(set) var downloading = false

    init(root: URL, manifest: MacSyncManifest?) { self.root = root; value = manifest }
    func manifest() async throws -> MacSyncManifest {
        requests += 1
        guard let value else { throw URLError(.cannotConnectToHost) }
        return value
    }
    func serve(manifest: MacSyncManifest, content: Data, hash: String) {
        value = manifest; self.content = content; self.hash = hash
    }
    func finishDownload() { authorizedDownload = true }
    func download(_ hash: String) async throws -> URL {
        guard hash == self.hash else { throw URLError(.resourceUnavailable) }
        downloading = true
        for _ in 0..<200 where !authorizedDownload { try await Task.sleep(nanoseconds: 5_000_000) }
        guard authorizedDownload else { throw URLError(.timedOut) }
        let url = root.appendingPathComponent("download-\(UUID().uuidString)")
        try content.write(to: url)
        return url
    }
    func upload(_ hash: String, file: URL) async throws { throw URLError(.unsupportedURL) }
    func commit(_ operation: MacSyncOperation) async throws -> MacSyncReceipt { throw URLError(.unsupportedURL) }
}
