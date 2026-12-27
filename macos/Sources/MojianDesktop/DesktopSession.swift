import AppKit
import MojianCore

@MainActor final class DesktopSession {
    private(set) var store: CanonicalStore
    private let preferences: UserDefaults
    private let preferenceKey: String
    private var writer: DesktopWriter
    private var delayedSave: DispatchWorkItem?
    private var histories = [String: ([PageDocument], [PageDocument])]()
    private var inactiveHistoryBases = [String: PageDocument]()
    private(set) var notebooks: [Notebook]
    private(set) var notebook: Notebook?
    private(set) var section: Section?
    private(set) var page: Page?
    private var selectedFolderID: String?
    private(set) var needsSyncRecovery = false
    var syncActivationInProgress = false
    var document: PageDocument?
    var settings = Settings()
    var dark = true
    var defaultBackground = "GRID_STANDARD"
    var presets = ToolPreset.defaults
    private(set) var activePreset = "pen-black"
    /// macOS adaptation: mouse/trackpad either selects content or uses the active tool (OneNote for Mac).
    var mouseWriting = false
    var showSectionPane = true
    var showPagePane = true
    var lastPaper = "BOUNDLESS"
    /// Expansion is local viewing state, so browsing never rewrites the shared index.
    private var collapsed = Set<String>()
    var changed: (() -> Void)?
    var onError: ((Error) -> Void)?
    var onLocalSaved: (() -> Void)?
    private(set) var dirty = false
    private(set) var saveError: Error?
    private var generation = 0
    private var completionEpoch = 0
    private var libraryDirty = false
    private var stagedAssets = [String: Data]()
    var syncStatus: String?
    var syncRevision: Int64?
    var canManageFolders: Bool { !store.readOnly && !syncActivationInProgress && !needsSyncRecovery && !store.hasPendingStructure }
    var canEdit: Bool { canManageFolders && page != nil }
    var canUndo: Bool { page.map { !(histories[$0.id]?.0.isEmpty ?? true) } ?? false }
    var canRedo: Bool { page.map { !(histories[$0.id]?.1.isEmpty ?? true) } ?? false }
    var status: String {
        if needsSyncRecovery || store.hasPendingStructure { return syncStatus ?? "需要完成笔记库恢复" }
        if let saveError { return "保存失败：\(saveError.localizedDescription)" }
        if dirty { return "正在保存…" }
        if let syncStatus { return syncStatus }
        if store.readOnly { return "外部笔记库 · 只读" }
        return store.recoveredFiles.isEmpty ? "已保存在本机" : "已从上一修订恢复 · 原文件保留"
    }
    init(store: CanonicalStore, preferences: UserDefaults = .standard) throws {
        self.store = store; self.preferences = preferences; writer = DesktopWriter(store: store)
        preferenceKey = "workspace:" + store.root.path
        notebooks = try store.loadLibrary()
        if let data = preferences.data(forKey: "drawing"), let value = try? JSONDecoder().decode(Settings.self, from: data) { settings = value }
        dark = preferences.object(forKey: "darkPages") as? Bool ?? true
        defaultBackground = preferences.string(forKey: "defaultBackground") ?? "GRID_STANDARD"
        if let data = preferences.data(forKey: "toolPresets"), let value = try? JSONDecoder().decode([ToolPreset].self, from: data), !value.isEmpty { presets = value }
        let presetList = presets, tool = settings.tool
        activePreset = preferences.string(forKey: "activePreset").flatMap { id in presetList.first { $0.id == id }?.id }
            ?? presetList.first { $0.tool == tool }?.id ?? presetList[0].id
        mouseWriting = preferences.bool(forKey: "mouseWriting")
        showSectionPane = preferences.object(forKey: "showSectionPane") as? Bool ?? true
        showPagePane = preferences.object(forKey: "showPagePane") as? Bool ?? true
        lastPaper = preferences.string(forKey: "lastPaper") ?? "BOUNDLESS"
        if let ids = preferences.stringArray(forKey: preferenceKey + ":collapsed") { collapsed = Set(ids) }
        else { collapsed = Set(notebooks.flatMap(\.allSections).filter { !$0.expanded }.map(\.id)) }
        selectedFolderID = preferences.string(forKey: preferenceKey + ":folder")
        let last = preferences.string(forKey: preferenceKey + ":page")
        try bindLibrary(notebooks, pageID: last, fallback: !preferences.bool(forKey: preferenceKey + ":restoreSelection"), preserveDocument: false)
    }

    var selectedFolder: WorkspaceFolder? { selectedFolderID.flatMap { Self.folderLocation($0, in: notebooks) } }

    @discardableResult func selectFolder(_ id: String) -> Bool {
        guard Self.folderLocation(id, in: notebooks) != nil else { return false }
        selectedFolderID = id
        preferences.set(id, forKey: preferenceKey + ":folder")
        return true
    }

    nonisolated static func folderLocation(_ id: String, in notebooks: [Notebook]) -> WorkspaceFolder? {
        for owner in notebooks {
            if owner.id == id { return WorkspaceFolder(owner: owner, folder: nil) }
            if let folder = owner.allSections.first(where: { $0.id == id }) { return WorkspaceFolder(owner: owner, folder: folder) }
        }
        return nil
    }

    func pageLocation(_ id: String) -> (Notebook, Section, Page)? { Self.pageLocation(id, in: notebooks) }

    private static func pageLocation(_ id: String, in notebooks: [Notebook]) -> (Notebook, Section, Page)? {
        for owner in notebooks {
            for section in owner.allSections {
                if let page = section.pages.first(where: { $0.id == id }) { return (owner, section, page) }
            }
        }
        return nil
    }

    var displayPage: Page? { page.map { AppearanceBridge.display($0, dark: dark) } }

    private func bindLibrary(_ loaded: [Notebook], pageID: String?, fallback: Bool, preserveDocument: Bool) throws {
        let located = pageID.flatMap { Self.pageLocation($0, in: loaded) }
        let folder = selectedFolderID.flatMap { Self.folderLocation($0, in: loaded) }
            ?? located.map { WorkspaceFolder(owner: $0.0, folder: $0.1.id == $0.0.id ? nil : $0.1) }
            ?? loaded.first.map { WorkspaceFolder(owner: $0, folder: nil) }
        let first = fallback ? loaded.lazy.compactMap { owner -> (Notebook, Section, Page)? in
            for section in owner.allSections { if let page = section.pages.first { return (owner, section, page) } }
            return nil
        }.first : nil
        let next = located ?? first
        if let document, document.pageID != next?.2.id { rememberHistoryBase(document) }
        let nextDocument = try next.map { owner, _, page -> PageDocument in
            if preserveDocument, var document, document.pageID == page.id {
                document.json["notebookId"] = .string(owner.id)
                return document
            }
            return try store.loadPage(notebook: owner.id, page: page.id)
        }
        notebooks = loaded; (notebook, section, page) = (next?.0, next?.1, next?.2)
        selectedFolderID = folder?.id; document = nextDocument
    }

    func reloadLibrary() throws {
        let before = document
        let currentID = page?.id ?? (needsSyncRecovery ? preferences.string(forKey: preferenceKey + ":page") : nil)
        try bindLibrary(store.loadLibrary(), pageID: currentID, fallback: false, preserveDocument: false)
        if let before, let current = document, before.pageID == current.pageID { validateHistory(current, against: before) }
        needsSyncRecovery = false; savePreferences()
    }

    func suspendLibrary() {
        needsSyncRecovery = true
        notebooks = []; notebook = nil; section = nil; page = nil; document = nil
        histories.removeAll(); inactiveHistoryBases.removeAll()
    }

    func replaceStore(_ replacement: CanonicalStore) throws {
        guard CanonicalStore.canonicalRoot(replacement.root) == CanonicalStore.canonicalRoot(store.root), !dirty else { throw MojianError.invalid("无法启用笔记编辑") }
        let previous = store
        store = replacement
        do { try reloadLibrary() } catch { store = previous; throw error }
        writer = DesktopWriter(store: replacement)
    }
    func savePreferences() {
        preferences.set(try? JSONEncoder().encode(settings), forKey: "drawing")
        preferences.set(dark, forKey: "darkPages"); preferences.set(defaultBackground, forKey: "defaultBackground")
        if !needsSyncRecovery {
            preferences.set(page?.id, forKey: preferenceKey + ":page")
            preferences.set(true, forKey: preferenceKey + ":restoreSelection")
        }
        preferences.set(try? JSONEncoder().encode(presets), forKey: "toolPresets"); preferences.set(activePreset, forKey: "activePreset")
        preferences.set(mouseWriting, forKey: "mouseWriting"); preferences.set(lastPaper, forKey: "lastPaper")
        preferences.set(showSectionPane, forKey: "showSectionPane"); preferences.set(showPagePane, forKey: "showPagePane")
        preferences.set(Array(collapsed).sorted(), forKey: preferenceKey + ":collapsed")
        preferences.set(selectedFolderID, forKey: preferenceKey + ":folder")
    }
    func isCollapsed(_ id: String) -> Bool { collapsed.contains(id) }
    func toggleCollapsed(_ id: String) {
        if collapsed.remove(id) == nil { collapsed.insert(id) }; savePreferences()
    }
    func collapseAllFolders() {
        for owner in notebooks {
            collapsed.insert(owner.id)
            for s in owner.allSections { collapsed.insert(s.id) }
        }
        savePreferences()
    }
    var active: ToolPreset { presets.first { $0.id == activePreset } ?? presets[0] }
    func apply(_ preset: ToolPreset) {
        activePreset = preset.id; preset.apply(to: &settings); savePreferences(); changed?()
    }
    func update(_ preset: ToolPreset) {
        guard let index = presets.firstIndex(where: { $0.id == preset.id }) else { return }
        presets[index] = preset
        if preset.id == activePreset { preset.apply(to: &settings) }
        savePreferences(); changed?()
    }
    func addPreset(_ tool: PenTool) {
        let preset = ToolPreset.added(tool)
        // Add-only: a new pen/highlighter joins the end of its own ribbon group.
        let index = presets.lastIndex { $0.tool == tool }.map { $0 + 1 } ?? presets.count
        presets.insert(preset, at: index); mouseWriting = true; apply(preset)
    }
    func viewport() -> Viewport {
        guard let id = page?.id, let values = preferences.array(forKey: preferenceKey + ":view:" + id) as? [Double], values.count == 3 else {
            return Viewport(scale: 1, x: showSectionPane ? 220 : 32, y: 24)
        }
        return Viewport(scale: values[0], x: values[1], y: values[2])
    }
    func remember(_ viewport: Viewport) {
        guard let id = page?.id else { return }
        preferences.set([viewport.scale, viewport.x, viewport.y], forKey: preferenceKey + ":view:" + id)
    }
    func openPage(_ id: String) throws {
        guard !needsSyncRecovery, let (owner, folder, page) = pageLocation(id) else { throw MojianError.invalid("页面已不存在") }
        guard self.page?.id != id else { return }
        try flush()
        let next = try store.loadPage(notebook: owner.id, page: page.id)
        if let document { rememberHistoryBase(document) }
        if let baseline = inactiveHistoryBases.removeValue(forKey: id) { validateHistory(next, against: baseline) }
        notebook = owner; section = folder; self.page = page; document = next
        savePreferences(); changed?()
    }
    func mutate(assets: [String: Data] = [:], _ action: (inout PageDocument) -> Void) {
        guard canEdit, var d = document else { return }
        let before = d; action(&d)
        guard d != before else { return }
        stagedAssets.merge(assets) { _, replacement in replacement }
        pushUndo(before); document = d; contentChanged()
    }
    func stagedAsset(_ name: String) -> Data? { stagedAssets[name] }
    func commitPreview(_ before: PageDocument) {
        guard canEdit, document != before else { return }
        pushUndo(before); contentChanged()
    }
    private func rememberHistoryBase(_ document: PageDocument) {
        if histories[document.pageID] != nil { inactiveHistoryBases[document.pageID] = document }
    }
    private func validateHistory(_ current: PageDocument, against baseline: PageDocument) {
        func body(_ document: PageDocument) -> [String: JSON] {
            document.json.dictionary.filter { !["notebookId", "revision", "updatedAt"].contains($0.key) }
        }
        if body(current) != body(baseline) { histories[current.pageID] = nil }
    }
    private func pushUndo(_ before: PageDocument) {
        var h = histories[before.pageID] ?? ([], [])
        h.0.append(before); if h.0.count > 100 { h.0.removeFirst() }; h.1 = []; histories[before.pageID] = h
    }
    private func contentChanged() {
        generation += 1; dirty = true
        if let p = displayPage, let d = document {
            let b = d.contentBounds, gap = 32.0
            var source = page!.json["appearance"]
            if p.paper == "A4", !b.isNull {
                let count = max(p.sheetCount, Int(max(0, b.maxY + 24 * unitsPerMM + gap) / (p.height + gap)) + 1)
                if count != p.sheetCount { source["sheetCount"] = .number(Double(min(10000, count))); page!.json["appearance"] = source; libraryDirty = true }
            } else if p.paper == "BOUNDLESS", !b.isNull {
                let w = max(p.width, b.maxX + 24 * unitsPerMM), h = max(p.height, b.maxY + 24 * unitsPerMM)
                if w != p.width || h != p.height { source["infiniteWidth"] = .number(w); source["infiniteHeight"] = .number(h); page!.json["appearance"] = source; libraryDirty = true }
            }
        }
        scheduleSave(); changed?()
    }
    private func scheduleSave() {
        delayedSave?.cancel()
        let task = DispatchWorkItem { [weak self] in self?.saveInBackground() }
        delayedSave = task; DispatchQueue.main.asyncAfter(deadline: .now() + 0.45, execute: task)
    }
    private func saveInBackground() {
        guard dirty, let d = document else { return }
        let epoch = completionEpoch
        let current = generation, library: JSON? = libraryDirty ? .array(notebooks.map(\.json)) : nil
        writer.enqueue(d, library: library, assets: stagedAssets, generation: current) { [weak self] result in
            guard let self, self.completionEpoch == epoch, self.page?.id == d.pageID else { return }
            switch result {
            case .success(let assets):
                for name in assets { self.stagedAssets[name] = nil }
                if self.generation == current { self.dirty = false; self.libraryDirty = false }; self.saveError = nil
                self.onLocalSaved?()
            case .failure(let error): self.saveError = error; self.dirty = true
            }
            self.changed?()
        }
    }
    /// Navigation and close are refused when the pending canonical snapshot cannot be saved.
    func flush() throws {
        let hadDirty = dirty
        delayedSave?.cancel(); delayedSave = nil; completionEpoch += 1
        do {
            let library: JSON? = libraryDirty ? .array(notebooks.map(\.json)) : nil
            try writer.flush(dirty ? document : nil, library: library, assets: stagedAssets, generation: generation)
            stagedAssets.removeAll()
            dirty = false; libraryDirty = false; saveError = nil; savePreferences()
            if hadDirty { onLocalSaved?() }
        } catch { saveError = error; dirty = true; changed?(); throw error }
    }
    func undo() {
        guard canEdit, let d = document, var h = histories[d.pageID], let prior = h.0.popLast() else { return }
        h.1.append(d); histories[d.pageID] = h; document = reowned(prior, by: d.notebookID); contentChanged()
    }
    func redo() {
        guard canEdit, let d = document, var h = histories[d.pageID], let next = h.1.popLast() else { return }
        h.0.append(d); histories[d.pageID] = h; document = reowned(next, by: d.notebookID); contentChanged()
    }
    func choose(_ tool: PenTool) {
        if let preset = presets.first(where: { $0.tool == tool && $0.id == activePreset }) ?? presets.first(where: { $0.tool == tool }) { apply(preset) }
        else { settings.tool = tool; savePreferences(); changed?() }
    }
    func editTree(_ change: (inout WorkspaceTree) throws -> Void) throws {
        guard canManageFolders else { throw MojianError.invalid("当前笔记库暂不可编辑") }
        try flush()
        var tree = WorkspaceTree(notebooks: notebooks.map { Notebook($0.json) })
        try change(&tree)
        try store.saveLibrary(tree.notebooks, newPages: tree.newPages, newAssets: tree.newAssets)
        if let folderID = tree.selectedFolderID { selectedFolderID = folderID }
        if let expanded = tree.expandedFolderID { collapsed.remove(expanded) }
        try bindLibrary(store.loadLibrary(), pageID: tree.openedPageID ?? page?.id, fallback: false, preserveDocument: true)
        for id in tree.deletedPageIDs { histories[id] = nil; inactiveHistoryBases[id] = nil }
        savePreferences(); changed?(); onLocalSaved?()
    }

    private func reowned(_ document: PageDocument, by owner: String) -> PageDocument {
        var document = document
        document.json["notebookId"] = .string(owner)
        return document
    }

    @discardableResult func addFolder(title: String, parentID: String? = nil) throws -> String {
        let id = JSON.id("folder")
        try editTree { tree in
            try tree.addFolder(Section(id: id, title: title), parentID: parentID)
            tree.selectedFolderID = id
            tree.expandedFolderID = parentID
        }
        return id
    }

    @discardableResult func addPage(title: String, paper: String, background: String? = nil, in folderID: String? = nil) throws -> String {
        guard let targetID = folderID ?? selectedFolder?.id else { throw MojianError.invalid("请先选择文件夹") }
        let new = CanonicalStore.newPage(title: title, paper: paper, background: background ?? defaultBackground)
        let now = ISO8601DateFormatter().string(from: Date())
        new.json["createdAt"] = .string(now); new.json["updatedAt"] = .string(now)
        try editTree { tree in
            let target = try tree.folder(targetID)
            tree.directPages(target).pages.append(new)
            tree.newPages.append(PageDocument(notebook: target.owner.id, page: new.id))
            tree.selectedFolderID = targetID; tree.openedPageID = new.id
        }
        return new.id
    }

    func rename(_ node: NavNode, to title: String) throws {
        try editTree { tree in
            switch node {
            case .folder(let id):
                let target = try tree.folder(id)
                if let folder = target.folder { folder.title = title } else { target.owner.title = title }
            case .page(let id): try tree.page(id).2.title = title
            }
        }
    }

    func renamePage(_ title: String) throws { if let page { try rename(.page(page.id), to: title) } }
    private func editAppearance(_ change: (inout JSON) -> Void) throws {
        guard canEdit, let page else { return }; try flush()
        let old = page.json
        let display = AppearanceBridge.display(page)
        var v = display.view; change(&v); display.view = v; AppearanceBridge.makeCanonical(display)
        page.json["appearance"] = display.json["appearance"]
        do { try store.saveLibrary(notebooks); changed?() } catch { page.json = old; throw error }
    }
    func setBackground(_ name: String) throws { try editAppearance { $0["backgroundFormat"] = .string(name) } }
    func setPaper(_ paper: String) throws { try editAppearance { $0["paperSize"] = .string(paper) } }
    func setTitleVisible(_ visible: Bool) throws { try editAppearance { $0["pageTitleVisible"] = .bool(visible) } }
    /// Clearing keeps immutable PDF page backgrounds, like the Windows/Android clear-page command.
    func clearPage() { mutate { d in d.strokes = []; d.texts = []; d.tags = []; d.objects = d.objects.filter { $0["isPageBackground"].bool() } } }
    func formatTexts(_ ids: Set<String>, _ change: (inout JSON) -> Void) {
        mutate { d in d.texts = d.texts.map { item in
            guard ids.contains(item["id"].string) else { return item }
            var value = item; change(&value); return value
        } }
    }
    func delete(_ node: NavNode) throws {
        try editTree { tree in
            switch node {
            case .folder(let id):
                let folder = try tree.folder(id)
                tree.deletedPageIDs = (folder.directPages?.pages ?? []).map(\.id) + folder.descendants.flatMap(\.pages).map(\.id)
                if let selected = selectedFolder?.id, selected == id || folder.descendants.contains(where: { $0.id == selected }) {
                    tree.selectedFolderID = tree.parentID(of: folder)
                }
                _ = try tree.removeFolder(id)
            case .page(let id):
                let (_, folder, _) = try tree.page(id)
                folder.pages.removeAll { $0.id == id }; tree.deletedPageIDs = [id]
            }
        }
    }

    func exportFolder(_ id: String, to url: URL) throws {
        guard let target = Self.folderLocation(id, in: notebooks) else { throw MojianError.invalid("文件夹已不存在") }
        try flush()
        let root = target.folder.map { Notebook(id: target.owner.id, title: $0.title, sections: [Section($0.json)]) }
            ?? Notebook(target.owner.json)
        let staging = URL(fileURLWithPath: "/tmp/.agents/mojian-macos-export-\(UUID().uuidString)")
        defer { try? FileManager.default.removeItem(at: staging) }
        var archiveStore = WorkspaceStore(canonical: store)
        let groupUsesSharedPDF = root.pages.contains { p in
            let source = p.json["pdfPage"]["sourceOwnerPageId"].string
            return !source.isEmpty && source != p.id
        }
        if groupUsesSharedPDF {
            let staged = try WorkspaceStore(root: staging)
            for page in root.pages {
                let (metadata, document, assets) = try WorkspaceTree.archiveSnapshot(page, from: root.id, assigningOwner: page.id, store: store)
                page.json = metadata
                try staged.writePage(document)
                for (name, bytes) in assets { try staged.writeAsset(bytes, notebook: root.id, page: page.id, name: name) }
            }
            archiveStore = staged
        }
        for s in root.allSections { s.pages = s.pages.map { AppearanceBridge.display($0) } }
        if target.folder != nil, let section = root.sections.first {
            try NotebookArchive.exportSection(section, in: root, store: archiveStore, to: url)
        } else { try NotebookArchive.export(root, store: archiveStore, to: url) }
    }

    func importFolder(_ url: URL) throws {
        guard canManageFolders else { throw MojianError.invalid("请在可编辑笔记库中导入") }
        let staging = URL(fileURLWithPath: "/tmp/.agents/mojian-macos-import-\(UUID().uuidString)")
        defer { try? FileManager.default.removeItem(at: staging) }
        let stagedStore = try WorkspaceStore(root: staging)
        let imported = try NotebookArchive.importNotebook(from: url, store: stagedStore)
        try editTree { tree in
            for p in imported.pages {
                AppearanceBridge.makeCanonical(p)
                tree.newPages.append(try stagedStore.loadPage(notebook: imported.id, page: p.id))
                let dir = try stagedStore.assets(notebook: imported.id, page: p.id)
                tree.newAssets[p.id] = try WorkspaceTree.loadAssets(dir)
            }
            tree.notebooks.append(imported); tree.selectedFolderID = imported.id
        }
    }
}

/// Queue-owned sequence avoids stale asynchronous save completions and duplicate close writes.
private final class DesktopWriter: @unchecked Sendable {
    private let queue = DispatchQueue(label: "com.meta.mojian.macos.save", qos: .utility)
    private let store: CanonicalStore
    private var savedGeneration = 0
    init(store: CanonicalStore) { self.store = store }
    private var publishedAssets = Set<String>()
    private func persist(_ document: PageDocument?, library: JSON?, assets: [String: Data], generation: Int) throws -> Set<String> {
        let staged = assets.filter { !publishedAssets.contains($0.key) }
        if generation > savedGeneration {
            if let document { try store.saveEditorSnapshot(document, library: library, newAssets: staged) }
            savedGeneration = generation
            publishedAssets.formUnion(staged.keys)
        }
        return Set(assets.keys.filter { publishedAssets.contains($0) })
    }
    func enqueue(_ document: PageDocument, library: JSON?, assets: [String: Data], generation: Int,
                 completion: @escaping @MainActor @Sendable (Result<Set<String>, Error>) -> Void) {
        queue.async {
            let result = Result { try self.persist(document, library: library, assets: assets, generation: generation) }
            DispatchQueue.main.async { completion(result) }
        }
    }
    func flush(_ document: PageDocument?, library: JSON?, assets: [String: Data], generation: Int) throws {
        _ = try queue.sync { try persist(document, library: library, assets: assets, generation: generation) }
    }
}
