import AppKit
import MojianCore

@MainActor final class NoteCanvas: NSView, NSTextViewDelegate, NSTextFieldDelegate {
    let session: DesktopSession
    let renderer: MacRenderer
    var viewport: Viewport
    var selected = Set<String>() { didSet { if oldValue != selected { selectionChanged?() } } }
    /// Mouse/trackpad route: select content, or use the active preset (persisted per device).
    var mouseWriting: Bool { get { session.mouseWriting } set { session.mouseWriting = newValue } }
    var viewportChanged: (() -> Void)?
    var selectionChanged: (() -> Void)?
    var editText: ((JSON?, CGPoint) -> Void)?
    var renameTitle: ((String) -> Void)?
    private var points = [InkSample]()
    private var before: PageDocument?
    private var start = CGPoint.zero
    private var startScreen = CGPoint.zero
    private var previous = CGPoint.zero
    private var gesture = ""
    private var dragExceededSlop = false
    private var pendingTitleTap = false
    private var pendingTextItemTap: JSON?
    private var resizeHandle: Int?
    private var originalBounds = CGRect.null
    private var startTime = 0.0

    // Direct in-place canvas editors (transparent, borderless — matching Windows editing experience).
    private var activeTextEditor: InlineCanvasTextView?
    private var activeTextItem: JSON?
    private var activeTextDocOrigin = CGPoint.zero
    private var activeTextIsNew = false
    private var activeTitleEditor: NSTextField?
    private var activeTitleOriginal = ""
    private var committingInline = false

    var isEditingTitle: Bool { activeTitleEditor != nil }
    var isEditingText: Bool { activeTextEditor != nil }
    var hasActiveEdit: Bool { (!gesture.isEmpty && gesture != "pan") || isEditingTitle || isEditingText }

    override var isFlipped: Bool { true }
    override var acceptsFirstResponder: Bool { true }
    override func acceptsFirstMouse(for event: NSEvent?) -> Bool { true }
    init(session: DesktopSession) {
        self.session = session; renderer = MacRenderer(store: session.store); viewport = session.viewport()
        super.init(frame: .zero)
        wantsLayer = true; layer?.backgroundColor = NSColor(hex: "#0A0A0A").cgColor
        setAccessibilityLabel("笔记画布"); setAccessibilityRole(.group)
        renderer.stagedAsset = { [weak session] name in session?.stagedAsset(name) }
        if let d = session.document { renderer.bind(d) }
    }
    required init?(coder: NSCoder) { fatalError("init(coder:) is unavailable") }
    func rebind(resetViewport: Bool = false) {
        if resetViewport { dismissInlineEditors(commit: false) }
        renderer.store = session.store
        if resetViewport { viewport = session.viewport(); selected.removeAll() }
        if let d = session.document { renderer.bind(d) }
        repositionInlineEditors()
        needsDisplay = true
    }
    var visibleDocument: CGRect {
        let a = viewport.document(.zero), b = viewport.document(CGPoint(x: bounds.width, y: bounds.height))
        return CGRect(x: a.x, y: a.y, width: b.x - a.x, height: b.y - a.y)
    }
    override func draw(_ dirtyRect: NSRect) {
        NSColor(hex: "#0A0A0A").setFill(); bounds.fill()
        guard let d = session.document, let page = session.displayPage, let c = NSGraphicsContext.current?.cgContext else {
            let text: String
            if session.needsSyncRecovery { text = "等待恢复笔记库" }
            else if session.store.readOnly { text = "选择一个页面开始阅读" }
            else { text = "创建或选择一个页面" }
            (text as NSString).draw(at: CGPoint(x: 40, y: 80), withAttributes: [.font: WorkspaceFont.body, .foregroundColor: NSColor.secondaryLabelColor]); return
        }
        c.saveGState(); c.translateBy(x: viewport.x, y: viewport.y); c.scaleBy(x: viewport.scale, y: viewport.scale)
        renderer.drawPaper(page, in: c, visible: visibleDocument, scale: viewport.scale, hideTitle: isEditingTitle)
        renderer.draw(d, page: page, in: c, visible: visibleDocument, hidingTextID: activeTextItem?["id"].string)
        if gesture == "ink" || gesture == "shape", !points.isEmpty {
            let samples = gesture == "shape" ? session.settings.shape.points(from: points[0].point, to: points.last!.point) : points
            let stroke = session.settings.stroke(samples, shape: gesture == "shape")
            c.setFillColor(renderer.inkColor(stroke, page: page, printing: false).cgColor)
            c.setAlpha(renderer.opacity(stroke)); c.addPath(InkPath.make(stroke, completed: false)); c.fillPath()
        }
        c.setAlpha(1)
        if gesture == "lasso" || gesture == "marquee", points.count > 1 {
            c.setStrokeColor(Palette.accent.cgColor); c.setLineWidth(1 / viewport.scale); c.setLineDash(phase: 0, lengths: [4 / viewport.scale, 3 / viewport.scale])
            if gesture == "marquee" { c.stroke(Geometry.rect(points: [points[0].point, points.last!.point])) }
            else { c.beginPath(); c.move(to: points[0].point); for p in points.dropFirst() { c.addLine(to: p.point) }; c.strokePath() }
        }
        let selection = renderer.bounds(for: selected)
        if !selection.isNull && !isEditingText {
            c.setStrokeColor(Palette.accent.cgColor); c.setFillColor(NSColor(hex: "#1B1B1B").cgColor)
            c.setLineWidth(1 / viewport.scale); c.setLineDash(phase: 0, lengths: [3 / viewport.scale, 3 / viewport.scale]); c.stroke(selection)
            c.setLineDash(phase: 0, lengths: [])
            for handle in Geometry.handles(selection) {
                let r = CGRect(x: handle.x - 3 / viewport.scale, y: handle.y - 3 / viewport.scale, width: 6 / viewport.scale, height: 6 / viewport.scale)
                c.fill(r); c.stroke(r)
            }
        }
        if let editor = activeTextEditor {
            // Subtle transparent guide matching Windows inline text-box frame.
            let docRect = CGRect(
                x: (editor.frame.minX - viewport.x) / viewport.scale,
                y: (editor.frame.minY - viewport.y) / viewport.scale,
                width: editor.frame.width / viewport.scale,
                height: editor.frame.height / viewport.scale
            )
            c.setStrokeColor(Palette.accent.withAlphaComponent(0.55).cgColor)
            c.setLineWidth(1 / viewport.scale)
            c.setLineDash(phase: 0, lengths: [3 / viewport.scale, 3 / viewport.scale])
            c.stroke(docRect)
            c.setLineDash(phase: 0, lengths: [])
        }
        c.restoreGState()
    }

    // MARK: Direct in-place canvas text-box & page title editing

    func beginInlineTextEdit(item: JSON?, at docPoint: CGPoint) {
        guard session.canEdit, let page = session.displayPage else { return }
        commitInlineEditors()
        let baseItem = item ?? .object([
            "id": .string(JSON.id("text")),
            "x": .number(docPoint.x),
            "y": .number(docPoint.y),
            "width": .number(360),
            "height": .number(48),
            "fontSize": .number(16),
            "text": .string("")
        ])
        activeTextItem = baseItem
        activeTextIsNew = (item == nil)
        activeTextDocOrigin = CGPoint(x: baseItem["x"].number(docPoint.x), y: baseItem["y"].number(docPoint.y))
        selected = item == nil ? [] : [baseItem["id"].string]

        let editor = InlineCanvasTextView(frame: .zero)
        editor.drawsBackground = false
        editor.backgroundColor = .clear
        editor.isRichText = false
        editor.isAutomaticQuoteSubstitutionEnabled = false
        editor.isAutomaticDashSubstitutionEnabled = false
        editor.isVerticallyResizable = true
        editor.isHorizontallyResizable = false
        editor.textContainerInset = NSSize(width: 2, height: 2)
        editor.textContainer?.lineFragmentPadding = 2
        editor.textContainer?.widthTracksTextView = true
        editor.delegate = self
        editor.onCommit = { [weak self] in self?.commitInlineTextEdit() }
        editor.onCancel = { [weak self] in self?.cancelInlineTextEdit() }

        let fontSize = max(8, baseItem["fontSize"].number(16)) * viewport.scale
        var font = NSFont.systemFont(ofSize: fontSize, weight: baseItem["bold"].bool() ? .bold : .regular)
        if baseItem["italic"].bool() { font = NSFontManager.shared.convert(font, toHaveTrait: .italicFontMask) }
        let color = renderer.inkColor(baseItem, page: page, printing: false)
        let paragraph = NSMutableParagraphStyle()
        paragraph.lineSpacing = max(0, baseItem["lineSpacing"].number(1) - 1) * fontSize
        paragraph.alignment = baseItem["alignment"].string == "Center" ? .center : baseItem["alignment"].string == "Right" ? .right : .left

        editor.font = font
        editor.textColor = color
        editor.insertionPointColor = color
        editor.defaultParagraphStyle = paragraph
        editor.typingAttributes = [.font: font, .foregroundColor: color, .paragraphStyle: paragraph]
        editor.string = baseItem["text"].string

        activeTextEditor = editor
        addSubview(editor)
        repositionInlineEditors()
        window?.makeFirstResponder(editor)
        editor.setSelectedRange(NSRange(location: (editor.string as NSString).length, length: 0))
        needsDisplay = true
    }

    func beginInlineTitleEdit() {
        guard session.canEdit, let page = session.displayPage, page.view["pageTitleVisible"].bool(true) else { return }
        commitInlineEditors()
        activeTitleOriginal = page.title

        let field = NSTextField(string: page.title)
        field.isBordered = false
        field.isBezeled = false
        field.drawsBackground = false
        field.backgroundColor = .clear
        field.focusRingType = .none
        field.isEditable = true
        field.isSelectable = true
        field.usesSingleLineMode = true
        field.cell?.isScrollable = true
        field.cell?.wraps = false
        field.placeholderString = "无标题页"
        field.delegate = self
        field.textColor = page.dark ? .white : .black
        field.font = NSFont.systemFont(ofSize: max(10, 23 * viewport.scale), weight: .semibold)

        activeTitleEditor = field
        addSubview(field)
        repositionInlineEditors()
        window?.makeFirstResponder(field)
        if let editor = field.currentEditor() as? NSTextView {
            editor.insertionPointColor = page.dark ? .white : .black
            editor.setSelectedRange(NSRange(location: (field.stringValue as NSString).length, length: 0))
        }
        needsDisplay = true
    }

    func commitInlineEditors() {
        commitInlineTextEdit()
        commitInlineTitleEdit()
    }

    private func dismissInlineEditors(commit: Bool) {
        if commit {
            commitInlineEditors()
            return
        }
        activeTextEditor?.removeFromSuperview()
        activeTextEditor = nil
        activeTextItem = nil
        activeTextIsNew = false
        activeTitleEditor?.removeFromSuperview()
        activeTitleEditor = nil
        needsDisplay = true
    }

    private func commitInlineTextEdit() {
        guard !committingInline, let editor = activeTextEditor, var item = activeTextItem else { return }
        committingInline = true
        defer { committingInline = false }
        let text = editor.string
        let docHeight = max(item["height"].number(48), Double(editor.frame.height) / max(0.01, viewport.scale))
        let docWidth = max(item["width"].number(360), Double(editor.frame.width) / max(0.01, viewport.scale))
        let isNew = activeTextIsNew
        editor.removeFromSuperview()
        activeTextEditor = nil
        activeTextItem = nil
        activeTextIsNew = false

        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        if trimmed.isEmpty {
            if !isNew {
                let id = item["id"].string
                session.mutate { d in d.texts.removeAll { $0["id"].string == id } }
                selected.remove(id)
            }
        } else {
            item["text"] = .string(text)
            item["width"] = .number(docWidth)
            item["height"] = .number(docHeight)
            let targetID = item["id"].string
            session.mutate { d in
                if let index = d.texts.firstIndex(where: { $0["id"].string == targetID }) {
                    d.texts[index] = item
                } else {
                    d.texts.append(item)
                }
            }
            selected = [targetID]
        }
        if let d = session.document { renderer.bind(d) }
        needsDisplay = true
    }

    private func cancelInlineTextEdit() {
        guard let editor = activeTextEditor else { return }
        editor.removeFromSuperview()
        activeTextEditor = nil
        activeTextItem = nil
        activeTextIsNew = false
        window?.makeFirstResponder(self)
        needsDisplay = true
    }

    private func commitInlineTitleEdit() {
        guard !committingInline, let field = activeTitleEditor else { return }
        committingInline = true
        defer { committingInline = false }
        let next = field.stringValue.trimmingCharacters(in: .whitespacesAndNewlines)
        let original = activeTitleOriginal
        field.removeFromSuperview()
        activeTitleEditor = nil
        needsDisplay = true
        if !next.isEmpty && next != original {
            renameTitle?(next)
        }
    }

    private func cancelInlineTitleEdit() {
        guard let field = activeTitleEditor else { return }
        field.removeFromSuperview()
        activeTitleEditor = nil
        window?.makeFirstResponder(self)
        needsDisplay = true
    }

    private func repositionInlineEditors() {
        if let editor = activeTextEditor, let item = activeTextItem, let page = session.displayPage {
            let fontSize = max(8, item["fontSize"].number(16)) * viewport.scale
            var font = NSFont.systemFont(ofSize: fontSize, weight: item["bold"].bool() ? .bold : .regular)
            if item["italic"].bool() { font = NSFontManager.shared.convert(font, toHaveTrait: .italicFontMask) }
            editor.font = font
            let color = renderer.inkColor(item, page: page, printing: false)
            editor.textColor = color
            editor.insertionPointColor = color

            let docW = max(120, item["width"].number(360))
            let minDocH = max(36, item["height"].number(48))
            let screenOrigin = CGPoint(x: viewport.x + activeTextDocOrigin.x * viewport.scale,
                                       y: viewport.y + activeTextDocOrigin.y * viewport.scale)
            let screenW = max(80, docW * viewport.scale)
            editor.textContainer?.containerSize = NSSize(width: screenW, height: .greatestFiniteMagnitude)
            editor.layoutManager?.ensureLayout(for: editor.textContainer!)
            let used = editor.layoutManager?.usedRect(for: editor.textContainer!) ?? .zero
            let screenH = max(minDocH * viewport.scale, ceil(used.height) + 12)
            editor.frame = CGRect(x: screenOrigin.x, y: screenOrigin.y, width: screenW, height: screenH)
        }
        if let field = activeTitleEditor, let page = session.displayPage {
            let font = NSFont.systemFont(ofSize: max(10, 23 * viewport.scale), weight: .semibold)
            field.font = font
            field.textColor = page.dark ? .white : .black
            let x = viewport.x + 24 * viewport.scale
            let y = viewport.y + 20 * viewport.scale
            let maxW = max(140, (page.width - 48) * viewport.scale)
            let measured = (field.stringValue.isEmpty ? "无标题页" : field.stringValue as NSString).size(withAttributes: [.font: font])
            let w = min(maxW, max(140, ceil(measured.width) + 28))
            let h = max(28, ceil(measured.height) + 6)
            field.frame = CGRect(x: x, y: y, width: w, height: h)
        }
    }

    func textDidChange(_ notification: Notification) {
        repositionInlineEditors()
        needsDisplay = true
    }

    func textDidEndEditing(_ notification: Notification) {
        commitInlineTextEdit()
    }

    func controlTextDidChange(_ obj: Notification) {
        repositionInlineEditors()
    }

    func controlTextDidEndEditing(_ obj: Notification) {
        commitInlineTitleEdit()
    }

    func control(_ control: NSControl, textView: NSTextView, doCommandBy commandSelector: Selector) -> Bool {
        if commandSelector == #selector(NSResponder.insertNewline(_:)) {
            commitInlineTitleEdit()
            window?.makeFirstResponder(self)
            return true
        }
        if commandSelector == #selector(NSResponder.cancelOperation(_:)) {
            cancelInlineTitleEdit()
            return true
        }
        return false
    }

    // MARK: Pointer / tablet / scroll handling

    private func location(_ event: NSEvent) -> CGPoint { convert(event.locationInWindow, from: nil) }
    private func sample(_ event: NSEvent) -> InkSample {
        let p = viewport.document(location(event)), tablet = event.subtype == .tabletPoint
        return InkSample(x: p.x, y: p.y, pressure: tablet ? Double(event.pressure) : 0.5,
                         elapsed: max(0, (event.timestamp - startTime) * 1000), tiltX: tablet ? event.tilt.x : 0, tiltY: tablet ? event.tilt.y : 0)
    }
    override func mouseDown(with event: NSEvent) { begin(event, forced: nil) }
    override func rightMouseDown(with event: NSEvent) { begin(event, forced: "lasso") }
    override func otherMouseDown(with event: NSEvent) { begin(event, forced: "pan") }
    private func begin(_ event: NSEvent, forced: String?) {
        commitInlineEditors()
        window?.makeFirstResponder(self)
        guard session.document != nil else { return }
        startTime = event.timestamp
        startScreen = location(event)
        start = viewport.document(startScreen)
        previous = startScreen
        dragExceededSlop = false
        pendingTitleTap = false
        pendingTextItemTap = nil
        points = [sample(event)]; before = session.document
        if forced == "pan" || event.modifierFlags.contains(.option) { gesture = "pan"; return }
        guard session.canEdit else { gesture = "pan"; return }
        if let forced { gesture = forced; needsDisplay = true; return }
        let tablet = event.subtype == .tabletPoint
        if tablet || mouseWriting {
            switch session.settings.tool {
            case .pen, .highlighter: gesture = "ink"
            case .shape: gesture = "shape"
            case .eraser: gesture = "erase"; erase(at: start)
            case .lasso: gesture = "lasso"
            case .hand: gesture = "pan"
            }
            needsDisplay = true; return
        }
        // Tight-bounds page title hit test (mouse/trackpad only, never stylus/drag).
        if let page = session.displayPage, page.view["pageTitleVisible"].bool(true),
           renderer.titleDocumentBounds(for: page).contains(start) {
            pendingTitleTap = true
            selected.removeAll()
            gesture = "titleTap"
            needsDisplay = true
            return
        }
        originalBounds = renderer.bounds(for: selected)
        resizeHandle = originalBounds.isNull ? nil : Geometry.handle(at: start, bounds: originalBounds, radius: 8 / viewport.scale)
        if resizeHandle != nil { gesture = "transform"; return }
        if !originalBounds.isNull && originalBounds.contains(start) {
            if selected.count == 1, let (category, item) = renderer.hit(start, radius: 3 / viewport.scale),
               category == "textItems", selected.contains(item["id"].string) {
                pendingTextItemTap = item
            }
            gesture = "transform"
            return
        }
        if let (category, item) = renderer.hit(start, radius: 3 / viewport.scale) {
            selected = [item["id"].string]
            if event.clickCount >= 2, category == "textItems" {
                beginInlineTextEdit(item: item, at: start)
                gesture = ""
            } else {
                originalBounds = renderer.bounds(for: selected); resizeHandle = nil; gesture = "transform"
            }
        } else {
            selected.removeAll()
            gesture = "marquee"
        }
        needsDisplay = true
    }
    override func mouseDragged(with event: NSEvent) { move(event) }
    override func rightMouseDragged(with event: NSEvent) { move(event) }
    override func otherMouseDragged(with event: NSEvent) { move(event) }
    private func move(_ event: NSEvent) {
        let s = sample(event), screen = location(event)
        if hypot(screen.x - startScreen.x, screen.y - startScreen.y) > 5 {
            dragExceededSlop = true
            if gesture == "titleTap" { pendingTitleTap = false; gesture = "marquee" }
        }
        switch gesture {
        case "pan":
            viewport.x += screen.x - previous.x; viewport.y += screen.y - previous.y
            session.remember(viewport); viewportChanged?()
        case "ink", "shape", "marquee", "lasso": points.append(s)
        case "erase": erase(at: s.point)
        case "transform":
            guard dragExceededSlop || resizeHandle != nil, var d = before, !originalBounds.isNull else { break }
            pendingTextItemTap = nil
            let delta = CGPoint(x: s.x - start.x, y: s.y - start.y)
            let target = resizeHandle.map { Geometry.resize(originalBounds, handle: $0, delta: delta, minimum: 2 / viewport.scale) } ?? originalBounds.offsetBy(dx: delta.x, dy: delta.y)
            d.transform(ids: selected, from: originalBounds, to: target); session.document = d; renderer.bind(d)
        default: break
        }
        previous = screen; needsDisplay = true
    }
    override func mouseUp(with event: NSEvent) { end(event) }
    override func rightMouseUp(with event: NSEvent) { end(event) }
    override func otherMouseUp(with event: NSEvent) { end(event) }
    private func end(_ event: NSEvent) {
        if gesture == "titleTap" {
            let shouldEdit = pendingTitleTap && !dragExceededSlop
            gesture = ""; pendingTitleTap = false; points.removeAll(); before = nil
            if shouldEdit { beginInlineTitleEdit() }
            needsDisplay = true
            return
        }
        if gesture == "ink" || gesture == "shape" {
            points.append(sample(event))
            let shape = gesture == "shape", samples = shape ? session.settings.shape.points(from: points[0].point, to: points.last!.point) : points
            let stroke = session.settings.completedStroke(samples, shape: shape)
            session.mutate { $0.strokes.append(stroke) }
        } else if gesture == "transform" {
            if let tapText = pendingTextItemTap, !dragExceededSlop {
                gesture = ""; points.removeAll(); before = nil; pendingTextItemTap = nil
                beginInlineTextEdit(item: tapText, at: start)
                return
            }
            if dragExceededSlop || resizeHandle != nil, let before { session.commitPreview(before) }
        } else if gesture == "erase", let before {
            session.commitPreview(before)
        } else if gesture == "marquee" {
            if !dragExceededSlop, let page = session.displayPage, renderer.paperBounds(page).contains(start) {
                // Single click on blank paper in select mode: start direct in-place text typing (Windows-like).
                gesture = ""; points.removeAll(); before = nil
                beginInlineTextEdit(item: nil, at: start)
                return
            }
            if let document = session.document, let first = points.first, let last = points.last {
                let b = Geometry.rect(points: [first.point, last.point])
                let polygon = [b.origin, CGPoint(x: b.maxX, y: b.minY), CGPoint(x: b.maxX, y: b.maxY), CGPoint(x: b.minX, y: b.maxY)]
                selected = Geometry.selected(in: document, polygon: polygon)
            }
        } else if gesture == "lasso", let document = session.document {
            selected = Geometry.selected(in: document, polygon: points.map(\.point))
        }
        gesture = ""; points.removeAll(); before = nil; pendingTextItemTap = nil; pendingTitleTap = false
        if let d = session.document { renderer.bind(d) }; needsDisplay = true
    }
    private func erase(at point: CGPoint) {
        guard var d = session.document else { return }
        let ids = renderer.stroke(at: point, radius: session.settings.eraserRadiusMM * unitsPerMM)
        guard !ids.isEmpty else { return }
        d.strokes.removeAll { ids.contains($0["id"].string) }; session.document = d; renderer.bind(d)
    }
    /// Applies scroll-wheel / two-finger scroll deltas to a flipped document viewport.
    static func applyScroll(
        to viewport: inout Viewport,
        deltaX: Double,
        deltaY: Double,
        hasPreciseDeltas: Bool,
        commandPressed: Bool,
        shiftPressed: Bool,
        anchor: CGPoint
    ) {
        let unit = hasPreciseDeltas ? 1.0 : 12.0
        let dx = deltaX * unit
        let dy = deltaY * unit
        if commandPressed {
            let step = max(-0.5, min(0.5, dy * 0.01))
            viewport.zoom(viewport.scale * exp(step), anchor: anchor)
        } else if shiftPressed && dx == 0 && dy != 0 {
            viewport.x += dy
        } else {
            viewport.x += dx
            viewport.y += dy
        }
    }
    override func scrollWheel(with event: NSEvent) {
        Self.applyScroll(
            to: &viewport,
            deltaX: Double(event.scrollingDeltaX),
            deltaY: Double(event.scrollingDeltaY),
            hasPreciseDeltas: event.hasPreciseScrollingDeltas,
            commandPressed: event.modifierFlags.contains(.command),
            shiftPressed: event.modifierFlags.contains(.shift),
            anchor: location(event)
        )
        session.remember(viewport); repositionInlineEditors(); viewportChanged?(); needsDisplay = true
    }
    override func magnify(with event: NSEvent) {
        guard !session.settings.pinchLocked else { return }
        viewport.zoom(viewport.scale * (1 + event.magnification), anchor: location(event))
        session.remember(viewport); repositionInlineEditors(); viewportChanged?(); needsDisplay = true
    }
    func zoom(_ value: Double) {
        viewport.zoom(value, anchor: CGPoint(x: bounds.midX, y: bounds.midY))
        session.remember(viewport); repositionInlineEditors(); viewportChanged?(); needsDisplay = true
    }
    func fitPage() {
        guard let page = session.displayPage else { return }
        let b = renderer.paperBounds(page), scale = min(64, max(0.5, (bounds.width - 64) / max(1, b.width)))
        viewport = Viewport(scale: scale, x: (bounds.width - b.width * scale) / 2 - b.minX * scale, y: 24 - b.minY * scale)
        session.remember(viewport); repositionInlineEditors(); viewportChanged?(); needsDisplay = true
    }
    func deleteSelection() {
        guard !selected.isEmpty else { return }
        let ids = selected; session.mutate { $0.delete(ids: ids) }; selected.removeAll(); rebind()
    }
    override func keyDown(with event: NSEvent) {
        if event.keyCode == 51 || event.keyCode == 117 { deleteSelection() }
        else if event.keyCode == 53 { selected.removeAll(); needsDisplay = true }
        else if event.keyCode == 36, selected.count == 1,
                let id = selected.first,
                let textItem = session.document?.texts.first(where: { $0["id"].string == id }) {
            beginInlineTextEdit(item: textItem, at: CGPoint(x: textItem["x"].number(), y: textItem["y"].number()))
        } else { super.keyDown(with: event) }
    }
    override func cancelOperation(_ sender: Any?) {
        if isEditingTitle { cancelInlineTitleEdit(); return }
        if isEditingText { commitInlineTextEdit(); return }
        if gesture == "transform" || gesture == "erase", let before { session.document = before; rebind() }
        gesture = ""; points.removeAll(); before = nil; selected.removeAll(); needsDisplay = true
    }
}

/// Transparent in-place canvas text view supporting Escape (commit) and Cmd+Enter (commit).
@MainActor final class InlineCanvasTextView: NSTextView {
    var onCommit: (() -> Void)?
    var onCancel: (() -> Void)?
    override func keyDown(with event: NSEvent) {
        if event.keyCode == 53 { // Escape commits non-empty or discards empty draft
            onCommit?()
            return
        }
        if event.keyCode == 36 && event.modifierFlags.contains(.command) {
            onCommit?()
            return
        }
        super.keyDown(with: event)
    }
}
