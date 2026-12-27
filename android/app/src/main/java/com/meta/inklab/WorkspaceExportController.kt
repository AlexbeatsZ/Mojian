package com.meta.inklab

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.print.PrintAttributes
import android.print.PrintManager
import android.widget.Toast
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.util.Locale
import java.util.concurrent.Executor
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.ceil

internal data class WorkspaceExportSelection(
    val notebook: NotebookWorkspace,
    val pages: List<NotePage>,
    val title: String,
    val folder: LibraryFolder? = null,
)

internal data class FolderPackageSource(
    val repository: PageContentRepository,
    val folder: LibraryFolder,
    val currentPageId: String?,
    val layers: Map<String, Bitmap>,
)

/** Owns the system picker and the lifetime of output and offscreen rendering sessions. */
internal class WorkspaceExportController(
    private val activity: Activity,
    private val worker: Executor,
    private val pickerRequest: Int,
) {
    private sealed interface Destination {
        data class Output(
            val selection: WorkspaceExportSelection,
            val repository: PageContentRepository,
            val options: ExportOptions,
            val session: ExportProductSession?,
        ) : Destination

        data class Folder(val id: String) : Destination
    }

    private val sessions = mutableSetOf<ExportProductSession>()
    private var pendingDestination: Destination? = null

    fun createSession(
        notebookId: String,
        pages: List<NotePage>,
        repository: PageContentRepository,
        appearance: AppearancePreferences,
    ): ExportProductSession {
        val identities = pages.map { page ->
            ExportPageIdentity(
                page.id, page.title, appearance.display(page.viewSettings),
                page.pdfPage?.let { PdfOutputPageSize(it.widthPoints, it.heightPoints) },
            )
        }
        return ExportProductSession(activity, repository, notebookId, identities).also { sessions += it }
    }

    fun releaseSession(session: ExportProductSession) {
        session.cancel()
        sessions.remove(session)
    }

    fun close() {
        pendingDestination = null
        sessions.forEach(ExportProductSession::cancel)
        sessions.clear()
    }

    fun showOptions(
        palette: ChromePalette,
        printing: Boolean,
        scopes: Map<ExportScope, WorkspaceExportSelection>,
        repository: PageContentRepository,
        appearance: AppearancePreferences,
        initialOptions: ExportOptions,
        onOptionsChanged: (ExportOptions) -> Unit,
    ) {
        val summaries = scopes.mapValues { (_, source) ->
            createSession(source.notebook.id, source.pages, repository, appearance)
        }
        ExportOptionsDialog(
            activity, palette, printing,
            images = { options -> summaries.getValue(options.scope).images() },
            describe = { options ->
                val (_, pages, title, folder) = scopes.getValue(options.scope)
                val packageFormat = !printing && options.format == ExportFormat.PACKAGE
                require(pages.isNotEmpty() || (packageFormat && folder != null)) {
                    "请先选择要导出的${options.scope.label}"
                }
                if (packageFormat) "$title\n${pages.size} 个笔记页面，包含可编辑内容和原始附件"
                else {
                    val plan = summaries.getValue(options.scope).plan(options)
                    "$title\n${pages.size} 个笔记页面 → 本次输出 ${plan.pages.size} 页"
                }
            },
            action = { options, preview ->
                startOutput(scopes.getValue(options.scope), repository, appearance, options, printing, preview)
            },
            summaryExecutor = worker,
            onDismiss = { summaries.values.forEach(::releaseSession) },
            initialOptions = initialOptions,
            onOptionsChanged = onOptionsChanged,
        ).show()
    }

    fun startOutput(
        selection: WorkspaceExportSelection,
        repository: PageContentRepository,
        appearance: AppearancePreferences,
        options: ExportOptions = ExportOptions(),
        printing: Boolean = false,
        preview: Boolean = false,
    ) {
        runCatching {
            val (notebook, pages, title, folder) = selection
            val resolved = options.forOutput(printing)
            val nativePreview = printing || preview
            require(pages.isNotEmpty() || (!nativePreview && resolved.format == ExportFormat.PACKAGE && folder != null)) {
                "当前范围没有页面"
            }
            val session = if (resolved.format != ExportFormat.PACKAGE || nativePreview) {
                createSession(notebook.id, pages, repository, appearance)
            } else null
            if (nativePreview) startPrintPreview(title, checkNotNull(session), resolved)
            else launchPicker(Destination.Output(selection, repository, resolved, session), title, resolved.format)
        }.onFailure(::reportFailure)
    }

    fun startFolderPackage(folder: LibraryFolder) {
        runCatching { launchPicker(Destination.Folder(folder.id), folder.title, ExportFormat.PACKAGE) }
            .onFailure(::reportFailure)
    }

    @Suppress("DEPRECATION")
    private fun launchPicker(destination: Destination, title: String, format: ExportFormat) {
        cancelPicker()
        pendingDestination = destination
        try {
            activity.startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = format.mime
                val fileName = title.replace(Regex("[\\\\/:*?\"<>|]"), "_").take(80).ifBlank { "导出" }
                putExtra(Intent.EXTRA_TITLE, "$fileName.${format.extension}")
            }, pickerRequest)
        } catch (error: Exception) {
            cancelPicker()
            throw error
        }
    }

    fun cancelPicker() {
        val output = pendingDestination as? Destination.Output
        pendingDestination = null
        output?.session?.let(::releaseSession)
    }

    fun onPickerResult(uri: Uri?, resolveFolder: (String) -> FolderPackageSource?) {
        if (uri == null) {
            cancelPicker()
            return
        }
        val destination = pendingDestination
        pendingDestination = null
        runCatching {
            when (destination) {
                is Destination.Output -> writeOutput(uri, destination)
                is Destination.Folder -> writeFolderPackage(uri, checkNotNull(resolveFolder(destination.id)) { "文件夹已不存在" })
                null -> error("导出任务已失效，请重新导出")
            }
        }.onFailure { error ->
            (destination as? Destination.Output)?.session?.let(::releaseSession)
            reportFailure(error)
        }
    }

    private fun startPrintPreview(title: String, session: ExportProductSession, options: ExportOptions) {
        try {
            worker.execute {
                try {
                    val first = session.plan(options).pages.first().sheet
                    activity.runOnUiThread {
                        if (session.isCancelled || activity.isDestroyed) return@runOnUiThread
                        runCatching {
                            val media = PrintAttributes.MediaSize(
                                "MOJIAN", "墨笺页面",
                                (first.widthPoints / 72 * 1000).toInt(), (first.heightPoints / 72 * 1000).toInt(),
                            )
                            val margin = (options.marginMm / 25.4f * 1000).toInt()
                            val attributes = PrintAttributes.Builder().setMediaSize(media)
                                .setMinMargins(PrintAttributes.Margins(margin, margin, margin, margin))
                                .setColorMode(PrintAttributes.COLOR_MODE_COLOR).build()
                            checkNotNull(activity.getSystemService(PrintManager::class.java)).print(
                                title, PaginatedPrintAdapter(title, session, options, worker) { releaseSession(session) }, attributes,
                            )
                        }.onFailure { error -> releaseSession(session); reportFailure(error) }
                    }
                } catch (error: Exception) {
                    session.cancel()
                    activity.runOnUiThread { releaseSession(session); reportFailure(error) }
                }
            }
        } catch (error: Exception) {
            releaseSession(session)
            throw error
        }
    }

    private fun writeOutput(uri: Uri, destination: Destination.Output) {
        val (selection, repository, options, session) = destination
        Toast.makeText(activity, "正在导出…", Toast.LENGTH_SHORT).show()
        worker.execute {
            try {
                val plan = session?.plan(options)
                activity.contentResolver.openOutputStream(uri, "wt").use { stream ->
                    val output = requireNotNull(stream) { "无法写入目标文件" }
                    when (options.format) {
                        ExportFormat.PDF -> {
                            val provider = checkNotNull(session)
                            VectorPdfExporter.capturePages(checkNotNull(plan), provider, options, cancelled = { provider.isCancelled }).use { pdf ->
                                if (!provider.isCancelled) pdf.writeTo(output)
                            }
                        }
                        ExportFormat.PACKAGE -> {
                            val exporter = NotebookPackageExporter(repository)
                            if (options.scope == ExportScope.PAGE) exporter.writePage(output, selection.notebook, selection.pages.first())
                            else writeFolder(exporter, output, checkNotNull(selection.folder), null, emptyMap())
                        }
                        ExportFormat.PNG_ZIP -> writeImageZip(output, checkNotNull(plan), checkNotNull(session), options)
                    }
                }
                if (session?.isCancelled != true) {
                    val pages = plan?.pages?.size ?: 0
                    showCompletion(if (pages > 0) "导出完成 · $pages 页" else "导出完成")
                }
            } catch (error: Exception) {
                if (session?.isCancelled != true) reportFailure(error)
            } finally {
                session?.let {
                    it.cancel()
                    activity.runOnUiThread { releaseSession(it) }
                }
            }
        }
    }

    private fun writeFolderPackage(uri: Uri, source: FolderPackageSource) {
        Toast.makeText(activity, "正在导出…", Toast.LENGTH_SHORT).show()
        try {
            worker.execute {
                try {
                    activity.contentResolver.openOutputStream(uri, "wt").use { stream ->
                        val output = requireNotNull(stream) { "无法写入目标文件" }
                        val png = source.layers.mapValues { (_, bitmap) ->
                            ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
                        }
                        writeFolder(NotebookPackageExporter(source.repository), output, source.folder, source.currentPageId, png)
                    }
                    showCompletion("导出完成")
                } catch (error: Exception) {
                    reportFailure(error)
                } finally {
                    source.layers.values.forEach(Bitmap::recycle)
                }
            }
        } catch (error: Exception) {
            source.layers.values.forEach(Bitmap::recycle)
            throw error
        }
    }

    private fun writeFolder(
        exporter: NotebookPackageExporter,
        output: OutputStream,
        folder: LibraryFolder,
        pageId: String?,
        pngLayers: Map<String, ByteArray>,
    ) {
        val section = folder.node
        if (section == null) exporter.write(output, folder.notebook, pageId, pngLayers)
        else exporter.writeSection(output, folder.notebook, section, pageId, pngLayers)
    }

    private fun writeImageZip(
        output: OutputStream,
        plan: ExportPlan,
        provider: ExportProductSession,
        options: ExportOptions,
    ) {
        ZipOutputStream(output).use { zip ->
            VectorPdfExporter.forEachPage(plan, provider, options, cancelled = { provider.isCancelled }) { index, page ->
                val scale = 200f / 72
                val width = ceil(page.sheet.widthPoints * scale).toInt()
                val height = ceil(page.sheet.heightPoints * scale).toInt()
                require(width.toLong() * height <= 32_000_000L) { "输出图片过大，请选择较小纸张" }
                val image = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                try {
                    val canvas = Canvas(image)
                    canvas.scale(scale, scale)
                    VectorPdfExporter.renderPage(canvas, page)
                    zip.putNextEntry(ZipEntry("page-%04d.png".format(Locale.ROOT, index + 1)))
                    check(image.compress(Bitmap.CompressFormat.PNG, 100, zip)) { "图片编码失败" }
                    zip.closeEntry()
                } finally {
                    image.recycle()
                }
            }
        }
    }

    private fun showCompletion(message: String) {
        activity.runOnUiThread { if (!activity.isDestroyed) Toast.makeText(activity, message, Toast.LENGTH_LONG).show() }
    }

    private fun reportFailure(error: Throwable) {
        showCompletion("导出失败：${error.message ?: "未知错误"}")
    }
}
