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
    @MainActor func reloaded(_ s: DesktopSession) throws -> [Notebook] { try CanonicalStore(root: s.store.root).loadLibrary() }

    @MainActor func testRenameAndDeleteCommitIndexBeforeMovingFiles() async throws {
        let s = try session(), n = s.notebook!
        try s.addSection(title: "化学", in: n, parent: nil); let chemistry = s.section!
        try s.addPage(title: "反应", paper: "A4", in: chemistry); let page = s.page!
        s.mutate { $0.strokes.append(Settings().stroke([InkSample(x: 10, y: 10), InkSample(x: 40, y: 40)])) }
        try s.flush()
        try s.rename(n, "主笔记本"); try s.rename(chemistry, "无机化学"); try s.rename(page, "速率")
        var books = try reloaded(s)
        XCTAssertEqual(books[0].title, "主笔记本"); XCTAssertEqual(books[0].sections.last?.title, "无机化学"); XCTAssertEqual(books[0].sections.last?.pages[0].title, "速率")
        let file = try s.store.pageURL(notebook: n.id, page: page.id)
        XCTAssertTrue(FileManager.default.fileExists(atPath: file.path))
        XCTAssertTrue(file.path.hasSuffix("主笔记本/无机化学/速率.mojian"), file.path)
        try s.delete(page, from: chemistry, in: n)
        books = try reloaded(s)
        XCTAssertTrue(books[0].sections.last?.pages.isEmpty ?? false); XCTAssertFalse(FileManager.default.fileExists(atPath: file.path))
        XCTAssertNotEqual(s.page?.id, page.id); XCTAssertFalse(s.canUndo)
        try s.delete(chemistry, in: n)
        XCTAssertEqual(try reloaded(s)[0].sections.count, 1)
    }
    @MainActor func testDeletingLastNotebookLeavesFreshEmptyNotebook() async throws {
        let s = try session(), n = s.notebook!
        let folder = s.store.folder.url(s.store.folder.index.folders[n.id]!)
        try s.delete(n)
        let books = try reloaded(s)
        XCTAssertEqual(books.count, 1); XCTAssertNotEqual(books[0].id, n.id); XCTAssertTrue(books[0].pages.isEmpty)
        // The replacement may reuse the default title; the folder must no longer be the deleted notebook.
        let descriptor = try? JSON.read(Data(contentsOf: folder.appendingPathComponent(FolderNames.descriptor)))
        XCTAssertNotEqual(descriptor?["id"].string, n.id)
        XCTAssertTrue(s.notebook === s.notebooks[0])
    }
    @MainActor func testReadOnlyLibraryRefusesHierarchyEdits() async throws {
        let writable = try session(), root = writable.store.root
        let index = librarySnapshot(root)
        let reader = try DesktopSession(store: CanonicalStore(root: root), preferences: prefs), n = reader.notebook!
        XCTAssertThrowsError(try reader.rename(n, "x")); XCTAssertThrowsError(try reader.delete(n))
        XCTAssertEqual(index, librarySnapshot(root))
    }
    @MainActor func testReadOnlyFolderRowsKeepCanvasAndSurviveCrossRootReload() async throws {
        _ = NSApplication.shared
        let writer = try session(), first = try XCTUnwrap(writer.notebook)
        let firstFolder = try XCTUnwrap(writer.section), firstPage = try XCTUnwrap(writer.page)
        try writer.rename(first, "合成笔记")
        try writer.rename(firstPage, "正在查看的页面")
        writer.mutate { doc in
            doc.texts.append(.object(["id": .string("fixture-copy"), "text": .string("正在查看的页面"),
                                      "x": .number(55), "y": .number(140), "width": .number(240),
                                      "height": .number(30), "fontSize": .number(17), "bold": .bool(true)]))
        }
        try writer.addNotebook(title: "另一组")
        let second = try XCTUnwrap(writer.notebook), child = try XCTUnwrap(writer.section)
        try writer.rename(child, "子文件夹")
        try writer.addPage(title: "第二页", paper: "A4", in: child)
        let secondPage = try XCTUnwrap(writer.page)
        let direct = Section(id: second.id, title: second.title)
        second.sections.insert(direct, at: 0)
        try writer.addPage(title: "顶层页", paper: "A4", in: direct)
        try writer.addSection(title: "空文件夹", in: second, parent: nil)
        try writer.select(first, firstFolder, firstPage)

        let reader = try DesktopSession(store: CanonicalStore(root: writer.store.root), preferences: prefs)
        let window = MacWindow(session: reader)
        func row(_ title: String, in list: PaneList) throws -> PaneRowView {
            for index in 0..<list.table.numberOfRows {
                let row = try XCTUnwrap(list.tableView(list.table, viewFor: nil, row: index) as? PaneRowView)
                if row.model.title == title { return row }
            }
            throw MojianError.invalid("Fixture row missing: \(title)")
        }
        let viewport = Viewport(scale: 2, x: 22, y: -11)
        window.canvas.viewport = viewport
        window.canvas.selected = ["active-selection"]
        let document = reader.document
        let files = librarySnapshot(writer.store.root)
        XCTAssertTrue(window.keyed["addSection"]?.isHidden == true)
        XCTAssertTrue(window.keyed["addPage"]?.isHidden == true)

        let top = try row("另一组", in: window.sectionList)
        XCTAssertTrue(top.accessibilityPerformPress())
        XCTAssertEqual(reader.browsedFolder?.owner.id, second.id)
        XCTAssertNil(reader.browsedFolder?.folder)
        XCTAssertEqual(try row("另一组", in: window.sectionList).onMenu?()?.items.map(\.title), ["导出文件夹 (.mjn)…"])
        XCTAssertEqual(window.pageList.table.numberOfRows, 1)
        XCTAssertEqual(try row("顶层页", in: window.pageList).model.title, "顶层页")
        if let output = ProcessInfo.processInfo.environment["MOJIAN_MAC_FOLDER_SCREENSHOT"] {
            let url = URL(fileURLWithPath: output).resolvingSymlinksInPath()
            let fixtures = URL(fileURLWithPath: "/tmp/.agents").resolvingSymlinksInPath()
            guard url.path.hasPrefix(fixtures.path + "/") else { throw MojianError.invalid("截图必须位于测试目录") }
            let content = try XCTUnwrap(window.window?.contentView)
            content.layoutSubtreeIfNeeded()
            let bitmap = try XCTUnwrap(NSBitmapImageRep(bitmapDataPlanes: nil, pixelsWide: 1280, pixelsHigh: 800,
                                                        bitsPerSample: 8, samplesPerPixel: 4, hasAlpha: true, isPlanar: false,
                                                        colorSpaceName: .deviceRGB, bytesPerRow: 0, bitsPerPixel: 0))
            let graphics = try XCTUnwrap(NSGraphicsContext(bitmapImageRep: bitmap))
            NSGraphicsContext.saveGraphicsState()
            NSGraphicsContext.current = NSGraphicsContext(cgContext: graphics.cgContext, flipped: true)
            defer { NSGraphicsContext.restoreGraphicsState() }
            Palette.workspace.setFill()
            NSBezierPath(rect: NSRect(x: 0, y: 0, width: 1280, height: 800)).fill()
            for (view, background, x) in [(window.sectionList.table, Palette.sectionPane, 32.0),
                                          (window.pageList.table, Palette.pagePane, 228.0)] {
                background.setFill()
                NSBezierPath(rect: NSRect(x: x, y: 0, width: 196, height: 800)).fill()
                var y = 800.0
                for i in 0..<view.numberOfRows {
                    let list = view === window.sectionList.table ? window.sectionList : window.pageList
                    let row = try XCTUnwrap(list.tableView(view, viewFor: nil, row: i) as? PaneRowView)
                    let height = list.height(i)
                    y -= height
                    row.frame = NSRect(x: x, y: y, width: 196, height: height)
                    graphics.cgContext.saveGState()
                    graphics.cgContext.translateBy(x: x, y: y + height)
                    graphics.cgContext.scaleBy(x: 1, y: -1)
                    row.draw(row.bounds)
                    graphics.cgContext.restoreGState()
                }
            }
            let canvas = window.canvas
            canvas.setFrameSize(CGSize(width: 856, height: 800))
            graphics.cgContext.translateBy(x: 424, y: 800)
            graphics.cgContext.scaleBy(x: 1, y: -1)
            canvas.draw(canvas.bounds)
            try XCTUnwrap(bitmap.representation(using: .png, properties: [:])).write(to: url)
        }
        try row("另一组", in: window.sectionList).onClick?(true, false)
        XCTAssertTrue(reader.isCollapsed(second.id))
        XCTAssertEqual(reader.browsedFolder?.owner.id, second.id)
        try row("另一组", in: window.sectionList).onClick?(true, false)
        XCTAssertFalse(reader.isCollapsed(second.id))
        XCTAssertTrue(try row("空文件夹", in: window.sectionList).accessibilityPerformPress())
        XCTAssertEqual(window.pageList.table.numberOfRows, 0)
        XCTAssertEqual(reader.page?.id, firstPage.id)
        XCTAssertEqual(reader.document, document)
        XCTAssertEqual(window.canvas.viewport, viewport)
        XCTAssertEqual(window.canvas.selected, ["active-selection"])
        XCTAssertEqual(librarySnapshot(writer.store.root), files)

        XCTAssertTrue(try row("子文件夹", in: window.sectionList).accessibilityPerformPress())
        XCTAssertEqual(reader.page?.id, firstPage.id)
        XCTAssertTrue(try row("第二页", in: window.pageList).accessibilityPerformPress())
        XCTAssertEqual(reader.page?.id, secondPage.id)
        XCTAssertEqual(reader.browsedFolder?.folder?.id, child.id)
        window.canvas.viewport = viewport
        let oldPath = try XCTUnwrap(writer.store.folder.index.folders[child.id])
        let newPath = try XCTUnwrap(writer.store.folder.index.folders[first.id]) + "/移动改名后"
        let root = writer.store.root
        try window.applyReadOnlySync {
            try FileManager.default.moveItem(at: root.appendingPathComponent(oldPath), to: root.appendingPathComponent(newPath))
        }
        XCTAssertEqual(reader.browsedFolder?.owner.id, first.id)
        XCTAssertEqual(reader.browsedFolder?.folder?.id, child.id)
        XCTAssertTrue(try row("移动改名后", in: window.sectionList).model.selected)
        XCTAssertEqual(reader.page?.id, secondPage.id)
        XCTAssertEqual(reader.document?.notebookID, first.id)
        XCTAssertEqual(window.canvas.viewport, viewport)
        let reopened = try DesktopSession(store: CanonicalStore(root: root), preferences: prefs)
        XCTAssertEqual(reopened.browsedFolder?.folder?.id, child.id)
        XCTAssertEqual(reopened.page?.id, secondPage.id)
    }
    @MainActor func testReadOnlyFolderExportUsesExplicitOrBrowsedSubtreeWithoutChangingCanvas() async throws {
        let writer = try session(), root = writer.store.root, owner = try XCTUnwrap(writer.notebook)
        let originalPage = try XCTUnwrap(writer.page), originalFolder = try XCTUnwrap(writer.section)
        try writer.addSection(title: "选中分支", in: owner, parent: nil)
        let selection = try XCTUnwrap(writer.section)
        try writer.addPage(title: "直属页", paper: "A4", in: selection)
        let direct = try XCTUnwrap(writer.page)
        try writer.store.writeAsset(Data("fixture".utf8), notebook: owner.id, page: direct.id, name: "fixture.txt")
        try writer.addSection(title: "后代文件夹", in: owner, parent: selection)
        try writer.addPage(title: "后代页", paper: "A4", in: try XCTUnwrap(writer.section))
        let directAdapter = Section(id: owner.id, title: owner.title)
        owner.sections.insert(directAdapter, at: 0)
        try writer.addPage(title: "顶层直属页", paper: "A4", in: directAdapter)
        try writer.select(owner, originalFolder, originalPage)
        try FileManager.default.removeItem(at: root.appendingPathComponent(".mojian-macos-library"))
        try FileManager.default.createDirectory(at: root.appendingPathComponent(".mojian-sync/macos-readonly"), withIntermediateDirectories: true)

        let reader = try DesktopSession(store: CanonicalStore(root: root), preferences: prefs)
        let before = librarySnapshot(root)
        let context = try XCTUnwrap(reader.folderArchiveTarget(selection.id))
        XCTAssertNotEqual(reader.folderArchiveTarget()?.folder?.id, selection.id)
        let archive = temp.appendingPathComponent("subtree.mjn")
        try reader.exportFolder(context, to: archive)
        let importedStore = try WorkspaceStore(root: temp.appendingPathComponent("imported"))
        let imported = try NotebookArchive.importNotebook(from: archive, store: importedStore)
        XCTAssertEqual(imported.title, "选中分支")
        XCTAssertEqual(imported.pages.map(\.title), ["直属页", "后代页"])
        XCTAssertEqual(imported.sections.first?.children.map(\.title), ["后代文件夹"])
        let assets = try importedStore.assets(notebook: imported.id, page: XCTUnwrap(imported.pages.first?.id))
        XCTAssertEqual(try Data(contentsOf: assets.appendingPathComponent("fixture.txt")), Data("fixture".utf8))
        XCTAssertTrue(reader.browseFolder(selection.id))
        XCTAssertEqual(reader.folderArchiveTarget()?.folder?.id, selection.id)
        let top = try XCTUnwrap(reader.folderArchiveTarget(owner.id))
        let topArchive = temp.appendingPathComponent("top-folder.mjn")
        try reader.exportFolder(top, to: topArchive)
        let importedTop = try NotebookArchive.importNotebook(from: topArchive, store: importedStore)
        XCTAssertEqual(importedTop.sections.first?.id, importedTop.id)
        XCTAssertEqual(importedTop.sections.first?.pages.map(\.title), ["顶层直属页"])
        XCTAssertEqual(reader.page?.id, originalPage.id)
        XCTAssertEqual(librarySnapshot(root), before)
    }
    @MainActor func testPresetsAreAddOnlyAndDeviceLocal() async throws {
        let s = try session(), count = s.presets.count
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
        let s = try session(), n = s.notebook!
        let before = librarySnapshot(s.store.root)
        s.toggleCollapsed(n.sections[0].id)
        XCTAssertEqual(before, librarySnapshot(s.store.root))
        XCTAssertTrue(try DesktopSession(store: CanonicalStore(root: s.store.root), preferences: prefs).isCollapsed(n.sections[0].id))
        try s.setPaper("A4"); try s.setTitleVisible(false); try s.setBackground("DOTS_WIDE")
        let page = AppearanceBridge.display(try reloaded(s)[0].pages[0])
        XCTAssertEqual(page.paper, "A4"); XCTAssertEqual(page.view["pageTitleVisible"], .bool(false)); XCTAssertEqual(page.view["backgroundFormat"], .string("DOTS_WIDE"))
    }
    @MainActor func testTextFormattingAndClearPageKeepBackgrounds() async throws {
        let s = try session()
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
}
