import Foundation
import Darwin

/// The v3 folder library (docs/design/folder-library.md): notebooks and sections are folders, pages `<title>.mojian`,
/// assets `.mojian/assets/<page>`. Existing external folders are opened without creating or rewriting files.
public final class CanonicalStore: @unchecked Sendable {
    private let mutex = NSRecursiveLock()
    public let root: URL
    public let readOnly: Bool
    public let folder: FolderLibrary
    private let mutations: WorkspaceMutations
    private let authorization: MacWorkspaceAuthorization?
    private let owner: String
    private var recovered = [String]()
    public var recoveredFiles: [String] { mutex.lock(); defer { mutex.unlock() }; return recovered + folder.recovered }
    private var lockDescriptor: Int32 = -1
    /// Page id -> stamp of the bytes this store last read or wrote (absent: never read).
    private var observed = [String: Stamp?]()
    private var validated = [String: Stamp]()
    private var cachedContent = [String: JSON]()
    private var librarySource: JSON = .object(["version": .number(2), "notebooks": .array([])])
    private var librarySignature: String?
    private let fm = FileManager.default
    /// Removal of pages, assets and folders the library no longer lists; tests substitute a private folder for the user's Trash.
    public var discard: (URL) throws -> Void {
        get { folder.discard }
        set { folder.discard = newValue }
    }
    private struct Stamp: Equatable {
        var size: UInt64, modified: Date, inode: UInt64
        init(_ url: URL) throws {
            let a = try FileManager.default.attributesOfItem(atPath: url.path)
            size = (a[.size] as? NSNumber)?.uint64Value ?? 0
            modified = a[.modificationDate] as? Date ?? .distantPast
            inode = (a[.systemFileNumber] as? NSNumber)?.uint64Value ?? 0
        }
    }
    private func stamp(_ url: URL) throws -> Stamp? { fm.fileExists(atPath: url.path) ? try Stamp(url) : nil }

    public init(root: URL, create: Bool = false, writable: Bool = false, owner: String = "macos",
                synchronization: MacWorkspaceAuthorization? = nil) throws {
        readOnly = !create && !writable && synchronization == nil
        self.root = readOnly ? ((try? WorkspacePaths.root(root)) ?? root.standardizedFileURL.resolvingSymlinksInPath()) : try WorkspacePaths.root(root)
        self.owner = owner
        authorization = synchronization
        mutations = WorkspaceMutations.forRoot(self.root)
        folder = FolderLibrary(root: self.root, readOnly: readOnly)
        #if os(macOS)
        folder.discard = { try FileManager.default.trashItem(at: $0, resultingItemURL: nil) }
        #endif
        guard owner == "macos" || owner == "archive" else { throw MojianError.invalid("笔记库类型无效") }
        if create {
            guard synchronization == nil else { throw MojianError.invalid("请先创建笔记库，再启用同步") }
            try Self.rejectSyncthing(self.root)
            if fm.fileExists(atPath: self.root.path) {
                guard try fm.contentsOfDirectory(atPath: self.root.path).isEmpty else { throw MojianError.invalid("请选择空文件夹创建笔记库") }
            } else { try fm.createDirectory(at: self.root, withIntermediateDirectories: true) }
        } else {
            guard FolderLibrary.isLibrary(self.root) else { throw MojianError.invalid("所选文件夹不是墨笺笔记库") }
        }
        if !readOnly {
            if !create { try checkOwnership() }
            lockDescriptor = try Self.lock(self.root)
            do {
                if create {
                    try fm.createDirectory(at: checked(FolderNames.hiddenRoot), withIntermediateDirectories: false)
                    try FolderTransaction.write(FolderTransaction.emptyLibraryData, to: checked(FolderTransaction.emptyLibrary))
                    try FolderTransaction.write(Self.ownerMarkerData, to: checked(".mojian-\(owner)-library"))
                } else {
                    try checkOwnership()
                    try mutations.withMutation { try FolderTransaction.recover(self.root) }
                }
            } catch {
                Self.unlock(lockDescriptor); lockDescriptor = -1
                throw error
            }
        }
    }

    deinit { if lockDescriptor >= 0 { Self.unlock(lockDescriptor) } }

    private static let ownerMarkerData = Data("Mojian local library v3\n".utf8)
    public static let syncMetadata = ".mojian-sync/macos-readonly"

    public static func canonicalRoot(_ url: URL) -> URL {
        (try? WorkspacePaths.root(url)) ?? url.standardizedFileURL.resolvingSymlinksInPath()
    }

    private static func rejectSyncthing(_ root: URL) throws {
        var ancestor = root
        while ancestor.path != "/" {
            for marker in [".stfolder", ".stignore"] where try WorkspacePaths.identity(ancestor.appendingPathComponent(marker)) != nil {
                throw MojianError.invalid("此笔记库由 Syncthing 管理")
            }
            ancestor.deleteLastPathComponent()
        }
    }

    /// Validates the dedicated v3 root independently of network credentials or permissions.
    public static func validateSynchronizedRoot(_ root: URL) throws -> URL {
        let root = try WorkspacePaths.root(root)
        try rejectSyncthing(root)
        guard FolderLibrary.isLibrary(root), try WorkspacePaths.identity(root)?.isDirectory == true else {
            throw MojianError.invalid("请选择 v3 墨笺笔记库")
        }
        for marker in [".mojian-native-workspace", ".mojian-archive-library", "library.json"]
        where try WorkspacePaths.identity(root.appendingPathComponent(marker)) != nil {
            throw MojianError.invalid("不能在其他设备的笔记库副本上启用 Mac 同步")
        }
        _ = try WorkspacePaths.checked(FolderNames.hiddenRoot, in: root)
        let state = try WorkspacePaths.checked(".mojian-sync", in: root)
        if let identity = try WorkspacePaths.identity(state) {
            guard identity.isDirectory, try FileManager.default.contentsOfDirectory(atPath: state.path).allSatisfy({ $0 == "macos-readonly" }) else {
                throw MojianError.invalid("不能使用其他设备的同步记录")
            }
            _ = try WorkspacePaths.checked(syncMetadata + "/device.json", in: root)
        }
        return root
    }

    private func checkOwnership() throws {
        if let authorization {
            let saved = try checked(Self.syncMetadata + "/device.json")
            guard try WorkspacePaths.identity(saved)?.isRegular == true,
                  try MacWorkspaceAuthorization(root: root, endpoint: authorization.endpoint, workspaceId: authorization.workspaceId,
                                                deviceId: authorization.deviceId) == authorization,
                  try JSONDecoder().decode(MacWorkspaceAuthorization.self, from: Data(contentsOf: saved)) == authorization else {
                throw MojianError.invalid("此笔记库未在本机启用同步写入")
            }
        } else { try Self.checkLocalOwnership(root, owner: owner) }
    }

    public static func canOpenLocalWritable(_ root: URL) -> Bool {
        (try? checkLocalOwnership(WorkspacePaths.root(root), owner: "macos")) != nil
    }

    private static func checkLocalOwnership(_ root: URL, owner: String) throws {
        try rejectSyncthing(root)
        for marker in [".mojian-native-workspace", "library.json"] where try WorkspacePaths.identity(root.appendingPathComponent(marker)) != nil {
            throw MojianError.invalid("此笔记库由同步管理，需要本机授权后才能写入")
        }
        let sync = try WorkspacePaths.checked(".mojian-sync", in: root)
        if let identity = try WorkspacePaths.identity(sync) {
            let fm = FileManager.default
            guard identity.isDirectory, owner == "macos", try fm.contentsOfDirectory(atPath: sync.path).allSatisfy({ $0 == "macos-readonly" }) else {
                throw MojianError.invalid("此笔记库由同步管理，需要本机授权后才能写入")
            }
            let mac = try WorkspacePaths.checked(syncMetadata, in: root)
            if let identity = try WorkspacePaths.identity(mac) {
                guard identity.isDirectory, try fm.contentsOfDirectory(atPath: mac.path).allSatisfy({ $0 == "lock" }) else {
                    throw MojianError.invalid("此笔记库由同步管理，需要本机授权后才能写入")
                }
                _ = try WorkspacePaths.checked(syncMetadata + "/lock", in: root)
            }
        }
        let marker = try WorkspacePaths.checked(".mojian-\(owner)-library", in: root)
        guard try WorkspacePaths.identity(marker)?.isRegular == true,
              try Data(contentsOf: marker) == ownerMarkerData else { throw MojianError.invalid("外部笔记库请以只读方式打开") }
    }

    private static func lock(_ root: URL) throws -> Int32 {
        let url = try WorkspacePaths.checked(".mojian-macos.lock", in: root)
        if let identity = try WorkspacePaths.identity(url), !identity.isRegular { throw MojianError.invalid("笔记库锁文件无效") }
        let descriptor = Darwin.open(url.path, O_CREAT | O_RDWR | O_NOFOLLOW, S_IRUSR | S_IWUSR)
        guard descriptor >= 0 else { throw WorkspacePaths.error() }
        guard flock(descriptor, LOCK_EX | LOCK_NB) == 0 else {
            Darwin.close(descriptor)
            throw MojianError.invalid("此笔记库已在另一个墨笺进程中打开")
        }
        return descriptor
    }

    private static func unlock(_ descriptor: Int32) { flock(descriptor, LOCK_UN); Darwin.close(descriptor) }

    public static func requireStructureReady(_ root: URL) throws { try FolderTransaction.requireReady(root) }

    public static func recoverStructure(at root: URL) throws {
        let root = try validateSynchronizedRoot(root)
        let pending = try WorkspacePaths.checked(FolderTransaction.pending, in: root)
        guard try WorkspacePaths.identity(pending) != nil else { return }
        if !canOpenLocalWritable(root) {
            let saved = try WorkspacePaths.checked(syncMetadata + "/device.json", in: root)
            guard try WorkspacePaths.identity(saved)?.isRegular == true else {
                throw MojianError.invalid("只有本机可写笔记库可以恢复目录事务")
            }
            let device = try JSONDecoder().decode(MacWorkspaceAuthorization.self, from: Data(contentsOf: saved))
            guard try MacWorkspaceAuthorization(root: root, endpoint: device.endpoint, workspaceId: device.workspaceId,
                                                deviceId: device.deviceId) == device else {
                throw MojianError.invalid("同步身份不属于待恢复的笔记库")
            }
        }
        let descriptor = try lock(root)
        defer { unlock(descriptor) }
        try WorkspaceMutations.forRoot(root).withMutation { try FolderTransaction.recover(root) }
    }

    public var hasPendingStructure: Bool { (try? Self.requireStructureReady(root)) == nil }

    public func recoverStructure() throws {
        guard !readOnly else { throw MojianError.invalid("当前笔记库为只读") }
        try mutations.withMutation {
            mutex.lock(); defer { mutex.unlock() }
            try checkOwnership()
            try FolderTransaction.recover(root)
            librarySignature = nil
        }
    }

    public static func newPage(title: String, paper: String = "BOUNDLESS", background: String = "GRID_STANDARD") -> Page {
        let page = Page(title: title)
        var view = Page.defaultView
        view["paperSize"] = .string(paper); view["backgroundFormat"] = .string(background)
        page.view = view; AppearanceBridge.makeCanonical(page)
        return page
    }
    /// A path below the library root; folder and page names are titles, so any storable name is accepted.
    public func checked(_ relative: String) throws -> URL { try WorkspacePaths.checked(relative, in: root) }

    private func writable() throws {
        guard !readOnly else { throw MojianError.invalid("当前笔记库为只读") }
        try checkOwnership()
        try Self.requireStructureReady(root)
        let incoming = try checked(Self.syncMetadata + "/incoming.json")
        guard try WorkspacePaths.identity(incoming) == nil else {
            throw MojianError.invalid("笔记库有未完成的同步写入，请先恢复")
        }
    }

    private func readLibrary() throws {
        let before = try folder.signature()
        let next = try folder.read()
        if !readOnly, next["notebooks"].array.isEmpty {
            try Self.requireEmptyMarker(root)
        }
        guard try folder.signature() == before else { throw MojianError.invalid("读取时笔记库已被外部修改，请重新载入") }
        librarySource = next
        librarySignature = before
    }

    private static func requireEmptyMarker(_ root: URL) throws {
        let marker = try WorkspacePaths.checked(FolderTransaction.emptyLibrary, in: root)
        guard try WorkspacePaths.identity(marker)?.isRegular == true,
              try Data(contentsOf: marker) == FolderTransaction.emptyLibraryData else {
            throw MojianError.invalid("空笔记库缺少本机创建或同步删除记录")
        }
    }

    /// Performs the same read-only structural preflight the editor requires before an outgoing scan.
    public static func validateWritableFolderTree(_ root: URL) throws {
        let folder = FolderLibrary(root: root, readOnly: false)
        if try folder.read()["notebooks"].array.isEmpty { try requireEmptyMarker(root) }
    }

    public func loadLibrary() throws -> [Notebook] {
        try mutations.withStableAccess {
            mutex.lock(); defer { mutex.unlock() }
            try readLibrary()
            return librarySource["notebooks"].array.map(Notebook.init)
        }
    }

    /// True when another program changed folders, page names or descriptors.
    public var libraryChanged: Bool {
        mutations.withStableAccess {
            mutex.lock(); defer { mutex.unlock() }
            return librarySignature.map { $0 != (try? folder.signature()) } ?? false
        }
    }

    public func saveLibrary(_ notebooks: [Notebook], newPages: [PageDocument] = [], newAssets: [String: [String: Data]] = [:]) throws {
        try mutations.withMutation {
            mutex.lock(); defer { mutex.unlock() }
            try writable()
            if librarySignature == nil { try readLibrary() }
            var contents = [String: Data]()
            for doc in newPages {
                let id = try WorkspaceStore.safe(doc.pageID)
                _ = try WorkspaceStore.safe(doc.notebookID)
                _ = try PageDocument(doc.json)
                guard folder.index.pages[id] == nil, contents[id] == nil else { throw MojianError.invalid("新页面标识重复或已存在") }
                contents[id] = try InkPoints.pack(doc.json).data()
            }
            try applySnapshot(.array(notebooks.map(\.json)), content: contents, newAssets: newAssets)
        }
    }

    private static let navigation: Set<String> = ["expanded", "focusedSectionId", "selectedPageSectionId", "selectedPageId", "pagePaneMode", "activeNotebookId"]

    private static func shared(_ json: JSON) -> JSON {
        switch json {
        case .object(let values): return .object(values.filter { !navigation.contains($0.key) }.mapValues(shared))
        case .array(let items): return .array(items.map(shared))
        default: return json
        }
    }

    public func saveLibrarySnapshot(_ notebooks: JSON) throws {
        try mutations.withMutation {
            mutex.lock(); defer { mutex.unlock() }
            try writable()
            if librarySignature == nil { try readLibrary() }
            try applySnapshot(notebooks)
        }
    }

    private func applySnapshot(_ notebooks: JSON, content: [String: Data] = [:], newAssets: [String: [String: Data]] = [:]) throws {
        var next = librarySource
        next["notebooks"] = notebooks
        guard Self.shared(next) != Self.shared(librarySource) || !content.isEmpty || !newAssets.isEmpty else { return }
        guard librarySignature == (try folder.signature()) else { throw MojianError.invalid("笔记库已被外部修改，已阻止覆盖。请重新打开笔记库。") }
        var changed = [String: Stamp]()
        try folder.apply(next, content: content, newAssets: newAssets, beforeWrite: { id, url in
            if let expected = self.observed[id] {
                guard try self.stamp(url) == expected else { throw MojianError.invalid("文件已被外部修改，已阻止覆盖。请重新打开笔记库。") }
            }
        }, afterWrite: { id, url in
            if self.observed[id] != nil || content[id] != nil { changed[id] = try Stamp(url) }
        })
        for (id, stamp) in changed {
            if validated[id] == observed[id] ?? nil || content[id] != nil { validated[id] = stamp }
            observed[id] = stamp
        }
        librarySource = next
        // The transaction is committed. If stat fails, make the next edit reload the index.
        librarySignature = try? folder.signature()
    }

    /// The file holding a page: its library file, or staged content before the page joins the library.
    public func pageURL(notebook: String, page: String) throws -> URL {
        try mutations.withStableAccess {
            mutex.lock(); defer { mutex.unlock() }
            try Self.requireStructureReady(root)
            let url = try folder.pageURL(page) ?? folder.pendingURL(page)
            return try WorkspacePaths.checked(url, in: root)
        }
    }

    private func content(of json: JSON, notebook: String, page: String) throws -> JSON {
        guard case .object = json else { throw MojianError.invalid("页面格式无效或版本不受支持") }
        var content = json["version"].number() == 3 ? json["content"] : json
        guard case .object = content else { throw MojianError.invalid("页面格式无效或版本不受支持") }
        content["notebookId"] = .string(notebook); content["pageId"] = .string(page)
        if content["version"] == .null { content["version"] = .number(2) }
        return content
    }

    public func loadPage(notebook: String, page: String) throws -> PageDocument {
        try mutations.withStableAccess {
            mutex.lock(); defer { mutex.unlock() }
            _ = try WorkspaceStore.safe(notebook); _ = try WorkspaceStore.safe(page)
            let url = try pageURL(notebook: notebook, page: page)
            guard try WorkspacePaths.identity(url)?.isRegular == true else { throw MojianError.invalid("页面文件缺失：\(folder.relative(url))") }
            let current = try Stamp(url)
            let data = try Data(contentsOf: url)
            let json: JSON
            do {
                let decoded = try content(of: JSON.read(data), notebook: notebook, page: page)
                _ = try PageDocument(decoded)
                json = decoded
                validated[page] = current
            } catch {
                let previous = try WorkspacePaths.checked(folder.previousURL(url), in: root)
                guard try WorkspacePaths.identity(previous)?.isRegular == true else { throw error }
                json = try content(of: JSON.read(Data(contentsOf: previous)), notebook: notebook, page: page)
                _ = try PageDocument(json)
                if !readOnly {
                    let recovery = try checked(".mojian-corrupt.previous/\(UUID().uuidString)/\(folder.relative(url))")
                    try fm.createDirectory(at: recovery.deletingLastPathComponent(), withIntermediateDirectories: true)
                    try FolderTransaction.write(data, to: recovery)
                }
                validated.removeValue(forKey: page)
                recovered.append(folder.relative(url))
            }
            observed[page] = current
            cachedContent[page] = json
            return try PageDocument(json)
        }
    }

    private func preparedPage(_ document: PageDocument, current: Stamp?, url: URL, incrementRevision: Bool) throws -> (JSON, needsWrite: Bool) {
        let page = document.pageID
        if (observed[page] ?? nil) != current {
            // If file metadata (mtime/inode) drifted without content changes (e.g., APFS clone or sync touch),
            // verify decoded content against our last known snapshot before blocking the user's save.
            var sameContent = false
            if let current, let cached = cachedContent[page],
               let raw = try? Data(contentsOf: url),
               let decoded = try? content(of: JSON.read(raw), notebook: document.notebookID, page: page),
               InkPoints.pack(decoded) == InkPoints.pack(cached) {
                observed[page] = current
                validated[page] = current
                sameContent = true
            }
            guard sameContent else { throw MojianError.invalid("文件已被外部修改，已阻止覆盖。请重新打开笔记库。") }
        }
        var packed = InkPoints.pack(document.json)
        if incrementRevision {
            let previous = cachedContent[page]
            func body(_ json: JSON) -> JSON { .object(json.dictionary.filter { !["revision", "updatedAt"].contains($0.key) }) }
            if current != nil, validated[page] == current, let previous, body(InkPoints.pack(previous)) == body(packed) {
                return (previous, false)
            }
            packed["revision"] = .number(max(packed["revision"].number(), previous?["revision"].number() ?? 0) + 1)
            packed["updatedAt"] = .string(ISO8601DateFormatter().string(from: Date()))
        }
        _ = try PageDocument(packed)
        return (packed, true)
    }

    /// Saves an editor document and its folder metadata/attachments in the same recovery scope.
    @discardableResult public func saveEditorSnapshot(_ document: PageDocument, library: JSON?, newAssets: [String: Data] = [:]) throws -> PageDocument {
        if library == nil && newAssets.isEmpty { return try writePage(document) }
        return try mutations.withMutation {
            mutex.lock(); defer { mutex.unlock() }
            try writable()
            _ = try WorkspaceStore.safe(document.notebookID); let page = try WorkspaceStore.safe(document.pageID)
            if librarySignature == nil { try readLibrary() }
            guard let relative = folder.index.pages[page] else { throw MojianError.invalid("编辑的页面没有目录位置") }
            let url = try checked(relative)
            let (json, needsWrite) = try preparedPage(document, current: stamp(url), url: url, incrementRevision: true)
            try applySnapshot(library ?? librarySource["notebooks"], content: needsWrite ? [page: try json.data()] : [:],
                              newAssets: newAssets.isEmpty ? [:] : [page: newAssets])
            cachedContent[page] = json
            return try PageDocument(json)
        }
    }

    @discardableResult public func writePage(_ document: PageDocument, incrementRevision: Bool = true) throws -> PageDocument {
        try mutations.withMutation {
            mutex.lock(); defer { mutex.unlock() }
            try writable()
            _ = try WorkspaceStore.safe(document.notebookID); let page = try WorkspaceStore.safe(document.pageID)
            let url = try pageURL(notebook: document.notebookID, page: page)
            let current = try stamp(url)
            let (json, needsWrite) = try preparedPage(document, current: current, url: url, incrementRevision: incrementRevision)
            guard needsWrite else { return try PageDocument(json) }
            let contentData = try json.data()
            let data: Data
            if current != nil, folder.index.pages[page] != nil {
                let previous = try WorkspacePaths.checked(folder.previousURL(url), in: root)
                let original = try Data(contentsOf: url)
                let bytes = validated[page] == current ? original : ((try? Data(contentsOf: previous)) ?? original)
                if let prefix = PageFileFormat.headPrefix(bytes) {
                    data = PageFileFormat.recompose(prefix: prefix, content: contentData)
                } else {
                    let head = try PageFileFormat.readHead(previous)
                    data = try PageFileFormat.compose(id: page, sortKey: head.sortKey ?? folder.index.keys[page] ?? "a0",
                                                      page: head.page, content: contentData)
                }
            } else { data = contentData }
            try folder.atomic(data, to: url, keepPrevious: validated[page] == current)
            let written = try Stamp(url)
            observed[page] = written; validated[page] = written; cachedContent[page] = json
            return try PageDocument(json)
        }
    }

    public func writeAsset(_ data: Data, notebook: String, page: String, name: String) throws {
        try mutations.withMutation {
            mutex.lock(); defer { mutex.unlock() }
            try writable()
            _ = try WorkspaceStore.safe(notebook)
            let url = try folder.assetDirectory(page).appendingPathComponent(WorkspaceStore.safe(name))
            _ = try WorkspacePaths.checked(url, in: root)
            guard try WorkspacePaths.identity(url) == nil else { throw MojianError.invalid("资源文件已存在") }
            try folder.atomic(data, to: url, keepPrevious: false, exclusive: true)
        }
    }

    /// Removes unindexed staging files (indexed pages are deleted by the structure transaction).
    @discardableResult public func trash(notebook: String, pages: [String]) -> [String] {
        mutations.withMutation {
            mutex.lock(); defer { mutex.unlock() }
            guard (try? writable()) != nil else { return pages }
            return pages.filter { id in
                guard (try? WorkspaceStore.safe(id)) != nil, folder.index.pages[id] == nil,
                      let pending = try? folder.pendingURL(id), let assets = try? folder.assetDirectory(id) else { return true }
                let moved = [pending, folder.previousURL(pending), assets].map(moveToTrash)
                observed.removeValue(forKey: id); validated.removeValue(forKey: id); cachedContent.removeValue(forKey: id)
                return moved.contains(false)
            }
        }
    }

    @discardableResult public func trashNotebook(_ notebook: String) -> Bool {
        mutex.lock(); defer { mutex.unlock() }
        return !readOnly && folder.index.folders[notebook] == nil
    }
    private func moveToTrash(_ url: URL) -> Bool {
        do {
            let url = try WorkspacePaths.checked(url, in: root)
            if try WorkspacePaths.identity(url) != nil { try discard(url) }
            return true
        } catch { return false }
    }
    public func assetURL(_ name: String, document: PageDocument, owner: String? = nil) throws -> URL {
        try WorkspacePaths.checked(folder.assetDirectory(owner ?? document.pageID).appendingPathComponent(WorkspaceStore.safe(name)), in: root)
    }
    public func assetDirectory(page: String) throws -> URL {
        try WorkspacePaths.checked(folder.assetDirectory(page), in: root)
    }

}

public enum AppearanceBridge {
    public static let backgroundNames = ["BLANK", "RULE_NARROW", "RULE_STANDARD", "RULE_WIDE", "GRID_DENSE", "GRID_STANDARD", "GRID_WIDE", "DOTS_DENSE", "DOTS_STANDARD", "DOTS_WIDE", "RULE_TWO_COLUMN_STANDARD", "RULE_TWO_COLUMN_NARROW", "RULE_TWO_COLUMN_WIDE", "RULE_CLEAN"]

    public static func view(_ appearance: JSON) -> JSON {
        var view = Page.defaultView
        let kind = Int(appearance["paperKind"].number())
        view["paperSize"] = .string(kind == 2 ? "PDF" : kind == 1 ? "A4" : "BOUNDLESS")
        let background = Int(appearance["background"].number(5))
        view["backgroundFormat"] = .string(backgroundNames[min(backgroundNames.count - 1, max(0, background))])
        view["darkBackground"] = .bool(appearance["theme"].number() == 0)
        view["pageTitleVisible"] = .bool(appearance["showTitle"].bool(true))
        view["a4PageCount"] = .number(max(1, appearance["sheetCount"].number(1)))
        view["customDocumentWidth"] = .number(appearance["width"].number(793.7))
        view["customDocumentHeight"] = .number(appearance["height"].number(1122.5))
        view["boundlessDocumentWidth"] = .number(appearance["infiniteWidth"].number(793.7) * androidUnitsPerUnit)
        view["boundlessDocumentHeight"] = .number(appearance["infiniteHeight"].number(1122.5) * androidUnitsPerUnit)
        return view
    }

    public static func appearance(_ view: JSON, original: JSON) -> JSON {
        var result = original == .null ? JSON.object([:]) : original
        let previous = Self.view(original)
        if original == .null || previous["paperSize"] != view["paperSize"] {
            result["paperKind"] = .number(view["paperSize"].string == "PDF" ? 2 : view["paperSize"].string == "A4" ? 1 : 0)
        }
        if original == .null || previous["backgroundFormat"] != view["backgroundFormat"] {
            result["background"] = .number(Double(backgroundNames.firstIndex(of: view["backgroundFormat"].string) ?? 5))
        }
        result["theme"] = .number(view["darkBackground"].bool(true) ? 0 : 1)
        result["showTitle"] = .bool(view["pageTitleVisible"].bool(true))
        result["sheetCount"] = .number(view["a4PageCount"].number(1))
        result["width"] = .number(view["customDocumentWidth"].number(793.7))
        result["height"] = .number(view["customDocumentHeight"].number(1122.5))
        result["infiniteWidth"] = .number(view["boundlessDocumentWidth"].number(793.7 * androidUnitsPerUnit) / androidUnitsPerUnit)
        result["infiniteHeight"] = .number(view["boundlessDocumentHeight"].number(1122.5 * androidUnitsPerUnit) / androidUnitsPerUnit)
        if result["pageColor"] == .null { result["pageColor"] = .string(view["darkBackground"].bool(true) ? "#1B1B1B" : "#FAFAFA") }
        return result
    }

    public static func display(_ source: Page, dark: Bool? = nil) -> Page {
        let copy = Page(source.json)
        if let dark { var view = copy.view; view["darkBackground"] = .bool(dark); copy.view = view }
        return copy
    }

    public static func makeCanonical(_ page: Page) {
        let view = page.view
        page.json["appearance"] = appearance(view, original: page.json["appearance"])
        // Newly authored pages use a single canonical representation. Historical extra data
        // is retained by load/save, including legacy viewSettings already present in old files.
        page.json = .object(page.json.dictionary.filter { $0.key != "viewSettings" })
    }
}
