package com.meta.inklab

import java.io.File
import org.json.JSONObject

class PageContentRepository(val root: File, private val hashFile: (File) -> String? = NativeSyncFiles::hash) {
    internal val editorConflicts = EditorConflictStore(root)
    /** Called (on the save thread) after a save kept a displaced disk version for review. */
    @Volatile var onEditorConflict: (() -> Unit)? = null
    private val localMutations = LocalMutationEpoch.forWorkspace(root)
    /** The v3 folder library: notebooks/sections are folders, pages `<title>.mojian`, assets `.mojian/assets/<page>`. */
    val folder = FolderLibrary(root)
    private val observed = mutableMapOf<String, String?>()
    private val loadedPages = mutableMapOf<String, java.lang.ref.WeakReference<PageInsertDocument>>()
    // Page writes patch a single indexed appearance after publication. Library encoding reads
    // the same JSON under a separate lock so it never waits for a dense page's file I/O.
    private class LibrarySource(val json: JSONObject) {
        val appearances = buildMap {
            SharedWorkspaceCodec.items(json.optJSONArray("notebooks")).forEach { notebook ->
                SharedWorkspaceCodec.visitPages(notebook) { page ->
                    page.optJSONObject("appearance")?.let { put(page.getString("id"), it) }
                }
            }
        }
        var generation = 0L
    }
    @Volatile private var librarySource: LibrarySource? = null
    val hasLoadedLibrary get() = librarySource != null
    /** Structure signature (folders, page names, descriptors) when the library was last read or written. */
    @Volatile private var libraryIdentity: String? = null
    private val receivedPages = mutableSetOf<String>()
    // Bytes this process last read or wrote, with every stamp observed for them. HyperOS FUSE
    // later rewrites a replaced file's mtime to the replaced file's old value, so a stamp change
    // is only a hint; the content digest decides whether another writer actually changed it.
    // `physical` (size + inode) of the bytes we read/wrote: Mojian and native sync publish by rename,
    // so while it is unchanged the bytes are ours and a 6.5 MB re-read per save can be skipped.
    private class DiskIdentity(
        val hash: String, val stamps: MutableSet<String>, val physical: String?,
        // The editor baseline survives local header changes even when the queued snapshot is gone.
        val contentFingerprint: String?,
    )
    private val identities = mutableMapOf<String, DiskIdentity>()
    // Serialized stroke text of the page saved most recently (dense pages are rewritten whole).
    private var strokeTextPath: String? = null
    private var strokeText = StrokeTextCache()
    /** Phase timings of the last completed page save, for on-device diagnosis. */
    @Volatile var lastSaveTimings: String = ""
        private set
    val isShared get() = librarySource != null || folder.isLibrary()

    @Synchronized
    fun loadLibrary(): NotebookLibrary {
        val source = folder.read()
        val library = SharedWorkspaceCodec.decodeLibrary(source)
        librarySource = LibrarySource(source)
        libraryIdentity = folder.signature()
        receivedPages.clear()
        library.notebooks.forEach { notebook -> notebook.allSections().forEach { section ->
            section.pages.forEach { receivedPages += "${notebook.id}/${it.id}" }
        } }
        return library
    }

    /** Synchronized structure only: navigation is device-local and never makes a library "changed". */
    private fun shared(json: JSONObject): String {
        val local = setOf("expanded", "focusedSectionId", "selectedPageSectionId", "selectedPageId", "pagePaneMode", "activeNotebookId")
        fun strip(value: Any?): Any? = when (value) {
            is JSONObject -> JSONObject().also { result -> value.keys().forEach { key -> if (key !in local) result.put(key, strip(value.get(key))) } }
            is org.json.JSONArray -> org.json.JSONArray().also { result -> for (i in 0 until value.length()) result.put(strip(value.get(i))) }
            else -> value
        }
        return WorkspaceJson.fingerprint(strip(json) as JSONObject)
    }

    fun saveLibrary(library: NotebookLibrary): Boolean = saveLibrary(library, emptyMap(), emptyMap())

    internal fun saveLibrary(library: NotebookLibrary, metadataSources: Map<String, String>, stagedCopyAssets: Map<String, File>): Boolean {
        FolderMutationJournal.requireReady(root)
        val source = librarySource ?: return false
        val (next, generation) = synchronized(source) {
            val encoded = SharedWorkspaceCodec.encodeLibrary(library, source.json, metadataSources)
            if (shared(encoded) == shared(source.json)) return false
            encoded to source.generation
        }
        synchronized(this) {
            check(librarySource === source && source.generation == generation) { "笔记库已重新加载，请重试操作" }
            localMutations.begin().use {
                synchronized(FolderMutationJournal.gate(root)) {
                    FolderMutationJournal.requireReady(root)
                    check(!libraryChanged()) { "笔记库已在另一台设备更新，请重新加载后编辑" }
                    val writes = linkedMapOf<File, String?>()
                    val rewrittenHeads = mutableSetOf<File>()
                    folder.apply(next, beforeDelete = { file ->
                        // Preserve a displaced version for conflict review.
                        if (observed.containsKey(file.path) && !unchanged(file, observed[file.path], verifyContent = true)) {
                            editorConflicts.record(file.relativeTo(root).invariantSeparatorsPath, file)
                            onEditorConflict?.invoke()
                        }
                    }, afterWrite = { file, movedFrom ->
                        if (movedFrom == null) rewrittenHeads += file
                        if (movedFrom != null || file !in writes) writes[file] = movedFrom
                    }, stagedCopyAssets = stagedCopyAssets)
                    // Snapshot the old map keys before remapping the whole batch. Two pages can swap paths.
                    val moving = writes.values.filterNotNull()
                    val priorObservations = moving.filter(observed::containsKey).associateWith(observed::remove)
                    val priorIdentities = moving.mapNotNull { old -> identities.remove(old)?.let { old to it } }.toMap()
                    val priorDocuments = moving.mapNotNull { old -> loadedPages.remove(old)?.let { old to it } }.toMap()
                    for ((file, movedFrom) in writes) {
                        val path = file.path
                        if (movedFrom != null) {
                            // A page loaded before it had a file already has an observation, with a null stamp.
                            if (movedFrom in priorObservations) observed[path] = priorObservations[movedFrom]
                            priorIdentities[movedFrom]?.let { identities[path] = it }
                            priorDocuments[movedFrom]?.let { loadedPages[path] = it }
                        }
                        if (path !in observed) continue
                        val stamp = stamp(file)
                        val physical = physical(file)
                        val old = identities[path]
                        // A header rewrite wraps the content actually on disk. Only carry forward the
                        // editor baseline if the journal moved our own bytes to .previous. An external
                        // edit just before growth must remain visible to the next poll/save.
                        if (old != null) {
                            val original = if (file in rewrittenHeads) folder.previousFile(file) else file
                            if ((old.physical == null || physical(original) != old.physical) &&
                                runCatching { hashFile(original) }.getOrNull() != old.hash) continue
                        }
                        val hash = if (physical != null && physical == old?.physical) old.hash
                            else runCatching { hashFile(file) }.getOrNull()
                        if (hash != null) remember(file, hash, physical, old?.contentFingerprint, stamp, observed[path])
                        observed[path] = stamp
                        loadedPages[path]?.get()?.diskStamp = stamp
                    }
                    librarySource = LibrarySource(next)
                    libraryIdentity = folder.signature()
                }
            }
            return true
        }
    }

    fun libraryChanged(): Boolean {
        val known = libraryIdentity ?: return false
        return folder.signature() != known || folder.deferredDuplicateReady()
    }
    @Synchronized
    fun pageChanged(notebookId: String,pageId: String): Boolean {
        val file = pageFile(notebookId,pageId)
        if (!observed.containsKey(file.path)) return false
        if (!unchanged(file, observed[file.path])) return true
        observed[file.path] = stamp(file)
        return false
    }

    /** Current page stamp for callers that later ask [pageUnchangedSince]; not a content identity. */
    fun pageStamp(notebookId: String, pageId: String): String? = stamp(pageFile(notebookId, pageId))

    @Synchronized
    fun pageUnchangedSince(notebookId: String, pageId: String, expectedStamp: String?): Boolean =
        unchanged(pageFile(notebookId, pageId), expectedStamp)

    /**
     * True when [file] still holds the bytes identified by [expectedStamp], even if its metadata drifted.
     * [verifyContent] makes the content digest authoritative even when the stamp matches: HyperOS can
     * report a replaced file with an older mtime, so an equal stamp does not prove equal bytes. Writers
     * verify; frequent UI-side change polls use the stamp as a fast path.
     */
    @Synchronized
    private fun unchanged(file: File, expectedStamp: String?, verifyContent: Boolean = false): Boolean {
        val current = stamp(file)
        if (current == null || expectedStamp == null) return current == expectedStamp
        val known = identities[file.path]?.takeIf { expectedStamp in it.stamps } ?: return current == expectedStamp
        if (current == expectedStamp && !verifyContent) return true
        // Stability during hashing is size + inode: HyperOS may rewrite only the mtime at any moment,
        // which must not fail a check of unchanged bytes; a real replacement always has a new inode.
        val before = physical(file)
        if (before == null || before != known.physical) {
            if (hashFile(file) != known.hash || physical(file) != before) return false
        }
        if (known.stamps.size >= 8) known.stamps.clear()
        known.stamps += expectedStamp; known.stamps += current
        return true
    }

    private fun remember(file: File, hash: String, physical: String?, contentFingerprint: String?, vararg stamps: String?) {
        identities[file.path] = DiskIdentity(hash, stamps.filterNotNullTo(mutableSetOf()), physical, contentFingerprint)
    }

    @Synchronized
    fun load(notebookId: String, pageId: String): PageInsertDocument {
        val file = pageFile(notebookId, pageId)
        if (!file.isFile) restoreJson(file) { json -> requireIdentity(contentOf(json, notebookId, pageId), notebookId, pageId) }
        check(file.isFile || "$notebookId/$pageId" !in receivedPages) { "页面文件尚未同步完成，请稍后重新加载" }
        var generation=stamp(file)
        loadedPages[file.path]?.get()?.takeIf { it.diskStamp==generation && it.notebookId==notebookId && it.pageId==pageId }?.let { return it }
        removeStaleTemporaries(file)
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        val source = if (file.isFile) try {
            contentOf(readJson(file, digest), notebookId, pageId).also { SharedWorkspaceCodec.decodeDocument(it) }
        } catch (error: Exception) {
            restoreJson(file) { json -> requireIdentity(contentOf(json, notebookId, pageId), notebookId, pageId) }
            digest.reset()
            generation = stamp(file)
            contentOf(readJson(file, digest), notebookId, pageId)
        } else null
        val readHash = source?.let { hex(digest.digest()) }
        val document = source?.let(SharedWorkspaceCodec::decodeDocument) ?: PageInsertDocument(notebookId,pageId)
        require(document.notebookId == notebookId && document.pageId == pageId) { "Page identity mismatch" }
        document.diskFingerprint = source?.let(WorkspaceJson::fingerprint)
        document.baseSharedSource = source
        val after = stamp(file)
        val afterPhysical = physical(file)
        check(after==generation || (readHash != null && after != null && hashFile(file) == readHash && physical(file) == afterPhysical)) {
            "页面正在同步更新，请稍后重新加载"
        }
        if (readHash != null) remember(file, readHash, afterPhysical, document.diskFingerprint, generation, after) else identities.remove(file.path)
        observed[file.path] = generation
        document.diskStamp = generation
        loadedPages[file.path]=java.lang.ref.WeakReference(document)
        return document
    }

    /** A folder-library page's editable part; staged content of a page not yet in the library is already bare. */
    private fun contentOf(file: JSONObject, notebookId: String, pageId: String): JSONObject {
        val content = if (file.optInt("version") == 3 && file.has("content")) file.getJSONObject("content") else file
        return content.put("notebookId", notebookId).put("pageId", pageId).also { if (!it.has("version")) it.put("version", 2) }
    }

    private fun requireIdentity(content: JSONObject, notebookId: String, pageId: String) {
        val restored = SharedWorkspaceCodec.decodeDocument(content)
        require(restored.notebookId == notebookId && restored.pageId == pageId) { "Page identity mismatch" }
    }

    @Synchronized
    fun save(document: PageInsertDocument) {
        synchronized(FolderMutationJournal.gate(root)) { savePage(document) }
    }

    private fun savePage(document: PageInsertDocument) {
        val file = pageFile(document.notebookId, document.pageId)
        // A page file this store never read (e.g. written by the library for a new page) is not a reason to refuse:
        // the comparison below keeps any real content found there for review.
        if (!observed.containsKey(file.path)) observed[file.path] = null
        val started = System.nanoTime()
        // A save never refuses (docs/design/folder-library.md "Editor save conflicts"): when the file changed under the
        // editor, keep the disk head, and if its content differs from what the editor loaded, keep that version for review.
        var diskHead: JSONObject? = null
        var conflicted = false
        // The queue saves a detached snapshot. Its live editor can still have a pre-growth
        // stamp after a poll or several sheet additions. Match the last saved content first,
        // then verify the current file against that baseline, never against the new edits.
        val baseline = document.diskFingerprint
        val baseSource = document.baseSharedSource ?: document.sharedSource
        val expected = if (baseline != null && identities[file.path]?.contentFingerprint == baseline)
            observed[file.path] else document.diskStamp
        var diskVerifiedHash: String? = null
        if (!unchanged(file, expected, verifyContent = true) && file.isFile) {
            val digest = java.security.MessageDigest.getInstance("SHA-256")
            val disk = readJson(file, digest)
            diskVerifiedHash = hex(digest.digest())
            diskHead = disk.optJSONObject("page")
            if (diskHead != null && folder.index.pages.containsKey(document.pageId)) {
                folder.index.pageMeta[document.pageId] = diskHead.toString()
                disk.optString("sortKey").takeIf(FractionalIndex::isValid)?.let { folder.index.keys[document.pageId] = it }
            }
            val diskContent = contentOf(disk, document.notebookId, document.pageId)
            if (!isBlank(diskContent) && !sameContent(diskContent, baseSource)) {
                editorConflicts.record(file.relativeTo(root).invariantSeparatorsPath, file)
                conflicted = true
            }
        }
        val verified = System.nanoTime()
        val expectedStamp = stamp(file)
        if (diskVerifiedHash != null && file.isFile) {
            remember(file, diskVerifiedHash, physical(file), baseline, expectedStamp, observed[file.path])
            observed[file.path] = expectedStamp
        }
        document.diskStamp = expectedStamp
        val json = SharedWorkspaceCodec.encodeDocument(document)
        if(WorkspaceJson.fingerprint(json)==document.diskFingerprint) return
        json.put("revision",document.sharedSource.optLong("revision")+1).put("updatedAt",java.time.Instant.now().toString())
        val encoded = System.nanoTime()
        if (strokeTextPath != file.path) { strokeTextPath = file.path; strokeText = StrokeTextCache() }
        // A library page keeps its stored head; content staged before the page joins the library is written bare.
        val pageId = document.pageId
        val growth = document.pendingGrowth
        val head = folder.index.pages[pageId]?.let { diskHead ?: JSONObject(folder.index.pageMeta[pageId] ?: "{}") }
        val grew = growth != null && head?.optJSONObject("appearance")?.let(growth::applyTo) == true
        val output = if (head == null) json else PageFileFormat.compose(pageId, folder.index.keys[pageId].orEmpty(), head, json)
        val writtenHash = atomicWrite(file,output,expectedStamp,strokeText,document.notebookId,pageId,baseSource)
        if (grew) folder.index.pageMeta[pageId] = head.toString()
        // Track the local editor's request separately from the actual (possibly larger)
        // disk head. A later preferences save must not reissue the same growth as a library edit.
        if (growth != null && head != null) librarySource?.let { source ->
            synchronized(source) {
                if (source.appearances[pageId]?.let(growth::applyTo) == true) source.generation++
            }
        }
        val written = System.nanoTime()
        document.sharedSource = json
        document.baseSharedSource = json
        document.diskFingerprint = WorkspaceJson.fingerprint(json)
        fun ms(from: Long, to: Long) = (to - from) / 1_000_000
        lastSaveTimings = "verify ${ms(started, verified)} ms, encode ${ms(verified, encoded)} ms, " +
            "write ${ms(encoded, written)} ms (strokes cached ${strokeText.hits}/${strokeText.hits + strokeText.misses}), " +
            "fingerprint ${ms(written, System.nanoTime())} ms, ${file.length()} bytes"
        val savedStamp = stamp(file)
        observed[file.path] = savedStamp; document.diskStamp = savedStamp
        remember(file, writtenHash, physical(file), document.diskFingerprint, savedStamp)
        loadedPages[file.path] = java.lang.ref.WeakReference(document)
        if (conflicted) onEditorConflict?.invoke()
    }

    /** Nothing to lose: only identity fields and empty strokes/objects (the library writes this for a new page). */
    private fun isBlank(content: JSONObject) = content.keys().asSequence().all { key ->
        key in BLANK_FIELDS || (key in BLANK_ARRAYS && (content.optJSONArray(key)?.length() ?: 1) == 0)
    }

    /** Page content equality ignoring timestamps and the owner changed by a folder move. */
    private fun sameContent(left: JSONObject, right: JSONObject): Boolean {
        fun fingerprint(value: JSONObject): String {
            val removed = VOLATILE.associateWith { value.opt(it) }
            VOLATILE.forEach(value::remove)
            try { return WorkspaceJson.fingerprint(value) }
            finally { removed.forEach { (key, old) -> if (old != null) value.put(key, old) } }
        }
        return fingerprint(left) == fingerprint(right)
    }

    private fun stamp(file: File) = if(file.isFile) "${file.lastModified()}:${file.length()}" else null
    /**
     * A write killed mid-way (crash, swipe-away, background freeze then kill) can leave a page's temporary write file.
     * The published page is intact (rename is atomic); remove such leftovers once they are clearly
     * abandoned. An in-flight write of this process is always younger than the threshold.
     */
    private fun removeStaleTemporaries(file: File, now: Long = System.currentTimeMillis()) {
        val prefix = folder.temporaryPrefix(file)
        val legacyPrefix = "${file.name}."
        folder.temporaryFile(file).parentFile?.listFiles { candidate ->
            candidate.isFile && (candidate.name.startsWith(prefix) || candidate.name.startsWith(legacyPrefix)) &&
                candidate.name.endsWith(".tmp") &&
                now - candidate.lastModified() > STALE_TEMPORARY_MS
        }?.forEach { it.delete() }
    }

    /** Size and inode only; unlike [stamp] it is not affected by HyperOS mtime rewrites. */
    private fun physical(file: File): String? = runCatching {
        java.nio.file.Files.readAttributes(file.toPath(), java.nio.file.attribute.BasicFileAttributes::class.java,
            java.nio.file.LinkOption.NOFOLLOW_LINKS).let { attributes ->
            // Without an inode key, size alone is no identity: callers then fall back to hashing.
            attributes.fileKey()?.let { "${attributes.size()}:$it" }
        }
    }.getOrNull()
    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it.toInt() and 255) }

    private fun atomicWrite(
        file: File,
        json: JSONObject,
        expectedStamp: String?,
        cache: StrokeTextCache?,
        notebookId: String? = null,
        pageId: String? = null,
        baseSource: JSONObject? = null,
    ) = atomicWrite(file,
        beforeReplace={
            // Changed during encoding: verify content (immune to HyperOS mtime drift) before recording a conflict.
            if (!unchanged(file, expectedStamp) && file.isFile) {
                val different = if (notebookId != null && pageId != null && baseSource != null) {
                    runCatching {
                        val diskContent = contentOf(readJson(file), notebookId, pageId)
                        !isBlank(diskContent) && !sameContent(diskContent, baseSource)
                    }.getOrDefault(true)
                } else true
                if (different) {
                    editorConflicts.record(file.relativeTo(root).invariantSeparatorsPath, file)
                    onEditorConflict?.invoke()
                }
            }
        }) { WorkspaceJson.write(json,it,cache) }
    /** Returns the SHA-256 of the bytes published at [file]. */
    private fun atomicWrite(file: File,beforeReplace: ()->Unit = {},rotatePrevious: Boolean = true,write: (java.io.Writer)->Unit): String {
        localMutations.begin().use {
            check(file.parentFile!!.isDirectory || file.parentFile!!.mkdirs()) { "Unable to create workspace directory" }
            val temp = folder.temporaryFile(file).also { it.parentFile!!.mkdirs() }
            val digest = java.security.MessageDigest.getInstance("SHA-256")
            try {
                java.io.FileOutputStream(temp).use { stream ->
                    // Few large writes: FUSE shared storage is slow per syscall.
                    val writer=java.io.BufferedWriter(java.io.OutputStreamWriter(java.security.DigestOutputStream(
                        java.io.BufferedOutputStream(stream, 256 * 1024), digest),Charsets.UTF_8), 64 * 1024)
                    write(writer);writer.flush();stream.fd.sync()
                }
                beforeReplace()
                if (rotatePrevious && file.isFile) {
                    val previous = folder.previousFile(file).also { it.parentFile!!.mkdirs() }
                    val prevTemp = folder.temporaryFile(previous).also { it.parentFile!!.mkdirs() }
                    try {
                        java.io.FileOutputStream(prevTemp).use { out ->
                            file.inputStream().use { inp -> inp.copyTo(out, 256 * 1024) }
                            out.fd.sync()
                        }
                        java.nio.file.Files.move(prevTemp.toPath(), previous.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                    } finally { prevTemp.delete() }
                }
                java.nio.file.Files.move(temp.toPath(),file.toPath(),java.nio.file.StandardCopyOption.ATOMIC_MOVE,java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                FolderMutationJournal.syncDirectory(file.parentFile!!)
            } finally { temp.delete() }
            return hex(digest.digest())
        }
    }

    /** Streams a page into org.json; dense pages must never be materialized as one String first. */
    private fun readJson(file: File, digest: java.security.MessageDigest? = null): JSONObject {
        val bytes = java.io.BufferedInputStream(file.inputStream(), 256 * 1024)
        val input = if (digest == null) bytes else java.security.DigestInputStream(bytes, digest)
        return input.reader(Charsets.UTF_8).use(StreamingJson::readObject)
    }

    private fun restoreJson(file: File, validate: (JSONObject) -> Unit) {
        fun read(source: File): JSONObject = readJson(source).also(validate)
        if (file.isFile) {
            try { read(file); return }
            catch (error: Exception) {
                val previous = folder.previousFile(file)
                val restored = try { read(previous) } catch (_: Exception) { throw error }
                val corrupt = File(root, ".mojian-corrupt.previous/${file.relativeTo(root).path}.${java.util.UUID.randomUUID()}")
                corrupt.parentFile!!.mkdirs()
                file.copyTo(corrupt, overwrite = false)
                atomicWrite(file, rotatePrevious = false) { it.write(restored.toString()) }
            }
        } else {
            val previous = folder.previousFile(file)
            if (previous.isFile) {
                val restored = read(previous)
                atomicWrite(file, rotatePrevious = false) { it.write(restored.toString()) }
            }
        }
    }

    /** Publish asset bytes only after the complete stream is durable. */
    fun writeAsset(notebookId: String, pageId: String, name: String, write: (java.io.OutputStream) -> Unit): File =
        synchronized(FolderMutationJournal.gate(root)) {
            localMutations.begin().use {
                val target = File(assetDirectory(notebookId, pageId), safeId(name))
                check(!target.exists()) { "Asset already exists" }
                val temporary = File(target.path + ".${java.util.UUID.randomUUID()}.tmp")
                try {
                    java.io.FileOutputStream(temporary).use { stream ->
                        val buffered = java.io.BufferedOutputStream(stream, 256 * 1024)
                        write(buffered); buffered.flush(); stream.fd.sync()
                    }
                    java.nio.file.Files.move(temporary.toPath(), target.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE)
                } finally { temporary.delete() }
                target
            }
        }

    /** The page's file in the folder library, or its staged content before the page joins the library. */
    fun pageFile(notebookId: String, pageId: String): File = folder.pagePath(pageId) ?: folder.pendingFile(pageId)

    fun assetDirectory(notebookId: String, pageId: String): File {
        FolderMutationJournal.requireReady(root)
        return folder.assetDirectory(pageId).apply { mkdirs() }
    }

    /** Read-only asset folder lookup without mutation-journal checks or mkdirs side effects (safe on UI thread). */
    fun readOnlyAssetDirectory(pageId: String): File = folder.assetDirectory(pageId)

    fun notebookDirectory(notebookId: String): File = folder.index.folders[notebookId]?.let { File(root, it) } ?: File(root, ".mojian/missing/$notebookId")

    @Synchronized
    fun deletePageData(notebookId: String, pageId: String) {
        localMutations.begin().use {
            FolderMutationJournal.requireReady(root)
            check(!isShared || !libraryChanged()) { "笔记库已更新，删除清理待重新加载后重试" }
            if (folder.pagePath(pageId) != null) return
            if (librarySource?.let { source -> SharedWorkspaceCodec.decodeLibrary(source.json).notebooks.flatMap { it.allSections() }
                    .flatMap { it.pages }.any { it.pdfPage?.sourceOwnerPageId == pageId } } == true) return
            val page = folder.pendingFile(pageId)
            check(!page.exists() || page.delete()) { "Unable to delete page data" }
            observed.remove(page.path); identities.remove(page.path); loadedPages.remove(page.path)
            check(folder.assetDirectory(pageId).deleteRecursively()) { "Unable to delete page assets" }
        }
    }

    fun copyPageData(
        sourceNotebookId: String,
        sourcePageId: String,
        targetNotebookId: String,
        targetPageId: String,
        extraAssets: List<File> = emptyList(),
        stagedAssets: File? = null,
    ) {
        localMutations.begin().use {
            val sourceDocument = load(sourceNotebookId, sourcePageId)
            check(!pageFile(targetNotebookId, targetPageId).exists()) { "Target page already exists" }
            val sourceDirectory = assetDirectory(sourceNotebookId, sourcePageId)
            extraAssets.forEach { source -> check(source.isFile) { "Source asset has not synchronized: ${source.name}" } }
            val assets = (sourceDirectory.listFiles()?.filter(File::isFile).orEmpty() + extraAssets).distinctBy(File::getName)
            val required = sourceDocument.objects.flatMap { item -> when(item) {
                is InsertObject.Attachment -> listOf(item.assetName)
                is InsertObject.Spreadsheet -> listOf(item.assetName)
                is InsertObject.Image -> listOfNotNull(item.assetName, item.sourceAssetName)
                else -> emptyList()
            } }.toSet()
            val available = assets.map { it.name }.toSet()
            required.forEach { name ->
                safeId(name)
                check(name in available) { "Source asset has not synchronized: $name" }
            }
            val destination = stagedAssets ?: assetDirectory(targetNotebookId, targetPageId)
            if (assets.isNotEmpty()) check(destination.isDirectory || destination.mkdirs()) { "Unable to create copy asset directory" }
            assets.forEach { source ->
                val target = File(destination, source.name)
                check(target.createNewFile()) { "Target asset already exists: ${source.name}" }
                java.io.FileOutputStream(target).use { output ->
                    source.inputStream().use { it.copyTo(output) }
                    output.fd.sync()
                }
            }
            if (assets.isNotEmpty()) FolderMutationJournal.syncDirectory(destination)
            if (sourceDocument.objects.isNotEmpty() || pageFile(sourceNotebookId, sourcePageId).isFile) {
                save(
                    PageInsertDocument(
                        notebookId = targetNotebookId,
                        pageId = targetPageId,
                        objects = sourceDocument.objects.mapTo(mutableListOf()) { InsertObject.fromJson(it.toJson()) },
                        strokes = org.json.JSONArray(sourceDocument.strokes.toString()),
                        sharedSource = SharedWorkspaceCodec.copy(sourceDocument.sharedSource),
                    ),
                )
            }
        }
    }

    companion object {
        private val BLANK_FIELDS = setOf("version", "notebookId", "pageId", "revision", "updatedAt")
        private val BLANK_ARRAYS = setOf("strokes", "objects")
        internal const val STALE_TEMPORARY_MS = 60 * 60 * 1000L
        private val VOLATILE = listOf("revision", "updatedAt", "notebookId")

        fun safeId(value: String): String {
            // Same component rule as native sync and Windows WorkspaceStore.SafeId.
            require(value.isNotEmpty() && value.length < 240 && value.first() != '.' && value.last() != '.' &&
                value.all { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it in "._-" }) { "Invalid workspace ID" }
            return value
        }
    }
}
