package com.meta.inklab

import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * Versions an editor save displaced (docs/design/folder-library.md "Editor save conflicts").
 *
 * A save never refuses: when the page file changed under the editor (another program, or a sync step that did not
 * update the editor's identity), the editor's version is saved and the version it replaced is kept here until the user
 * chooses in the conflict review. Like a Syncthing conflict copy, nothing is lost and nothing is decided silently.
 * Kept under `.mojian-sync`, which is never synchronized.
 */
internal class EditorConflictStore(private val root: File) {
    private val directory = File(root, ".mojian-sync/editor-conflicts")

    data class Record(val path: String, val other: File, val folder: File)

    /** Keeps the current bytes of [page] (relative [path]) as the displaced version; an earlier one is merged in. */
    fun record(path: String, page: File) = synchronized(LOCK) {
        requireInside(path)
        val existing = records().firstOrNull { it.path == path }
        val folder = existing?.folder ?: File(directory, UUID.randomUUID().toString())
        check(folder.isDirectory || folder.mkdirs()) { "无法创建冲突目录" }
        val other = File(folder, "other${FolderNames.PAGE_EXTENSION}")
        val staged = File(folder, "other.tmp")
        if (existing == null) {
            page.copyTo(staged, overwrite = true)
        } else {
            // A second displaced version of a page still awaiting review: keep every item of both.
            val merged = NativeSyncMerge.union(read(other), read(page))
            staged.writeText(merged.toString(), Charsets.UTF_8)
        }
        check(staged.renameTo(other)) { "无法保存冲突版本" }
        NativeSyncFiles.atomicJson(File(folder, "record.json"), JSONObject().put("path", path).put("createdAt", java.time.Instant.now().toString()))
    }

    fun records(): List<Record> = synchronized(LOCK) { directory.listFiles()?.filter(File::isDirectory)?.mapNotNull { folder ->
        val path = runCatching { NativeSyncFiles.read(File(folder, "record.json")).getString("path") }.getOrNull()
        val other = File(folder, "other${FolderNames.PAGE_EXTENSION}")
        if (path != null && inside(path) && other.isFile) Record(path, other, folder) else null
    }.orEmpty().sortedBy { it.path } }

    /** Review items: this device's page file against the displaced version. */
    fun items(): List<NativeSyncConflictItem> = records().map { record ->
        val local = File(root, record.path).takeIf(File::isFile)
        val summary = if (local != null && local.length() <= MERGE_LIMIT && record.other.length() <= MERGE_LIMIT)
            runCatching { NativeSyncMerge.summarize(read(local), read(record.other)) }.getOrNull() else null
        NativeSyncConflictItem(record.path, if (local == null) "add" else "modify", local, record.other, summary)
    }

    fun contains(path: String) = records().any { it.path == path }

    /**
     * Applies a choice on the UI thread (inside the incoming-application barrier, which reloads the open page):
     * LOCAL keeps the page file, REMOTE restores the displaced version, BOTH keeps every item of the two.
     */
    fun resolve(path: String, choice: NativeSyncChoice) = synchronized(LOCK) {
        val record = records().firstOrNull { it.path == path } ?: return
        val page = File(root, path)
        when (choice) {
            NativeSyncChoice.LOCAL -> Unit
            NativeSyncChoice.REMOTE -> NativeSyncFiles.atomic(page) { target -> record.other.copyTo(target, overwrite = true) }
            NativeSyncChoice.BOTH -> {
                check(page.isFile) { "本机页面已不存在，无法保留两边" }
                val merged = NativeSyncMerge.union(read(page), read(record.other)).toString()
                NativeSyncFiles.atomic(page) { target -> target.writeText(merged, Charsets.UTF_8) }
            }
        }
        check(record.folder.deleteRecursively()) { "无法清理冲突记录" }
    }

    fun signature(): String = records().joinToString("|") { "${it.path}:${it.other.length()}:${it.other.lastModified()}" }

    /** Page files and staged pages (hidden `.mojian` paths included): anything inside the library, nothing outside it. */
    private fun inside(path: String) = path.isNotEmpty() && !path.startsWith("/") && path.split('/').none { it.isEmpty() || it == "." || it == ".." }
    private fun requireInside(path: String) = require(inside(path)) { "冲突路径无效：$path" }

    private fun read(file: File) = file.bufferedReader(Charsets.UTF_8).use(StreamingJson::readObject)

    private companion object {
        const val MERGE_LIMIT = 24L * 1024 * 1024
        /** One library is reached by the repository (saves) and the sync controller (review): one lock for both. */
        val LOCK = Any()
    }
}
