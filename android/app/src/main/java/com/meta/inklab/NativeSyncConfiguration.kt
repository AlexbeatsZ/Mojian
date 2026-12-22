package com.meta.inklab

import android.content.Context
import org.json.JSONObject
import org.json.JSONArray
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest

data class NativeSyncConfiguration(val endpoint: String = DEFAULT_ENDPOINT, val token: String = "", val enabled: Boolean = false,
    val addresses: List<String> = emptyList(), val certificatePins: Map<String, String> = emptyMap()) {
    val serverAddresses: List<String> get() = (addresses.ifEmpty { listOf(endpoint) }).map(::normalizeAddress)
    fun save(context: Context, root: File) = save(context.filesDir, root)

    fun save(appPrivateDirectory: File, root: File) {
        if (enabled) { serverAddresses; require(token.isNotBlank() && !token.contains('\r') && !token.contains('\n')) }
        NativeSyncFiles.atomicJson(configurationFile(appPrivateDirectory, root), JSONObject()
            .put("endpoint", endpoint).put("token", token).put("enabled", enabled)
            .put("addresses", JSONArray(addresses)).put("certificatePins", JSONObject(certificatePins)))
    }

    override fun toString() = "NativeSyncConfiguration(endpoint=$endpoint, token=[redacted], enabled=$enabled)"

    companion object {
        const val DEFAULT_ENDPOINT = "https://cdn.u3146344.nyat.app:63573/mojian-sync/v1/"
        fun normalizeAddress(value: String): String {
            val text = value.trim().let { if (it.contains("://")) it else "https://$it" }
            val uri = NativeSyncFiles.endpoint(text)
            return (if (uri.path == "/") uri.resolve("mojian-sync/v1/") else uri).toString()
        }
        fun parseAddresses(text: String): List<String> = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }
            .map(::normalizeAddress).toList().also { require(it.isNotEmpty()) { "请至少输入一个同步地址" } }
        fun load(context: Context, root: File) = load(context.filesDir, root)
        fun load(appPrivateDirectory: File, root: File): NativeSyncConfiguration {
            val file = configurationFile(appPrivateDirectory, root)
            if (!file.exists()) return NativeSyncConfiguration()
            val value = NativeSyncFiles.read(file)
            val addresses = value.optJSONArray("addresses")?.let { array -> (0 until array.length()).map { array.getString(it) } }.orEmpty()
            val pins = value.optJSONObject("certificatePins")?.let { pins -> pins.keys().asSequence().associateWith { pins.getString(it) } }.orEmpty()
            return NativeSyncConfiguration(value.getString("endpoint"), value.getString("token"), value.getBoolean("enabled"), addresses, pins)
        }

        private fun configurationFile(appPrivateDirectory: File, root: File): File {
            require(!appPrivateDirectory.canonicalFile.toPath().startsWith(root.canonicalFile.toPath())) { "同步凭据必须保存在应用私有目录" }
            val key = MessageDigest.getInstance("SHA-256").digest(root.canonicalPath.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it.toInt() and 255) }
            return File(appPrivateDirectory, "native-sync/$key.json")
        }

        fun requireDedicatedWorkspace(root: File) {
            val normalized = canonicalBoundary(root)
            requireDedicatedBoundary(normalized)
            rejectLinks(normalized, rejectSyncthing = true)
        }

        internal fun requireDedicatedBoundary(root: File) {
            val normalized = canonicalBoundary(root)
            rejectSyncthingAncestors(normalized)
            require(File(normalized, ".mojian-native-workspace").isFile) { "请先创建原生同步专用副本" }
            require(!Files.isSymbolicLink(File(normalized, ".mojian-native-workspace").toPath()))
            listOf(".mojian-sync", ".mojian-sync/transfer", ".mojian-sync/state.json", ".mojian-sync/outbox.json",
                ".mojian-sync/incoming.json", ".mojian-sync/deferred-incoming.json", ".mojian-sync/remote-view.json",
                ".mojian-sync/remote-pages.json", ".mojian-sync/client.lock", ".mojian-sync/conflicts", ".mojian-sync/conflict.json").forEach {
                require(!Files.isSymbolicLink(File(normalized, it).toPath())) { "同步状态不能使用符号链接" }
            }
        }

        /**
         * Resolve platform aliases such as macOS `/tmp` and `/var` before walking ancestors.
         * The selected workspace itself may not be a link. A canonical root keeps the
         * containment and Syncthing checks stable without rejecting harmless system aliases.
         */
        private fun canonicalBoundary(root: File): File {
            val absolute = root.absoluteFile
            require(!Files.isSymbolicLink(absolute.toPath())) { "同步路径不允许符号链接" }
            return absolute.canonicalFile
        }

        private fun rejectSyncthingAncestors(root: File) {
            var parent: File? = canonicalBoundary(root)
            while (parent != null) {
                require(!File(parent, ".stfolder").exists()) { "请在 Syncthing 文件夹之外创建专用副本" }
                parent = parent.parentFile
            }
        }

        private fun rejectLinks(root: File, rejectSyncthing: Boolean = false) {
            if (!root.exists()) return
            Files.walk(root.toPath()).use { paths ->
                paths.forEach {
                    require(!Files.isSymbolicLink(it)) { "同步副本不允许符号链接" }
                    require(!rejectSyncthing || it.fileName.toString() != ".stfolder") { "专用副本内不能包含 Syncthing 文件夹" }
                }
            }
        }

        fun cloneWorkspace(source: File, target: File) {
            val destination = canonicalBoundary(target)
            rejectSyncthingAncestors(destination)
            val origin = canonicalBoundary(source)
            rejectLinks(origin)
            val scanner = NativeSyncHashCache()
            val before = scanner.scan(origin)
            // Report unsupported items before the library-shape check so callers can fix the
            // exact file that would otherwise be silently omitted from a clone.
            require(scanner.failures.isEmpty()) {
                "原笔记库有 ${scanner.failures.size} 项无法同步，未复制：" +
                    scanner.failures.entries.take(3).joinToString("；") { (path, reason) -> "$path（$reason）" }
            }
            require(!destination.exists() && !destination.toPath().startsWith(origin.toPath())) { "请选择原笔记库之外尚不存在的新目录" }
            require(FolderLibrary(origin).isLibrary()) { "原笔记库必须使用共享文件夹格式" }
            check(destination.mkdirs()) { "无法创建副本目录" }
            // Folders are items of their own, so an empty section survives the copy (shallow paths sort first).
            before.toSortedMap().forEach { (path, hash) ->
                val copy = NativeSyncFiles.safeFile(destination, path)
                if (hash == NativeSyncFiles.DIRECTORY) check(copy.isDirectory || copy.mkdirs()) { "无法创建副本文件夹：$path" }
                else NativeSyncFiles.copyVerified(NativeSyncFiles.safeFile(origin, path), copy, hash)
            }
            check(before == NativeSyncClient.scanWorkspace(origin)) { "原笔记在复制期间发生变化，请重试到新目录" }
            NativeSyncFiles.atomicJson(File(destination, ".mojian-native-workspace"), JSONObject().put("id", java.util.UUID.randomUUID().toString()))
            requireDedicatedWorkspace(destination)
        }
    }
}
