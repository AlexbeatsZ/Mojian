import AppKit
import MojianCore

/// One vector export implementation for the editor and read-only command-line consumers.
@MainActor enum MacPDFExport {
    static func data(renderer: MacRenderer, page: Page, document d: PageDocument, printing: Bool = false) throws -> Data {
        let result = NSMutableData(), consumer = CGDataConsumer(data: result)!
        guard let c = CGContext(consumer: consumer, mediaBox: nil, nil) else { throw MojianError.invalid("无法创建 PDF") }
        let legacy = page.id.hasPrefix("page-notein-") || page.id.hasPrefix("page-onenote-")
        let outputPage = Page(page.json)
        if legacy && page.paper != "PDF" { var v = outputPage.view; v["paperSize"] = .string("BOUNDLESS"); outputPage.view = v }
        for sheet in ExportPlan.sheets(page: outputPage, document: d, a4Gap: 32) {
            let media = CGRect(x: 0, y: 0, width: sheet.widthPoints, height: sheet.heightPoints)
            var box = media
            let boxData = Data(bytes: &box, count: MemoryLayout<CGRect>.size)
            c.beginPDFPage([kCGPDFContextMediaBox as String: boxData] as CFDictionary)
            c.setFillColor(renderer.paperColor(page, printing: printing).cgColor); c.fill(media)
            c.saveGState(); c.translateBy(x: 0, y: media.height); c.scaleBy(x: sheet.scale, y: -sheet.scale); c.translateBy(x: -sheet.source.minX, y: -sheet.source.minY); c.clip(to: sheet.source)
            let prior = NSGraphicsContext.current; NSGraphicsContext.current = NSGraphicsContext(cgContext: c, flipped: true)
            renderer.drawPaper(page, in: c, visible: sheet.source, printing: printing)
            renderer.draw(d, page: page, in: c, visible: sheet.source, printing: printing)
            NSGraphicsContext.current = prior; c.restoreGState(); c.endPDFPage()
        }
        c.closePDF(); return result as Data
    }

    /// Resolve the exact requested page through its canonical library. No session,
    /// preferences, sync activation, editor save, or library write is involved.
    static func readOnlyPage(at input: URL) throws -> Data {
        let file = input.standardizedFileURL.resolvingSymlinksInPath()
        guard file.pathExtension.lowercased() == "mojian" else {
            throw MojianError.invalid("请选择 .mojian 页面文件")
        }
        var root = file.deletingLastPathComponent()
        while root.path != "/" {
            let marker = root.appendingPathComponent(".mojian")
            if (try? marker.resourceValues(forKeys: [.isDirectoryKey, .isSymbolicLinkKey]))?.isDirectory == true,
               (try? marker.resourceValues(forKeys: [.isSymbolicLinkKey]))?.isSymbolicLink != true { break }
            root.deleteLastPathComponent()
        }
        guard root.path != "/" else { throw MojianError.invalid("找不到页面所属的墨笺笔记库") }
        let store = try CanonicalStore(root: root)
        for owner in try store.loadLibrary() {
            for page in owner.pages {
                guard try store.pageURL(notebook: owner.id, page: page.id).standardizedFileURL.resolvingSymlinksInPath().path == file.path else { continue }
                let document = try store.loadPage(notebook: owner.id, page: page.id)
                let renderer = MacRenderer(store: store)
                renderer.bind(document)
                return try data(renderer: renderer, page: AppearanceBridge.display(page), document: document)
            }
        }
        throw MojianError.invalid("页面不在墨笺笔记库中")
    }
}
