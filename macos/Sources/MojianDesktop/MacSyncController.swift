import AppKit
import MojianCore

struct SyncEditorBusy: LocalizedError {
    var errorDescription: String? { "编辑器正在使用，笔记将在下次同步时更新" }
}

@MainActor final class MacSyncController: NSObject {
    private weak var window: MacWindow?
    private let engine: MacSync
    private var configuration: MacSyncConfiguration
    private let saveConfiguration: (MacSyncConfiguration) throws -> Void
    private var task: Task<Void, Never>?
    private var timer: Timer?
    private var debouncedSync: DispatchWorkItem?
    private var closed = false
    private(set) var activeConflict: MacSyncConflictReview?
    var isActivated: Bool { configuration.mode == .twoWay }
    var isPaused: Bool { isActivated && !configuration.enabled }
    var canRequest: Bool { isActivated && task == nil && (!isPaused || window?.session.needsSyncRecovery == true) }
    var canActivate: Bool { !isActivated && task == nil }
    var canReviewConflict: Bool { isActivated && task == nil }

    init(window: MacWindow, engine: MacSync, configuration: MacSyncConfiguration,
         saveConfiguration: @escaping (MacSyncConfiguration) throws -> Void) {
        self.window = window; self.engine = engine; self.configuration = configuration; self.saveConfiguration = saveConfiguration
        super.init()
        window.session.onLocalSaved = { [weak self] in self?.scheduleSoon() }
        timer = Timer.scheduledTimer(withTimeInterval: 30, repeats: true) { [weak self] _ in
            Task { @MainActor in self?.request() }
        }
    }

    func scheduleSoon(delay: TimeInterval = 2.0) {
        guard !closed, isActivated, !isPaused else { return }
        debouncedSync?.cancel()
        let work = DispatchWorkItem { [weak self] in
            Task { @MainActor in self?.request() }
        }
        debouncedSync = work
        DispatchQueue.main.asyncAfter(deadline: .now() + delay, execute: work)
    }

    func presentStatus() {
        if !isActivated { status("双向同步待启用") }
        else if isPaused { status("同步已暂停 · 编辑将保存在本机") }
        else { status("正在检查笔记更新") }
    }

    func request(manual: Bool = false) {
        guard !closed, canRequest, let window,
              manual || (NSApp.isActive && window.window?.isVisible == true) else { return }
        task = Task { [weak self, engine] in
            defer { self?.task = nil }
            guard let self else { return }
            do {
                if window.session.needsSyncRecovery, !MacSync.incomingExists(root: window.session.store.root) {
                    try window.applySync({})
                }
                if window.session.store.hasPendingStructure { try window.restoreWorkspace() }
                if isPaused {
                    _ = try await engine.recover(apply: application)
                    if window.session.needsSyncRecovery { try window.applySync({}) }
                    presentStatus()
                    return
                }
                let result = try await engine.synchronize(prepare: { [weak self] in
                    guard let self else { throw CancellationError() }
                    try await self.prepare()
                }, apply: application, progress: { [weak self] text in
                    await self?.status(text)
                })
                if window.session.needsSyncRecovery { try window.applySync({}) }
                activeConflict = nil
                window.session.syncRevision = result.revision
                if result.skipped.isEmpty {
                    status(result.pending > 0 ? "已同步 · 另有 \(result.pending) 项本机更改待上传" : "笔记已同步")
                    if result.pending > 0 { scheduleSoon(delay: 2.0) }
                } else {
                    let shown = result.skipped.sorted { $0.key < $1.key }.prefix(3).map { "\($0.key)（\($0.value)）" }.joined(separator: "；")
                    status("\(result.skipped.count) 项未同步：\(shown)")
                }
            } catch {
                activeConflict = try? await engine.conflictReview()
                showSyncError(error)
            }
        }
    }

    private var application: MacSync.Apply {
        { [weak self] action in
            guard let self else { throw CancellationError() }
            try await self.apply(action)
        }
    }

    private func prepare() throws {
        guard let window, !closed else { throw CancellationError() }
        guard window.canApplySync, window.session.canManageFolders else { throw SyncEditorBusy() }
        try window.session.flush()
    }

    private func apply(_ action: @Sendable () throws -> Void) throws {
        guard let window, !closed else { throw CancellationError() }
        try window.applySync(action)
    }

    static func activationAlert() -> NSAlert {
        let alert = NSAlert(); alert.messageText = "启用双向同步？"
        alert.informativeText = "墨笺会先核对服务器和本机笔记。启用后，此 Mac 的新增、修改和删除会同步到其他设备。"
        alert.addButton(withTitle: "启用双向同步"); alert.addButton(withTitle: "取消")
        return alert
    }

    func confirmActivation() {
        guard canActivate, let window else { return }
        window.present(Self.activationAlert()) { [weak self] response in
            if response == .alertFirstButtonReturn { self?.activate() }
        }
    }

    func activate() {
        guard canActivate, let window, !closed else { return }
        task = Task { [weak self, engine] in
            defer { self?.task = nil }
            guard let self else { return }
            guard let session = self.window?.session, self.window?.canApplySync == true else { return }
            defer { session.syncActivationInProgress = false; self.window?.refresh() }
            do {
                try session.flush()
                session.syncActivationInProgress = true
                status("正在核对同步笔记库")
                // Activation may materialize the first v3 files while editing is suspended.
                try await engine.activate(apply: { [weak self] action in
                    guard let self else { throw CancellationError() }
                    try await self.publishActivation(action)
                })
                guard let authorization = await engine.authorization, !closed else { throw CancellationError() }
                let root = session.store.root
                if !session.store.readOnly {
                    try session.replaceStore(CanonicalStore(root: root)); window.canvas.rebind()
                }
                let writable = try CanonicalStore(root: root, writable: true, synchronization: authorization)
                var active = configuration
                active.mode = .twoWay; active.enabled = true
                try saveConfiguration(active)
                do { try window.session.replaceStore(writable) }
                catch { try saveConfiguration(configuration); throw error }
                configuration = active
                await engine.setEnabled(true)
                window.canvas.rebind(); window.refresh(reloadTree: true)
                status("双向同步已启用")
            } catch {
                let root = session.store.root
                if !session.needsSyncRecovery && !session.store.readOnly && !CanonicalStore.canOpenLocalWritable(root) {
                    do { try session.replaceStore(CanonicalStore(root: root)); window.canvas.rebind() }
                    catch { window.suspendForRecovery() }
                }
                showSyncError(error)
            }
        }
    }

    private func publishActivation(_ action: @Sendable () throws -> Void) throws {
        guard let window, !closed else { throw CancellationError() }
        guard window.canApplySync, window.session.syncActivationInProgress, !window.session.dirty else { throw SyncEditorBusy() }
        do { try action() }
        catch {
            if MacSync.incomingExists(root: window.session.store.root) { window.suspendForRecovery() }
            throw error
        }
    }

    func togglePause() {
        guard isActivated, !closed else { return }
        var next = configuration
        next.enabled.toggle()
        do { try saveConfiguration(next) }
        catch { window?.showError(error); return }
        configuration = next
        if !next.enabled { task?.cancel() }
        Task { [weak self, engine] in
            await engine.setEnabled(next.enabled)
            guard let self else { return }
            presentStatus()
            if next.enabled { request(manual: true) }
        }
    }

    func reviewConflict() {
        guard canReviewConflict, let window, !closed else { return }
        Task { [weak self, engine] in
            guard let self else { return }
            do {
                guard let review = try await engine.conflictReview() else {
                    let alert = NSAlert(); alert.messageText = "暂无同步冲突"; window.present(alert) { _ in }
                    return
                }
                let alert = NSAlert()
                alert.messageText = "处理 \(review.paths.count) 项同步冲突"
                alert.informativeText = "选择冲突项目要保留的版本。两份版本的备份仍可在冲突文件夹中查看。"
                alert.addButton(withTitle: "保留此 Mac 版本")
                alert.addButton(withTitle: "接收服务器版本")
                alert.addButton(withTitle: "取消")
                let paths = NSTextView(frame: CGRect(x: 0, y: 0, width: 480, height: 130))
                paths.isEditable = false; paths.isAutomaticSpellingCorrectionEnabled = false
                paths.font = WorkspaceFont.filePath
                paths.string = review.paths.joined(separator: "\n")
                let scroll = NSScrollView(frame: paths.frame); scroll.documentView = paths; scroll.hasVerticalScroller = true
                let reveal = NSButton(title: "在访达中查看备份", target: self, action: #selector(revealConflict(_:)))
                reveal.identifier = NSUserInterfaceItemIdentifier(review.directory.path)
                let stack = NSStackView(views: [scroll, reveal]); stack.orientation = .vertical; stack.alignment = .leading
                stack.frame = CGRect(x: 0, y: 0, width: 480, height: 168)
                scroll.widthAnchor.constraint(equalToConstant: 480).isActive = true
                scroll.heightAnchor.constraint(equalToConstant: 130).isActive = true
                alert.accessoryView = stack
                window.present(alert) { [weak self] response in
                    if response == .alertFirstButtonReturn { self?.resolve(.keepLocal, reviewID: review.id) }
                    if response == .alertSecondButtonReturn { self?.resolve(.useRemote, reviewID: review.id) }
                }
            } catch { window.showError(error) }
        }
    }

    @objc private func revealConflict(_ button: NSButton) {
        if let path = button.identifier?.rawValue { NSWorkspace.shared.open(URL(fileURLWithPath: path)) }
    }

    private func resolve(_ choice: MacSyncConflictChoice, reviewID: String) {
        guard canReviewConflict, !closed else { return }
        task = Task { [weak self, engine] in
            guard let self else { return }
            defer { task = nil }
            do {
                try await engine.resolveConflict(choice, reviewID: reviewID, prepare: { [weak self] in
                    guard let self else { throw CancellationError() }
                    try await self.prepare()
                }, apply: application)
                status(isPaused ? "冲突已处理 · 同步已暂停" : "冲突已处理")
                Task { @MainActor [weak self] in self?.request(manual: true) }
            } catch { showSyncError(error) }
        }
    }

    private func showSyncError(_ error: Error) {
        if Task.isCancelled {
            status(isPaused ? "同步已暂停 · 编辑将保存在本机" : "同步将在返回前台后继续")
        } else if error is SyncEditorBusy {
            status(error.localizedDescription)
        } else if case MacSyncError.busy = error {
            status("本地有新保存，下一轮继续同步")
            scheduleSoon(delay: 3.0)
        } else {
            status("同步未完成：\(error.localizedDescription)")
        }
    }

    private func status(_ text: String) { window?.session.syncStatus = text; window?.refresh() }
    func pauseInBackground() {
        // Do not cancel an in-flight upload/commit when the app resigns active (e.g., switching windows or sheets).
        // Periodic timer checks NSApp.isActive, so background polling naturally pauses while active commits complete cleanly.
        debouncedSync?.cancel(); debouncedSync = nil
    }
    func close() { closed = true; debouncedSync?.cancel(); debouncedSync = nil; timer?.invalidate(); timer = nil; task?.cancel() }
}
