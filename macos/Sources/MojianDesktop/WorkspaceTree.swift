import Foundation
import MojianCore

enum FolderTransfer {
    case move, copy, merge

    var title: String {
        switch self {
        case .move: "移动到文件夹"
        case .copy: "复制到文件夹"
        case .merge: "合并到文件夹"
        }
    }
}

/// Builds a detached candidate for a single v3 structure transaction.
struct WorkspaceTree {
    var notebooks: [Notebook]
    var newPages: [PageDocument] = []
    var newAssets: [String: [String: Data]] = [:]
    var deletedPageIDs: [String] = []
    var selectedFolderID: String?
    var expandedFolderID: String?
    var openedPageID: String?

    func folder(_ id: String) throws -> WorkspaceFolder {
        guard let result = DesktopSession.folderLocation(id, in: notebooks) else { throw MojianError.invalid("文件夹已不存在") }
        return result
    }

    func page(_ id: String) throws -> (Notebook, Section, Page) {
        for owner in notebooks {
            for section in owner.allSections {
                if let page = section.pages.first(where: { $0.id == id }) { return (owner, section, page) }
            }
        }
        throw MojianError.invalid("页面已不存在")
    }

    func directPages(_ target: WorkspaceFolder) -> Section {
        if let existing = target.directPages { return existing }
        let direct = Section(id: target.id, title: target.title)
        target.owner.sections.insert(direct, at: 0)
        return direct
    }

    mutating func addFolder(_ folder: Section, parentID: String?) throws {
        guard let parentID else {
            var json = folder.json
            let direct = folder.pages.isEmpty ? [] : [Section(id: folder.id, title: folder.title, pages: folder.pages)]
            json["sections"] = .array((direct + folder.children).map(\.json))
            notebooks.append(Notebook(json))
            return
        }
        let parent = try self.folder(parentID)
        if let nested = parent.folder { nested.children.append(folder) }
        else { parent.owner.sections.append(folder) }
    }

    func parentID(of target: WorkspaceFolder) -> String? {
        guard target.folder != nil else { return nil }
        return target.owner.allSections.first { parent in parent.children.contains { $0.id == target.id } }?.id ?? target.owner.id
    }

    mutating func removeFolder(_ id: String) throws -> Section {
        let target = try folder(id)
        if let nested = target.folder {
            if let parent = target.owner.allSections.first(where: { $0.children.contains { $0.id == id } }) {
                parent.children.removeAll { $0.id == id }
            } else { target.owner.sections.removeAll { $0.id == id } }
            return nested
        }
        notebooks.removeAll { $0.id == id }
        return materialize(target)
    }

    func materialize(_ target: WorkspaceFolder) -> Section {
        if let nested = target.folder { return nested }
        var json = target.owner.json
        json["pages"] = .array((target.directPages?.pages ?? []).map(\.json))
        json["children"] = .array(target.children.map(\.json))
        return Section(json)
    }

    static func loadAssets(_ directory: URL) throws -> [String: Data] {
        guard FileManager.default.fileExists(atPath: directory.path) else { return [:] }
        let entries = try FileManager.default.contentsOfDirectory(at: directory, includingPropertiesForKeys: [.isRegularFileKey, .isSymbolicLinkKey])
        var assets = [String: Data]()
        for entry in entries {
            let values = try entry.resourceValues(forKeys: [.isRegularFileKey, .isSymbolicLinkKey])
            guard values.isRegularFile == true, values.isSymbolicLink != true else { continue }
            assets[entry.lastPathComponent] = try Data(contentsOf: entry, options: .mappedIfSafe)
        }
        return assets
    }

    /// Materializes a shared PDF source when copying a page or making its archive independent.
    static func archiveSnapshot(_ page: Page, from source: String, assigningOwner id: String, store: CanonicalStore) throws
        -> (JSON, PageDocument, [String: Data]) {
        var meta = page.json
        var document = try store.loadPage(notebook: source, page: page.id)
        var assets = try Self.loadAssets(store.assetDirectory(page: page.id))
        let sourceName = meta["pdfPage"]["sourceAssetName"].string
        let oldName = sourceName.isEmpty ? meta["pdfSourceAssetName"].string : sourceName
        let oldOwner = meta["pdfPage"]["sourceOwnerPageId"].string
        if !oldName.isEmpty {
            let origin = oldOwner.isEmpty ? page.id : oldOwner
            let from = try store.assetURL(oldName, document: document, owner: origin)
            let data = try Data(contentsOf: from, options: .mappedIfSafe)
            let filename = assets[oldName] != nil && origin != page.id ? JSON.id("source") + ".pdf" : oldName
            assets[filename] = data
            if !sourceName.isEmpty {
                meta["pdfPage"]["sourceOwnerPageId"] = .string(id)
                meta["pdfPage"]["sourceAssetName"] = .string(filename)
            }
            if !meta["pdfSourceAssetName"].string.isEmpty { meta["pdfSourceAssetName"] = .string(filename) }
            if filename != oldName {
                document.objects = document.objects.map { item in
                    var item = item
                    if item["sourceAssetName"].string == oldName { item["sourceAssetName"] = .string(filename) }
                    return item
                }
            }
        }
        return (meta, document, assets)
    }

    mutating func copyPage(_ page: Page, from source: String, to owner: String, store: CanonicalStore) throws -> Page {
        let id = JSON.id("page")
        let snapshot = try Self.archiveSnapshot(page, from: source, assigningOwner: id, store: store)
        var (meta, document) = (snapshot.0, snapshot.1)
        let assets = snapshot.2
        for object in document.objects {
            for field in ["assetName", "sourceAssetName"] {
                let name = object[field].string
                if !name.isEmpty, assets[name] == nil { throw MojianError.invalid("复制需要可用的附件：\(name)") }
            }
        }
        meta["id"] = .string(id)
        document.json["pageId"] = .string(id); document.json["notebookId"] = .string(owner); document.json["revision"] = .number(0)
        newPages.append(document); newAssets[id] = assets
        return Page(meta)
    }

    mutating func copyFolder(_ folder: Section, from source: String, to owner: String?, store: CanonicalStore) throws -> Section {
        let id = JSON.id("folder"), notebook = owner ?? id
        let copied = Section(folder.json)
        copied.id = id
        copied.pages = try folder.pages.map { try copyPage($0, from: source, to: notebook, store: store) }
        copied.children = try folder.children.map { try copyFolder($0, from: source, to: notebook, store: store) }
        return copied
    }
}

@MainActor extension DesktopSession {
    func destinationFolders(for node: NavNode, operation: FolderTransfer) -> [(id: String, title: String)] {
        let excluded: Set<String>
        if case .folder(let id) = node, let source = Self.folderLocation(id, in: notebooks) {
            excluded = Set([id] + source.descendants.map(\.id))
        } else { excluded = [] }
        var choices = [(String, String)]()
        func add(_ folder: WorkspaceFolder, prefix: String) {
            guard !excluded.contains(folder.id) else { return }
            let title = prefix + folder.title
            choices.append((folder.id, title))
            for nested in folder.children { add(WorkspaceFolder(owner: folder.owner, folder: nested), prefix: title + " › ") }
        }
        for owner in notebooks { add(WorkspaceFolder(owner: owner, folder: nil), prefix: "") }
        let tree = WorkspaceTree(notebooks: notebooks)
        if operation == .move {
            switch node {
            case .folder(let id):
                if let source = Self.folderLocation(id, in: notebooks), let parent = tree.parentID(of: source) { choices.removeAll { $0.0 == parent } }
            case .page(let id):
                if let (_, folder, _) = pageLocation(id) { choices.removeAll { $0.0 == folder.id } }
            }
        }
        return choices
    }

    func canTransfer(_ node: NavNode, operation: FolderTransfer, to destination: String?) -> Bool {
        let tree = WorkspaceTree(notebooks: notebooks)
        if let destination, (try? tree.folder(destination)) == nil { return false }
        switch node {
        case .page(let id):
            guard let destination, let (_, folder, _) = pageLocation(id), operation != .merge else { return false }
            return operation != .move || folder.id != destination
        case .folder(let id):
            guard let folder = Self.folderLocation(id, in: notebooks), id != destination,
                  !folder.descendants.contains(where: { $0.id == destination }) else { return false }
            if operation == .merge { return destination != nil }
            return operation != .move || tree.parentID(of: folder) != destination
        }
    }

    func transfer(_ node: NavNode, operation: FolderTransfer, to destinationID: String?) throws {
        try editTree { tree in
            let target = try destinationID.map { try tree.folder($0) }
            switch node {
            case .page(let id):
                guard let target, operation != .merge else { throw MojianError.invalid("请选择此页面的目标文件夹") }
                let (owner, folder, page) = try tree.page(id)
                if operation == .move {
                    guard folder.id != target.id else { return }
                    folder.pages.removeAll { $0.id == id }
                    tree.directPages(target).pages.append(page)
                } else {
                    let copied = try tree.copyPage(page, from: owner.id, to: target.owner.id, store: store)
                    tree.directPages(target).pages.append(copied)
                }
            case .folder(let id):
                let source = try tree.folder(id)
                if let target {
                    guard target.id != id, !source.descendants.contains(where: { $0.id == target.id }) else {
                        throw MojianError.invalid("目标不能是源文件夹或其子文件夹")
                    }
                }
                switch operation {
                case .move:
                    guard tree.parentID(of: source) != destinationID else { return }
                    let moved = try tree.removeFolder(id)
                    try tree.addFolder(moved, parentID: destinationID)
                case .copy:
                    let contents = tree.materialize(source)
                    let copied = try tree.copyFolder(contents, from: source.owner.id, to: target?.owner.id, store: store)
                    try tree.addFolder(copied, parentID: destinationID)
                    tree.selectedFolderID = copied.id
                case .merge:
                    guard let target else { throw MojianError.invalid("请选择合并目标文件夹") }
                    let merged = try tree.removeFolder(id)
                    if !merged.pages.isEmpty { tree.directPages(target).pages.append(contentsOf: merged.pages) }
                    if let folder = target.folder { folder.children.append(contentsOf: merged.children) }
                    else { target.owner.sections.append(contentsOf: merged.children) }
                    if selectedFolder?.id == id { tree.selectedFolderID = target.id }
                }
                tree.expandedFolderID = destinationID
            }
        }
    }
}
