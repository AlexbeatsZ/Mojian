import AppKit
import PDFKit
import UniformTypeIdentifiers
import MojianCore

enum RibbonTab: Int, CaseIterable {
    case home, insert, draw, view
    var title: String { ["开始", "插入", "绘图", "视图"][rawValue] }
}

/// Main note window matching the Windows/Android Material 3 layout:
/// ribbon tabs, icon ribbon, 34 pt navigation rail (`文件` + `设置`), single 196 pt Shale-style
/// overlay file tree (over the canvas without squeezing it), bottom floating zoom strip, full-page
/// floating toolbar, and direct in-place canvas text/title editing.
@MainActor final class MacWindow: NSWindowController, NSWindowDelegate, NSMenuItemValidation, NSToolbarDelegate, NSPopoverDelegate {
    let session: DesktopSession
    let canvas: NoteCanvas
    let sectionList = PaneList(background: Palette.sectionPane, label: "文件树", hideScroller: true)
    let ribbon = FillView(Palette.toolbar)
    let ribbonStack = NSStackView()
    private let rail = FillView(Palette.rail)
    private let sectionPane = FillView(Palette.sectionPane)
    private let canvasHost = FillView(Palette.workspace)
    private let statusBadge = FillView(Palette.toolbar)
    private let statusLabel = NSTextField(labelWithString: "")
    private let floatingZoomBar = PillView(Palette.toolbar, cornerRadius: 16)
    private let floatingToolbar = PillView(Palette.surface, cornerRadius: 13)
    let floatingToolStack = NSStackView()
    private let syncConflictBar = PillView(Palette.toolbar, cornerRadius: 12)
    private let syncConflictLabel = NSTextField(labelWithString: "")
    var tabButtons = [TabButton]()
    var tab = RibbonTab.draw
    private var treeRows = [TreeRow]()
    private(set) var fullPage = false
    private var transientSections = false
    private var railButtons = [RibbonButton]()
    private var floatingFileButton: RibbonButton!
    private var enterFullButton: RibbonButton!, exitFullButton: RibbonButton!
    var keyed = [String: RibbonButton]()
    var presetButtons = [String: RibbonButton]()
    var floatingPresetButtons = [String: RibbonButton]()
    var popover: NSPopover?
    var popoverPreset: String?
    var lastPopoverClose: (String, Date)?
    private var clipboard: (PageDocument, [String: Data], Int)?
    private var hierarchyClipboard: (node: NavNode, operation: FolderTransfer, changeCount: Int)?
    private var listTopConstraint: NSLayoutConstraint!
    private var sectionPaneTopConstraint: NSLayoutConstraint!
    private var conflictTopConstraint: NSLayoutConstraint!
    private var bodyTop: NSLayoutConstraint!, bodyTopFull: NSLayoutConstraint!
    var closeHandler: (() -> Void)?
    var sync: MacSyncController?
    var configuresSync = false
    var configureSync: (() -> Void)?

    init(session: DesktopSession, persistWindowFrame: Bool = true) {
        self.session = session; canvas = NoteCanvas(session: session)
        let window = NSWindow(contentRect: CGRect(x: 0, y: 0, width: 1280, height: 820), styleMask: [.titled, .closable, .miniaturizable, .resizable], backing: .buffered, defer: false)
        window.minSize = CGSize(width: 960, height: 600); window.title = "墨笺"
        window.titlebarAppearsTransparent = true; window.titleVisibility = .hidden; window.backgroundColor = Palette.chrome
        window.tabbingMode = .disallowed; window.appearance = NSAppearance(named: .darkAqua)
        super.init(window: window); window.delegate = self
        if persistWindowFrame { window.setFrameAutosaveName("MojianMacMainWindow") }; window.center()
        let toolbar = NSToolbar(identifier: "MojianRibbonTabs"); toolbar.delegate = self; toolbar.displayMode = .iconOnly; toolbar.allowsUserCustomization = false
        window.toolbar = toolbar; window.toolbarStyle = .unifiedCompact
        buildContent()
        session.changed = { [weak self] in self?.refresh() }
        session.onError = { [weak self] in self?.showError($0) }
        canvas.viewportChanged = { [weak self] in self?.updateZoomLabel() }
        canvas.selectionChanged = { [weak self] in self?.updateRibbonState() }
        canvas.editText = { [weak self] item, point in self?.canvas.beginInlineTextEdit(item: item, at: point) }
        canvas.renameTitle = { [weak self] newTitle in self?.run { try self?.session.renamePage(newTitle) } }
        selectTab(.draw); layoutChrome(); refresh(reloadTree: true)
        window.setContentSize(CGSize(width: 1280, height: 800))
    }
    required init?(coder: NSCoder) { fatalError("init(coder:) is unavailable") }

    // MARK: Title-bar ribbon tabs
    func toolbarDefaultItemIdentifiers(_ toolbar: NSToolbar) -> [NSToolbarItem.Identifier] { [.init("tabs"), .flexibleSpace] }
    func toolbarAllowedItemIdentifiers(_ toolbar: NSToolbar) -> [NSToolbarItem.Identifier] { toolbarDefaultItemIdentifiers(toolbar) }
    func toolbar(_ toolbar: NSToolbar, itemForItemIdentifier itemIdentifier: NSToolbarItem.Identifier, willBeInsertedIntoToolbar flag: Bool) -> NSToolbarItem? {
        guard itemIdentifier.rawValue == "tabs" else { return nil }
        if tabButtons.isEmpty { tabButtons = RibbonTab.allCases.map { t in TabButton(title: t.title) { [weak self] in self?.selectTab(t) } } }
        for (index, button) in tabButtons.enumerated() { button.isSelected = index == tab.rawValue }
        let item = NSToolbarItem(itemIdentifier: itemIdentifier)
        let stack = NSStackView(views: tabButtons); stack.spacing = 2; stack.setAccessibilityLabel("功能区选项卡")
        item.view = stack; item.label = "功能区"; return item
    }

    // MARK: Layout
    private func buildContent() {
        let content = FillView(Palette.workspace)
        ribbon.top = true; ribbon.bottom = true
        ribbonStack.orientation = .horizontal; ribbonStack.alignment = .centerY; ribbonStack.spacing = 0
        ribbonStack.translatesAutoresizingMaskIntoConstraints = false; ribbon.addSubview(ribbonStack)

        // Persistent 34pt left rail: 文件 + 设置 (matching Windows NavigationRail).
        rail.right = true
        let filesRailBtn = RibbonButton(icon: "notebook", tip: "文件（折叠或展开文件树）", size: NSSize(width: 30, height: 34), iconSize: 19) { [weak self] _ in self?.toggleSidebar(nil) }
        let settingsRailBtn = RibbonButton(symbol: "gearshape", tip: "设置", size: NSSize(width: 30, height: 34), iconSize: 17) { _ in
            NSApp.sendAction(#selector(MacApplication.showPreferences(_:)), to: nil, from: nil)
        }
        railButtons = [filesRailBtn, settingsRailBtn]
        let railStack = NSStackView(views: railButtons); railStack.orientation = .vertical; railStack.spacing = 4
        railStack.translatesAutoresizingMaskIntoConstraints = false; rail.addSubview(railStack)

        // Unified 196pt overlay file tree (overlays canvasHost without squeezing the canvas).
        sectionPane.right = true
        let addSection = RibbonButton(symbol: "folder.badge.plus", tip: "新建文件夹", size: NSSize(width: 30, height: 30), iconSize: 16) { [weak self] b in self?.showAddMenu(b) }
        let addPage = RibbonButton(symbol: "doc.badge.plus", tip: "新建页面", size: NSSize(width: 30, height: 30), iconSize: 16) { [weak self] _ in self?.newPage(nil) }
        let collapseAll = RibbonButton(symbol: "rectangle.compress.vertical", tip: "全部折叠", size: NSSize(width: 30, height: 30), iconSize: 15) { [weak self] _ in
            self?.session.collapseAllFolders()
            self?.refresh()
        }
        keyed["addSection"] = addSection; keyed["addPage"] = addPage; keyed["collapseAll"] = collapseAll
        let treeHeader = NSStackView(views: [addSection, addPage, collapseAll])
        treeHeader.orientation = .horizontal; treeHeader.spacing = 2; treeHeader.translatesAutoresizingMaskIntoConstraints = false
        sectionPane.addSubview(treeHeader); sectionPane.addSubview(sectionList.scroll)
        listTopConstraint = sectionList.scroll.topAnchor.constraint(equalTo: sectionPane.topAnchor, constant: 40)
        NSLayoutConstraint.activate([
            treeHeader.trailingAnchor.constraint(equalTo: sectionPane.trailingAnchor, constant: -6),
            treeHeader.topAnchor.constraint(equalTo: sectionPane.topAnchor, constant: 5),
            listTopConstraint,
            sectionList.scroll.leadingAnchor.constraint(equalTo: sectionPane.leadingAnchor),
            sectionList.scroll.trailingAnchor.constraint(equalTo: sectionPane.trailingAnchor, constant: -1),
            sectionList.scroll.bottomAnchor.constraint(equalTo: sectionPane.bottomAnchor)
        ])
        configureLists()

        // Canvas + overlays inside canvasHost.
        canvas.translatesAutoresizingMaskIntoConstraints = false; canvasHost.addSubview(canvas)
        canvasHost.addSubview(sectionPane)

        let search = RibbonButton(icon: "search", tip: "搜索页面", size: NSSize(width: 34, height: 34), iconSize: 19) { [weak self] b in self?.showSearch(b) }
        enterFullButton = RibbonButton(icon: "full_screen_maximize", tip: "进入整页视图", size: NSSize(width: 34, height: 34), iconSize: 15) { [weak self] _ in self?.toggleFullPage(nil) }
        exitFullButton = RibbonButton(icon: "full_screen_minimize", tip: "退出整页视图", size: NSSize(width: 34, height: 34), iconSize: 15) { [weak self] _ in self?.toggleFullPage(nil) }
        for b in [search, enterFullButton!, exitFullButton!] { b.resting = Palette.canvasAction; b.cornerRadius = 10 }
        let actions = NSStackView(views: [search, enterFullButton, exitFullButton]); actions.spacing = 4; actions.translatesAutoresizingMaskIntoConstraints = false

        floatingFileButton = RibbonButton(icon: "notebook", tip: "文件", size: NSSize(width: 34, height: 34), iconSize: 18) { [weak self] _ in self?.toggleSidebar(nil) }
        floatingFileButton.resting = Palette.canvasAction; floatingFileButton.cornerRadius = 10

        floatingToolStack.orientation = .horizontal; floatingToolStack.alignment = .centerY; floatingToolStack.spacing = 2
        floatingToolStack.translatesAutoresizingMaskIntoConstraints = false
        floatingToolbar.addSubview(floatingToolStack)

        // Bottom-center floating zoom strip (matching Windows FloatingZoomBar).
        let zOut = RibbonButton(icon: "zoom_out", tip: "缩小 25%", size: NSSize(width: 32, height: 32), iconSize: 17) { [weak self] _ in self?.zoomOut(nil) }
        let zPct = RibbonButton(text: "100%", tip: "显示比例", size: NSSize(width: 58, height: 32)) { [weak self] b in self?.showZoomPresets(b) }
        let zIn = RibbonButton(icon: "zoom_in", tip: "放大 25%", size: NSSize(width: 32, height: 32), iconSize: 17) { [weak self] _ in self?.zoomIn(nil) }
        let zLock = RibbonButton(symbol: "lock.open", tip: "锁定显示比例", size: NSSize(width: 32, height: 32), iconSize: 16) { [weak self] _ in
            guard let self else { return }
            session.settings.pinchLocked.toggle(); session.savePreferences(); updateRibbonState()
        }
        keyed["floatingZoom"] = zPct; keyed["floatingZoomLock"] = zLock
        let zoomStack = NSStackView(views: [zOut, zPct, zIn, zLock]); zoomStack.orientation = .horizontal; zoomStack.spacing = 2
        zoomStack.translatesAutoresizingMaskIntoConstraints = false
        floatingZoomBar.addSubview(zoomStack)

        // Inline top-center sync conflict banner (matching Windows SyncConflictBar).
        syncConflictLabel.font = WorkspaceFont.label; syncConflictLabel.textColor = Palette.warning
        let reviewConflictBtn = RibbonButton(text: "处理冲突", tip: "查看并处理同步冲突", size: NSSize(width: 68, height: 28)) { [weak self] _ in self?.reviewSyncConflict(nil) }
        reviewConflictBtn.resting = Palette.surface; reviewConflictBtn.cornerRadius = 8
        let conflictStack = NSStackView(views: [syncConflictLabel, reviewConflictBtn]); conflictStack.orientation = .horizontal; conflictStack.spacing = 8
        conflictStack.translatesAutoresizingMaskIntoConstraints = false
        syncConflictBar.addSubview(conflictStack)
        syncConflictBar.isHidden = true

        statusBadge.top = true; statusBadge.left = true
        statusLabel.font = WorkspaceFont.detail; statusLabel.lineBreakMode = .byTruncatingTail; statusLabel.textColor = Palette.secondary; statusLabel.translatesAutoresizingMaskIntoConstraints = false
        statusBadge.addSubview(statusLabel)

        for v in [actions, floatingFileButton!, floatingToolbar, syncConflictBar, floatingZoomBar, statusBadge] as [NSView] {
            canvasHost.addSubview(v)
        }

        sectionPaneTopConstraint = sectionPane.topAnchor.constraint(equalTo: canvasHost.topAnchor)
        conflictTopConstraint = syncConflictBar.topAnchor.constraint(equalTo: canvasHost.topAnchor, constant: 8)
        NSLayoutConstraint.activate([
            canvas.leadingAnchor.constraint(equalTo: canvasHost.leadingAnchor), canvas.trailingAnchor.constraint(equalTo: canvasHost.trailingAnchor),
            canvas.topAnchor.constraint(equalTo: canvasHost.topAnchor), canvas.bottomAnchor.constraint(equalTo: canvasHost.bottomAnchor),

            sectionPane.leadingAnchor.constraint(equalTo: canvasHost.leadingAnchor),
            sectionPane.widthAnchor.constraint(equalToConstant: 196),
            sectionPaneTopConstraint,
            sectionPane.bottomAnchor.constraint(equalTo: canvasHost.bottomAnchor),

            actions.topAnchor.constraint(equalTo: canvasHost.topAnchor, constant: 7), actions.trailingAnchor.constraint(equalTo: canvasHost.trailingAnchor, constant: -7),
            floatingFileButton.topAnchor.constraint(equalTo: canvasHost.topAnchor, constant: 7), floatingFileButton.leadingAnchor.constraint(equalTo: canvasHost.leadingAnchor, constant: 7),

            floatingToolbar.topAnchor.constraint(equalTo: canvasHost.topAnchor, constant: 6),
            floatingToolbar.centerXAnchor.constraint(equalTo: canvasHost.centerXAnchor),
            floatingToolStack.leadingAnchor.constraint(equalTo: floatingToolbar.leadingAnchor, constant: 4),
            floatingToolStack.trailingAnchor.constraint(equalTo: floatingToolbar.trailingAnchor, constant: -4),
            floatingToolStack.topAnchor.constraint(equalTo: floatingToolbar.topAnchor, constant: 3),
            floatingToolStack.bottomAnchor.constraint(equalTo: floatingToolbar.bottomAnchor, constant: -3),

            conflictTopConstraint,
            syncConflictBar.centerXAnchor.constraint(equalTo: canvasHost.centerXAnchor),
            conflictStack.leadingAnchor.constraint(equalTo: syncConflictBar.leadingAnchor, constant: 10),
            conflictStack.trailingAnchor.constraint(equalTo: syncConflictBar.trailingAnchor, constant: -6),
            conflictStack.topAnchor.constraint(equalTo: syncConflictBar.topAnchor, constant: 4),
            conflictStack.bottomAnchor.constraint(equalTo: syncConflictBar.bottomAnchor, constant: -4),

            floatingZoomBar.centerXAnchor.constraint(equalTo: canvasHost.centerXAnchor),
            floatingZoomBar.bottomAnchor.constraint(equalTo: canvasHost.bottomAnchor, constant: -12),
            zoomStack.leadingAnchor.constraint(equalTo: floatingZoomBar.leadingAnchor, constant: 4),
            zoomStack.trailingAnchor.constraint(equalTo: floatingZoomBar.trailingAnchor, constant: -4),
            zoomStack.topAnchor.constraint(equalTo: floatingZoomBar.topAnchor, constant: 2),
            zoomStack.bottomAnchor.constraint(equalTo: floatingZoomBar.bottomAnchor, constant: -2),

            // Sync/save status: compact bottom-right overlay with zero right/bottom margin.
            statusBadge.trailingAnchor.constraint(equalTo: canvasHost.trailingAnchor),
            statusBadge.widthAnchor.constraint(lessThanOrEqualTo: canvasHost.widthAnchor), statusBadge.bottomAnchor.constraint(equalTo: canvasHost.bottomAnchor),
            statusLabel.leadingAnchor.constraint(equalTo: statusBadge.leadingAnchor, constant: 8), statusLabel.trailingAnchor.constraint(equalTo: statusBadge.trailingAnchor, constant: -8),
            statusLabel.topAnchor.constraint(equalTo: statusBadge.topAnchor, constant: 4), statusLabel.bottomAnchor.constraint(equalTo: statusBadge.bottomAnchor, constant: -4)
        ])

        let body = NSStackView(views: [rail, canvasHost]); body.orientation = .horizontal; body.spacing = 0; body.alignment = .top
        body.translatesAutoresizingMaskIntoConstraints = false
        content.addSubview(ribbon); content.addSubview(body)
        NSLayoutConstraint.activate([
            ribbon.topAnchor.constraint(equalTo: content.topAnchor), ribbon.leadingAnchor.constraint(equalTo: content.leadingAnchor), ribbon.trailingAnchor.constraint(equalTo: content.trailingAnchor),
            ribbon.heightAnchor.constraint(equalToConstant: 50),
            ribbonStack.leadingAnchor.constraint(equalTo: ribbon.leadingAnchor, constant: 8), ribbonStack.centerYAnchor.constraint(equalTo: ribbon.centerYAnchor),
            body.leadingAnchor.constraint(equalTo: content.leadingAnchor), body.trailingAnchor.constraint(equalTo: content.trailingAnchor), body.bottomAnchor.constraint(equalTo: content.bottomAnchor),
            rail.widthAnchor.constraint(equalToConstant: 34),
            railStack.topAnchor.constraint(equalTo: rail.topAnchor, constant: 6), railStack.centerXAnchor.constraint(equalTo: rail.centerXAnchor)
        ])
        bodyTop = body.topAnchor.constraint(equalTo: ribbon.bottomAnchor); bodyTopFull = body.topAnchor.constraint(equalTo: content.topAnchor)
        bodyTop.isActive = true
        for v in [rail, canvasHost] { v.heightAnchor.constraint(equalTo: body.heightAnchor).isActive = true }
        canvasHost.setContentHuggingPriority(.defaultLow, for: .horizontal)
        window?.contentView = content
    }

    private func layoutChrome() {
        window?.toolbar?.isVisible = !fullPage
        ribbon.isHidden = fullPage; rail.isHidden = fullPage
        bodyTop.isActive = !fullPage; bodyTopFull.isActive = fullPage
        sectionPane.isHidden = fullPage ? !transientSections : !session.showSectionPane
        sectionPaneTopConstraint.constant = fullPage ? 52 : 0
        conflictTopConstraint.constant = fullPage ? 52 : 8
        floatingFileButton.isHidden = !fullPage
        floatingToolbar.isHidden = !fullPage
        enterFullButton.isHidden = fullPage; exitFullButton.isHidden = !fullPage
        railButtons[0].isSelected = session.showSectionPane
        floatingFileButton.isSelected = transientSections
    }

    // MARK: Unified single-tree navigation
    private func configureLists() {
        sectionList.count = { [weak self] in self?.treeRows.count ?? 0 }
        sectionList.height = { [weak self] row in
            guard let self, row < treeRows.count else { return 36 }
            if case .page = treeRows[row] { return 34 }
            return 36
        }
        sectionList.configure = { [weak self] view, row in
            guard let self, row < treeRows.count else { return }
            switch treeRows[row] {
            case .folder(let target, let depth, let color):
                view.model = .init(kind: .folder, title: target.title, depth: depth, accent: Palette.sections[color],
                                   expanded: !session.isCollapsed(target.id), hasChildren: target.hasTreeChildren,
                                   selected: session.selectedFolder?.id == target.id)
                view.onClick = { [weak self] arrow, double in
                    guard let self else { return }
                    if arrow { session.toggleCollapsed(target.id); refresh() }
                    else if double && session.canManageFolders { promptRename(.folder(target.id)) }
                    else if session.selectFolder(target.id) { refresh() }
                }
                view.onMenu = { [weak self] in self?.contextMenu(.folder(target.id)) }
            case .page(_, _, let p, let depth):
                view.model = .init(kind: .page, title: p.title.isEmpty ? "无标题页" : p.title, subtitle: "",
                                   depth: depth, selected: p.id == session.page?.id, pdf: p.isPDF)
                view.onClick = { [weak self] _, double in
                    guard let self else { return }
                    if double && session.canManageFolders { promptRename(.page(p.id)) }
                    else { navigate(to: p.id) }
                }
                view.onMenu = { [weak self] in self?.contextMenu(.page(p.id)) }
            }
        }
    }

    private func rebuildRows() {
        treeRows = []
        func addFolder(_ folder: WorkspaceFolder, depth: Int, color: Int) {
            treeRows.append(.folder(folder, depth: depth, colorIndex: color))
            if !session.isCollapsed(folder.id) {
                for child in folder.children {
                    addFolder(WorkspaceFolder(owner: folder.owner, folder: child), depth: depth + 1, color: (color + 1) % Palette.sections.count)
                }
                if let direct = folder.directPages {
                    for p in direct.pages {
                        treeRows.append(.page(folder.owner, direct, p, depth: depth + 1))
                    }
                }
            }
        }
        for (i, owner) in session.notebooks.enumerated() {
            addFolder(WorkspaceFolder(owner: owner, folder: nil), depth: 0, color: i % Palette.sections.count)
        }
    }

    func navigate(to id: String, selectOwner: Bool = false) {
        guard let (_, folder, _) = session.pageLocation(id) else { return }
        run {
            canvas.commitInlineEditors()
            if canvas.hasActiveEdit { canvas.cancelOperation(nil) }
            try session.openPage(id)
            if selectOwner { session.selectFolder(folder.id) }
        }
    }

    var canApplySync: Bool {
        !canvas.hasActiveEdit && window?.attachedSheet == nil && NSApp.modalWindow == nil
            && (window?.firstResponder as? NSTextView)?.hasMarkedText() != true
    }

    func applySync(_ publish: () throws -> Void) throws {
        guard canApplySync, !session.dirty, session.saveError == nil else { throw SyncEditorBusy() }
        let oldPage = session.page?.id
        session.remember(canvas.viewport)
        do { try publish() }
        catch {
            if MacSync.incomingExists(root: session.store.root) { suspendForRecovery() }
            throw error
        }
        do { try session.reloadLibrary() }
        catch { suspendForRecovery(); throw error }
        canvas.rebind(resetViewport: oldPage != session.page?.id)
        refresh(reloadTree: true)
    }

    func suspendForRecovery() {
        if !session.needsSyncRecovery { session.suspendLibrary() }
        canvas.rebind(); refresh(reloadTree: true)
    }

    @objc func synchronize(_ sender: Any?) { sync?.request(manual: true) }
    func restoreWorkspace() throws {
        guard canApplySync else { throw SyncEditorBusy() }
        try session.store.recoverStructure()
        if session.dirty { try session.flush() }
        try applySync({})
    }

    @objc func recoverWorkspace(_ sender: Any?) {
        do { try restoreWorkspace() } catch { showError(error) }
    }

    @objc func activateSync(_ sender: Any?) { sync?.confirmActivation() }
    @objc func pauseSync(_ sender: Any?) { sync?.togglePause() }
    @objc func reviewSyncConflict(_ sender: Any?) { sync?.reviewConflict() }
    @objc func openSyncConfiguration(_ sender: Any?) { configureSync?() }

    func refresh(reloadTree: Bool = false) {
        rebuildRows()
        sectionList.table.reloadData()
        if reloadTree, let id = session.page?.id, let row = treeRows.firstIndex(where: { if case .page(_, _, let p, _) = $0 { return p.id == id }; return false }) {
            sectionList.table.scrollRowToVisible(row)
        }
        keyed["addSection"]?.isHidden = session.store.readOnly
        keyed["addPage"]?.isHidden = session.store.readOnly
        listTopConstraint.constant = 40
        let title = session.page.map { $0.title.isEmpty ? "无标题页" : $0.title } ?? "墨笺"
        window?.title = title + (session.store.readOnly ? " — 只读" : "")
        window?.representedURL = session.store.root; window?.isDocumentEdited = session.dirty
        statusLabel.stringValue = session.status
        statusLabel.toolTip = session.status
        statusLabel.textColor = session.saveError == nil ? Palette.secondary : Palette.error
        if let conflict = sync?.activeConflict {
            syncConflictLabel.stringValue = "同步冲突（\(conflict.paths.count) 项待处理）"
            syncConflictBar.isHidden = false
        } else {
            syncConflictBar.isHidden = true
        }
        updateRibbonState(); canvas.needsDisplay = true
    }

    // MARK: Hierarchy commands
    private func showAddMenu(_ b: RibbonButton) {
        let menu = NSMenu(); menu.autoenablesItems = false
        let selected = session.selectedFolder.map { NavNode.folder($0.id) }
        menu.addItem(item("新建顶层文件夹…", #selector(newFolder(_:)), nil))
        menu.addItem(item("新建子文件夹…", #selector(newFolder(_:)), selected, enabled: selected != nil))
        if canPasteHierarchy(into: nil) { menu.addItem(item("粘贴到笔记库根目录", #selector(pasteHierarchy(_:)), nil)) }
        menu.popUp(positioning: nil, at: CGPoint(x: 0, y: b.bounds.height + 2), in: b)
    }

    func item(_ title: String, _ action: Selector, _ node: NavNode?, enabled: Bool = true, key: String = "") -> NSMenuItem {
        let item = NSMenuItem(title: title, action: action, keyEquivalent: key); item.target = self; item.representedObject = node; item.isEnabled = enabled; return item
    }

    private var hierarchyPaste: (node: NavNode, operation: FolderTransfer)? {
        guard let entry = hierarchyClipboard, entry.changeCount == NSPasteboard.general.changeCount else { return nil }
        return (entry.node, entry.operation)
    }

    private func canPasteHierarchy(into target: String?) -> Bool {
        guard session.canManageFolders, let source = hierarchyPaste else { return false }
        return session.canTransfer(source.node, operation: source.operation, to: target)
    }

    func contextMenu(_ node: NavNode) -> NSMenu {
        let menu = NSMenu(); menu.autoenablesItems = false
        let writable = session.canManageFolders
        switch node {
        case .folder(let id):
            if writable {
                menu.addItem(item("新建子文件夹…", #selector(newFolder(_:)), node))
                menu.addItem(item("新建页面…", #selector(newPage(_:)), node))
                menu.addItem(item("粘贴", #selector(pasteHierarchy(_:)), node, enabled: canPasteHierarchy(into: id)))
                menu.addItem(.separator())
            }
            menu.addItem(item("导出文件夹 (.mjn)…", #selector(exportFolder(_:)), node))
        case .page:
            menu.addItem(item("导出 PDF…", #selector(exportPDF(_:)), node))
            menu.addItem(item("打印…", #selector(printPage(_:)), node))
        }
        if writable {
            menu.addItem(.separator())
            menu.addItem(item("重命名…", #selector(renameNode(_:)), node))
            menu.addItem(item("剪切", #selector(cutHierarchy(_:)), node))
            menu.addItem(item("复制", #selector(copyHierarchy(_:)), node))
            menu.addItem(item("复制到…", #selector(transferNode(_:)), node))
            let move = item("移动到…", #selector(transferNode(_:)), node); move.tag = 1; menu.addItem(move)
            if case .folder = node {
                let merge = item("合并到…", #selector(transferNode(_:)), node); merge.tag = 2; menu.addItem(merge)
            }
            menu.addItem(.separator()); menu.addItem(item("删除…", #selector(deleteNode(_:)), node))
        }
        return menu
    }

    private func focus(_ sender: Any?) -> Bool {
        guard case .page(let id)? = (sender as? NSMenuItem)?.representedObject as? NavNode else { return true }
        navigate(to: id)
        return session.page?.id == id
    }
    func ask(_ message: String, value: String = "", informative: String? = nil, completion: @escaping (String) -> Void) {
        let alert = NSAlert(); alert.messageText = message; if let informative { alert.informativeText = informative }
        alert.addButton(withTitle: "确定"); alert.addButton(withTitle: "取消")
        let field = NSTextField(string: value); field.frame = CGRect(x: 0, y: 0, width: 300, height: 24); alert.accessoryView = field
        alert.window.initialFirstResponder = field
        present(alert) { response in
            let text = field.stringValue.trimmingCharacters(in: .whitespacesAndNewlines)
            if response == .alertFirstButtonReturn, !text.isEmpty { completion(text) }
        }
    }
    /// Sheets on the note window (macOS convention); app-modal only when no window is visible.
    func present(_ alert: NSAlert, completion: @escaping (NSApplication.ModalResponse) -> Void) {
        if let window, window.isVisible { alert.beginSheetModal(for: window, completionHandler: completion) }
        else { completion(alert.runModal()) }
    }
    func run(_ action: () throws -> Void) {
        let oldPage = session.page?.id
        session.remember(canvas.viewport)
        do {
            try action(); canvas.rebind(resetViewport: session.page?.id != oldPage); refresh(reloadTree: true)
        } catch { showError(error); refresh() }
    }

    @objc func renameNode(_ sender: NSMenuItem) {
        guard let node = sender.representedObject as? NavNode else { return }
        promptRename(node)
    }

    private func promptRename(_ node: NavNode) {
        guard session.canManageFolders else { return }
        let (kind, title): (String, String)
        switch node {
        case .folder(let id):
            guard let folder = DesktopSession.folderLocation(id, in: session.notebooks) else { return }
            (kind, title) = ("文件夹", folder.title)
        case .page(let id):
            guard let (_, _, page) = session.pageLocation(id) else { return }
            (kind, title) = ("页面", page.title)
        }
        ask("重命名\(kind)", value: title) { [weak self] name in
            self?.run { try self?.session.rename(node, to: name) }
        }
    }

    @objc func deleteNode(_ sender: NSMenuItem) {
        guard session.canManageFolders, let node = sender.representedObject as? NavNode else { return }
        let alert = NSAlert(); alert.alertStyle = .critical; alert.addButton(withTitle: "删除"); alert.addButton(withTitle: "取消")
        alert.buttons.first?.hasDestructiveAction = true
        switch node {
        case .folder(let id):
            guard let target = DesktopSession.folderLocation(id, in: session.notebooks) else { return }
            let childPages = target.descendants.flatMap(\.pages).count
            let pages = (target.directPages?.pages.count ?? 0) + childPages
            alert.messageText = "删除文件夹“\(target.title)”？"
            alert.informativeText = "将删除其中的 \(target.descendants.count) 个子文件夹和 \(pages) 个页面。"
        case .page(let id):
            guard let (_, _, page) = session.pageLocation(id) else { return }
            alert.messageText = "删除页面“\(page.title)”？"
        }
        present(alert) { [weak self] response in
            guard let self, response == .alertFirstButtonReturn else { return }
            run { try self.session.delete(node) }
        }
    }

    @objc func newFolder(_ sender: Any?) {
        guard session.canManageFolders else { return }
        let menu = sender as? NSMenuItem
        let parentID: String?
        if case .folder(let id)? = menu?.representedObject as? NavNode { parentID = id }
        else if menu?.tag == 1 {
            guard let selected = session.selectedFolder else { return }
            parentID = selected.id
        } else { parentID = nil }
        ask(parentID == nil ? "新建顶层文件夹" : "新建子文件夹", value: "新文件夹") { [weak self] title in
            self?.run { try self?.session.addFolder(title: title, parentID: parentID) }
        }
    }

    @objc func copyHierarchy(_ sender: NSMenuItem) { captureHierarchy(sender, operation: .copy) }
    @objc func cutHierarchy(_ sender: NSMenuItem) { captureHierarchy(sender, operation: .move) }

    private func captureHierarchy(_ sender: NSMenuItem, operation: FolderTransfer) {
        guard let node = sender.representedObject as? NavNode else { return }
        NSPasteboard.general.clearContents()
        NSPasteboard.general.setString(UUID().uuidString, forType: .init("com.meta.mojian.hierarchy"))
        hierarchyClipboard = (node, operation, NSPasteboard.general.changeCount)
    }

    @objc func pasteHierarchy(_ sender: NSMenuItem) {
        if case .folder(let id)? = sender.representedObject as? NavNode { pasteHierarchy(into: id) }
        else { pasteHierarchy(into: nil) }
    }

    @objc func pasteInSelectedFolder(_ sender: Any?) {
        if let folder = session.selectedFolder { pasteHierarchy(into: folder.id) }
    }

    private func pasteHierarchy(into id: String?) {
        guard let source = hierarchyPaste, canPasteHierarchy(into: id) else { return }
        run {
            try session.transfer(source.node, operation: source.operation, to: id)
            if source.operation == .move { hierarchyClipboard = nil }
        }
    }

    @objc func transferNode(_ sender: NSMenuItem) {
        guard session.canManageFolders, let node = sender.representedObject as? NavNode else { return }
        let operation: FolderTransfer = sender.tag == 2 ? .merge : sender.tag == 1 ? .move : .copy
        let chooser = NSPopUpButton(frame: CGRect(x: 0, y: 0, width: 400, height: 28))
        if session.canTransfer(node, operation: operation, to: nil) {
            chooser.addItem(withTitle: "笔记库根目录")
        }
        for (id, title) in session.destinationFolders(for: node, operation: operation) {
            let item = NSMenuItem(title: title, action: nil, keyEquivalent: "")
            item.representedObject = id; chooser.menu?.addItem(item)
        }
        guard chooser.numberOfItems > 0 else {
            let alert = NSAlert(); alert.messageText = "没有可用的目标文件夹"; present(alert) { _ in }
            return
        }
        chooser.selectItem(at: 0)
        let alert = NSAlert(); alert.messageText = operation.title
        alert.addButton(withTitle: operation == .copy ? "复制" : operation == .move ? "移动" : "合并")
        alert.addButton(withTitle: "取消"); alert.accessoryView = chooser
        present(alert) { [weak self] response in
            guard let self, response == .alertFirstButtonReturn else { return }
            run { try self.session.transfer(node, operation: operation, to: chooser.selectedItem?.representedObject as? String) }
        }
    }

    @objc func newPage(_ sender: Any?) {
        guard session.canManageFolders else { return }
        let target: String
        if case .folder(let id)? = (sender as? NSMenuItem)?.representedObject as? NavNode { target = id }
        else if let id = session.selectedFolder?.id { target = id }
        else { return }
        let alert = NSAlert(); alert.messageText = "新建页面"; alert.addButton(withTitle: "创建"); alert.addButton(withTitle: "取消")
        let title = NSTextField(string: "无标题页")
        let paper = NSSegmentedControl(labels: ["无界纸张", "A4 连续纸张"], trackingMode: .selectOne, target: nil, action: nil)
        paper.selectedSegment = session.lastPaper == "A4" ? 1 : 0
        let background = NSPopUpButton(); for b in Background.allCases { background.addItem(withTitle: b.title); background.lastItem?.representedObject = b.rawValue }
        background.selectItem(at: Background.allCases.firstIndex { $0.rawValue == session.defaultBackground } ?? 0)
        let grid = NSGridView(views: [[NSTextField(labelWithString: "标题"), title], [NSTextField(labelWithString: "纸张"), paper], [NSTextField(labelWithString: "背景"), background]])
        grid.rowSpacing = 10; grid.columnSpacing = 10; grid.frame = CGRect(x: 0, y: 0, width: 340, height: 96)
        title.widthAnchor.constraint(equalToConstant: 260).isActive = true
        alert.accessoryView = grid; alert.window.initialFirstResponder = title
        present(alert) { [weak self] response in
            guard let self, response == .alertFirstButtonReturn else { return }
            let name = title.stringValue.trimmingCharacters(in: .whitespacesAndNewlines)
            let selectedPaper = paper.selectedSegment == 1 ? "A4" : "BOUNDLESS"
            let selectedBackground = background.selectedItem?.representedObject as? String
            run {
                try self.session.addPage(title: name.isEmpty ? "无标题页" : name, paper: selectedPaper, background: selectedBackground, in: target)
                self.session.lastPaper = selectedPaper
                if let selectedBackground { self.session.defaultBackground = selectedBackground }
                self.session.savePreferences()
            }
        }
    }
    @objc func renamePage(_ sender: Any?) {
        if let id = session.page?.id { promptRename(.page(id)) }
    }
    @objc func deleteCurrentPage(_ sender: Any?) {
        guard let id = session.page?.id else { return }
        let item = NSMenuItem(); item.representedObject = NavNode.page(id); deleteNode(item)
    }

    // MARK: View state
    @objc func toggleFullPage(_ sender: Any?) {
        fullPage.toggle(); transientSections = false; popover?.close(); layoutChrome()
    }
    @objc func toggleSidebar(_ sender: Any?) {
        if fullPage { transientSections.toggle() } else { session.showSectionPane.toggle(); session.savePreferences() }
        layoutChrome()
    }
    @objc func togglePages(_ sender: Any?) {
        toggleSidebar(sender)
    }
    @objc func fullScreen(_ sender: Any?) { window?.toggleFullScreen(sender) }
    private func showSearch(_ b: RibbonButton) {
        popover?.close()
        let controller = SearchController(notebooks: session.notebooks) { [weak self] _, _, p in
            self?.popover?.close(); self?.navigate(to: p.id, selectOwner: true)
        }
        let p = NSPopover(); p.behavior = .transient; p.contentViewController = controller; p.contentSize = CGSize(width: 360, height: 380)
        p.appearance = NSAppearance(named: .darkAqua); p.delegate = self; popover = p; popoverPreset = nil
        p.show(relativeTo: b.bounds, of: b, preferredEdge: .maxY)
    }
    func popoverDidClose(_ notification: Notification) {
        if let id = popoverPreset { lastPopoverClose = (id, Date()) }
        popoverPreset = nil
    }

    // MARK: Editing commands
    @objc func performUndo(_ sender: Any?) { canvas.commitInlineEditors(); session.undo(); canvas.rebind() }
    @objc func performRedo(_ sender: Any?) { canvas.commitInlineEditors(); session.redo(); canvas.rebind() }
    @objc func fitPage(_ sender: Any?) { canvas.fitPage() }
    @objc func zoomIn(_ sender: Any?) { canvas.zoom(canvas.viewport.scale * 1.25) }
    @objc func zoomOut(_ sender: Any?) { canvas.zoom(canvas.viewport.scale / 1.25) }
    @objc func actualSize(_ sender: Any?) { canvas.zoom(1) }
    @objc func toggleTheme(_ sender: Any?) { session.dark.toggle(); session.savePreferences(); canvas.needsDisplay = true; updateRibbonState() }
    @objc func chooseBackground(_ sender: NSMenuItem) {
        do { try session.setBackground(sender.representedObject as? String ?? "BLANK") } catch { showError(error) }
    }
    @objc func choosePaper(_ sender: NSMenuItem) {
        do { try session.setPaper(sender.representedObject as? String ?? "BOUNDLESS"); canvas.rebind() } catch { showError(error) }
    }
    @objc func toggleTitle(_ sender: Any?) {
        guard let page = session.displayPage else { return }
        do { try session.setTitleVisible(!page.view["pageTitleVisible"].bool(true)) } catch { showError(error) }
    }
    @objc func chooseDefaultBackground(_ sender: NSMenuItem) { session.defaultBackground = sender.representedObject as? String ?? "GRID_STANDARD"; session.savePreferences() }
    @objc func chooseTool(_ sender: NSMenuItem) { session.choose(PenTool.allCases[sender.tag]); session.mouseWriting = true; session.savePreferences(); updateRibbonState() }
    @objc func chooseShape(_ sender: NSMenuItem) {
        guard var preset = session.presets.first(where: { $0.tool == .shape }) else { return }
        preset.shape = ShapeKind.allCases[sender.tag]; session.update(preset); session.apply(preset)
    }
    @objc func chooseColor(_ sender: NSMenuItem) { var p = session.active; p.color = sender.tag; session.update(p); rebuildRibbon() }
    @objc func chooseWidth(_ sender: NSMenuItem) { var p = session.active; p.widthMM = (sender.representedObject as? Double) ?? 0.4; session.update(p) }
    @objc func toggleMouseWriting(_ sender: Any?) { session.mouseWriting.toggle(); session.savePreferences(); updateRibbonState(); canvas.needsDisplay = true }
    @objc func clearPage(_ sender: Any?) {
        guard session.canEdit else { return }
        let alert = NSAlert(); alert.messageText = "清除当前页的所有内容？"; alert.informativeText = "PDF 页面背景会保留。可以撤销。"
        alert.addButton(withTitle: "清纸"); alert.addButton(withTitle: "取消"); alert.buttons.first?.hasDestructiveAction = true
        present(alert) { [weak self] response in
            guard let self, response == .alertFirstButtonReturn else { return }
            canvas.commitInlineEditors(); canvas.selected.removeAll(); session.clearPage(); canvas.rebind()
        }
    }
    @objc func insertTextBlock(_ sender: Any?) {
        canvas.beginInlineTextEdit(item: nil, at: canvas.viewport.document(CGPoint(x: 80, y: 120)))
    }
    @objc func insertImage(_ sender: Any?) {
        let panel = NSOpenPanel(); panel.allowedContentTypes = [.png, .jpeg, .tiff, .heic]; panel.canChooseDirectories = false
        if panel.runModal() == .OK, let url = panel.url { do { try insertImageData(Data(contentsOf: url), title: url.lastPathComponent) } catch { showError(error) } }
    }
    func insertImageData(_ data: Data, title: String) throws {
        guard session.canEdit, let image = NSImage(data: data), let tiff = image.tiffRepresentation, let bitmap = NSBitmapImageRep(data: tiff), let png = bitmap.representation(using: .png, properties: [:]) else { throw MojianError.invalid("图片格式无效或当前页不可编辑") }
        let name = JSON.id("image") + ".png", point = canvas.viewport.document(CGPoint(x: 60, y: 100)), width = min(480, Double(bitmap.pixelsWide)), height = width * Double(bitmap.pixelsHigh) / Double(max(1, bitmap.pixelsWide))
        let value: JSON = .object(["id": .string(JSON.id("object")), "kind": .number(2), "x": .number(point.x), "y": .number(point.y), "width": .number(width), "height": .number(height), "assetName": .string(name), "displayName": .string(title), "viewInverted": .bool(false)])
        session.mutate(assets: [name: png]) { $0.objects.append(value) }; canvas.rebind()
    }
    @objc func importFolder(_ sender: Any?) {
        guard session.canManageFolders else { return }
        let panel = NSOpenPanel(); panel.allowedContentTypes = [UTType(filenameExtension: "mjn") ?? .zip, .zip]
        if panel.runModal() == .OK, let url = panel.url { run { try session.importFolder(url) } }
    }
    @objc func exportFolder(_ sender: Any?) {
        let id: String
        if case .folder(let folderID)? = (sender as? NSMenuItem)?.representedObject as? NavNode { id = folderID }
        else if let selected = session.selectedFolder { id = selected.id }
        else { return }
        guard let target = DesktopSession.folderLocation(id, in: session.notebooks) else { return }
        let panel = NSSavePanel(); panel.allowedContentTypes = [UTType(filenameExtension: "mjn") ?? .zip]; panel.nameFieldStringValue = target.title + ".mjn"
        if panel.runModal() == .OK, let url = panel.url {
            do { try session.exportFolder(id, to: url) } catch { showError(error) }
        }
    }
    @objc func exportPDF(_ sender: Any?) {
        guard focus(sender) else { return }
        canvas.commitInlineEditors()
        let panel = NSSavePanel(); panel.allowedContentTypes = [.pdf]; panel.nameFieldStringValue = (session.page?.title ?? "笔记") + ".pdf"
        if panel.runModal() == .OK, let url = panel.url { do { try pdfData().write(to: url, options: .atomic) } catch { showError(error) } }
    }
    func pdfData(printing: Bool = false) throws -> Data {
        canvas.commitInlineEditors()
        try session.flush()
        guard let page = session.displayPage, let d = session.document else { throw MojianError.invalid("请先选择一个页面") }
        return try MacPDFExport.data(renderer: canvas.renderer, page: page, document: d, printing: printing)
    }
    @objc func printPage(_ sender: Any?) {
        guard focus(sender) else { return }
        do {
            guard let pdf = PDFDocument(data: try pdfData(printing: true)), let operation = pdf.printOperation(for: NSPrintInfo.shared, scalingMode: .pageScaleToFit, autoRotate: true) else { throw MojianError.invalid("无法准备打印") }
            if let window { operation.runModal(for: window, delegate: nil, didRun: nil, contextInfo: nil) } else { operation.run() }
        } catch { showError(error) }
    }
    @objc func saveNow(_ sender: Any?) {
        canvas.commitInlineEditors()
        do { try session.flush(); refresh() } catch { showError(error) }
    }
    @objc func copy(_ sender: Any?) {
        guard var d = session.document, !canvas.selected.isEmpty else { return }
        for key in ["strokes", "objects", "textItems", "tags"] { d.json[key] = .array(d.json[key].array.filter { canvas.selected.contains($0["id"].string) }) }
        do {
            var assets = [String: Data]()
            for item in d.objects { for key in ["assetName", "sourceAssetName"] where !item[key].string.isEmpty {
                let name = item[key].string
                if let bytes = session.stagedAsset(name) { assets[name] = bytes }
                else {
                    let pdf = session.page?.json["pdfPage"]
                    let owner = key == "sourceAssetName" && pdf?["sourceAssetName"].string == name ? pdf?["sourceOwnerPageId"].string : nil
                    assets[name] = try Data(contentsOf: session.store.assetURL(name, document: d, owner: owner.flatMap { $0.isEmpty ? nil : $0 }))
                }
            } }
            NSPasteboard.general.clearContents(); NSPasteboard.general.setString(UUID().uuidString, forType: .init("com.meta.mojian.selection"))
            clipboard = (d, assets, NSPasteboard.general.changeCount)
        } catch { showError(error) }
    }
    @objc func cut(_ sender: Any?) {
        guard session.canEdit else { return }
        copy(sender)
        if clipboard?.2 == NSPasteboard.general.changeCount { canvas.deleteSelection() }
    }
    @objc func delete(_ sender: Any?) { if session.canEdit { canvas.deleteSelection() } }
    @objc override func selectAll(_ sender: Any?) {
        guard let d = session.document else { return }
        canvas.selected = Set(["strokes", "objects", "textItems", "tags"].flatMap { d.json[$0].array.filter { !$0["isPageBackground"].bool() }.map { $0["id"].string } }); canvas.needsDisplay = true
    }
    @objc func paste(_ sender: Any?) {
        if hierarchyPaste != nil { pasteInSelectedFolder(sender); return }
        guard session.canEdit else { return }
        do {
            if let (source, assets, count) = clipboard, count == NSPasteboard.general.changeCount {
                var copy = source, ids = Set<String>(), mapping = [String: String](), newAssets = [String: Data]()
                for (old, data) in assets {
                    let ext = (old as NSString).pathExtension
                    let name = JSON.id("pasted") + (ext.isEmpty ? "" : "." + ext)
                    mapping[old] = name; newAssets[name] = data
                }
                for key in ["strokes", "objects", "textItems", "tags"] { copy.json[key] = .array(copy.json[key].array.map { old in
                    var j = old; j["id"] = .string(JSON.id("pasted")); ids.insert(j["id"].string); j["layerId"] = .string(""); j["zOrder"] = .number(0)
                    for field in ["assetName", "sourceAssetName"] { if let name = mapping[j[field].string] { j[field] = .string(name) } }; return j
                }) }
                let b = copy.contentBounds; copy.transform(ids: ids, from: b, to: b.offsetBy(dx: 24, dy: 24))
                session.mutate(assets: newAssets) { d in for key in ["strokes", "objects", "textItems", "tags"] { d.json[key] = .array(d.json[key].array + copy.json[key].array) } }; canvas.selected = ids
            } else if let image = NSImage(pasteboard: .general), let data = image.tiffRepresentation { try insertImageData(data, title: "粘贴的图片") }
            else if let text = NSPasteboard.general.string(forType: .string), !text.isEmpty {
                let p = canvas.viewport.document(CGPoint(x: 60, y: 100)); session.mutate { $0.texts.append(.object(["id": .string(JSON.id("text")), "x": .number(p.x), "y": .number(p.y), "width": .number(400), "height": .number(180), "fontSize": .number(16), "text": .string(text)])) }
            }
            canvas.rebind()
        } catch { showError(error) }
    }
    func validateMenuItem(_ menuItem: NSMenuItem) -> Bool {
        let action = menuItem.action, writable = session.canManageFolders
        if action == #selector(performUndo(_:)) { return session.canEdit && session.canUndo }
        if action == #selector(performRedo(_:)) { return session.canEdit && session.canRedo }
        if action == #selector(toggleMouseWriting(_:)) { menuItem.state = session.mouseWriting ? .on : .off }
        if action == #selector(toggleTheme(_:)) { menuItem.state = session.dark ? .on : .off }
        if action == #selector(toggleFullPage(_:)) { menuItem.state = fullPage ? .on : .off }
        if action == #selector(toggleSidebar(_:)) { menuItem.state = session.showSectionPane ? .on : .off }
        if action == #selector(togglePages(_:)) { menuItem.state = session.showSectionPane ? .on : .off }
        if action == #selector(chooseTool(_:)) { menuItem.state = PenTool.allCases[menuItem.tag] == session.settings.tool ? .on : .off }
        if action == #selector(chooseShape(_:)) { menuItem.state = ShapeKind.allCases[menuItem.tag] == session.settings.shape ? .on : .off }
        if action == #selector(chooseDefaultBackground(_:)) { menuItem.state = menuItem.representedObject as? String == session.defaultBackground ? .on : .off }
        if action == #selector(chooseColor(_:)) { menuItem.state = menuItem.tag == session.active.color ? .on : .off; return [.pen, .highlighter, .shape].contains(session.active.tool) }
        if action == #selector(chooseWidth(_:)) { return [.pen, .shape].contains(session.active.tool) }
        if action == #selector(chooseBackground(_:)) { menuItem.state = menuItem.representedObject as? String == session.displayPage?.view["backgroundFormat"].string ? .on : .off }
        if action == #selector(choosePaper(_:)) { menuItem.state = menuItem.representedObject as? String == session.displayPage?.paper ? .on : .off; return session.canEdit && session.displayPage?.paper != "PDF" }
        if action == #selector(newPage(_:)) { return writable && session.selectedFolder != nil }
        let edits: [Selector] = [#selector(insertTextBlock(_:)), #selector(insertImage(_:)), #selector(renamePage(_:)), #selector(chooseBackground(_:)),
                                 #selector(cut(_:)), #selector(delete(_:)), #selector(clearPage(_:)), #selector(toggleTitle(_:)), #selector(deleteCurrentPage(_:))]
        if action == #selector(paste(_:)) {
            if hierarchyPaste != nil { return session.selectedFolder.map { canPasteHierarchy(into: $0.id) } == true }
            return session.canEdit
        }
        if edits.contains(where: { $0 == action }) { return session.canEdit }
        if action == #selector(newFolder(_:)) { return writable && (menuItem.tag != 1 || session.selectedFolder != nil) }
        if action == #selector(importFolder(_:)) { return writable }
        if action == #selector(exportFolder(_:)) { return session.selectedFolder != nil || menuItem.representedObject != nil }
        if action == #selector(pasteInSelectedFolder(_:)) { return session.selectedFolder.map { canPasteHierarchy(into: $0.id) } == true }
        if action == #selector(synchronize(_:)) { return sync?.canRequest == true }
        if action == #selector(recoverWorkspace(_:)) { return session.store.hasPendingStructure && !session.store.readOnly }
        if action == #selector(activateSync(_:)) { return sync?.canActivate == true }
        if action == #selector(reviewSyncConflict(_:)) { return sync?.canReviewConflict == true }
        if action == #selector(pauseSync(_:)) {
            menuItem.title = sync?.isPaused == true ? "继续同步" : "暂停同步"
            return sync?.isActivated == true
        }
        if action == #selector(openSyncConfiguration(_:)) { return configuresSync }
        if action == #selector(exportPDF(_:)) || action == #selector(printPage(_:)) { return session.page != nil || menuItem.representedObject != nil }
        return true
    }
    func windowShouldClose(_ sender: NSWindow) -> Bool {
        canvas.commitInlineEditors()
        canvas.cancelOperation(nil)
        do { try session.flush(); return true } catch { showError(error); return false }
    }
    func windowWillClose(_ notification: Notification) { sync?.close(); closeHandler?() }
    func showError(_ error: Error) {
        let alert = NSAlert(error: error)
        if let window, window.isVisible, window.attachedSheet == nil { alert.beginSheetModal(for: window) } else { alert.runModal() }
    }
}
