package com.meta.inklab

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption

/** Device-local evidence that Mojian deliberately removed the last top-level folder. */
internal object EmptyFolderLibrary {
    private const val MARKER = ".mojian/empty-library"
    private const val CONTENT = "empty-v3\n"

    private fun marker(root: File) = File(root, MARKER)

    fun hasVisibleFolder(root: File): Boolean =
        requireNotNull(root.listFiles()) { "无法读取本地笔记库" }.any { !it.name.startsWith('.') && it.isDirectory }

    fun wasDeletedLocally(root: File): Boolean {
        val file = marker(root)
        return Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS) &&
            !Files.isSymbolicLink(file.parentFile!!.toPath()) &&
            file.length() == CONTENT.length.toLong() && file.readText(Charsets.UTF_8) == CONTENT
    }

    fun recordDeletion(root: File, journal: FolderMutationJournal) {
        check(!hasVisibleFolder(root)) { "笔记库仍有文件夹，请重新加载" }
        val file = marker(root)
        journal.replace(file, File(root, ".mojian/empty-library.previous")) { it.write(CONTENT) }
    }

    fun clear(root: File, journal: FolderMutationJournal) = journal.remove(marker(root))

    fun clearAfterObservation(root: File) {
        val file = marker(root)
        if (!Files.exists(file.toPath(), LinkOption.NOFOLLOW_LINKS)) return
        check(!Files.isSymbolicLink(file.parentFile!!.toPath())) { "笔记目录不能使用符号链接" }
        Files.deleteIfExists(file.toPath())
        FolderMutationJournal.syncDirectory(file.parentFile!!)
    }

    fun verifiedRemoteEmpty(root: File): Boolean = runCatching {
        NativeSyncConfiguration.requireDedicatedBoundary(root)
        if (hasVisibleFolder(root)) return false
        val directory = File(root, ".mojian-sync")
        val unresolved = listOf("incoming.json", "deferred-incoming.json", "conflict.json")
        if (unresolved.any { File(directory, it).exists() }) return false
        val state = NativeSyncFiles.read(File(directory, "state.json"))
        require(NativeSyncFiles.validId(state.getString("deviceId")))
        val entries = NativeSyncManifest.parse(state).files
            .filterKeys { !it.startsWith('.') && !NativeSyncFiles.isLegacy(it) }
        entries.none { it.value.hash != null } && entries.any { '/' !in it.key && it.value.hash == null }
    }.getOrDefault(false)
}
