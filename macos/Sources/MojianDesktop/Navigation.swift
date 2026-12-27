import AppKit
import MojianCore

/// A visible folder. A top-level folder's direct pages use an internal section with its ID.
struct WorkspaceFolder {
    let owner: Notebook
    let folder: Section?

    var id: String { folder?.id ?? owner.id }
    var title: String { folder?.title ?? owner.title }
    var children: [Section] { folder?.children ?? owner.sections.filter { $0.id != owner.id } }
    var directPages: Section? { folder ?? owner.sections.first { $0.id == owner.id } }
    var descendants: [Section] { children.flatMap(\.all) }
    var hasTreeChildren: Bool { !children.isEmpty || !(directPages?.pages.isEmpty ?? true) }
}

/// Unified single-tree row matching the Windows/Android Shale-style overlay file tree.
enum TreeRow {
    case folder(WorkspaceFolder, depth: Int, colorIndex: Int)
    case page(Notebook, Section, Page, depth: Int)
}

/// IDs keep actions associated with the same item if a native sheet spans a reload.
enum NavNode { case folder(String), page(String) }

/// Draw-based navigation row; avoids per-row Auto Layout for libraries with hundreds of pages.
@MainActor final class PaneRowView: NSView {
    enum Kind { case folder, header, page }
    struct Model {
        var kind = Kind.page, title = "", subtitle = "", depth = 0, accent = Palette.accent
        var expanded = false, hasChildren = false, selected = false, pdf = false
    }
    var model = Model() {
        didSet {
            needsDisplay = true
            setAccessibilityLabel(model.title)
            setAccessibilityCustomActions(model.hasChildren ? [NSAccessibilityCustomAction(name: model.expanded ? "收起" : "展开") { [weak self] in
                self?.onClick?(true, false)
                return self != nil
            }] : nil)
        }
    }
    var onClick: ((_ chevron: Bool, _ double: Bool) -> Void)?
    var onMenu: (() -> NSMenu?)?
    private var hovering = false, tracking: NSTrackingArea?
    override var isFlipped: Bool { true }
    override func acceptsFirstMouse(for event: NSEvent?) -> Bool { true }
    override func updateTrackingAreas() {
        if let tracking { removeTrackingArea(tracking) }
        let area = NSTrackingArea(rect: .zero, options: [.mouseEnteredAndExited, .activeInKeyWindow, .inVisibleRect], owner: self)
        addTrackingArea(area); tracking = area; super.updateTrackingAreas()
    }
    override func mouseEntered(with event: NSEvent) { hovering = true; needsDisplay = true }
    override func mouseExited(with event: NSEvent) { hovering = false; needsDisplay = true }
    private var chevron: CGRect {
        guard model.kind == .folder else { return .zero }
        return CGRect(x: 6 + CGFloat(model.depth) * 14, y: 0, width: 22, height: bounds.height)
    }
    override func mouseDown(with event: NSEvent) {
        let p = convert(event.locationInWindow, from: nil)
        onClick?(model.hasChildren && chevron.contains(p), event.clickCount >= 2)
    }
    override func menu(for event: NSEvent) -> NSMenu? { onMenu?() }
    override func accessibilityPerformPress() -> Bool { onClick?(false, false); return true }
    override func draw(_ dirtyRect: NSRect) {
        let m = model
        let box = CGRect(x: 5, y: 1, width: bounds.width - 10, height: bounds.height - 2)
        switch m.kind {
        case .folder:
            if m.selected {
                Palette.selected.setFill()
                NSBezierPath(roundedRect: box, xRadius: 8, yRadius: 8).fill()
            } else if hovering {
                Palette.hover.setFill()
                NSBezierPath(roundedRect: box, xRadius: 8, yRadius: 8).fill()
            }
            if m.hasChildren { drawChevron(in: chevron, expanded: m.expanded, color: Palette.secondary) }
            let iconX = chevron.maxX
            let folderIcon = FluentIcon.symbol("folder", size: 15, tint: m.selected ? Palette.accent : Palette.secondary)
            folderIcon.draw(in: CGRect(x: iconX, y: (bounds.height - 15) / 2, width: 15, height: 15),
                            from: .zero, operation: .sourceOver, fraction: 1, respectFlipped: true, hints: nil)
            let textX = iconX + 20
            line(m.title, in: CGRect(x: textX, y: 0, width: box.maxX - textX - 6, height: bounds.height),
                 font: m.selected ? WorkspaceFont.emphasizedLabel : WorkspaceFont.label,
                 color: m.selected ? Palette.accent : Palette.text)
        case .header:
            Palette.surface.setFill(); NSBezierPath(roundedRect: box, xRadius: 6, yRadius: 6).fill()
            let x = box.minX + 9 + CGFloat(m.depth) * 13
            line(m.title, in: CGRect(x: x, y: box.minY, width: box.maxX - x - 8, height: box.height), font: WorkspaceFont.emphasizedDetail, color: Palette.secondary)
        case .page:
            if m.selected {
                Palette.selected.setFill()
                NSBezierPath(roundedRect: box, xRadius: 8, yRadius: 8).fill()
            } else if hovering {
                Palette.hover.setFill()
                NSBezierPath(roundedRect: box, xRadius: 8, yRadius: 8).fill()
            }
            let x = 14 + CGFloat(m.depth) * 14
            let pageIcon = FluentIcon.image("document_page", size: 15, tint: m.selected ? Palette.accent : Palette.secondary)
            pageIcon.draw(in: CGRect(x: x, y: (bounds.height - 15) / 2, width: 15, height: 15),
                          from: .zero, operation: .sourceOver, fraction: 1, respectFlipped: true, hints: nil)
            let textX = x + 20, right = box.maxX - (m.pdf ? 32 : 8)
            if m.subtitle.isEmpty {
                line(m.title, in: CGRect(x: textX, y: box.minY, width: right - textX, height: box.height),
                     font: m.selected ? WorkspaceFont.emphasizedLabel : WorkspaceFont.label,
                     color: m.selected ? Palette.accent : Palette.text)
            } else {
                line(m.title, in: CGRect(x: textX, y: box.minY + 4, width: right - textX, height: 18),
                     font: m.selected ? WorkspaceFont.emphasizedLabel : WorkspaceFont.label,
                     color: m.selected ? Palette.accent : Palette.text)
                line(m.subtitle, in: CGRect(x: textX, y: box.minY + 24, width: right - textX, height: 15),
                     font: WorkspaceFont.detail, color: Palette.secondary)
            }
            if m.pdf {
                line("PDF", in: CGRect(x: box.maxX - 30, y: box.minY, width: 26, height: box.height),
                     font: WorkspaceFont.emphasizedDetail, color: Palette.muted, center: true)
            }
        }
    }
    private func line(_ text: String, in rect: CGRect, font: NSFont, color: NSColor, center: Bool = false) {
        guard rect.width > 4 else { return }
        let style = NSMutableParagraphStyle(); style.lineBreakMode = .byTruncatingTail; style.alignment = center ? .center : .left
        let height = ceil(font.ascender - font.descender + font.leading)
        (text as NSString).draw(with: CGRect(x: rect.minX, y: rect.midY - height / 2, width: rect.width, height: height), options: [.usesLineFragmentOrigin, .truncatesLastVisibleLine],
                                attributes: [.font: font, .foregroundColor: color, .paragraphStyle: style])
    }
    /// One Fluent chevron rotated for expansion; font glyphs would change baseline and center.
    private func drawChevron(in rect: CGRect, expanded: Bool, color: NSColor) {
        guard let c = NSGraphicsContext.current?.cgContext else { return }
        let image = FluentIcon.image("chevron_right", size: 15, tint: color)
        c.saveGState(); c.translateBy(x: rect.midX, y: rect.midY); if expanded { c.rotate(by: .pi / 2) }
        image.draw(in: CGRect(x: -7.5, y: -7.5, width: 15, height: 15), from: .zero, operation: .sourceOver, fraction: 1, respectFlipped: true, hints: nil)
        c.restoreGState()
    }
}

/// Virtualized row list used by the unified overlay tree and page search.
@MainActor final class PaneList: NSObject, NSTableViewDataSource, NSTableViewDelegate {
    let table = NSTableView()
    let scroll = NSScrollView()
    var count: () -> Int = { 0 }
    var height: (Int) -> CGFloat = { _ in 36 }
    var configure: (PaneRowView, Int) -> Void = { _, _ in }
    init(background: NSColor, label: String, hideScroller: Bool = false) {
        super.init()
        let column = NSTableColumn(identifier: .init("row")); column.resizingMask = .autoresizingMask
        table.addTableColumn(column); table.headerView = nil; table.style = .plain
        table.backgroundColor = background; table.selectionHighlightStyle = .none; table.focusRingType = .none
        table.intercellSpacing = .zero; table.rowSizeStyle = .custom; table.columnAutoresizingStyle = .uniformColumnAutoresizingStyle
        table.dataSource = self; table.delegate = self; table.setAccessibilityLabel(label)
        scroll.documentView = table; scroll.hasVerticalScroller = true; scroll.autohidesScrollers = true; scroll.scrollerStyle = .overlay
        if hideScroller { scroll.verticalScroller?.alphaValue = 0 }
        scroll.drawsBackground = true; scroll.backgroundColor = background; scroll.borderType = .noBorder
        scroll.translatesAutoresizingMaskIntoConstraints = false
    }
    func numberOfRows(in tableView: NSTableView) -> Int { count() }
    func tableView(_ tableView: NSTableView, heightOfRow row: Int) -> CGFloat { height(row) }
    func tableView(_ tableView: NSTableView, shouldSelectRow row: Int) -> Bool { false }
    func tableView(_ tableView: NSTableView, viewFor tableColumn: NSTableColumn?, row: Int) -> NSView? {
        let view = tableView.makeView(withIdentifier: .init("pane-row"), owner: nil) as? PaneRowView ?? {
            let created = PaneRowView(); created.identifier = .init("pane-row"); return created
        }()
        configure(view, row); return view
    }
}

/// Top-right search surface. Matches page titles across every notebook without loading page files.
@MainActor final class SearchController: NSViewController, NSSearchFieldDelegate {
    private let field = NSSearchField()
    private let list = PaneList(background: .clear, label: "搜索结果")
    private let notebooks: [Notebook]
    private let open: (Notebook, Section, Page) -> Void
    private var results = [(Notebook, Section, Page)]()
    init(notebooks: [Notebook], open: @escaping (Notebook, Section, Page) -> Void) {
        self.notebooks = notebooks; self.open = open; super.init(nibName: nil, bundle: nil)
    }
    required init?(coder: NSCoder) { fatalError("init(coder:) is unavailable") }
    override func loadView() {
        let root = NSView(frame: CGRect(x: 0, y: 0, width: 360, height: 380))
        field.placeholderString = "搜索页面标题"; field.delegate = self; field.translatesAutoresizingMaskIntoConstraints = false
        field.setAccessibilityLabel("搜索页面标题")
        list.scroll.drawsBackground = false; list.table.backgroundColor = .clear
        list.count = { [weak self] in self?.results.count ?? 0 }
        list.height = { _ in 48 }
        list.configure = { [weak self] view, row in
            guard let self else { return }
            let (n, s, p) = results[row]
            view.model = .init(kind: .page, title: p.title.isEmpty ? "无标题页" : p.title, subtitle: s.id == n.id ? n.title : "\(n.title) › \(s.title)")
            view.onClick = { [weak self] _, _ in self?.open(n, s, p) }
            view.onMenu = nil
        }
        root.addSubview(field); root.addSubview(list.scroll)
        NSLayoutConstraint.activate([
            field.topAnchor.constraint(equalTo: root.topAnchor, constant: 12), field.leadingAnchor.constraint(equalTo: root.leadingAnchor, constant: 12),
            field.trailingAnchor.constraint(equalTo: root.trailingAnchor, constant: -12),
            list.scroll.topAnchor.constraint(equalTo: field.bottomAnchor, constant: 8), list.scroll.leadingAnchor.constraint(equalTo: root.leadingAnchor, constant: 4),
            list.scroll.trailingAnchor.constraint(equalTo: root.trailingAnchor, constant: -4), list.scroll.bottomAnchor.constraint(equalTo: root.bottomAnchor, constant: -6)
        ])
        view = root
    }
    override func viewDidAppear() { super.viewDidAppear(); view.window?.makeFirstResponder(field) }
    func controlTextDidChange(_ obj: Notification) {
        let query = field.stringValue.trimmingCharacters(in: .whitespacesAndNewlines)
        results = query.isEmpty ? [] : Array(notebooks.lazy.flatMap { n in n.allSections.lazy.flatMap { s in s.pages.lazy.filter { $0.title.localizedCaseInsensitiveContains(query) }.map { (n, s, $0) } } }.prefix(300))
        list.table.reloadData()
    }
    func control(_ control: NSControl, textView: NSTextView, doCommandBy selector: Selector) -> Bool {
        guard selector == #selector(NSResponder.insertNewline(_:)), let first = results.first else { return false }
        open(first.0, first.1, first.2); return true
    }
}

extension Page {
    /// Gray-pane subtitle: time for today's edits, otherwise the date (Windows `NotePage.Subtitle`).
    var paneSubtitle: String {
        let raw = json["updatedAt"].string.isEmpty ? json["createdAt"].string : json["updatedAt"].string
        guard raw.count >= 19 else { return "" }
        let parser = DateFormatter(); parser.locale = Locale(identifier: "en_US_POSIX"); parser.timeZone = TimeZone(identifier: "UTC")
        parser.dateFormat = "yyyy-MM-dd'T'HH:mm:ss"
        guard let date = parser.date(from: String(raw.prefix(19))) else { return "" }
        let output = DateFormatter(); output.dateFormat = Calendar.current.isDateInToday(date) ? "HH:mm" : "yyyy-MM-dd"
        return output.string(from: date)
    }
    var isPDF: Bool { AppearanceBridge.display(self).paper == "PDF" }
}
