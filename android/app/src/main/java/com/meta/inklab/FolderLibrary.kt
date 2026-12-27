package com.meta.inklab

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import org.json.JSONArray
import org.json.JSONObject

/**
 * Names of the v3 folder library (docs/design/folder-library.md); identical rules to
 * tools/folder-library/convert.mjs and the Windows FolderNames, so a title maps to one file name everywhere.
 */
object FolderNames {
    const val PAGE_EXTENSION = ".mojian"
    const val DESCRIPTOR = ".mojian-folder.json"
    const val HIDDEN_ROOT = ".mojian"
    internal const val DUPLICATE_ADOPTION = "duplicate-adoption"
    private val fullWidth = mapOf('\\' to '＼', '/' to '／', ':' to '：', '*' to '＊', '?' to '？',
        '"' to '＂', '<' to '＜', '>' to '＞', '|' to '｜')
    private val reserved = Regex("^(con|prn|aux|nul|com[0-9]|lpt[0-9])(?=\\.|$)", RegexOption.IGNORE_CASE)
    private val temporaryPart = Regex("\\.tmp-|-sync-conflict-", RegexOption.IGNORE_CASE)
    private val temporaryEnd = Regex("\\.(tmp|previous)$", RegexOption.IGNORE_CASE)
    private val excluded = setOf("_migration", "_backup", "_backups", "desktop.ini", "thumbs.db")
    private val dedup = Regex("^(.*) \\(([0-9]+)\\)$")

    fun storable(title: String?): String {
        val builder = StringBuilder()
        val text = title.orEmpty()
        var index = 0
        while (index < text.length) {
            val codePoint = text.codePointAt(index)
            index += Character.charCount(codePoint)
            if (codePoint < 0x20 || codePoint == 0x7f) continue
            val mapped = if (codePoint < 0x10000) fullWidth[codePoint.toChar()] else null
            if (mapped != null) builder.append(mapped)
            else builder.appendCodePoint(if (codePoint in 0xd800..0xdfff) 0xfffd else codePoint)
        }
        var name = builder.toString().trim()
        if (name.startsWith('.')) name = "．" + name.substring(1)
        reserved.find(name)?.let { name = name.substring(0, it.value.length) + "_" + name.substring(it.value.length) }
        name = temporaryPart.replace(name) { "_" + it.value.substring(1) }
        if (name.lowercase() in excluded) name = "_$name"
        return fit(name.ifEmpty { "无标题" }, "")
    }

    // Fit the complete component, including its extension and collision suffix. The UTF-8
    // budget leaves nine bytes for the hidden .previous file on 255-byte filesystems.
    private fun fit(base: String, affix: String): String {
        var units = affix.length
        var bytes = affix.toByteArray(Charsets.UTF_8).size
        var end = 0
        var count = 0
        while (end < base.length && count < 120) {
            val cp = base.codePointAt(end)
            val width = Character.charCount(cp)
            val encoded = when {
                cp <= 0x7f -> 1
                cp <= 0x7ff -> 2
                cp <= 0xffff -> 3
                else -> 4
            }
            if (units + width > 240 || bytes + encoded > 246) break
            end += width
            units += width
            bytes += encoded
            count++
        }
        var name = base.substring(0, end).trimEnd()
        if (name.endsWith('.')) name = name.dropLast(1) + if (bytes + 2 <= 246 && units <= 240) "．" else "_"
        name = temporaryEnd.replace(name, "_$1")
        return name
    }

    /** Explorer-style de-duplication, case-insensitive across pages and folders of one parent. */
    fun unique(base: String, suffix: String, taken: MutableSet<String>): String {
        var n = 1
        while (true) {
            val affix = if (n == 1) suffix else " ($n)$suffix"
            val candidate = fit(base, affix) + affix
            if (taken.add(candidate.lowercase())) return candidate
            n++
        }
    }

    /** True when [name] already stores [title], possibly with a de-dup suffix. */
    fun represents(name: String, title: String?, suffix: String = ""): Boolean {
        if (!name.endsWith(suffix)) return false
        val stem = name.dropLast(suffix.length)
        if (stem == title) return true // A name read from disk must survive an unrelated structure edit.
        val base = storable(title)
        if (name == fit(base, suffix) + suffix) return true
        val match = dedup.matchEntire(stem) ?: return false
        val n = match.groupValues[2].toIntOrNull() ?: return false
        return n >= 2 && match.groupValues[1] == fit(base, " ($n)$suffix")
    }
}

/** Fractional ordering keys, a port of rocicorp/fractional-indexing (CC0-1.0); compared ordinally. */
object FractionalIndex {
    private const val DIGITS = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz"
    private const val ZERO = '0'

    private fun midpoint(a: String, b: String?): String {
        require(b == null || a < b) { "$a >= $b" }
        require(a.lastOrNull() != ZERO && b?.lastOrNull() != ZERO) { "trailing zero" }
        if (!b.isNullOrEmpty()) {
            var n = 0
            while ((a.getOrNull(n) ?: ZERO) == b[n]) n++
            if (n > 0) return b.substring(0, n) + midpoint(if (a.length > n) a.substring(n) else "", b.substring(n))
        }
        val digitA = if (a.isNotEmpty()) DIGITS.indexOf(a[0]) else 0
        val digitB = if (b != null) DIGITS.indexOf(b[0]) else DIGITS.length
        if (digitB - digitA > 1) return DIGITS[Math.round(0.5 * (digitA + digitB)).toInt()].toString()
        if (b != null && b.length > 1) return b.substring(0, 1)
        return DIGITS[digitA] + midpoint(if (a.length > 1) a.substring(1) else "", null)
    }

    private fun integerLength(head: Char) = when (head) {
        in 'a'..'z' -> head - 'a' + 2
        in 'A'..'Z' -> 'Z' - head + 2
        else -> throw IllegalArgumentException("invalid order key head: $head")
    }

    private fun integerPart(key: String): String {
        val length = integerLength(key[0])
        require(length <= key.length) { "invalid order key: $key" }
        return key.substring(0, length)
    }

    fun isValid(key: String?): Boolean {
        if (key.isNullOrEmpty() || key == "A" + ZERO.toString().repeat(26)) return false
        return runCatching { val integer = integerPart(key); key.length == integer.length || key.last() != ZERO }.getOrDefault(false)
    }

    private fun increment(x: String): String? {
        val head = x[0]
        val digits = x.substring(1).toMutableList()
        var carry = true
        var i = digits.size - 1
        while (carry && i >= 0) {
            val d = DIGITS.indexOf(digits[i]) + 1
            if (d == DIGITS.length) digits[i] = ZERO else { digits[i] = DIGITS[d]; carry = false }
            i--
        }
        if (!carry) return head + digits.joinToString("")
        if (head == 'Z') return "a$ZERO"
        if (head == 'z') return null
        val next = head + 1
        if (next > 'a') digits.add(ZERO) else digits.removeAt(digits.size - 1)
        return next + digits.joinToString("")
    }

    private fun decrement(x: String): String? {
        val head = x[0]
        val digits = x.substring(1).toMutableList()
        var borrow = true
        var i = digits.size - 1
        while (borrow && i >= 0) {
            val d = DIGITS.indexOf(digits[i]) - 1
            if (d == -1) digits[i] = DIGITS.last() else { digits[i] = DIGITS[d]; borrow = false }
            i--
        }
        if (!borrow) return head + digits.joinToString("")
        if (head == 'a') return "Z" + DIGITS.last()
        if (head == 'A') return null
        val next = head - 1
        if (next < 'Z') digits.add(DIGITS.last()) else digits.removeAt(digits.size - 1)
        return next + digits.joinToString("")
    }

    /** A key strictly between [a] and [b]; null is unbounded. */
    fun between(a: String?, b: String?): String {
        require(a == null || isValid(a)) { "invalid order key: $a" }
        require(b == null || isValid(b)) { "invalid order key: $b" }
        require(a == null || b == null || a < b) { "$a >= $b" }
        if (a == null) {
            if (b == null) return "a$ZERO"
            val ib = integerPart(b)
            if (ib == "A" + ZERO.toString().repeat(26)) return ib + midpoint("", b.substring(ib.length))
            if (ib < b) return ib
            return decrement(ib) ?: error("cannot decrement any more")
        }
        if (b == null) {
            val ia = integerPart(a)
            return increment(ia) ?: (ia + midpoint(a.substring(ia.length), null))
        }
        val ia = integerPart(a)
        val ib = integerPart(b)
        if (ia == ib) return ia + midpoint(a.substring(ia.length), b.substring(ib.length))
        val next = increment(ia) ?: error("cannot increment any more")
        return if (next < b) next else ia + midpoint(a.substring(ia.length), null)
    }

    /** Keys for [ordered] in display order, keeping every still-increasing existing key so a move rewrites only moved items. */
    fun assign(ordered: List<String>, existing: Map<String, String>): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        var previous: String? = null
        ordered.forEachIndexed { i, id ->
            val key = existing[id]
            if (isValid(key) && (previous == null || key!! > previous!!)) { previous = key; result[id] = key!!; return@forEachIndexed }
            var next: String? = null
            for (j in i + 1 until ordered.size) {
                val later = existing[ordered[j]]
                if (isValid(later) && (previous == null || later!! > previous!!)) { next = later; break }
            }
            val assigned = between(previous, next)
            previous = assigned
            result[id] = assigned
        }
        return result
    }
}

/** `{"version":3,"id","sortKey","page":{…},"content":{…}}`; `page` is always written before `content`. */
object PageFileFormat {
    data class Head(val version: Int, val id: String?, val sortKey: String?, val page: JSONObject?)

    fun readHead(file: File): Head = file.bufferedReader(Charsets.UTF_8).use { reader ->
        val head = StreamingJson.readUntil(reader, "content")
        Head(head.optInt("version"), head.optString("id").ifEmpty { null }, head.optString("sortKey").ifEmpty { null }, head.optJSONObject("page"))
    }

    fun compose(id: String, sortKey: String, page: JSONObject, content: JSONObject): JSONObject =
        JSONObject().put("version", 3).put("id", id).put("sortKey", sortKey).put("page", page).put("content", content)
}

/**
 * The v3 folder library as the canonical v2-shaped library JSON the Android codec already understands. Reading walks the
 * folder tree (adopting folders and pages made in a file manager); applying turns a changed library into folder and
 * file operations. Navigation fields never reach a synchronized descriptor; Android keeps them in its preferences.
 */
class FolderLibrary(val root: File) {
    class Index {
        val folders = mutableMapOf<String, String>()      // notebook/section id -> relative folder
        val pages = mutableMapOf<String, String>()        // page id -> relative file
        val keys = mutableMapOf<String, String>()         // item id -> sortKey
        val pageMeta = mutableMapOf<String, String>()     // page id -> "page" object text as stored
        val folderMeta = mutableMapOf<String, String>()   // folder id -> descriptor extras text
        val pageOwner = mutableMapOf<String, String>()    // page id -> notebook id
        internal val pageObjects = mutableMapOf<String, JSONObject>()
        internal val deferredDuplicates = mutableMapOf<String, String>()
        internal val deferredDuplicateOwners = mutableSetOf<String>()
        internal val duplicates = mutableListOf<Pair<String, String>>()
    }

    var index = Index()
        private set
    private var indexed = false

    private fun absolute(relative: String) = File(root, relative)
    private fun combine(parent: String, name: String) = if (parent.isEmpty()) name else "$parent/$name"
    val pendingDirectory get() = File(root, "${FolderNames.HIDDEN_ROOT}/pending")
    fun pendingFile(pageId: String) = File(pendingDirectory, "${PageContentRepository.safeId(pageId)}.json")
    fun assetDirectory(pageId: String) = File(root, "${FolderNames.HIDDEN_ROOT}/assets/${PageContentRepository.safeId(pageId)}")

    fun pagePath(pageId: String): File? { ensureIndex(); return index.pages[pageId]?.let(::absolute) }

    fun ensureIndex() {
        FolderMutationJournal.requireReady(root)
        if (indexed) return
        read()
    }

    /** True when [root] holds a folder library (or is a fresh native clone of one). */
    fun isLibrary(): Boolean = File(root, FolderNames.HIDDEN_ROOT).isDirectory ||
        root.listFiles()?.any { it.isDirectory && !it.name.startsWith('.') && File(it, FolderNames.DESCRIPTOR).isFile } == true

    /** The canonical library: `{"version":2,"notebooks":[…]}` with pages carrying their head metadata. */
    fun read(): JSONObject = synchronized(FolderMutationJournal.gate(root)) {
        val hadRecovery = FolderMutationJournal.recoveryRequired(root) ||
            File(root, "${FolderNames.HIDDEN_ROOT}/structure-transaction").listFiles()?.any { it.name.startsWith("cleanup-") } == true
        if (hadRecovery) {
            LocalMutationEpoch.forWorkspace(root).begin().use {
                FolderMutationJournal.recover(root)
                FolderMutationJournal.cleanup(root)
                recoverRecordedAdoptions()
                readIndex()
            }
        } else {
            readIndex()
        }
    }

    internal fun recoverBeforeIncoming() {
        LocalMutationEpoch.forWorkspace(root).begin().use {
            synchronized(FolderMutationJournal.gate(root)) {
                FolderMutationJournal.recover(root)
                recoverRecordedAdoptions()
                if (FolderMutationJournal.adoptionRecoveryRequired(root)) {
                    val existing = Index()
                    readFolders("", existing, null)
                    recoverDuplicateAdoptions(existing)
                }
                FolderMutationJournal.requireReady(root)
            }
        }
    }

    private fun readIndex(): JSONObject {
        val next = Index()
        val notebooks = readFolders("", next, null)
        if (notebooks.isNotEmpty()) EmptyFolderLibrary.clearAfterObservation(root)
        if (next.duplicates.isNotEmpty() || duplicateAdoptions.list()?.isNotEmpty() == true || deferredDuplicateFile(root).exists()) {
            LocalMutationEpoch.forWorkspace(root).begin().use {
                recoverDuplicateAdoptions(next)
                FolderMutationJournal.requireReady(root)
                resolveDuplicates(next, index)
                val deferred = JSONObject(next.deferredDuplicates)
                val file = deferredDuplicateFile(root)
                if (deferred.length() == 0) {
                    if (file.exists()) check(file.delete()) { "无法清理复制页等待记录" }
                } else if (readDeferredDuplicates(root) != next.deferredDuplicates) {
                    NativeSyncFiles.atomic(file) { temporary ->
                        java.io.FileOutputStream(temporary).use { output ->
                            output.write(deferred.toString().toByteArray(Charsets.UTF_8))
                            output.fd.sync()
                        }
                    }
                }
            }
        }
        index = next
        indexed = true
        return JSONObject().put("version", 2).put("notebooks", JSONArray().apply {
            notebooks.forEach { put(notebookJson(it, next)) }
        })
    }

    private class FolderRead(val id: String, val name: String, val relative: String, val extras: JSONObject,
        val folders: List<FolderRead>, val pages: List<JSONObject>)

    private fun notebookJson(folder: FolderRead, index: Index): JSONObject = copyInto(JSONObject(), folder.extras)
        .put("id", folder.id).put("title", folder.name).put("sections", JSONArray().apply {
            val pages = folder.pages.filter { it.getString("id") in index.pages }
            if (pages.isNotEmpty()) put(JSONObject().put("id", folder.id).put("title", folder.name)
                .put("pages", JSONArray().apply { pages.forEach(::put) }).put("children", JSONArray()))
            folder.folders.forEach { put(sectionJson(it, index)) }
        })

    private fun sectionJson(folder: FolderRead, index: Index): JSONObject = copyInto(JSONObject(), folder.extras)
        .put("id", folder.id).put("title", folder.name)
        .put("children", JSONArray().apply { folder.folders.forEach { put(sectionJson(it, index)) } })
        .put("pages", JSONArray().apply { folder.pages.filter { it.getString("id") in index.pages }.forEach(::put) })

    private fun copyInto(target: JSONObject, source: JSONObject): JSONObject {
        source.keys().forEach { target.put(it, source.get(it)) }
        return target
    }

    private fun readDescriptor(file: File): JSONObject {
        if (!file.isFile) return JSONObject()
        val text = file.readText(Charsets.UTF_8)
        try { return JSONObject(text) } catch (_: org.json.JSONException) { }
        LocalMutationEpoch.forWorkspace(root).begin().use {
            val corrupt = File(root, ".mojian-corrupt.previous/${file.relativeTo(root).path}.${java.util.UUID.randomUUID()}")
            corrupt.parentFile!!.mkdirs(); file.copyTo(corrupt)
            val previous = previousFile(file)
            if (previous.isFile) {
                try {
                    val restored = JSONObject(previous.readText(Charsets.UTF_8))
                    previous.copyTo(file, overwrite = true)
                    return restored
                } catch (_: org.json.JSONException) { }
            }
        }
        return JSONObject()
    }

    private fun readFolders(relative: String, index: Index, notebookId: String?): List<FolderRead> {
        val directory = if (relative.isEmpty()) root else absolute(relative)
        val result = mutableListOf<FolderRead>()
        directory.listFiles()?.filter { it.isDirectory && !it.name.startsWith('.') && !java.nio.file.Files.isSymbolicLink(it.toPath()) }
            ?.sortedBy { it.name }?.forEach { folder ->
                val childRelative = combine(relative, folder.name)
                val descriptorFile = File(folder, FolderNames.DESCRIPTOR)
                val descriptor = readDescriptor(descriptorFile)
                var id = descriptor.optString("id")
                if (id.isEmpty() || id in index.folders || !safe(id)) {
                    // A folder made in a file manager, or a copied descriptor, becomes its own notebook/section.
                    id = newId(if (notebookId == null) "notebook" else "section")
                    descriptor.put("id", id).put("version", 3)
                    LocalMutationEpoch.forWorkspace(root).begin().use { atomicText(descriptorFile, descriptor.toString(2)) }
                }
                index.folders[id] = childRelative
                val extras = JSONObject(descriptor.toString()).apply { remove("version"); remove("id"); remove("sortKey") }
                index.folderMeta[id] = extras.toString()
                val key = descriptor.optString("sortKey").takeIf { FractionalIndex.isValid(it) }.orEmpty()
                val owner = notebookId ?: id
                result += FolderRead(id, folder.name, childRelative, extras, readFolders(childRelative, index, owner),
                    readPages(childRelative, index, owner)).also { index.keys[id] = key }
            }
        assignMissingKeys(result.map { Triple(it.id, index.keys[it.id].orEmpty(), it.name) }, index)
        return result.sortedWith(compareBy<FolderRead> { index.keys[it.id] }.thenBy { it.name })
    }

    private fun readPages(relative: String, index: Index, notebookId: String): List<JSONObject> {
        val pages = mutableListOf<JSONObject>()
        absolute(relative).listFiles()?.filter { it.isFile && it.name.endsWith(FolderNames.PAGE_EXTENSION) && !it.name.startsWith('.') }
            ?.sortedBy { it.name }?.forEach { file ->
                // A corrupt page keeps its place through the previous version's head; loading it recovers the content.
                val head = try { PageFileFormat.readHead(file) }
                    catch (error: Exception) {
                        if (error is java.io.IOException || error is SecurityException) throw error
                        val previous = previousFile(file)
                        if (previous.isFile) try { PageFileFormat.readHead(previous) } catch (_: org.json.JSONException) { null } catch (_: IllegalArgumentException) { null }
                        else null
                    } ?: return@forEach
                val relativeFile = combine(relative, file.name)
                var id = head.id.orEmpty()
                if (id.isNotEmpty() && safe(id) && id in index.pages) {
                    index.duplicates += relativeFile to id
                    id = newId("page")
                } else if (id.isEmpty() || !safe(id)) {
                    id = newId("page")
                    LocalMutationEpoch.forWorkspace(root).begin().use { rewriteHead(file, id, head.sortKey.orEmpty(), head.page ?: JSONObject()) }
                }
                val meta = head.page ?: JSONObject()
                val page = copyInto(JSONObject(), meta).put("id", id).put("title", file.name.dropLast(FolderNames.PAGE_EXTENSION.length))
                index.pages[id] = relativeFile
                index.pageOwner[id] = notebookId
                index.pageMeta[id] = meta.toString()
                index.keys[id] = head.sortKey?.takeIf { FractionalIndex.isValid(it) }.orEmpty()
                index.pageObjects[relativeFile] = page
                pages += page
            }
        assignMissingKeys(pages.map { Triple(it.getString("id"), index.keys[it.getString("id")].orEmpty(), it.getString("title")) }, index)
        return pages.sortedWith(compareBy<JSONObject> { index.keys[it.getString("id")] }.thenBy { it.getString("title") })
    }

    private fun assignMissingKeys(items: List<Triple<String, String, String>>, index: Index) {
        var last = items.map { it.second }.filter { it.isNotEmpty() }.maxOrNull()
        items.sortedBy { it.third }.forEach { (id, key, _) -> index.keys[id] = key.ifEmpty { FractionalIndex.between(last, null).also { last = it } } }
    }

    /** The file the previous index knew keeps a duplicated id (otherwise the older file); the copy gets a new id. */
    private fun resolveDuplicates(index: Index, previous: Index) {
        for ((copyPath, originalId) in index.duplicates) {
            val firstPath = index.pages.getValue(originalId)
            val copyPage = index.pageObjects.getValue(copyPath)
            val copyId = copyPage.getString("id")
            val known = previous.pages[originalId]
            val copyWins = if (known == copyPath || known == firstPath) known == copyPath
                else created(absolute(copyPath)) < created(absolute(firstPath))
            val loserPath = if (copyWins) firstPath else copyPath
            if (copyWins) {
                index.pageObjects.getValue(firstPath).put("id", copyId); copyPage.put("id", originalId)
                index.pages[originalId] = copyPath; index.pages[copyId] = firstPath
                for (map in listOf(index.pageMeta, index.keys, index.pageOwner)) {
                    val original = map.remove(originalId); val other = map.remove(copyId)
                    if (other != null) map[originalId] = other
                    if (original != null) map[copyId] = original
                }
            }
            val loser = absolute(loserPath)
            val receipt = newAdoptionReceipt(copyId)
            val old = File(receipt, "original.mojian")
            val identity = adoptionIdentity(loser)
            copyAdoptionFile(loser, old)
            val originalHash = checkNotNull(NativeSyncFiles.hash(old))
            checkAdoptionSource(loser, identity, originalHash)
            val document = old.bufferedReader(Charsets.UTF_8).use(StreamingJson::readObject)
            check(document.optString("id") == originalId) { "复制页在接纳期间已变更，请重新加载：$loserPath" }
            val metadata = document.optJSONObject("page") ?: JSONObject()
            val content = document.optJSONObject("content") ?: JSONObject()
            val pdf = metadata.optJSONObject("pdfPage")
            val pdfSource = pdf?.optString("sourceAssetName").orEmpty()
            val pdfOwner = pdf?.optString("sourceOwnerPageId").orEmpty().ifBlank { originalId }
            val missing = missingDuplicateAsset(originalId, metadata, content)
            if (missing != null) {
                clearAdoptionReceipt(receipt)
                index.deferredDuplicates[loserPath] = missing
                index.deferredDuplicateOwners += originalId
                pdf?.optString("sourceOwnerPageId")?.takeIf { it.isNotBlank() }?.let { index.deferredDuplicateOwners += it }
                listOf(index.pages, index.pageMeta, index.keys, index.pageOwner).forEach { it.remove(copyId) }
                continue
            }
            if (pdf?.optString("sourceOwnerPageId") == originalId) pdf.put("sourceOwnerPageId", copyId)
            val sharedSource = pdfSource.takeIf { pdfOwner != originalId && it.isNotBlank() &&
                SharedWorkspaceCodec.items(content.optJSONArray("objects")).any { item -> item.optString("sourceAssetName") == it } }
                ?.let { File(assetDirectory(pdfOwner), PageContentRepository.safeId(it)) }
            val prepared = File(receipt, "page.mojian")
            atomicJson(prepared, PageFileFormat.compose(copyId, document.optString("sortKey"), metadata, content))
            val proposedBackup = File(receipt, "backup.mojian")
            copyAdoptionFile(prepared, proposedBackup)
            val previousFile = previousFile(loser)
            if (previousFile.isFile) copyAdoptionFile(previousFile, File(receipt, "previous.mojian"))
            atomicText(File(receipt, "page-path"), loserPath)
            FolderMutationJournal.syncDirectory(receipt)
            adoptDuplicateAssets(originalId, copyId, sharedSource, receipt)
            checkAdoptionSource(loser, identity, originalHash)
            ensureAdoptionDirectory(previousFile.parentFile!!)
            renameAdoptionEntry(proposedBackup, previousFile, replace = true)
            checkAdoptionSource(loser, identity, originalHash)
            renameAdoptionEntry(prepared, loser, replace = true)
            clearAdoptionReceipt(receipt)
            val page = index.pageObjects.getValue(loserPath)
            copyInto(page, metadata)
            index.pageMeta[copyId] = metadata.toString()
        }
        index.duplicates.clear()
    }

    private fun missingDuplicateAsset(id: String, metadata: JSONObject, content: JSONObject): String? {
        fun missing(owner: String, name: String): String? {
            if (name.isBlank()) return null
            val asset = File(assetDirectory(owner), PageContentRepository.safeId(name))
            return asset.relativeTo(root).invariantSeparatorsPath.takeUnless {
                java.nio.file.Files.isRegularFile(asset.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)
            }
        }
        val pdf = metadata.optJSONObject("pdfPage")
        val source = pdf?.optString("sourceAssetName").orEmpty()
        val owner = pdf?.optString("sourceOwnerPageId").orEmpty().ifBlank { id }
        for (item in SharedWorkspaceCodec.items(content.optJSONArray("objects"))) {
            missing(id, item.optString("assetName", ""))?.let { return it }
            val imageSource = item.optString("sourceAssetName", "")
            missing(if (imageSource == source) owner else id, imageSource)?.let { return it }
        }
        return if (source.isNotBlank()) missing(owner, source) else missing(id, metadata.optString("pdfSourceAssetName", ""))
    }

    internal fun deferredDuplicateReady(): Boolean = index.deferredDuplicates.values.any {
        java.nio.file.Files.isRegularFile(absolute(it).toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)
    }

    private val duplicateAdoptions get() = File(root, "${FolderNames.HIDDEN_ROOT}/${FolderNames.DUPLICATE_ADOPTION}")

    private fun newAdoptionReceipt(id: String): File {
        val receipt = File(duplicateAdoptions, id)
        check(!assetDirectory(id).exists() && receipt.mkdirs()) { "无法暂存复制页的附件" }
        FolderMutationJournal.syncDirectory(duplicateAdoptions.parentFile!!)
        FolderMutationJournal.syncDirectory(duplicateAdoptions)
        return receipt
    }

    private data class AdoptionIdentity(val size: Long, val key: Any?)
    private fun adoptionIdentity(file: File): AdoptionIdentity {
        val attributes = Files.readAttributes(file.toPath(), java.nio.file.attribute.BasicFileAttributes::class.java,
            java.nio.file.LinkOption.NOFOLLOW_LINKS)
        check(attributes.isRegularFile) { "复制页或附件不是普通文件：${file.name}" }
        return AdoptionIdentity(attributes.size(), attributes.fileKey())
    }

    private fun checkAdoptionSource(file: File, expected: AdoptionIdentity, hash: String) {
        check(adoptionIdentity(file) == expected && NativeSyncFiles.hash(file) == hash && adoptionIdentity(file) == expected) {
            "复制页在接纳期间已变更，请重新加载：${file.name}"
        }
    }

    private fun copyAdoptionFile(source: File, target: File) {
        val identity = adoptionIdentity(source)
        java.io.FileOutputStream(target).use { output ->
            source.inputStream().use { it.copyTo(output) }
            output.fd.sync()
        }
        check(adoptionIdentity(source) == identity) { "复制页或附件在接纳期间已变更：${source.name}" }
    }

    private fun adoptDuplicateAssets(originalId: String, copyId: String, sharedSource: File?, receipt: File) {
        val source = assetDirectory(originalId)
        val ownedFiles = if (source.isDirectory) source.listFiles()?.toList()
            ?: throw java.io.IOException("无法读取复制页的附件") else emptyList()
        val files = (ownedFiles.filter { Files.isRegularFile(it.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS) } +
            listOfNotNull(sharedSource)).distinctBy { it.name }
        if (files.isEmpty()) return
        val staged = File(receipt, "assets")
        check(staged.mkdir())
        files.forEach { file -> copyAdoptionFile(file, File(staged, file.name)) }
        FolderMutationJournal.syncDirectory(staged)
        val target = assetDirectory(copyId)
        ensureAdoptionDirectory(target.parentFile!!)
        renameAdoptionEntry(staged, target)
    }

    private fun adoptionHead(file: File): String? = runCatching { PageFileFormat.readHead(file).id }.getOrNull()

    // Reconcile any path-bound receipt before a previous-file fallback can enter the page index.
    private fun recoverRecordedAdoptions() {
        duplicateAdoptions.listFiles()?.forEach { receipt ->
            val record = File(receipt, "page-path")
            if (!record.isFile) return@forEach
            val relative = record.readText(Charsets.UTF_8)
            check(relative.endsWith(FolderNames.PAGE_EXTENSION) && relative.split('/').all {
                it.isNotEmpty() && !it.startsWith('.') && '\\' !in it && ':' !in it
            }) { "复制页恢复路径无效" }
            val current = absolute(relative)
            var parent = root
            for (part in relative.split('/')) {
                parent = File(parent, part)
                check(!Files.isSymbolicLink(parent.toPath())) { "复制页恢复路径包含符号链接" }
            }
            val previous = previousFile(current)
            val id = receipt.name
            val prepared = File(receipt, "page.mojian")
            val snapshot = File(receipt, "original.mojian")
            val currentId = adoptionHead(current)
            val hasBackup = adoptionHead(previous) == id
            if (currentId == id || (current.isFile && currentId == null && hasBackup && !prepared.exists())) {
                clearAdoptionReceipt(receipt)
                return@forEach
            }
            if (hasBackup && adoptionHead(prepared) == id && currentId != null && currentId == adoptionHead(snapshot)) {
                val identity = adoptionIdentity(current)
                val originalHash = NativeSyncFiles.hash(snapshot)
                if (originalHash != null && NativeSyncFiles.hash(current) == originalHash && adoptionIdentity(current) == identity) {
                    renameAdoptionEntry(prepared, current, replace = true)
                    clearAdoptionReceipt(receipt)
                    return@forEach
                }
            }

            val archivedBackup = File(receipt, "unpublished-backup.mojian")
            if (hasBackup) renameAdoptionEntry(previous, archivedBackup)
            val oldBackup = File(receipt, "previous.mojian")
            if (archivedBackup.isFile && !previous.exists() && oldBackup.isFile &&
                (currentId == null || adoptionHead(oldBackup) == currentId)) renameAdoptionEntry(oldBackup, previous)
            // Defer moving receipt/asset bytes until the fresh index has checked whether the
            // new page exists at another path, such as after an external rename.
        }
    }

    private fun clearAdoptionReceipt(receipt: File) {
        // A pre-existing backup can be older than the copied page. Preserve it if its bytes differ.
        val prior = File(receipt, "previous.mojian")
        val original = File(receipt, "original.mojian")
        if (prior.isFile && NativeSyncFiles.hash(prior) != NativeSyncFiles.hash(original)) {
            archiveAdoptionReceipt(receipt, keepAssets = true)
            return
        }
        for (name in listOf("original.mojian", "previous.mojian", "page-path")) {
            val stage = File(receipt, name)
            if (stage.exists()) check(stage.delete()) { "无法清理复制页接纳记录" }
        }
        if (receipt.delete()) FolderMutationJournal.syncDirectory(duplicateAdoptions)
        else archiveAdoptionReceipt(receipt, keepAssets = true)
    }

    private fun archiveAdoptionReceipt(receipt: File, keepAssets: Boolean) {
        val assets = assetDirectory(receipt.name)
        if (!keepAssets && assets.exists()) renameAdoptionEntry(assets, File(receipt, "published-assets"))
        val recovery = File(duplicateAdoptions.parentFile, "duplicate-recovery")
        ensureAdoptionDirectory(recovery)
        renameAdoptionEntry(receipt, File(recovery, receipt.name))
    }

    private fun recoverDuplicateAdoptions(index: Index) {
        duplicateAdoptions.listFiles()?.forEach { receipt ->
            val id = receipt.name
            if (!receipt.isDirectory || !id.matches(Regex("page-[a-f0-9]{32}"))) return@forEach
            if (receipt.list()?.isEmpty() == true && (id in index.pages || !assetDirectory(id).exists()))
                clearAdoptionReceipt(receipt)
            else archiveAdoptionReceipt(receipt, keepAssets = id in index.pages)
        }
    }

    private fun ensureAdoptionDirectory(directory: File) {
        if (directory.isDirectory) return
        val parent = checkNotNull(directory.parentFile)
        ensureAdoptionDirectory(parent)
        check(directory.mkdir() || directory.isDirectory) { "无法创建复制页附件恢复目录" }
        FolderMutationJournal.syncDirectory(parent)
    }

    private fun renameAdoptionEntry(from: File, to: File, replace: Boolean = false) {
        if (replace) Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        else Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE)
        FolderMutationJournal.syncDirectory(to.parentFile!!)
        if (from.parentFile != to.parentFile) FolderMutationJournal.syncDirectory(from.parentFile!!)
    }

    private fun created(file: File): Long = runCatching {
        java.nio.file.Files.readAttributes(file.toPath(), java.nio.file.attribute.BasicFileAttributes::class.java).creationTime().toMillis()
    }.getOrDefault(file.lastModified())

    /** Folder names, page files and descriptor content digests (immune to HyperOS FUSE mtime drift). */
    fun signature(): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        fun walk(directory: File, relative: String) {
            directory.listFiles()?.sortedBy { it.name }?.forEach { entry ->
                if (entry.name.startsWith('.') && entry.name != FolderNames.DESCRIPTOR) return@forEach
                val name = combine(relative, entry.name)
                when {
                    entry.isDirectory -> { digest.update("D $name\n".toByteArray()); walk(entry, name) }
                    entry.name == FolderNames.DESCRIPTOR -> {
                        val bytes = runCatching { entry.readBytes() }.getOrNull()
                        val marker = if (bytes != null) {
                            java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
                                .joinToString("") { "%02x".format(it.toInt() and 255) }
                        } else "${entry.length()}:${entry.lastModified()}"
                        digest.update("F $name $marker\n".toByteArray())
                    }
                    entry.name.endsWith(FolderNames.PAGE_EXTENSION) -> digest.update("P $name\n".toByteArray())
                }
            }
        }
        walk(root, "")
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
    }

    // ---- Applying a changed library ------------------------------------------------------------------------------

    private class Placement(val id: String, val title: String, val isPage: Boolean, val parent: String?, val owner: String, val json: JSONObject)

    /** Publishes a complete folder-library edit and rolls back an interrupted edit before the next read. */
    fun apply(
        library: JSONObject,
        beforeDelete: (File) -> Unit = {},
        afterWrite: (File, String?) -> Unit = { _, _ -> },
        stagedCopyAssets: Map<String, File> = emptyMap(),
    ) {
        LocalMutationEpoch.forWorkspace(root).begin().use {
            synchronized(FolderMutationJournal.gate(root)) {
                ensureIndex()
                val before = index
                index = Index().apply {
                    folders.putAll(before.folders); pages.putAll(before.pages); keys.putAll(before.keys)
                    pageMeta.putAll(before.pageMeta); folderMeta.putAll(before.folderMeta); pageOwner.putAll(before.pageOwner)
                    deferredDuplicates.putAll(before.deferredDuplicates)
                    deferredDuplicateOwners.addAll(before.deferredDuplicateOwners)
                }
                try {
                    applyIndex(library, FolderMutationJournal(root), beforeDelete, afterWrite, stagedCopyAssets)
                } catch (error: Exception) {
                    index = before
                    throw error
                }
            }
        }
    }

    private fun applyIndex(library: JSONObject, journal: FolderMutationJournal, beforeDelete: (File) -> Unit,
                           afterWrite: (File, String?) -> Unit, stagedCopyAssets: Map<String, File>) {
        val hadFolders = index.folders.isNotEmpty()
        val placements = mutableListOf<Placement>()
        fun addSection(section: JSONObject, parent: String, owner: String) {
            // The top folder's direct-page adapter shares its id; it never creates an extra physical folder.
            if (section.getString("id") != parent)
                placements += Placement(section.getString("id"), section.getString("title"), false, parent, owner, section)
            SharedWorkspaceCodec.items(section.optJSONArray("pages")).forEach { page ->
                placements += Placement(page.getString("id"), page.getString("title"), true, section.getString("id"), owner, page)
            }
            SharedWorkspaceCodec.items(section.optJSONArray("children")).forEach { addSection(it, section.getString("id"), owner) }
        }
        SharedWorkspaceCodec.items(library.getJSONArray("notebooks")).forEach { notebook ->
            val id = notebook.getString("id")
            placements += Placement(id, notebook.getString("title"), false, null, id, notebook)
            SharedWorkspaceCodec.items(notebook.optJSONArray("sections")).forEach { addSection(it, id, id) }
        }
        val keys = mutableMapOf<String, String>()
        placements.groupBy { it.parent to it.isPage }.values.forEach { siblings ->
            keys += FractionalIndex.assign(siblings.map { it.id }, index.keys)
        }
        fun currentRelative(item: Placement) = if (item.isPage) index.pages[item.id] else index.folders[item.id]
        val names = mutableMapOf<String, String>()
        placements.groupBy { it.parent }.forEach { (parent, items) ->
            val parentRelative = if (parent == null) "" else index.folders[parent]
            val taken = mutableSetOf(FolderNames.DESCRIPTOR.lowercase())
            index.deferredDuplicates.keys.filter { it.substringBeforeLast('/', "") == parentRelative }
                .forEach { taken += it.substringAfterLast('/').lowercase() }
            val decided = items.map { item ->
                val suffix = if (item.isPage) FolderNames.PAGE_EXTENSION else ""
                val current = currentRelative(item)
                val keep = current != null && current.substringBeforeLast('/', "") == parentRelative &&
                    FolderNames.represents(current.substringAfterLast('/'), item.title, suffix) && taken.add(current.substringAfterLast('/').lowercase())
                item to (if (keep) current!!.substringAfterLast('/') else null)
            }
            decided.forEach { (item, name) ->
                names[item.id] = name ?: FolderNames.unique(FolderNames.storable(item.title), if (item.isPage) FolderNames.PAGE_EXTENSION else "", taken)
            }
        }
        val byId = placements.associateBy { it.id }
        fun finalRelative(item: Placement): String = if (item.parent == null) names.getValue(item.id)
            else combine(finalRelative(byId.getValue(item.parent)), names.getValue(item.id))

        // Reject a newly overlong descendant before touching any existing file.
        placements.forEach { item ->
            val relative = finalRelative(item)
            if (relative != currentRelative(item)) {
                val itemPath = if (item.isPage) relative else combine(relative, FolderNames.DESCRIPTOR)
                check(itemPath.length < 1000) { "笔记目录层级过深，无法同步：$relative" }
            }
        }

        val wanted = placements.map { it.id }.toSet()
        check(index.deferredDuplicateOwners.none { it in index.pages && it !in wanted }) {
            "该页有副本等待附件同步，请同步后重新加载再删除"
        }
        check(index.deferredDuplicates.keys.none { pending ->
            index.folders.any { (id, path) ->
                pending.startsWith("$path/") && (id !in wanted || finalRelative(byId.getValue(id)) != path)
            }
        }) { "此文件夹有复制页等待附件同步，请同步后重新加载再试" }

        journal.run {
            val assetOwners = placements.mapNotNull { it.json.optJSONObject("pdfPage")?.optString("sourceOwnerPageId") }.toSet()
            val originalPages = index.pages.toMap()
            val originalFolders = index.folders.toMap()
            fun backedUpFile(relative: String, isPage: Boolean) =
                previousFile(absolute(if (isPage) relative else combine(relative, FolderNames.DESCRIPTOR)))
            val retainedBackups = mutableMapOf<String, File>()
            for (item in placements) {
                val original = currentRelative(item) ?: continue
                if (original == finalRelative(item)) continue
                val previous = backedUpFile(original, item.isPage)
                if (previous.isFile) retainedBackups[item.id] = journal.stage(previous)
            }
            fun restoreBackup(item: Placement, original: String?) {
                val destination = finalRelative(item)
                if (original == destination) return
                val previous = backedUpFile(destination, item.isPage)
                journal.remove(previous)
                retainedBackups[item.id]?.let { journal.install(it, previous) }
            }
            val formerPdfOwners = index.pageMeta.values.mapNotNull { metadata ->
                JSONObject(metadata).optJSONObject("pdfPage")?.optString("sourceOwnerPageId")?.takeIf(String::isNotEmpty)
            }.toSet()
            for (owner in formerPdfOwners - assetOwners - wanted - originalPages.keys) journal.remove(assetDirectory(owner))
            for ((id, relative) in index.pages.filterKeys { it !in wanted }) {
                val file = absolute(relative)
                if (file.isFile) { beforeDelete(file); journal.remove(file) }
                journal.remove(backedUpFile(relative, isPage = true))
                if (id !in assetOwners) journal.remove(assetDirectory(id))
                index.pages.remove(id); index.pageMeta.remove(id); index.keys.remove(id); index.pageOwner.remove(id)
            }
            // A removed folder is only renamed aside here: pages and sections moved out of it (a merge, a move before a
            // delete) still live inside it. What remains is deleted once every kept item is in place.
            val removedFolders = mutableListOf<File>()
            for ((id, relative) in index.folders.filterKeys { it !in wanted }.entries.sortedByDescending { it.value.length }) {
                index.folders.remove(id); index.folderMeta.remove(id); index.keys.remove(id)
                journal.remove(backedUpFile(relative, isPage = false))
                val folder = absolute(relative)
                if (!folder.isDirectory) continue
                val aside = journal.stage(folder)
                moveIndex(relative, aside.relativeTo(root).invariantSeparatorsPath, false)
                removedFolders += aside
            }

            // Descendants with the same parent and name follow that directory's rename without a separate move.
            val staged = mutableSetOf<String>()
            placements.filter { item ->
                currentRelative(item)?.let { current ->
                    val parent = item.parent?.let(index.folders::get) ?: ""
                    current.substringBeforeLast('/', "") != parent || current.substringAfterLast('/') != names.getValue(item.id)
                } == true
            }
                .sortedByDescending { currentRelative(it)!!.length }.forEach { item ->
                    val current = absolute(currentRelative(item)!!)
                    val temporary = journal.stage(current)
                    moveIndex(currentRelative(item)!!, temporary.relativeTo(root).invariantSeparatorsPath, item.isPage)
                    staged += item.id
                }
            for (item in placements) {
                val target = absolute(finalRelative(item))
                if (!item.isPage) {
                    if (item.id in staged) journal.move(absolute(index.folders.getValue(item.id)), target)
                    else if (item.id !in index.folders) journal.createFolder(target)
                    moveIndex(index.folders[item.id] ?: finalRelative(item), finalRelative(item), false)
                    index.folders[item.id] = finalRelative(item)
                    restoreBackup(item, originalFolders[item.id])
                    val extras = descriptorExtras(item.json)
                    val descriptor = File(target, FolderNames.DESCRIPTOR)
                    if (!descriptor.isFile || index.keys[item.id] != keys[item.id] || index.folderMeta[item.id] != extras.toString()) {
                        val json = JSONObject().put("version", 3).put("id", item.id).put("sortKey", keys.getValue(item.id))
                        copyInto(json, extras)
                        journal.replace(descriptor, previousFile(descriptor)) { it.write(json.toString(2)) }
                    }
                    index.folderMeta[item.id] = extras.toString()
                } else {
                    if (item.id in staged) {
                        val source = absolute(index.pages.getValue(item.id))
                        journal.move(source, target)
                        index.pages[item.id] = finalRelative(item)
                    }
                    restoreBackup(item, originalPages[item.id])
                    originalPages[item.id]?.takeIf { it != finalRelative(item) }?.let { afterWrite(target, absolute(it).path) }
                    stagedCopyAssets[item.id]?.takeIf(File::isDirectory)?.let { assets ->
                        journal.install(assets, assetDirectory(item.id))
                    }
                    writePageHead(item, target, keys.getValue(item.id), journal, afterWrite)
                }
                index.keys[item.id] = keys.getValue(item.id)
            }
            if (placements.isNotEmpty()) EmptyFolderLibrary.clear(root, journal)
            else if (hadFolders) EmptyFolderLibrary.recordDeletion(root, journal)
            journal.archiveUnmanagedContents(removedFolders)
        }
    }

    private fun descriptorExtras(json: JSONObject) = JSONObject(json.toString()).apply {
        listOf("id", "title", "sections", "children", "pages", "expanded", "focusedSectionId", "selectedPageSectionId",
            "selectedPageId", "pagePaneMode", "activeNotebookId").forEach(::remove)
    }

    private fun pageMetadata(page: JSONObject) = JSONObject(page.toString()).apply { remove("id"); remove("title") }

    private fun writePageHead(item: Placement, target: File, key: String, journal: FolderMutationJournal,
                              afterWrite: (File, String?) -> Unit) {
        val meta = pageMetadata(item.json)
        index.pageOwner[item.id] = item.owner
        if (item.id in index.pages) {
            check(target.isFile) { "页面文件已移除：${target.path}" }
            val stored = index.pageMeta[item.id]?.let(::JSONObject)
            val unchanged = stored != null && WorkspaceJson.fingerprint(stored) == WorkspaceJson.fingerprint(meta)
            if (unchanged && index.keys[item.id] == key) return
            // The head is rewritten around the content on disk now, so another device's strokes are never replaced.
            val file = target.bufferedReader(Charsets.UTF_8).use(StreamingJson::readObject)
            val content = file.optJSONObject("content") ?: JSONObject()
            journal.replace(target, previousFile(target)) { writer ->
                WorkspaceJson.write(PageFileFormat.compose(item.id, key, if (unchanged) stored!! else meta, content), writer)
            }
            afterWrite(target, null)
            if (!unchanged) index.pageMeta[item.id] = meta.toString()
        } else {
            check(!target.exists()) { "页面位置已被其他文件占用：${target.path}" }
            val pending = pendingFile(item.id)
            val content = if (pending.isFile) pending.bufferedReader(Charsets.UTF_8).use(StreamingJson::readObject)
                else JSONObject().put("version", 2).put("notebookId", item.owner).put("pageId", item.id).put("strokes", JSONArray()).put("objects", JSONArray())
            journal.replace(target, previousFile(target)) { writer ->
                WorkspaceJson.write(PageFileFormat.compose(item.id, key, meta, content), writer)
            }
            journal.remove(pending)
            index.pages[item.id] = target.relativeTo(root).invariantSeparatorsPath
            index.pageMeta[item.id] = meta.toString()
            // The page now lives in the library file: an open document follows it, also one loaded before
            // anything was staged (a new page opened before its first stroke).
            afterWrite(target, pending.path)
        }
    }

    private fun moveIndex(from: String, to: String, page: Boolean) {
        if (from == to) return
        fun under(path: String) = path == from || path.startsWith("$from/")
        index.pages.entries.filter { under(it.value) }.forEach { it.setValue(to + it.value.substring(from.length)) }
        if (!page) index.folders.entries.filter { under(it.value) }.forEach { it.setValue(to + it.value.substring(from.length)) }
    }

    private fun rewriteHead(file: File, id: String, sortKey: String, page: JSONObject) {
        val content = file.bufferedReader(Charsets.UTF_8).use(StreamingJson::readObject).optJSONObject("content") ?: JSONObject()
        atomicJson(file, PageFileFormat.compose(id, sortKey, page, content))
    }

    /** Where the previous version of a library file is kept: hidden under `.mojian/previous`, never beside a page. */
    fun previousFile(file: File): File {
        val relative = file.relativeTo(root).invariantSeparatorsPath
        return if (relative.startsWith("${FolderNames.HIDDEN_ROOT}/") || relative.startsWith("..")) File(file.path + ".previous")
            else File(root, "${FolderNames.HIDDEN_ROOT}/previous/$relative.previous")
    }

    fun temporaryPrefix(file: File): String = "write-${file.name.hashCode().toUInt().toString(16)}."

    fun temporaryFile(file: File): File =
        File(root, "${FolderNames.HIDDEN_ROOT}/tmp/${temporaryPrefix(file)}${java.util.UUID.randomUUID()}.tmp")

    private fun atomicText(file: File, text: String) = atomicWrite(file) { it.write(text) }
    private fun atomicJson(file: File, json: JSONObject) = atomicWrite(file) { WorkspaceJson.write(json, it) }

    fun atomicWrite(file: File, write: (java.io.Writer) -> Unit) {
        check(file.parentFile!!.isDirectory || file.parentFile!!.mkdirs()) { "Unable to create workspace directory" }
        val temporary = temporaryFile(file).also { it.parentFile!!.mkdirs() }
        try {
            java.io.FileOutputStream(temporary).use { stream ->
                val writer = java.io.BufferedWriter(java.io.OutputStreamWriter(java.io.BufferedOutputStream(stream, 256 * 1024), Charsets.UTF_8), 64 * 1024)
                write(writer); writer.flush(); stream.fd.sync()
            }
            if (file.isFile) previousFile(file).also { it.parentFile!!.mkdirs() }.let { file.copyTo(it, overwrite = true) }
            java.nio.file.Files.move(temporary.toPath(), file.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        } finally { temporary.delete() }
    }

    private fun safe(id: String) = runCatching { PageContentRepository.safeId(id) }.isSuccess

    companion object {
        private fun deferredDuplicateFile(root: File) = File(root, "${FolderNames.HIDDEN_ROOT}/deferred-duplicates.json")

        internal fun readDeferredDuplicates(root: File): Map<String, String> {
            val file = deferredDuplicateFile(root)
            if (!file.isFile) return emptyMap()
            val json = NativeSyncFiles.read(file)
            return json.keys().asSequence().associateWith(json::getString)
        }

        fun newId(prefix: String) = "$prefix-${java.util.UUID.randomUUID().toString().replace("-", "")}"
    }
}
