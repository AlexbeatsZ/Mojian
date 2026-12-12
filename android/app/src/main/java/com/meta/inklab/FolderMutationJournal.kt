package com.meta.inklab

import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.Writer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.UUID
import org.json.JSONArray
import java.util.concurrent.ConcurrentHashMap
import org.json.JSONObject

/** Reverse same-volume moves recorded before they execute. The journal directory's rename commits the batch. */
internal class FolderMutationJournal(private val root: File) {
    private val pending = pending(root)
    private var sequence = 0

    fun run(action: () -> Unit) {
        requireReady(root)
        createDirectory(pending.parentFile!!)
        Files.createDirectory(checked(root, pending).toPath())
        syncDirectory(pending.parentFile!!)
        try {
            action()
            finish(root, pending)
        } catch (error: Exception) {
            try {
                recover(root)
            } catch (rollback: Exception) {
                error.addSuppressed(rollback)
                throw IOException("笔记目录恢复未完成，请保留 ${pending.path}", error)
            }
            throw error
        }
    }

    fun remove(path: File) {
        if (exists(path)) move(path, slot())
    }

    fun stage(path: File): File = slot().also { move(path, it) }

    fun archiveUnmanagedContents(folders: List<File>) {
        for (folder in folders) {
            val entries = Files.newDirectoryStream(checked(root, folder).toPath()).use { it.toList() }
            if (entries.all { it.fileName.toString() == FolderNames.DESCRIPTOR }) continue
            val archive = File(root, "${FolderNames.HIDDEN_ROOT}/structure-recovery")
            createDirectory(archive)
            move(folder, File(archive, "folder-${UUID.randomUUID()}"))
        }
    }

    fun install(from: File, to: File) {
        createDirectory(to.parentFile!!)
        move(from, to)
    }

    fun createFolder(path: File) {
        val prepared = slot()
        Files.createDirectory(prepared.toPath())
        move(prepared, path, created = "directory")
    }

    /** The old canonical bytes become the ordinary previous version, inside the same transaction. */
    fun replace(path: File, previous: File, write: (Writer) -> Unit) {
        val prepared = slot()
        val digest = MessageDigest.getInstance("SHA-256")
        FileOutputStream(prepared).use { stream ->
            val writer = DigestOutputStream(BufferedOutputStream(stream, 256 * 1024), digest)
                .writer(Charsets.UTF_8).buffered(64 * 1024)
            write(writer)
            writer.flush()
            stream.fd.sync()
        }
        val identity = digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
        if (exists(path)) {
            createDirectory(previous.parentFile!!)
            remove(previous)
            move(path, previous)
        }
        move(prepared, path, created = identity)
    }

    fun move(from: File, to: File, created: String? = null) {
        checked(root, from)
        checked(root, to)
        if (!exists(from) || exists(to)) throw IOException("无法移动 ${from.name} → ${to.name}")
        val entry = JSONObject().put("from", relative(root, from)).put("to", relative(root, to))
        created?.let { entry.put("created", it) }
        val record = File(pending, "${(++sequence).toString().padStart(10, '0')}.json")
        val temporary = File(pending, "record.tmp")
        FileOutputStream(temporary).use { stream ->
            stream.write(entry.toString().toByteArray(Charsets.UTF_8))
            stream.fd.sync()
        }
        Files.move(temporary.toPath(), record.toPath(), StandardCopyOption.ATOMIC_MOVE)
        syncDirectory(pending)
        movePaths(from, to)
    }

    private fun slot() = File(pending, "item-${UUID.randomUUID()}")
    private fun createDirectory(path: File) {
        if (path == root) return
        checked(root, path)
        if (path.isDirectory) return
        createDirectory(path.parentFile!!)
        Files.createDirectory(path.toPath())
        syncDirectory(path.parentFile!!)
    }

    companion object {
        private val gates = ConcurrentHashMap<String, Any>()
        fun gate(root: File): Any = gates.computeIfAbsent(root.canonicalPath) { Any() }
        private fun pending(root: File) = File(root, "${FolderNames.HIDDEN_ROOT}/structure-transaction/pending")
        private fun exists(file: File): Boolean = try {
            Files.readAttributes(file.toPath(), java.nio.file.attribute.BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
            true
        } catch (_: java.nio.file.NoSuchFileException) {
            false
        }
        internal fun adoptionRecoveryRequired(root: File): Boolean {
            val directory = File(root, "${FolderNames.HIDDEN_ROOT}/${FolderNames.DUPLICATE_ADOPTION}")
            if (!exists(directory)) return false
            return Files.newDirectoryStream(directory.toPath()).use { it.iterator().hasNext() }
        }

        fun recoveryRequired(root: File): Boolean = exists(pending(root)) || adoptionRecoveryRequired(root)
        fun requireReady(root: File) {
            if (exists(pending(root))) throw IOException("笔记目录恢复未完成，请保留 ${pending(root).path}")
            if (adoptionRecoveryRequired(root)) throw IOException("复制页接纳尚未完成，请重新加载笔记库")
        }

        fun recover(root: File) {
            if (!exists(pending(root))) return
            val pending = checked(root, pending(root))
            val records = Files.newDirectoryStream(pending.toPath(), "*.json").use { entries ->
                entries.filter { stepName.matches(it.fileName.toString()) }
            }
            for (record in records.sortedDescending()) {
                val entry = JSONObject(checked(root, record.toFile()).readText())
                val from = resolveJournalPath(root, entry.getString("from"))
                val to = resolveJournalPath(root, entry.getString("to"))
                when {
                    exists(to) && !exists(from) -> {
                        val created = entry.optString("created")
                        if (created == "directory") {
                            Files.newDirectoryStream(to.toPath()).use {
                                if (it.iterator().hasNext()) throw IOException("恢复位置含有额外文件：${to.path}")
                            }
                        } else if (created.isNotEmpty() && fileIdentity(to) != created) {
                            throw IOException("恢复文件已被外部修改：${to.path}")
                        }
                        movePaths(to, from)
                    }
                    !exists(to) && exists(from) -> Unit // Move was never made, or already reversed.
                    else -> throw IOException("恢复路径与日志不符：${from.path} → ${to.path}")
                }
                Files.delete(record)
                syncDirectory(pending)
            }
            finish(root, pending)
        }

        private val stepName = Regex("[0-9]{10}\\.json")
        private val stagedName = Regex("(item-[0-9a-f-]{36}|[0-9]{10}\\.json|record\\.tmp)")
        private const val CLEANUP_PLAN = "cleanup.json"

        private fun finish(root: File, pending: File) {
            val discarded = File(pending.parentFile, "cleanup-${UUID.randomUUID()}")
            val plan = JSONArray()
            Files.newDirectoryStream(pending.toPath()).use { entries ->
                for (entry in entries.filter { stagedName.matches(it.fileName.toString()) }) {
                    Files.walk(entry).use { paths ->
                        paths.sorted(Comparator.reverseOrder()).forEach { plan.put(relative(pending, it.toFile())) }
                    }
                }
            }
            val temporary = File(pending, "record.tmp")
            FileOutputStream(checked(root, temporary)).use { stream ->
                stream.write(plan.toString().toByteArray(Charsets.UTF_8))
                stream.fd.sync()
            }
            Files.move(temporary.toPath(), checked(root, File(pending, CLEANUP_PLAN)).toPath(),
                StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            syncDirectory(pending)
            Files.move(pending.toPath(), discarded.toPath(), StandardCopyOption.ATOMIC_MOVE)
            try {
                syncDirectory(pending.parentFile!!)
                cleanup(root)
            } catch (_: IOException) {
                // The rename has committed in this process. Keep staged data if durability could not be confirmed.
            }
        }

        fun cleanup(root: File) {
            val parent = pending(root).parentFile!!
            if (!exists(parent)) return
            runCatching {
                Files.newDirectoryStream(checked(root, parent).toPath(), "cleanup-*").use { directories ->
                    for (directory in directories) runCatching { prune(root, checked(root, directory.toFile())) }
                }
            }
        }

        private fun prune(root: File, directory: File) {
            val receipt = checked(root, File(directory, CLEANUP_PLAN))
            if (!receipt.isFile) return
            val plan = JSONArray(receipt.readText())
            for (i in 0 until plan.length()) {
                val path = plan.getString(i)
                if (!stagedName.matches(path.substringBefore('/'))) throw IOException("无效的笔记目录清理路径")
                // A new unlisted file keeps its containing directory intact.
                runCatching { Files.deleteIfExists(resolve(directory, path).toPath()) }
            }
            Files.newDirectoryStream(directory.toPath()).use { entries ->
                if (entries.any { it != receipt.toPath() }) return
            }
            Files.delete(receipt.toPath())
            Files.delete(directory.toPath())
        }

        private fun relative(root: File, file: File) = file.relativeTo(root).invariantSeparatorsPath

        private fun checked(root: File, file: File) = resolve(root, relative(root, file))

        private fun resolveJournalPath(root: File, relative: String): File {
            val path = resolve(root, relative)
            val parts = relative.split('/')
            val allowed = when (parts.first()) {
                FolderNames.HIDDEN_ROOT -> parts.getOrNull(1) in setOf("assets", "pending", "previous", "structure-recovery", "pending-copy-assets") ||
                    (parts.size == 2 && parts[1] in setOf("empty-library", "empty-library.previous")) ||
                    (parts.size > 3 && parts[1] == "structure-transaction" && parts[2] == "pending" && parts[3].startsWith("item-"))
                else -> !parts.first().startsWith('.') && !NativeSyncFiles.isLegacy(relative)
            }
            if (!allowed) throw IOException("无效的笔记目录恢复路径")
            return path
        }

        private fun resolve(root: File, relative: String): File {
            var path = root
            for (component in relative.split('/')) {
                if (component.isEmpty() || component == "." || component == ".." || '\\' in component || ':' in component)
                    throw IOException("无效的笔记目录恢复路径")
                path = File(path, component)
                if (Files.isSymbolicLink(path.toPath())) throw IOException("恢复路径含符号链接：${path.path}")
            }
            return path
        }

        internal fun syncDirectory(directory: File) {
            FileChannel.open(directory.toPath()).use { it.force(true) }
        }

        private fun movePaths(from: File, to: File) {
            Files.move(from.toPath(), to.toPath())
            syncDirectory(from.parentFile!!)
            if (from.parentFile != to.parentFile) syncDirectory(to.parentFile!!)
        }

        // A remount can change the file key. Verify only newly generated files that rollback can discard.
        private fun fileIdentity(file: File): String =
            NativeSyncFiles.hash(file) ?: throw IOException("恢复文件已移除：${file.path}")
    }
}
