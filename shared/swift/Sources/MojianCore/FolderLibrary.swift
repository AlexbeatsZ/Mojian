import Foundation
import CryptoKit
import Darwin

/// Names of the v3 folder library (docs/design/folder-library.md); the same rules as tools/folder-library/convert.mjs,
/// Windows FolderNames and Android FolderNames, so one title maps to one file name on every device.
public enum FolderNames {
    public static let pageExtension = ".mojian"
    public static let descriptor = ".mojian-folder.json"
    public static let hiddenRoot = ".mojian"
    private static let fullWidth: [Unicode.Scalar: String] = ["\\": "＼", "/": "／", ":": "：", "*": "＊", "?": "？",
                                                             "\"": "＂", "<": "＜", ">": "＞", "|": "｜"]

    public static func storable(_ title: String?) -> String {
        var text = ""
        for scalar in (title ?? "").unicodeScalars {
            if scalar.value < 0x20 || scalar.value == 0x7f { continue }
            if let mapped = fullWidth[scalar] { text += mapped } else { text.unicodeScalars.append(scalar) }
        }
        var name = text.trimmingCharacters(in: .whitespacesAndNewlines)
        if name.hasPrefix(".") { name = "．" + name.dropFirst() }
        name = name.replacingOccurrences(of: "^(con|prn|aux|nul|com[0-9]|lpt[0-9])(?=\\.|$)", with: "$1_",
                                         options: [.regularExpression, .caseInsensitive])
        name = name.replacingOccurrences(of: "(?:\\.(tmp-)|-(sync-conflict-))", with: "_$1$2",
                                         options: [.regularExpression, .caseInsensitive])
        if ["_migration", "_backup", "_backups", "desktop.ini", "thumbs.db"].contains(name.lowercased()) { name = "_" + name }
        return fit(name.isEmpty ? "无标题" : name, affix: "")
    }

    private static func fit(_ base: String, affix: String) -> String {
        var prefix = String.UnicodeScalarView()
        var units = affix.utf16.count, bytes = affix.utf8.count
        for scalar in base.unicodeScalars.prefix(120) {
            let text = String(scalar)
            if units + text.utf16.count > 240 || bytes + text.utf8.count > 246 { break }
            prefix.append(scalar)
            units += text.utf16.count
            bytes += text.utf8.count
        }
        while let last = prefix.last, CharacterSet.whitespacesAndNewlines.contains(last) { prefix.removeLast() }
        var name = String(prefix)
        if name.hasSuffix(".") { name = String(name.dropLast()) + (bytes + 2 <= 246 ? "．" : "_") }
        return name.replacingOccurrences(of: "\\.(tmp|previous)$", with: "_$1", options: [.regularExpression, .caseInsensitive])
    }

    /// Explorer-style de-duplication, case-insensitive across the pages and folders of one parent.
    public static func unique(_ base: String, suffix: String, taken: inout Set<String>) -> String {
        var n = 1
        while true {
            let affix = n == 1 ? suffix : " (\(n))" + suffix
            let candidate = fit(base, affix: affix) + affix
            if taken.insert(candidate.lowercased()).inserted { return candidate }
            n += 1
        }
    }

    /// True when `name` already stores `title`, possibly with a de-duplication suffix.
    public static func represents(_ name: String, title: String?, suffix: String = "") -> Bool {
        guard name.hasSuffix(suffix) else { return false }
        let stem = String(name.dropLast(suffix.count)), base = storable(title)
        if stem == title || name == fit(base, affix: suffix) + suffix { return true }
        guard let match = stem.range(of: " \\(([0-9]+)\\)$", options: .regularExpression),
              let number = Int32(stem[match].dropFirst(2).dropLast()), number >= 2 else { return false }
        return String(stem[..<match.lowerBound]) == fit(base, affix: " (\(number))" + suffix)
    }
}

/// Fractional ordering keys, a port of rocicorp/fractional-indexing (CC0-1.0); compared ordinally.
public enum FractionalIndex {
    private static let digits = Array("0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz")
    private static let zero: Character = "0"
    private static func index(_ c: Character) -> Int { digits.firstIndex(of: c) ?? -1 }

    private static func midpoint(_ a: [Character], _ b: [Character]?) -> [Character] {
        if let b, !b.isEmpty {
            var n = 0
            while (n < a.count ? a[n] : zero) == b[n] { n += 1 }
            if n > 0 { return Array(b[0..<n]) + midpoint(a.count > n ? Array(a[n...]) : [], Array(b[n...])) }
        }
        let digitA = a.isEmpty ? 0 : index(a[0])
        let digitB = b.map { index($0[0]) } ?? digits.count
        if digitB - digitA > 1 { return [digits[Int((0.5 * Double(digitA + digitB)).rounded())]] }
        if let b, b.count > 1 { return [b[0]] }
        return [digits[digitA]] + midpoint(a.count > 1 ? Array(a[1...]) : [], nil)
    }
    private static func integerLength(_ head: Character) -> Int? {
        guard let v = head.asciiValue else { return nil }
        if v >= 97 && v <= 122 { return Int(v) - 97 + 2 }
        if v >= 65 && v <= 90 { return 90 - Int(v) + 2 }
        return nil
    }
    private static func integerPart(_ key: [Character]) -> [Character]? {
        guard let first = key.first, let length = integerLength(first), length <= key.count else { return nil }
        return Array(key[0..<length])
    }
    private static let smallest = Array("A" + String(repeating: "0", count: 26))

    public static func isValid(_ key: String?) -> Bool {
        guard let key, !key.isEmpty else { return false }
        let chars = Array(key)
        guard chars != smallest, chars.allSatisfy({ index($0) >= 0 }), let integer = integerPart(chars) else { return false }
        return chars.count == integer.count || chars.last != zero
    }
    private static func increment(_ x: [Character]) -> [Character]? {
        let head = x[0]; var d = Array(x[1...]); var carry = true; var i = d.count - 1
        while carry && i >= 0 {
            let next = index(d[i]) + 1
            if next == digits.count { d[i] = zero } else { d[i] = digits[next]; carry = false }
            i -= 1
        }
        if !carry { return [head] + d }
        if head == "Z" { return ["a", zero] }
        if head == "z" { return nil }
        let next = Character(Unicode.Scalar(head.asciiValue! + 1))
        if next > "a" { d.append(zero) } else { d.removeLast() }
        return [next] + d
    }
    private static func decrement(_ x: [Character]) -> [Character]? {
        let head = x[0]; var d = Array(x[1...]); var borrow = true; var i = d.count - 1
        while borrow && i >= 0 {
            let next = index(d[i]) - 1
            if next == -1 { d[i] = digits.last! } else { d[i] = digits[next]; borrow = false }
            i -= 1
        }
        if !borrow { return [head] + d }
        if head == "a" { return ["Z", digits.last!] }
        if head == "A" { return nil }
        let next = Character(Unicode.Scalar(head.asciiValue! - 1))
        if next < "Z" { d.append(digits.last!) } else { d.removeLast() }
        return [next] + d
    }

    /// A key strictly between `a` and `b`; nil is unbounded.
    public static func between(_ a: String?, _ b: String?) -> String {
        precondition(a == nil || isValid(a), "invalid order key")
        precondition(b == nil || isValid(b), "invalid order key")
        precondition(a == nil || b == nil || a! < b!, "order keys out of order")
        guard let a else {
            guard let b else { return "a0" }
            let kb = Array(b), ib = integerPart(kb)!
            if ib == smallest { return String(ib + midpoint([], Array(kb[ib.count...]))) }
            if ib.count < kb.count { return String(ib) }
            return String(decrement(ib)!)
        }
        let ka = Array(a), ia = integerPart(ka)!
        guard let b else {
            if let next = increment(ia) { return String(next) }
            return String(ia + midpoint(Array(ka[ia.count...]), nil))
        }
        let kb = Array(b), ib = integerPart(kb)!
        if ia == ib { return String(ia + midpoint(Array(ka[ia.count...]), Array(kb[ib.count...]))) }
        let next = increment(ia)!
        return String(next) < b ? String(next) : String(ia + midpoint(Array(ka[ia.count...]), nil))
    }

    /// Keys for `ordered`, keeping every still-increasing existing key so a move rewrites only the moved items.
    public static func assign(_ ordered: [String], existing: [String: String]) -> [String: String] {
        var result = [String: String](), previous: String?
        for (i, id) in ordered.enumerated() {
            if let key = existing[id], isValid(key), previous == nil || key > previous! { previous = key; result[id] = key; continue }
            var next: String?
            for later in ordered[(i + 1)...] {
                if let key = existing[later], isValid(key), previous == nil || key > previous! { next = key; break }
            }
            let assigned = between(previous, next)
            previous = assigned; result[id] = assigned
        }
        return result
    }
}

/// `{"version":3,"id","sortKey","page":{…},"content":{…}}`; writers always put `page` before `content`, so listing a
/// library reads only the bytes before `content`.
public enum PageFileFormat {
    public struct Head: Equatable { public var version: Int; public var id: String?; public var sortKey: String?; public var page: JSON }

    /// Offset of the top-level `"content"` key, or nil.
    static func contentOffset(_ bytes: UnsafeRawBufferPointer) -> Int? {
        var depth = 0, i = 0, expectKey = false
        let quote = UInt8(ascii: "\""), backslash = UInt8(ascii: "\\")
        let key = Array("content".utf8)
        while i < bytes.count {
            let c = bytes[i]
            if c == quote {
                let start = i; i += 1
                var escaped = false
                while i < bytes.count {
                    let s = bytes[i]
                    if escaped { escaped = false } else if s == backslash { escaped = true } else if s == quote { break }
                    i += 1
                }
                if depth == 1 && expectKey {
                    if i - start - 1 == key.count && zip(key, bytes[(start + 1)..<i]).allSatisfy({ $0 == $1 }) { return start }
                    expectKey = false
                }
            } else if c == UInt8(ascii: "{") || c == UInt8(ascii: "[") {
                depth += 1; if depth == 1 { expectKey = true }
            } else if c == UInt8(ascii: "}") || c == UInt8(ascii: "]") {
                depth -= 1
            } else if c == UInt8(ascii: ",") && depth == 1 { expectKey = true }
            i += 1
        }
        return nil
    }

    /// Bytes before the `"content"` key (ending in its comma), or nil when the file has no content after a head.
    public static func headPrefix(_ data: Data) -> Data? {
        guard let offset = data.withUnsafeBytes(contentOffset), offset > 1 else { return nil }
        return data.prefix(offset)
    }

    public static func readHead(_ url: URL) throws -> Head {
        let data = try Data(contentsOf: url, options: .alwaysMapped)
        if var prefix = headPrefix(data) {
            while let last = prefix.last, last == UInt8(ascii: ",") || last == 0x20 || last == 0x0a || last == 0x0d || last == 0x09 { prefix.removeLast() }
            prefix.append(UInt8(ascii: "}"))
            if let head = try? JSON.read(prefix) { return Self.head(head) }
        }
        return head(try JSON.read(data))
    }
    private static func head(_ json: JSON) -> Head {
        guard case .object = json else { return Head(version: 0, id: nil, sortKey: nil, page: .null) }
        return Head(version: Int(json["version"].number()), id: json["id"].string.isEmpty ? nil : json["id"].string,
                    sortKey: json["sortKey"].string.isEmpty ? nil : json["sortKey"].string, page: json["page"])
    }

    public static func compose(id: String, sortKey: String, page: JSON, content: Data) throws -> Data {
        var data = Data("{\"version\":3,\"id\":".utf8)
        data += try JSON.string(id).data(); data += Data(",\"sortKey\":".utf8); data += try JSON.string(sortKey).data()
        data += Data(",\"page\":".utf8); data += try (page == .null ? JSON.object([:]) : page).data()
        data += Data(",\"content\":".utf8); data += content; data += Data("}".utf8)
        return data
    }
    /// New content under the head bytes as another device wrote them.
    public static func recompose(prefix: Data, content: Data) -> Data {
        var data = prefix; data += Data("\"content\":".utf8); data += content; data += Data("}".utf8)
        return data
    }
}

/// The v3 folder library as the v2-shaped library JSON (`{"version":2,"notebooks":[…]}`) the models understand.
/// Applying turns a changed library into folder operations. Read-only navigation derives display IDs where needed;
/// writable navigation reports damaged canonical identities before saving or synchronizing.
public final class FolderLibrary: @unchecked Sendable {
    public struct Index {
        public var folders = [String: String]()     // notebook/section id -> relative folder
        public var pages = [String: String]()       // page id -> relative file
        public var keys = [String: String]()        // item id -> sortKey
        var pageMeta = [String: JSON]()             // page id -> stored "page" object
        var folderMeta = [String: JSON]()           // folder id -> descriptor extras
        public var pageOwner = [String: String]()   // page id -> notebook id
        var pageObjects = [String: JSON]()          // relative page file -> page node
        var duplicates = [(String, String)]()
    }
    public let root: URL
    public let readOnly: Bool
    public private(set) var index = Index()
    private var indexed = false
    private let fm = FileManager.default
    /// Removal of a page file or folder the library no longer lists; macOS moves it to the Trash.
    public var discard: (URL) throws -> Void = { try FileManager.default.removeItem(at: $0) }
    public private(set) var recovered = [String]()

    public init(root: URL, readOnly: Bool) { self.root = root; self.readOnly = readOnly }

    public func url(_ relative: String) -> URL {
        relative.split(separator: "/").reduce(root) { $0.appendingPathComponent(String($1)) }
    }
    private func combine(_ parent: String, _ name: String) -> String { parent.isEmpty ? name : parent + "/" + name }
    public func relative(_ url: URL) -> String {
        let base = root.path, path = url.path
        return path.hasPrefix(base + "/") ? String(path.dropFirst(base.count + 1)) : path
    }
    public func pendingURL(_ pageId: String) throws -> URL { url("\(FolderNames.hiddenRoot)/pending/\(try WorkspaceStore.safe(pageId)).json") }
    public func assetDirectory(_ pageId: String) throws -> URL { url("\(FolderNames.hiddenRoot)/assets/\(try WorkspaceStore.safe(pageId))") }
    public func pageURL(_ pageId: String) throws -> URL? { try ensureIndex(); return index.pages[pageId].map(url) }
    public func ensureIndex() throws { if !indexed { _ = try read() } }

    /// Where the previous version of a library file is kept: under `.mojian/previous`, never beside a page.
    public func previousURL(_ file: URL) -> URL {
        let r = relative(file)
        return r.hasPrefix(FolderNames.hiddenRoot + "/") || r.hasPrefix("/") ? URL(fileURLWithPath: file.path + ".previous")
            : url("\(FolderNames.hiddenRoot)/previous/\(r).previous")
    }

    /// True when `root` holds a folder library.
    public static func isLibrary(_ root: URL) -> Bool {
        let fm = FileManager.default
        if (try? WorkspacePaths.identity(root.appendingPathComponent(FolderNames.hiddenRoot)))?.isDirectory == true { return true }
        return ((try? fm.contentsOfDirectory(atPath: root.path)) ?? []).contains { name in
            guard !name.hasPrefix("."), let file = try? WorkspacePaths.checked(name + "/" + FolderNames.descriptor, in: root),
                  (try? WorkspacePaths.identity(file))?.isRegular == true,
                  let bytes = try? Data(contentsOf: file), let json = try? JSON.read(bytes) else { return false }
            return json["version"].number() == 3 && Self.safe(json["id"].string)
        }
    }

    // MARK: Reading

    private struct FolderRead { var id: String; var name: String; var extras: JSON; var folders: [FolderRead]; var pages: [String] }

    public func read() throws -> JSON {
        try CanonicalStore.requireStructureReady(root)
        if !readOnly, let page = try fm.contentsOfDirectory(atPath: root.path).first(where: {
            !$0.hasPrefix(".") && $0.hasSuffix(FolderNames.pageExtension) && isRegular(url($0))
        }) { throw MojianError.invalid("页面必须位于文件夹：\(page)") }
        var next = Index()
        recovered = []
        let notebooks = try readFolders("", &next, notebook: nil)
        try resolveDuplicates(&next)
        index = next; indexed = true
        return .object(["version": .number(2), "notebooks": .array(notebooks.map(notebookJSON))])
    }
    private func merged(_ extras: JSON, _ values: [String: JSON]) -> JSON {
        var result = extras.dictionary; for (k, v) in values { result[k] = v }; return .object(result)
    }
    private func notebookJSON(_ folder: FolderRead) -> JSON {
        var sections = folder.folders.map(sectionJSON)
        if !folder.pages.isEmpty {
            sections.insert(.object(["id": .string(folder.id), "title": .string(folder.name), "children": .array([]),
                                     "pages": .array(folder.pages.compactMap { index.pageObjects[$0] })]), at: 0)
        }
        return merged(folder.extras, ["id": .string(folder.id), "title": .string(folder.name), "sections": .array(sections)])
    }
    private func sectionJSON(_ folder: FolderRead) -> JSON {
        merged(folder.extras, ["id": .string(folder.id), "title": .string(folder.name), "children": .array(folder.folders.map(sectionJSON)),
                               "pages": .array(folder.pages.compactMap { index.pageObjects[$0] })])
    }
    private func isDirectory(_ url: URL) -> Bool {
        guard let a = try? fm.attributesOfItem(atPath: url.path) else { return false }
        return a[.type] as? FileAttributeType == .typeDirectory
    }
    private func isRegular(_ url: URL) -> Bool {
        guard let a = try? fm.attributesOfItem(atPath: url.path) else { return false }
        return a[.type] as? FileAttributeType == .typeRegular
    }
    /// Stable display identity for an external item that has no canonical ID.
    private func newId(_ prefix: String, relative: String) -> String {
        let digest = SHA256.hash(data: Data(relative.utf8)).map { String(format: "%02x", $0) }.joined()
        return "\(prefix)-\(digest.prefix(32))"
    }
    private static func safe(_ id: String) -> Bool { (try? WorkspaceStore.safe(id)) != nil }

    private func readDescriptor(_ file: URL) throws -> JSON {
        _ = try WorkspacePaths.checked(file, in: root)
        guard isRegular(file) else { return .object([:]) }
        if let json = try? JSON.read(Data(contentsOf: file)), json["version"].number() == 3 { return json }
        recovered.append(relative(file))
        if let previous = try? WorkspacePaths.checked(previousURL(file), in: root), isRegular(previous),
           let json = try? JSON.read(Data(contentsOf: previous)), json["version"].number() == 3 {
            return json
        }
        if readOnly { return .object([:]) }
        throw MojianError.invalid("目录描述文件无效：\(relative(file))")
    }

    private func readFolders(_ relative: String, _ index: inout Index, notebook: String?) throws -> [FolderRead] {
        let directory = relative.isEmpty ? root : url(relative)
        var result = [FolderRead]()
        for name in try fm.contentsOfDirectory(atPath: directory.path).sorted() where !name.hasPrefix(".") {
            let folder = directory.appendingPathComponent(name)
            guard isDirectory(folder) else { continue }
            let childRelative = combine(relative, name)
            let descriptorFile = folder.appendingPathComponent(FolderNames.descriptor)
            if !readOnly, try WorkspacePaths.identity(descriptorFile) == nil {
                if try containsCanonicalNotes(folder) { throw MojianError.invalid("缺少目录描述文件：\(childRelative)") }
                continue
            }
            let descriptor = try readDescriptor(descriptorFile)
            var id = descriptor["id"].string
            if id.isEmpty || index.folders[id] != nil || !Self.safe(id) {
                guard readOnly else { throw MojianError.invalid("目录标识重复或无效：\(childRelative)") }
                id = newId("folder", relative: childRelative)
            }
            index.folders[id] = childRelative
            var extras = descriptor.dictionary
            for key in ["version", "id", "sortKey"] { extras.removeValue(forKey: key) }
            index.folderMeta[id] = .object(extras)
            let key = descriptor["sortKey"].string
            index.keys[id] = FractionalIndex.isValid(key) ? key : ""
            let owner = notebook ?? id
            let children = try readFolders(childRelative, &index, notebook: owner)
            let pages = try readPages(childRelative, &index, notebook: owner)
            result.append(FolderRead(id: id, name: name, extras: .object(extras), folders: children, pages: pages))
        }
        assignMissingKeys(result.map { ($0.id, $0.name) }, &index)
        return result.sorted { (index.keys[$0.id]!, $0.name) < (index.keys[$1.id]!, $1.name) }
    }

    private func containsCanonicalNotes(_ directory: URL) throws -> Bool {
        for name in try fm.contentsOfDirectory(atPath: directory.path) {
            if name == FolderNames.descriptor || (!name.hasPrefix(".") && name.hasSuffix(FolderNames.pageExtension)) { return true }
            if !name.hasPrefix(".") {
                let child = directory.appendingPathComponent(name)
                if isDirectory(child), try containsCanonicalNotes(child) { return true }
            }
        }
        return false
    }

    private func readPages(_ relative: String, _ index: inout Index, notebook: String) throws -> [String] {
        var pages = [(String, String)]()   // relative file, title
        for name in try fm.contentsOfDirectory(atPath: url(relative).path).sorted()
        where name.hasSuffix(FolderNames.pageExtension) && !name.hasPrefix(".") {
            let file = url(relative).appendingPathComponent(name)
            guard isRegular(file) else { continue }
            // A corrupt page keeps its place through the previous version's head; loading it recovers the content.
            let previous = try? WorkspacePaths.checked(previousURL(file), in: root)
            let head = (try? PageFileFormat.readHead(file)) ?? previous.flatMap { try? PageFileFormat.readHead($0) }
            let relativeFile = combine(relative, name)
            guard let head, head.version == 3 else {
                if readOnly { continue }
                throw MojianError.invalid("页面头无效：\(relativeFile)")
            }
            var id = head.id ?? ""
            if !id.isEmpty && Self.safe(id) && index.pages[id] != nil {
                guard readOnly else { throw MojianError.invalid("页面标识重复：\(relativeFile)") }
                index.duplicates.append((relativeFile, id))
                id = newId("page", relative: relativeFile)
            } else if id.isEmpty || !Self.safe(id) {
                guard readOnly else { throw MojianError.invalid("页面标识无效：\(relativeFile)") }
                id = newId("page", relative: relativeFile)
            }
            let meta: JSON = head.page == .null ? .object([:]) : head.page
            let title = String(name.dropLast(FolderNames.pageExtension.count))
            index.pages[id] = relativeFile; index.pageOwner[id] = notebook; index.pageMeta[id] = meta
            index.keys[id] = FractionalIndex.isValid(head.sortKey) ? head.sortKey! : ""
            index.pageObjects[relativeFile] = merged(meta, ["id": .string(id), "title": .string(title)])
            pages.append((relativeFile, title))
        }
        let ids = pages.map { index.pageObjects[$0.0]!["id"].string }
        assignMissingKeys(zip(ids, pages.map(\.1)).map { ($0, $1) }, &index)
        return pages.sorted { a, b in
            let ka = index.keys[index.pageObjects[a.0]!["id"].string]!, kb = index.keys[index.pageObjects[b.0]!["id"].string]!
            return (ka, a.1) < (kb, b.1)
        }.map(\.0)
    }

    private func assignMissingKeys(_ items: [(String, String)], _ index: inout Index) {
        var last = items.compactMap { index.keys[$0.0] }.filter { !$0.isEmpty }.max()
        for (id, _) in items.sorted(by: { $0.1 < $1.1 }) where (index.keys[id] ?? "").isEmpty {
            let key = FractionalIndex.between(last, nil); index.keys[id] = key; last = key
        }
    }

    /// The file the previous index knew keeps a duplicated id (otherwise the older file); the copy gets a new id.
    private func resolveDuplicates(_ next: inout Index) throws {
        for (copyPath, originalId) in next.duplicates {
            let firstPath = next.pages[originalId]!
            let copyId = next.pageObjects[copyPath]!["id"].string
            let copyWins = index.pages[originalId].map { $0 == copyPath } ?? (created(url(copyPath)) < created(url(firstPath)))
            if copyWins {
                next.pageObjects[firstPath]!["id"] = .string(copyId); next.pageObjects[copyPath]!["id"] = .string(originalId)
                next.pages[originalId] = copyPath; next.pages[copyId] = firstPath
                swap(&next.pageMeta, originalId, copyId); swap(&next.keys, originalId, copyId); swap(&next.pageOwner, originalId, copyId)
            }
        }
        next.duplicates.removeAll()
    }
    private func swap<V>(_ map: inout [String: V], _ a: String, _ b: String) {
        let first = map.removeValue(forKey: a), second = map.removeValue(forKey: b)
        if let second { map[a] = second }
        if let first { map[b] = first }
    }
    private func created(_ url: URL) -> Date {
        let a = try? fm.attributesOfItem(atPath: url.path)
        return (a?[.creationDate] as? Date) ?? (a?[.modificationDate] as? Date) ?? .distantPast
    }

    /// Folder names, page files and descriptor stamps; page saves change only content and never look structural.
    func signature() throws -> String {
        var hasher = SHA256()
        func walk(_ directory: URL, _ relative: String) throws {
            for name in try fm.contentsOfDirectory(atPath: directory.path).sorted() {
                if name.hasPrefix(".") && name != FolderNames.descriptor { continue }
                let entry = directory.appendingPathComponent(name), path = combine(relative, name)
                if isDirectory(entry) { hasher.update(data: Data("D \(path)\n".utf8)); try walk(entry, path) }
                else if name == FolderNames.descriptor {
                    let a = try fm.attributesOfItem(atPath: entry.path)
                    let size = (a[.size] as? NSNumber)?.int64Value ?? 0
                    let inode = (a[.systemFileNumber] as? NSNumber)?.uint64Value ?? 0
                    let modified = (a[.modificationDate] as? Date)?.timeIntervalSince1970 ?? 0
                    hasher.update(data: Data("F \(path) \(size):\(inode):\(modified)\n".utf8))
                } else if name.hasSuffix(FolderNames.pageExtension) { hasher.update(data: Data("P \(path)\n".utf8)) }
            }
        }
        try walk(root, "")
        return hasher.finalize().map { String(format: "%02x", $0) }.joined()
    }

    // MARK: Applying a changed library

    private struct Placement { var id: String; var title: String; var isPage: Bool; var parent: String?; var owner: String; var json: JSON }
    private static let navigation = ["expanded", "focusedSectionId", "selectedPageSectionId", "selectedPageId", "pagePaneMode", "activeNotebookId"]

    /// Applies the complete candidate and related page/asset changes as one local transaction.
    func apply(_ library: JSON, content: [String: Data] = [:], newAssets: [String: [String: Data]] = [:],
               beforeWrite: (String, URL) throws -> Void = { _, _ in },
               afterWrite: (String, URL) throws -> Void = { _, _ in }) throws {
        guard !readOnly else { throw MojianError.invalid("当前笔记库为只读") }
        try ensureIndex()
        let placements = try placements(in: library)
        let wanted = Set(placements.map(\.id))
        let pageIDs = Set(placements.filter(\.isPage).map(\.id))
        guard Set(content.keys).isSubset(of: pageIDs), Set(newAssets.keys).isSubset(of: pageIDs) else {
            throw MojianError.invalid("修改包含没有目录位置的页面或附件")
        }
        let keys = ordering(for: placements)
        let names = try names(for: placements)
        var paths = [String: String]()
        for item in placements {
            let parent = item.parent.flatMap { paths[$0] } ?? ""
            let path = combine(parent, names[item.id]!)
            let old = item.isPage ? index.pages[item.id] : index.folders[item.id]
            let limitPath = item.isPage ? path : combine(path, FolderNames.descriptor)
            guard path == old || limitPath.utf16.count < 1000 else { throw MojianError.invalid("笔记目录层级过深：\(path)") }
            paths[item.id] = path
        }
        let existingPages = index.pages
        let existingFolders = index.folders
        let assetOwners = Set(placements.filter(\.isPage).map { $0.json["pdfPage"]["sourceOwnerPageId"].string }.filter { !$0.isEmpty })
        let removedPages = existingPages.filter { !wanted.contains($0.key) }.sorted { $0.value < $1.value }
        let removedFolders = existingFolders.filter { !wanted.contains($0.key) }
        let oldOwners = Set(index.pageMeta.values.map { $0["pdfPage"]["sourceOwnerPageId"].string }.filter(Self.safe))
        let unneededOwners = oldOwners.subtracting(assetOwners).subtracting(pageIDs).subtracting(Set(removedPages.map(\.key)))
        let changedPages = placements.filter { item in
            item.isPage && (existingPages[item.id] != paths[item.id] || content[item.id] != nil ||
                index.pageMeta[item.id] != .object(metadata(for: item)) || index.keys[item.id] != keys[item.id])
        }
        // Validate the original page identities before renaming any directory that contains them.
        for (id, relative) in removedPages + changedPages.compactMap({ item in existingPages[item.id].map { (item.id, $0) } }) {
            let file = try WorkspacePaths.checked(relative, in: root)
            guard isRegular(file) else { throw MojianError.invalid("页面文件已移动或删除：\(relative)") }
            try beforeWrite(id, file)
        }
        var next = Index()
        next.keys = keys
        var staged = [String: URL]()
        var backups = [String: URL]()
        let transaction = try FolderTransaction(root: root)
        do {
            for (id, relative) in removedPages {
                try transaction.retainDeleted(url(relative))
                try transaction.retainDeleted(previousURL(url(relative)))
                if !assetOwners.contains(id) { try transaction.retainDeleted(assetDirectory(id)) }
            }
            for id in unneededOwners { try transaction.retainDeleted(assetDirectory(id)) }
            let independentMoves = placements.compactMap { item -> (id: String, path: String)? in
                guard let old = item.isPage ? existingPages[item.id] : existingFolders[item.id] else { return nil }
                let oldParent = parentPath(old), targetParent = item.parent == nil ? "" : item.parent.flatMap { existingFolders[$0] }
                return oldParent != targetParent || pathName(old) != names[item.id] ? (item.id, old) : nil
            }
            let operations = independentMoves + removedFolders.map { ($0.key, $0.value) }
            for (id, old) in operations.sorted(by: { $0.path.count > $1.path.count }) {
                let source = url(old)
                if removedFolders[id] != nil {
                    let entries = try fm.contentsOfDirectory(atPath: source.path)
                    try transaction.retainDeleted(source, offerToTrash: entries.allSatisfy { $0 == FolderNames.descriptor || $0 == ".DS_Store" })
                } else {
                    let destination = try transaction.stage()
                    try transaction.move(source, to: destination)
                    staged[id] = destination
                }
            }
            // Recovery content follows every moved page and folder descriptor, including inherited renames.
            for item in placements {
                let old = item.isPage ? existingPages[item.id] : existingFolders[item.id]
                guard let old, old != paths[item.id] else { continue }
                let previous = previousURL(url(item.isPage ? old : combine(old, FolderNames.descriptor)))
                _ = try WorkspacePaths.checked(previous, in: root)
                if try WorkspacePaths.identity(previous) != nil {
                    let destination = try transaction.stage()
                    try transaction.move(previous, to: destination)
                    backups[item.id] = destination
                }
            }
            for id in newAssets.keys.sorted() {
                for (name, data) in newAssets[id]!.sorted(by: { $0.key < $1.key }) {
                    let target = try assetDirectory(id).appendingPathComponent(WorkspaceStore.safe(name))
                    _ = try WorkspacePaths.checked(target, in: root)
                    guard try WorkspacePaths.identity(target) == nil else { throw MojianError.invalid("资源文件已存在：\(name)") }
                    try transaction.replace(data, at: target)
                }
            }
            for item in placements {
                let relative = paths[item.id]!, target = url(relative), key = keys[item.id]!
                if let source = staged[item.id] { try transaction.move(source, to: target) }
                if !item.isPage, existingFolders[item.id] == nil {
                    _ = try WorkspacePaths.checked(target, in: root)
                    guard try WorkspacePaths.identity(target) == nil else { throw MojianError.invalid("文件夹目标已占用：\(relative)") }
                    try transaction.ensureDirectory(target)
                }
                let file = item.isPage ? target : target.appendingPathComponent(FolderNames.descriptor)
                if let backup = backups[item.id] {
                    let previous = previousURL(file)
                    try transaction.ensureDirectory(previous.deletingLastPathComponent())
                    try transaction.retainDeleted(previous)
                    try transaction.move(backup, to: previous)
                }
                let meta = metadata(for: item)
                if item.isPage {
                    if existingPages[item.id] == nil || content[item.id] != nil || index.pageMeta[item.id] != .object(meta) || index.keys[item.id] != key {
                        try writePageHead(item, target: file, key: key, meta: .object(meta), content: content[item.id], transaction: transaction)
                    }
                    next.pages[item.id] = relative
                    next.pageOwner[item.id] = item.owner
                    next.pageMeta[item.id] = .object(meta)
                    next.pageObjects[relative] = item.json
                } else {
                    if existingFolders[item.id] == nil || index.folderMeta[item.id] != .object(meta) || index.keys[item.id] != key {
                        var json = meta
                        json["version"] = .number(3); json["id"] = .string(item.id); json["sortKey"] = .string(key)
                        let valid = (try? JSON.read(Data(contentsOf: file)))?["version"].number() == 3
                        try transaction.replace(JSON.object(json).data(), at: file, previous: valid ? previousURL(file) : nil)
                    }
                    next.folders[item.id] = relative
                    next.folderMeta[item.id] = .object(meta)
                }
            }
            let marker = try WorkspacePaths.checked(FolderTransaction.emptyLibrary, in: root)
            if next.folders.isEmpty {
                if (try? Data(contentsOf: marker)) != FolderTransaction.emptyLibraryData {
                    try transaction.replace(FolderTransaction.emptyLibraryData, at: marker)
                }
            } else if try WorkspacePaths.identity(marker) != nil {
                try transaction.move(marker, to: transaction.stage())
            }
            for item in changedPages { try afterWrite(item.id, url(paths[item.id]!)) }
            try transaction.commit()
        } catch {
            try FolderTransaction.recover(root)
            throw error
        }
        index = next
        indexed = true
        transaction.cleanDeleted(using: discard)
    }

    private func placements(in library: JSON) throws -> [Placement] {
        func array(_ value: JSON) throws -> [JSON] {
            guard case .array(let items) = value else { throw MojianError.invalid("笔记目录快照无效") }
            return items
        }
        var result = [Placement]()
        var seen = Set<String>()
        func add(_ json: JSON, isPage: Bool, parent: String?, owner: String) throws {
            let id = json["id"].string
            guard Self.safe(id), seen.insert(id).inserted else { throw MojianError.invalid("笔记库中存在重复或无效标识") }
            result.append(Placement(id: id, title: json["title"].string, isPage: isPage, parent: parent, owner: owner, json: json))
        }
        func addSection(_ section: JSON, parent: String, owner: String, topLevel: Bool) throws {
            let id = section["id"].string
            let children = try array(section["children"])
            if !topLevel || id != owner { try add(section, isPage: false, parent: parent, owner: owner) }
            else if !children.isEmpty { throw MojianError.invalid("根目录的页面适配项不能包含文件夹") }
            for page in try array(section["pages"]) { try add(page, isPage: true, parent: id, owner: owner) }
            for child in children { try addSection(child, parent: id, owner: owner, topLevel: false) }
        }
        for notebook in try array(library["notebooks"]) {
            let id = notebook["id"].string
            try add(notebook, isPage: false, parent: nil, owner: id)
            var direct = false
            for section in try array(notebook["sections"]) {
                if section["id"].string == id {
                    guard !direct else { throw MojianError.invalid("同一文件夹的直属页面重复") }
                    direct = true
                }
                try addSection(section, parent: id, owner: id, topLevel: true)
            }
        }
        guard result.allSatisfy({ $0.isPage ? index.folders[$0.id] == nil : index.pages[$0.id] == nil }) else {
            throw MojianError.invalid("目录和页面不能共用标识")
        }
        return result
    }

    private func ordering(for placements: [Placement]) -> [String: String] {
        let groups = Dictionary(grouping: placements) { "\($0.parent ?? "")|\($0.isPage)" }
        var keys = [String: String]()
        for group in groups.values { keys.merge(FractionalIndex.assign(group.map(\.id), existing: index.keys)) { $1 } }
        return keys
    }

    private func names(for placements: [Placement]) throws -> [String: String] {
        let managed = Set(index.pages.values).union(index.folders.values)
        let parents = Dictionary(grouping: placements) { $0.parent ?? "" }
        var names = [String: String]()
        for (parent, items) in parents {
            let relative = parent.isEmpty ? "" : index.folders[parent]
            var taken: Set<String> = [FolderNames.descriptor]
            if let relative {
                let directory = relative.isEmpty ? root : try WorkspacePaths.checked(relative, in: root)
                for name in try fm.contentsOfDirectory(atPath: directory.path) where !managed.contains(combine(relative, name)) {
                    taken.insert(name.lowercased())
                }
            }
            for item in items {
                let suffix = item.isPage ? FolderNames.pageExtension : ""
                let current = item.isPage ? index.pages[item.id] : index.folders[item.id]
                if let current, parentPath(current) == relative, FolderNames.represents(pathName(current), title: item.title, suffix: suffix),
                   taken.insert(pathName(current).lowercased()).inserted {
                    names[item.id] = pathName(current)
                }
            }
            for item in items where names[item.id] == nil {
                names[item.id] = FolderNames.unique(FolderNames.storable(item.title), suffix: item.isPage ? FolderNames.pageExtension : "", taken: &taken)
            }
        }
        return names
    }

    private func parentPath(_ path: String) -> String { path.split(separator: "/").dropLast().joined(separator: "/") }
    private func pathName(_ path: String) -> String { String(path.split(separator: "/").last ?? "") }

    private func metadata(for item: Placement) -> [String: JSON] {
        var result = item.json.dictionary
        let keys = item.isPage ? ["id", "title"] : ["id", "title", "sections", "children", "pages"] + Self.navigation
        for key in keys { result.removeValue(forKey: key) }
        return result
    }

    private func writePageHead(_ item: Placement, target: URL, key: String, meta: JSON, content: Data?, transaction: FolderTransaction) throws {
        let target = try WorkspacePaths.checked(target, in: root)
        let previous = try WorkspacePaths.checked(previousURL(target), in: root)
        let current = try WorkspacePaths.identity(target)
        if index.pages[item.id] == nil, current != nil { throw MojianError.invalid("页面目标已占用：\(relative(target))") }
        let original = current?.isRegular == true ? try Data(contentsOf: target) : nil
        let originalHead = original.flatMap(PageFileFormat.headPrefix)
        let originalBody = original.flatMap { pageBody($0, id: item.id, owner: item.owner) }
        let data: Data
        if let content, let originalHead, originalBody != nil, index.keys[item.id] == key, index.pageMeta[item.id] == meta {
            data = PageFileFormat.recompose(prefix: originalHead, content: content)
        } else {
            let body: Data
            if let content { body = content }
            else if let originalBody { body = originalBody }
            else if original != nil {
                guard let saved = (try? Data(contentsOf: previous)).flatMap({ pageBody($0, id: item.id, owner: item.owner) }) else {
                    throw MojianError.invalid("无法恢复页面内容：\(relative(target))")
                }
                body = saved
            } else {
                let pending = try WorkspacePaths.checked(pendingURL(item.id), in: root)
                body = isRegular(pending) ? try Data(contentsOf: pending) : try PageDocument(notebook: item.owner, page: item.id).json.data()
            }
            data = try PageFileFormat.compose(id: item.id, sortKey: key, page: meta, content: body)
        }
        if original != nil, originalBody == nil { try transaction.retainDeleted(target) }
        try transaction.replace(data, at: target, previous: originalBody == nil ? nil : previous)
        let pending = try WorkspacePaths.checked(pendingURL(item.id), in: root)
        if isRegular(pending) { try transaction.move(pending, to: transaction.stage()) }
    }

    private func pageBody(_ data: Data, id: String, owner: String) -> Data? {
        func valid(_ json: JSON) -> Bool {
            guard case .object = json else { return false }
            var content = json
            content["pageId"] = .string(id)
            content["notebookId"] = .string(owner)
            return (try? PageDocument(content)) != nil
        }
        if let prefix = PageFileFormat.headPrefix(data),
           prefix.count + "\"content\"".utf8.count < data.count,
           let colon = data.suffix(from: prefix.count + "\"content\"".utf8.count).firstIndex(of: UInt8(ascii: ":")),
           let end = data.lastIndex(where: { ![0x20, 0x09, 0x0a, 0x0d].contains($0) }), colon < end, data[end] == UInt8(ascii: "}") {
            let body = data[(colon + 1)..<end]
            if let json = try? JSON.read(body), valid(json) { return body }
        }
        guard let json = try? JSON.read(data), valid(json["content"]) else { return nil }
        return try? json["content"].data()
    }

    /// Durable replace that keeps the replaced bytes as the previous version.
    func atomic(_ data: Data, to file: URL, keepPrevious: Bool, exclusive: Bool = false) throws {
        guard !readOnly else { throw MojianError.invalid("当前笔记库为只读") }
        let file = try WorkspacePaths.checked(file, in: root)
        if let identity = try WorkspacePaths.identity(file), !identity.isRegular { throw MojianError.invalid("只能写入普通文件") }
        try fm.createDirectory(at: file.deletingLastPathComponent(), withIntermediateDirectories: true)
        let temp = try WorkspacePaths.checked("\(FolderNames.hiddenRoot)/tmp/\(UUID().uuidString).tmp", in: root)
        try fm.createDirectory(at: temp.deletingLastPathComponent(), withIntermediateDirectories: true)
        defer { try? fm.removeItem(at: temp) }
        try FolderTransaction.write(data, to: temp)
        if keepPrevious, isRegular(file) {
            let previous = try WorkspacePaths.checked(previousURL(file), in: root)
            try fm.createDirectory(at: previous.deletingLastPathComponent(), withIntermediateDirectories: true)
            let backup = try WorkspacePaths.checked("\(FolderNames.hiddenRoot)/tmp/\(UUID().uuidString).previous", in: root)
            defer { try? fm.removeItem(at: backup) }
            try fm.copyItem(at: file, to: backup)
            guard Darwin.rename(backup.path, previous.path) == 0 else { throw WorkspacePaths.error() }
        }
        let result = exclusive ? renamex_np(temp.path, file.path, UInt32(RENAME_EXCL)) : Darwin.rename(temp.path, file.path)
        guard result == 0 else { throw WorkspacePaths.error() }
    }
}
