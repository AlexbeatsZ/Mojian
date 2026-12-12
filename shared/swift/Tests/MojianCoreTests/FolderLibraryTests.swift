import XCTest
@testable import MojianCore

final class FolderLibraryTests: XCTestCase {
    private var shared: URL { URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent() }
    private func scratch() throws -> URL {
        let url = URL(fileURLWithPath: "/private/tmp/.agents/mojian-folder-\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: url, withIntermediateDirectories: true)
        addTeardownBlock { try? FileManager.default.removeItem(at: url) }
        return url
    }

    private func seed(_ store: CanonicalStore) throws -> [Notebook] {
        let page = CanonicalStore.newPage(title: "开始书写")
        let top = Notebook(title: "文件夹", sections: [Section(title: "子目录", pages: [page])])
        try store.saveLibrary([top])
        return try store.loadLibrary()
    }

    /// Names and keys must match tools/folder-library, Windows and Android exactly (shared/fixtures/folder-library.json).
    func testNamesAndOrderKeysMatchTheSharedFixture() throws {
        let fixture = try JSON.read(Data(contentsOf: shared.appendingPathComponent("fixtures/folder-library.json")))
        for item in fixture["names"].array { XCTAssertEqual(FolderNames.storable(item["title"].string), item["name"].string, item["title"].string) }
        for item in fixture["generatedPaths"].array {
            let unit = item["text"].string
            let title = String(repeating: unit, count: Int(item["repeat"].number()))
            let suffix = item["suffix"].string
            var occupied = Set<String>()
            for (index, count) in item["expectedStemRepeats"].array.enumerated() {
                let name = FolderNames.unique(FolderNames.storable(title), suffix: suffix, taken: &occupied)
                let expected = String(repeating: unit, count: Int(count.number())) + (index == 0 ? "" : " (\(index + 1))") + suffix
                XCTAssertEqual(name, expected)
                XCTAssertLessThanOrEqual(name.utf16.count, 240)
                XCTAssertLessThanOrEqual((name + ".previous").utf8.count, 255)
                XCTAssertTrue(FolderNames.represents(name, title: title, suffix: suffix))
            }
        }
        var previous: String?
        for key in fixture["sequence"].array.map(\.string) {
            XCTAssertEqual(FractionalIndex.between(previous, nil), key); previous = key
        }
        for item in fixture["between"].array {
            let a = item["a"] == .null ? nil : item["a"].string, b = item["b"] == .null ? nil : item["b"].string
            XCTAssertEqual(FractionalIndex.between(a, b), item["key"].string, "\(a ?? "nil") \(b ?? "nil")")
        }
        var taken = Set<String>()
        XCTAssertEqual(FolderNames.unique("页", suffix: ".mojian", taken: &taken), "页.mojian")
        XCTAssertEqual(FolderNames.unique("页", suffix: ".mojian", taken: &taken), "页 (2).mojian")
        XCTAssertTrue(FolderNames.represents("页 (2).mojian", title: "页", suffix: ".mojian"))
        XCTAssertFalse(FolderNames.represents("页 (1).mojian", title: "页", suffix: ".mojian"))
    }

    func testRenamesMovesNewPagesAndDeletionsBecomeFolderOperations() throws {
        let root = try scratch().appendingPathComponent("library")
        let store = try CanonicalStore(root: root, create: true)
        var discarded = [String]()
        store.discard = { discarded.append($0.lastPathComponent); try FileManager.default.removeItem(at: $0) }
        let books = try seed(store)
        let book = books[0], section = book.sections[0], first = section.pages[0]
        let second = CanonicalStore.newPage(title: "第二页"), third = CanonicalStore.newPage(title: "第二页")
        try store.writePage(PageDocument(notebook: book.id, page: second.id), incrementRevision: false)
        section.pages += [second, third]
        let child = Section(title: "子/分区")
        section.children = [child]
        try store.saveLibrary(books)
        let base = root.appendingPathComponent(book.title).appendingPathComponent(section.title)
        XCTAssertTrue(FileManager.default.fileExists(atPath: base.appendingPathComponent("第二页.mojian").path))
        XCTAssertTrue(FileManager.default.fileExists(atPath: base.appendingPathComponent("第二页 (2).mojian").path))
        XCTAssertTrue(FileManager.default.fileExists(atPath: base.appendingPathComponent("子／分区/.mojian-folder.json").path))
        XCTAssertFalse(FileManager.default.fileExists(atPath: try store.folder.pendingURL(second.id).path))

        // Move a page into the child section and rename the section: content bytes travel with the file.
        var document = try store.loadPage(notebook: book.id, page: first.id)
        document.texts = [.object(["id": .string("t"), "text": .string("kept")])]
        try store.writePage(document)
        section.pages.removeAll { $0.id == first.id }
        child.pages = [first]
        section.title = "改名分区"
        try store.saveLibrary(books)
        let moved = root.appendingPathComponent(book.title).appendingPathComponent("改名分区/子／分区/开始书写.mojian")
        XCTAssertEqual(try store.pageURL(notebook: book.id, page: first.id).path, moved.path)
        XCTAssertEqual(try store.loadPage(notebook: book.id, page: first.id).texts.first?["text"], .string("kept"))

        section.pages.removeAll { $0.id == third.id }
        try store.saveLibrary(books)
        XCTAssertEqual(discarded, ["第二页 (2).mojian"])
        let reread = try CanonicalStore(root: root).loadLibrary()
        XCTAssertEqual(reread[0].sections[0].title, "改名分区")
        XCTAssertEqual(reread[0].sections[0].pages.map(\.id), [second.id])
        XCTAssertEqual(reread[0].sections[0].children[0].pages.map(\.id), [first.id])
    }

    /// A merge moves pages out of a section and removes the section in one save; the pages must survive.
    func testRemovingASectionKeepsPagesMovedOutOfItInTheSameSave() throws {
        let root = try scratch().appendingPathComponent("library")
        let store = try CanonicalStore(root: root, create: true)
        store.discard = { try FileManager.default.removeItem(at: $0) }
        let books = try seed(store)
        let book = books[0], source = book.sections[0], page = source.pages[0]
        let target = Section(title: "目标"); book.sections.append(target)
        try store.saveLibrary(books)
        source.pages.removeAll(); target.pages = [page]; book.sections.removeAll { $0.id == source.id }
        try store.saveLibrary(books)
        XCTAssertEqual(try store.pageURL(notebook: book.id, page: page.id).path, root.appendingPathComponent("\(book.title)/目标/开始书写.mojian").path)
        XCTAssertNoThrow(try store.loadPage(notebook: book.id, page: page.id))
        XCTAssertEqual(try FileManager.default.contentsOfDirectory(atPath: root.appendingPathComponent(book.title).path).filter { !$0.hasPrefix(".") }, ["目标"])
    }

    func testReadOnlyNeverWritesAndAdoptsUnmarkedFoldersWithStableIds() throws {
        let root = try scratch()
        try FileManager.default.copyItem(at: shared.appendingPathComponent("fixtures/workspace-v3"), to: root.appendingPathComponent("lib"))
        let library = root.appendingPathComponent("lib")
        try FileManager.default.createDirectory(at: library.appendingPathComponent("共享样例/文件管理器建的分区"), withIntermediateDirectories: true)
        func snapshot() -> [String] { (FileManager.default.enumerator(atPath: library.path)?.allObjects as? [String] ?? []).sorted() }
        let before = snapshot()
        let first = try CanonicalStore(root: library).loadLibrary()
        let second = try CanonicalStore(root: library).loadLibrary()
        XCTAssertEqual(snapshot(), before)
        let adopted = first[0].sections.first { $0.title == "文件管理器建的分区" }!
        XCTAssertEqual(adopted.id, second[0].sections.first { $0.title == "文件管理器建的分区" }!.id)
        XCTAssertEqual(try CanonicalStore(root: library).loadPage(notebook: "book.dot", page: "page.dot").json["revision"], .number(5))
    }

    func testTopFolderPagesWriteDirectlyAndReadOnlyCanOpenThem() throws {
        let root = try scratch().appendingPathComponent("library")
        let store = try CanonicalStore(root: root, create: true)
        let books = try seed(store), book = books[0]
        let page = CanonicalStore.newPage(title: "直接页面")
        book.sections.insert(Section(id: book.id, title: book.title, pages: [page]), at: 0)
        try store.saveLibrary(books)
        var document = try store.loadPage(notebook: book.id, page: page.id)
        document.texts = [.object(["id": .string("root-text"), "text": .string("direct content")])]
        try store.writePage(document)
        book.title = "改名文件夹"; page.title = "改名页面"
        try store.saveLibrary(books)
        let path = root.appendingPathComponent("改名文件夹/改名页面.mojian")
        XCTAssertEqual(try store.pageURL(notebook: book.id, page: page.id), path)
        XCTAssertFalse(FileManager.default.fileExists(atPath: root.appendingPathComponent("改名文件夹/改名文件夹").path))
        let before = try Data(contentsOf: path)
        let receiver = try CanonicalStore(root: root)
        XCTAssertTrue(receiver.readOnly)
        let loaded = try receiver.loadLibrary()[0]
        XCTAssertEqual(loaded.sections.first(where: { $0.id == loaded.id })?.pages.first?.id, page.id)
        XCTAssertEqual(try receiver.loadPage(notebook: book.id, page: page.id).texts.first?["text"], .string("direct content"))
        XCTAssertEqual(try Data(contentsOf: path), before)
    }
}
