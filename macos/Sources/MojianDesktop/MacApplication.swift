import AppKit
import MojianCore

@MainActor public final class MacApplication: NSObject, NSApplicationDelegate, NSMenuDelegate {
    private var controllers = [MacWindow]()
    private var welcome: NSWindow?
    private var preferences: PreferencesWindow?
    private var opening = Set<String>()
    private static var retained: MacApplication?
    public static func run() {
        if let index = CommandLine.arguments.firstIndex(of: "--readonly-sync-once"), index + 1 < CommandLine.arguments.count {
            let root = URL(fileURLWithPath: CommandLine.arguments[index + 1]).standardizedFileURL.resolvingSymlinksInPath()
            Task {
                do {
                    guard let configuration = try ReadOnlySyncConfiguration.load(root: root) else { throw MojianError.invalid("未配置只读同步") }
                    let engine = try ReadOnlySync(root: root, configuration: configuration)
                    let result = try await engine.synchronize(progress: { text in print(text) })
                    print(String(data: try JSONEncoder().encode(result), encoding: .utf8)!)
                    exit(0)
                } catch { fputs("只读同步失败：\(error.localizedDescription)\n", stderr); exit(1) }
            }
            RunLoop.main.run(); return
        }
        let application = NSApplication.shared
        let delegate = MacApplication(); retained = delegate
        application.delegate = delegate; application.setActivationPolicy(.regular); application.run()
    }
    public func applicationDidFinishLaunching(_ notification: Notification) {
        configureMenu()
        let arguments = CommandLine.arguments
        if let index = arguments.firstIndex(of: "--verify-reopen"), index + 1 < arguments.count {
            DispatchQueue.main.async { self.verifyReopen(URL(fileURLWithPath: arguments[index + 1])) }; return
        }
        if let index = arguments.firstIndex(of: "--ui-snapshots"), index + 1 < arguments.count {
            let library = arguments.firstIndex(of: "--library").flatMap { $0 + 1 < arguments.count ? URL(fileURLWithPath: arguments[$0 + 1]) : nil }
            DispatchQueue.main.async { self.uiSnapshots(URL(fileURLWithPath: arguments[index + 1]), library: library) }; return
        }
        if let index = arguments.firstIndex(of: "--smoke-test"), index + 1 < arguments.count {
            DispatchQueue.main.async { self.smokeTest(URL(fileURLWithPath: arguments[index + 1])) }
            return
        }
        if let path = UserDefaults.standard.string(forKey: "lastWorkspace"), FileManager.default.fileExists(atPath: path) {
            do {
                let url = URL(fileURLWithPath: path)
                let local = isLocalWritable(url)
                try open(url, writable: local); return
            } catch { NSAlert(error: error).runModal() }
        }
        showWelcome()
    }
    public func applicationShouldTerminate(_ sender: NSApplication) -> NSApplication.TerminateReply {
        do { for controller in controllers { controller.canvas.cancelOperation(nil); try controller.session.flush() }; return .terminateNow }
        catch { NSAlert(error: error).runModal(); return .terminateCancel }
    }
    public func applicationShouldHandleReopen(_ sender: NSApplication, hasVisibleWindows flag: Bool) -> Bool {
        if !flag { if let first = controllers.first { first.showWindow(nil) } else { showWelcome() } }; return true
    }
    public func applicationDidBecomeActive(_ notification: Notification) { for controller in controllers { controller.readOnlySync?.request() } }
    public func applicationDidResignActive(_ notification: Notification) { for controller in controllers { controller.readOnlySync?.pause() } }
    private var active: MacWindow? { controllers.first { $0.window?.isKeyWindow == true } ?? controllers.last }
    func open(_ url: URL, create: Bool = false, writable: Bool = false, preferences: UserDefaults = .standard) throws {
        if let existing = controllers.first(where: { $0.session.store.root == url.standardizedFileURL.resolvingSymlinksInPath() }) { existing.showWindow(nil); return }
        let configuration = !create && !writable && preferences === UserDefaults.standard ? try ReadOnlySyncConfiguration.load(root: url) : nil
        if !create, !writable, configuration == nil,
           FileManager.default.fileExists(atPath: url.appendingPathComponent(".mojian-sync/macos-readonly/incoming.json").path) {
            throw MojianError.invalid("只读同步尚有恢复记录，请恢复原同步配置后重新打开")
        }
        if let configuration {
            let key = url.standardizedFileURL.resolvingSymlinksInPath().path
            guard opening.insert(key).inserted else { return }
            let engine: ReadOnlySync
            do { engine = try ReadOnlySync(root: url, configuration: configuration) }
            catch { opening.remove(key); throw error }
            Task {
                defer { opening.remove(key) }
                do {
                    // No model may load a partially published batch, including when offline.
                    _ = try await engine.recover()
                    // A copy still in the v2 layout becomes a folder library through its first receive.
                    if !FolderLibrary.isLibrary(url) { _ = try await engine.synchronize() }
                    let controller = try openLocal(url, create: false, writable: false, preferences: preferences)
                    if configuration.enabled {
                        let receiver = ReadOnlySyncController(window: controller, engine: engine)
                        controller.readOnlySync = receiver
                        controller.session.syncStatus = "正在检查笔记更新 · 只读"
                        controller.refresh(); receiver.request()
                    } else { controller.session.syncStatus = "只读同步已暂停"; controller.refresh() }
                } catch { NSAlert(error: error).runModal(); showWelcome() }
            }
            return
        }
        _ = try openLocal(url, create: create, writable: writable, preferences: preferences)
    }
    @discardableResult private func openLocal(_ url: URL, create: Bool, writable: Bool, preferences: UserDefaults) throws -> MacWindow {
        let store = try CanonicalStore(root: url, create: create, writable: writable)
        let session = try DesktopSession(store: store, preferences: preferences)
        let controller = MacWindow(session: session)
        controllers.append(controller)
        controller.closeHandler = { [weak self, weak controller] in self?.controllers.removeAll { $0 === controller } }
        welcome?.close(); welcome = nil
        controller.showWindow(nil); controller.window?.makeKeyAndOrderFront(nil); NSApp.activate(ignoringOtherApps: true)
        if preferences === UserDefaults.standard { preferences.set(url.path, forKey: "lastWorkspace") }
        return controller
    }
    private func showWelcome() {
        if let welcome { welcome.makeKeyAndOrderFront(nil); return }
        let window = NSWindow(contentRect: CGRect(x: 0, y: 0, width: 620, height: 430), styleMask: [.titled, .closable, .miniaturizable], backing: .buffered, defer: false)
        window.title = "墨笺"; window.isReleasedWhenClosed = false; window.appearance = NSAppearance(named: .darkAqua)
        let icon = NSImageView(); if let path = Bundle.main.path(forResource: "Mojian", ofType: "icns") { icon.image = NSImage(contentsOfFile: path) }; icon.imageScaling = .scaleProportionallyUpOrDown
        icon.widthAnchor.constraint(equalToConstant: 90).isActive = true; icon.heightAnchor.constraint(equalToConstant: 90).isActive = true
        let title = NSTextField(labelWithString: "墨笺 Mojian"); title.font = .systemFont(ofSize: 28, weight: .semibold)
        let detail = NSTextField(wrappingLabelWithString: "原生 macOS 笔记\n创建本地笔记库，或只读打开已有的墨笺文件夹。")
        detail.alignment = .center; detail.textColor = .secondaryLabelColor
        let create = NSButton(title: "创建本地笔记库…", target: self, action: #selector(createWorkspace(_:))); create.bezelStyle = .rounded; create.keyEquivalent = "\r"
        let open = NSButton(title: "打开已有笔记库…", target: self, action: #selector(openWorkspace(_:))); open.bezelStyle = .rounded
        let stack = NSStackView(views: [icon, title, detail, create, open]); stack.orientation = .vertical; stack.spacing = 18
        window.contentView!.addSubview(stack); stack.translatesAutoresizingMaskIntoConstraints = false
        NSLayoutConstraint.activate([stack.centerXAnchor.constraint(equalTo: window.contentView!.centerXAnchor), stack.centerYAnchor.constraint(equalTo: window.contentView!.centerYAnchor), detail.widthAnchor.constraint(equalToConstant: 500)])
        welcome = window; window.center(); window.makeKeyAndOrderFront(nil); NSApp.activate(ignoringOtherApps: true)
    }
    private func isLocalWritable(_ url: URL) -> Bool {
        FileManager.default.fileExists(atPath: url.appendingPathComponent(".mojian-macos-library").path) &&
            ![".stfolder", ".mojian-sync", ".mojian-native-workspace"].contains { FileManager.default.fileExists(atPath: url.appendingPathComponent($0).path) }
    }
    @objc func createWorkspace(_ sender: Any?) {
        let panel = NSOpenPanel(); panel.message = "选择空文件夹，创建独立的本地墨笺笔记库。"; panel.canChooseDirectories = true; panel.canChooseFiles = false; panel.canCreateDirectories = true
        if panel.runModal() == .OK, let url = panel.url { do { try open(url, create: true) } catch { NSAlert(error: error).runModal() } }
    }
    @objc func openWorkspace(_ sender: Any?) {
        let panel = NSOpenPanel(); panel.message = "打开墨笺文件夹。已有外部笔记库保持只读；Mac 创建的本地库可继续编辑。"; panel.canChooseDirectories = true; panel.canChooseFiles = false
        if panel.runModal() == .OK, let url = panel.url {
            let local = isLocalWritable(url)
            do { try open(url, writable: local) } catch { NSAlert(error: error).runModal() }
        }
    }
    @objc func showAbout(_ sender: Any?) {
        let version = Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "0.2.0"
        NSApp.orderFrontStandardAboutPanel(options: [.applicationName: "墨笺 Mojian", .applicationVersion: "macOS \(version)", .credits: NSAttributedString(string: "原生 AppKit 客户端 · 与 Windows/Android 同一界面语言\n支持 HTTPS 只读接收同步。")])
    }
    @objc func showPreferences(_ sender: Any?) {
        if preferences == nil {
            preferences = PreferencesWindow(current: { [weak self] in self?.active?.session }) { [weak self] change in
                for controller in self?.controllers ?? [] { change(controller.session); controller.canvas.needsDisplay = true; controller.refresh(reloadTree: true) }
            }
        }
        preferences?.showWindow(sender)
    }
    private func configureMenu() {
        let main = NSMenu()
        func menu(_ title: String) -> NSMenu { let item = NSMenuItem(); let menu = NSMenu(title: title); item.submenu = menu; main.addItem(item); return menu }
        @discardableResult func add(_ menu: NSMenu, _ title: String, _ selector: Selector, _ key: String = "", target: AnyObject? = nil, shift: Bool = false, control: Bool = false, tag: Int = 0, value: Any? = nil) -> NSMenuItem {
            let item = NSMenuItem(title: title, action: selector, keyEquivalent: key); item.target = target; item.tag = tag; item.representedObject = value
            if shift { item.keyEquivalentModifierMask = [.command, .shift] }
            if control { item.keyEquivalentModifierMask = [.command, .control] }
            menu.addItem(item); return item
        }
        let app = menu("墨笺")
        add(app, "关于墨笺", #selector(showAbout(_:)), target: self); app.addItem(.separator())
        add(app, "设置…", #selector(showPreferences(_:)), ",", target: self); app.addItem(.separator())
        add(app, "隐藏墨笺", #selector(NSApplication.hide(_:)), "h", target: NSApp); add(app, "显示全部", #selector(NSApplication.unhideAllApplications(_:)), target: NSApp)
        app.addItem(.separator()); add(app, "退出墨笺", #selector(NSApplication.terminate(_:)), "q", target: NSApp)
        let file = menu("文件"); file.delegate = self
        add(file, "创建本地笔记库…", #selector(createWorkspace(_:)), "n", target: self, shift: true)
        add(file, "打开笔记库…", #selector(openWorkspace(_:)), "o", target: self)
        file.addItem(.separator())
        add(file, "新建笔记本…", #selector(MacWindow.newNotebook(_:)))
        add(file, "新建分区…", #selector(MacWindow.newSection(_:)))
        add(file, "新建子分区…", #selector(MacWindow.newSection(_:)), tag: 1)
        add(file, "新建页面…", #selector(MacWindow.newPage(_:)), "n")
        add(file, "重命名页面…", #selector(MacWindow.renamePage(_:)))
        add(file, "删除页面…", #selector(MacWindow.deleteCurrentPage(_:)))
        add(file, "保存", #selector(MacWindow.saveNow(_:)), "s")
        add(file, "立即同步只读笔记", #selector(MacWindow.synchronizeReadOnly(_:)))
        file.addItem(.separator()); add(file, "导入笔记本 (.mjn)…", #selector(MacWindow.importNotebook(_:)))
        add(file, "导出笔记本 (.mjn)…", #selector(MacWindow.exportNotebook(_:)))
        add(file, "导出当前页 PDF…", #selector(MacWindow.exportPDF(_:)), "e")
        add(file, "打印…", #selector(MacWindow.printPage(_:)), "p")
        file.addItem(.separator()); add(file, "关闭窗口", #selector(NSWindow.performClose(_:)), "w")
        let edit = menu("编辑")
        add(edit, "撤销", #selector(MacWindow.performUndo(_:)), "z"); add(edit, "重做", #selector(MacWindow.performRedo(_:)), "z", shift: true)
        edit.addItem(.separator()); add(edit, "剪切", #selector(MacWindow.cut(_:)), "x"); add(edit, "复制", #selector(MacWindow.copy(_:)), "c"); add(edit, "粘贴", #selector(MacWindow.paste(_:)), "v")
        add(edit, "删除", #selector(MacWindow.delete(_:))); add(edit, "全选", #selector(MacWindow.selectAll(_:)), "a")
        let insert = menu("插入"); add(insert, "文字…", #selector(MacWindow.insertTextBlock(_:))); add(insert, "图片…", #selector(MacWindow.insertImage(_:)))
        let draw = menu("绘图")
        for (i, tool) in PenTool.allCases.enumerated() { add(draw, tool.title, #selector(MacWindow.chooseTool(_:)), tag: i) }
        draw.addItem(.separator()); add(draw, "鼠标与触控板书写", #selector(MacWindow.toggleMouseWriting(_:)), "d", shift: true)
        let shapes = NSMenu(title: "图形种类"), shapeItem = NSMenuItem(title: "图形种类", action: nil, keyEquivalent: ""); shapeItem.submenu = shapes; draw.addItem(shapeItem)
        for (i, shape) in ShapeKind.allCases.enumerated() { add(shapes, shape.title, #selector(MacWindow.chooseShape(_:)), tag: i) }
        let colors = NSMenu(title: "笔色"), colorsItem = NSMenuItem(title: "笔色", action: nil, keyEquivalent: ""); colorsItem.submenu = colors; draw.addItem(colorsItem)
        for (i, title) in ["黑色 / 逻辑白色", "蓝色", "红色"].enumerated() { add(colors, title, #selector(MacWindow.chooseColor(_:)), tag: i) }
        let widths = NSMenu(title: "钢笔宽度"), widthItem = NSMenuItem(title: "钢笔宽度", action: nil, keyEquivalent: ""); widthItem.submenu = widths; draw.addItem(widthItem)
        for width in [0.2, 0.4, 0.6, 1.0, 1.5] { add(widths, "\(width) mm", #selector(MacWindow.chooseWidth(_:)), value: width) }
        let view = menu("显示")
        add(view, "放大", #selector(MacWindow.zoomIn(_:)), "+"); add(view, "缩小", #selector(MacWindow.zoomOut(_:)), "-")
        add(view, "实际大小", #selector(MacWindow.actualSize(_:)), "0"); add(view, "适合宽度", #selector(MacWindow.fitPage(_:)), "1")
        add(view, "整页视图", #selector(MacWindow.toggleFullPage(_:)), "f", shift: true)
        view.addItem(.separator()); add(view, "暗色页面", #selector(MacWindow.toggleTheme(_:)))
        add(view, "隐藏页面标题", #selector(MacWindow.toggleTitle(_:)))
        let papers = NSMenu(title: "纸张大小"), paperItem = NSMenuItem(title: "纸张大小", action: nil, keyEquivalent: ""); paperItem.submenu = papers; view.addItem(paperItem)
        add(papers, "无界纸张", #selector(MacWindow.choosePaper(_:)), value: "BOUNDLESS"); add(papers, "A4 连续纸张", #selector(MacWindow.choosePaper(_:)), value: "A4")
        let backgrounds = NSMenu(title: "当前页背景"), bg = NSMenuItem(title: "当前页背景", action: nil, keyEquivalent: ""); bg.submenu = backgrounds; view.addItem(bg)
        for format in Background.allCases { add(backgrounds, format.title, #selector(MacWindow.chooseBackground(_:)), value: format.rawValue) }
        let defaults = NSMenu(title: "新建页默认背景"), defaultItem = NSMenuItem(title: "新建页默认背景", action: nil, keyEquivalent: ""); defaultItem.submenu = defaults; view.addItem(defaultItem)
        for format in Background.allCases { add(defaults, format.title, #selector(MacWindow.chooseDefaultBackground(_:)), value: format.rawValue) }
        view.addItem(.separator()); add(view, "文件夹栏", #selector(MacWindow.toggleSidebar(_:)), "1", control: true); add(view, "页面栏", #selector(MacWindow.togglePages(_:)), "2", control: true)
        add(view, "进入 / 退出全屏幕", #selector(MacWindow.fullScreen(_:)), "f", control: true)
        let window = menu("窗口"); add(window, "最小化", #selector(NSWindow.performMiniaturize(_:)), "m"); add(window, "缩放", #selector(NSWindow.performZoom(_:))); add(window, "全部置前", #selector(NSApplication.arrangeInFront(_:)), target: NSApp); NSApp.windowsMenu = window
        NSApp.mainMenu = main
    }
    public func menuNeedsUpdate(_ menu: NSMenu) {
        let readOnly = active?.session.store.readOnly == true
        let edits = [#selector(MacWindow.newNotebook(_:)), #selector(MacWindow.newSection(_:)),
                     #selector(MacWindow.newPage(_:)), #selector(MacWindow.renamePage(_:)),
                     #selector(MacWindow.deleteCurrentPage(_:)), #selector(MacWindow.saveNow(_:)),
                     #selector(MacWindow.importNotebook(_:))]
        for item in menu.items {
            if let action = item.action, edits.contains(action) { item.isHidden = readOnly }
            if item.action == #selector(MacWindow.exportNotebook(_:)) {
                item.title = readOnly ? "导出文件夹 (.mjn)…" : "导出笔记本 (.mjn)…"
            }
        }
    }
    private func verifyReopen(_ root: URL) {
        do {
            guard root.resolvingSymlinksInPath().path.hasPrefix(URL(fileURLWithPath: "/tmp/.agents").resolvingSymlinksInPath().path + "/") else { throw MojianError.invalid("重开验收必须使用隔离库") }
            let prefsName = "com.meta.mojian.macos.qa.\(UUID().uuidString)", prefs = UserDefaults(suiteName: prefsName)!
            defer { prefs.removePersistentDomain(forName: prefsName) }
            let workspace = root.appendingPathComponent("library")
            try open(workspace, writable: true, preferences: prefs)
            RunLoop.current.run(until: Date().addingTimeInterval(0.3))
            guard let controller = controllers.last, let d = controller.session.document, d.strokes.count == 1, d.texts.count == 1, controller.window?.isVisible == true else { throw MojianError.invalid("新进程未恢复笔迹或文字") }
            try JSON.object(["freshProcess": .bool(true), "nativeWindow": .bool(true), "strokes": .number(1), "texts": .number(1)]).data().write(to: root.appendingPathComponent("reopen-receipt.json"))
            controller.window?.close(); NSApp.terminate(nil)
        } catch { try? error.localizedDescription.write(to: root.appendingPathComponent("reopen-failure.txt"), atomically: true, encoding: .utf8); exit(1) }
    }
    /// Visual QA: whole-window captures of every ribbon tab and pane mode. A generated library is
    /// written only under /tmp/.agents; `--library` opens an existing library strictly read-only.
    private func uiSnapshots(_ output: URL, library: URL?) {
        do {
            guard output.resolvingSymlinksInPath().path.hasPrefix(URL(fileURLWithPath: "/tmp/.agents").resolvingSymlinksInPath().path + "/") else { throw MojianError.invalid("界面截图必须位于 /tmp/.agents") }
            let prefsName = "com.meta.mojian.macos.qa.\(UUID().uuidString)", prefs = UserDefaults(suiteName: prefsName)!
            defer { prefs.removePersistentDomain(forName: prefsName) }
            try FileManager.default.createDirectory(at: output, withIntermediateDirectories: true)
            if let library { try open(library, writable: false, preferences: prefs) }
            else { try open(output.appendingPathComponent("library"), create: true, preferences: prefs) }
            guard let controller = controllers.last, let window = controller.window else { throw MojianError.invalid("未创建原生窗口") }
            let session = controller.session
            if library == nil, let n = session.notebook {
                try session.addSection(title: "化学", in: n, parent: nil)
                let chemistry = session.section
                try session.addPage(title: "反应速率", paper: "A4", in: chemistry)
                session.mutate { d in
                    for (i, color) in [0, 1, 2].enumerated() {
                        var s = Settings(); s.color = color
                        let samples: [InkSample] = (0..<40).map { k in
                            let x = 90.0 + Double(k) * 9.0
                            let y = 160.0 + Double(i) * 70.0 + sin(Double(k) / 4.0) * 18.0
                            let pressure = 0.3 + Double(k % 10) / 20.0
                            return InkSample(x: x, y: y, pressure: pressure)
                        }
                        d.strokes.append(s.stroke(samples))
                    }
                    d.texts.append(.object(["id": .string("text-qa"), "text": .string("墨笺 macOS · 与 Windows 同一界面"), "x": .number(90), "y": .number(400), "width": .number(460), "height": .number(60), "fontSize": .number(22), "bold": .bool(true)]))
                }
                try session.addPage(title: "第二页", paper: "BOUNDLESS", in: chemistry)
                try session.addSection(title: "有机化学", in: n, parent: chemistry)
                try session.addPage(title: "取代反应", paper: "BOUNDLESS")
                try session.addNotebook(title: "数学")
                if let first = session.notebooks.first, let page = chemistry?.pages.first { controller.navigate(first, chemistry, page, root: chemistry, focusNotebook: false) }
                try session.flush()
            }
            window.setContentSize(CGSize(width: 1280, height: 800)); controller.canvas.fitPage()
            func shot(_ name: String) throws {
                RunLoop.current.run(until: Date().addingTimeInterval(0.4))
                guard let frame = window.contentView?.superview, let bitmap = frame.bitmapImageRepForCachingDisplay(in: frame.bounds) else { throw MojianError.invalid("原生窗口截图失败") }
                frame.cacheDisplay(in: frame.bounds, to: bitmap)
                try bitmap.representation(using: .png, properties: [:])!.write(to: output.appendingPathComponent(name + ".png"))
            }
            for tab in RibbonTab.allCases { controller.selectTab(tab); try shot("tab-\(tab.rawValue)-\(tab.title)") }
            controller.selectTab(.draw)
            session.settings.recursivePages = true; controller.refresh(reloadTree: true); try shot("recursive-pages")
            session.settings.recursivePages = false; controller.refresh(reloadTree: true)
            controller.toggleFullPage(nil); try shot("full-page"); controller.toggleSidebar(nil); try shot("full-page-sections"); controller.toggleFullPage(nil)
            try JSON.object(["tabs": .number(Double(RibbonTab.allCases.count)), "readOnlyLibrary": .bool(library != nil)]).data().write(to: output.appendingPathComponent("snapshots-receipt.json"))
            window.close(); NSApp.terminate(nil)
        } catch {
            try? "FAILED: \(error.localizedDescription)\n".write(to: output.appendingPathComponent("failure.txt"), atomically: true, encoding: .utf8); exit(1)
        }
    }
    private func smokeTest(_ root: URL) {
        do {
            let temp = URL(fileURLWithPath: "/tmp/.agents").resolvingSymlinksInPath().path + "/"
            guard root.resolvingSymlinksInPath().path.hasPrefix(temp) else { throw MojianError.invalid("隔离验收必须位于 /tmp/.agents") }
            let prefsName = "com.meta.mojian.macos.qa.\(UUID().uuidString)", prefs = UserDefaults(suiteName: prefsName)!
            defer { prefs.removePersistentDomain(forName: prefsName) }
            let workspace = root.appendingPathComponent("library")
            try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
            try open(workspace, create: true, preferences: prefs)
            RunLoop.current.run(until: Date().addingTimeInterval(0.3))
            guard let controller = controllers.last, let page = controller.session.page else { throw MojianError.invalid("未创建原生窗口") }
            controller.window!.layoutIfNeeded(); controller.window!.contentView!.layoutSubtreeIfNeeded(); controller.canvas.mouseWriting = true
            let canvas = controller.canvas
            let diagnostics = "window=\(controller.window!.frame), key=\(controller.window!.isKeyWindow), canvas=\(canvas.frame), bounds=\(canvas.bounds), hit=\(String(describing: controller.window!.contentView!.hitTest(canvas.convert(CGPoint(x: 140, y: 140), to: controller.window!.contentView))))\n"
            try diagnostics.write(to: root.appendingPathComponent("input-diagnostic.txt"), atomically: true, encoding: .utf8)
            func send(_ type: NSEvent.EventType, _ point: CGPoint) throws {
                let p = canvas.convert(point, to: nil)
                guard let event = NSEvent.mouseEvent(with: type, location: p, modifierFlags: [], timestamp: ProcessInfo.processInfo.systemUptime, windowNumber: controller.window!.windowNumber, context: nil, eventNumber: 1, clickCount: 1, pressure: 0.5) else { throw MojianError.invalid("无法创建原生输入事件") }
                controller.window!.sendEvent(event)
            }
            try send(.leftMouseDown, CGPoint(x: 140, y: 140)); try send(.leftMouseDragged, CGPoint(x: 240, y: 210)); try send(.leftMouseUp, CGPoint(x: 300, y: 180))
            guard controller.session.document?.strokes.count == 1 else { throw MojianError.invalid("原生鼠标书写未保存到模型") }
            let focused = controller.window!.isKeyWindow
            let actionTarget: Any? = focused ? nil : controller
            guard NSApp.sendAction(#selector(MacWindow.performUndo(_:)), to: actionTarget, from: nil) else { throw MojianError.invalid("原生菜单撤销响应链未连接") }; guard controller.session.document?.strokes.isEmpty == true else { throw MojianError.invalid("撤销未执行") }
            guard NSApp.sendAction(#selector(MacWindow.performRedo(_:)), to: actionTarget, from: nil) else { throw MojianError.invalid("原生菜单重做响应链未连接") }; guard controller.session.document?.strokes.count == 1 else { throw MojianError.invalid("重做未执行") }
            controller.session.mutate { $0.texts.append(.object(["id": .string("text-qa"), "text": .string("墨笺 macOS · 原生笔记\nCanonical local-first workspace"), "x": .number(80), "y": .number(250), "width": .number(440), "height": .number(120), "fontSize": .number(24)])) }
            canvas.rebind(); try controller.session.flush()
            let store = controller.session.store
            let pageURL = try store.pageURL(notebook: controller.session.notebook!.id, page: page.id)
            let indexURL = store.folder.url(store.folder.index.folders[controller.session.notebook!.id]! + "/" + FolderNames.descriptor)
            let before = try Data(contentsOf: pageURL), index = try Data(contentsOf: indexURL)
            canvas.zoom(0.5); canvas.zoom(64); canvas.zoom(1); controller.toggleTheme(nil); controller.toggleTheme(nil)
            try controller.session.flush()
            guard before == (try Data(contentsOf: pageURL)), index == (try Data(contentsOf: indexURL)) else { throw MojianError.invalid("浏览修改了共享文件") }
            let reread = try controller.session.store.loadPage(notebook: controller.session.notebook!.id, page: page.id)
            guard reread.strokes.count == 1, reread.texts.count == 1 else { throw MojianError.invalid("持久化重读失败") }
            let pdf = try controller.pdfData(); try pdf.write(to: root.appendingPathComponent("native-output.pdf"))
            guard let view = controller.window?.contentView, let bitmap = view.bitmapImageRepForCachingDisplay(in: view.bounds) else { throw MojianError.invalid("原生窗口截图失败") }
            view.cacheDisplay(in: view.bounds, to: bitmap)
            try bitmap.representation(using: .png, properties: [:])!.write(to: root.appendingPathComponent("native-window.png"))
            let readonly = try CanonicalStore(root: workspace)
            _ = try readonly.loadLibrary()
            do { _ = try readonly.writePage(reread); throw MojianError.invalid("只读笔记库允许写入") }
            catch MojianError.invalid(let text) where text == "当前笔记库为只读" { }
            let receipt: JSON = .object(["nativeWindow": .bool(controller.window!.isVisible), "focusedMenuResponderRoute": focused ? .bool(true) : .null, "mouseEventInk": .bool(true), "undoRedo": .bool(true), "diskReload": .bool(true), "viewOnlyBytesUnchanged": .bool(true), "pdfBytes": .number(Double(pdf.count)), "readOnlyExternal": .bool(readonly.readOnly)])
            try receipt.data().write(to: root.appendingPathComponent("receipt.json"))
            controller.window?.close(); NSApp.terminate(nil)
        } catch {
            let message = "FAILED: \(error.localizedDescription)\n"
            try? message.write(to: root.appendingPathComponent("failure.txt"), atomically: true, encoding: .utf8)
            fputs(message, stderr); exit(1)
        }
    }
}
