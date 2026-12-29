package com.meta.inklab

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.FutureTask
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

internal class WorkspaceSyncController(
    private val context: Context,
    private val applyIncoming: (() -> Unit) -> Boolean,
    private val stateChanged: (String, Boolean) -> Unit,
    private val conflictsChanged: (ConflictIndex) -> Unit = {},
) : AutoCloseable {
    private val handler = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val generation = AtomicLong()
    private var passGeneration = 0L // Only the single sync worker reads or changes this.
    private val queued = AtomicBoolean()
    private val saveGeneration = AtomicLong()
    private var root: File? = null
    private var client: NativeSyncClient? = null
    private var activeConfiguration: NativeSyncConfiguration? = null
    @Volatile private var foreground = false
    @Volatile private var closed = false
    @Volatile private var enabled = false
    /** conflict.json text of the last published review; the review is recomputed only when it changes. */
    private var conflictKey: String? = UNKNOWN
    private val feedback = SyncStatusFeedback(
        schedule = { delay, task -> handler.postDelayed(task, delay) },
        cancel = { task -> handler.removeCallbacks(task) },
        render = stateChanged,
    )
    private val tick = object : Runnable {
        override fun run() {
            request()
            if (foreground && !closed) handler.postDelayed(this, 10000)
        }
    }

    fun resume(workspace: File) {
        if (closed) return
        foreground = true
        if (root != workspace.canonicalFile) {
            generation.incrementAndGet()
            feedback.cancelPending()
            root = workspace.canonicalFile
            client = null
            activeConfiguration = null
            worker.execute { conflictKey = UNKNOWN }
        }
        handler.removeCallbacks(tick)
        handler.post(tick)
    }

    fun pause() {
        foreground = false
        generation.incrementAndGet()
        handler.removeCallbacks(tick)
        feedback.cancelPending()
    }

    fun localSaved() {
        if (!enabled || closed) return
        saveGeneration.incrementAndGet()
        publish("本地已保存，待同步", true, generation.get())
        request()
    }

    private fun request() {
        val workspace = root ?: return
        if (!foreground || closed || !queued.compareAndSet(false, true)) return
        val request = generation.get()
        val saves = saveGeneration.get()
        worker.execute {
            var sync: NativeSyncClient? = null
            try {
                val cancelled = { closed || !foreground || generation.get() != request }
                if (cancelled()) return@execute
                if (!File(workspace, ".mojian-native-workspace").isFile) {
                    enabled = false
                    publish("同步未启用", false, request)
                    return@execute
                }
                val configuration = NativeSyncConfiguration.load(context, workspace)
                enabled = configuration.enabled
                if (!enabled) { publish("同步已暂停", false, request); return@execute }
                passGeneration = request
                sync = clientFor(workspace, configuration)
                sync.sync(onIdle(cancelled), cancelled)
                publish(sync.status, true, request)
            } catch (error: Exception) {
                publish("同步未完成，本地修改已保留：${error.cause?.message ?: error.message}", true, request)
            } finally {
                // Editor save conflicts need review even when synchronization is off or failing.
                if (!closed) runCatching { publishConflicts(workspace, sync) }
                queued.set(false)
                if (saveGeneration.get() != saves && foreground && !closed) request()
            }
        }
    }

    /**
     * Resolves reviewed conflict files on the sync worker (never concurrently with a pass); taking the
     * server's version replays through [applyIncoming], which reloads the library and the open page.
     */
    fun resolve(choices: Map<String, NativeSyncChoice>, done: (Boolean, String) -> Unit) {
        val workspace = root
        if (workspace == null || closed) { done(false, "同步未启用"); return }
        val request = generation.get()
        worker.execute {
            var result = false
            var status = "冲突处理未完成"
            try {
                val cancelled = { closed || !foreground || generation.get() != request }
                // Versions an editor save displaced are resolved locally without requiring remote sync configuration.
                val editor = EditorConflictStore(workspace)
                val (local, synced) = choices.entries.partition { editor.contains(it.key) }
                result = true
                var sync: NativeSyncClient? = null
                if (local.isNotEmpty()) {
                    result = onIdle(cancelled).invoke { local.forEach { (path, choice) -> editor.resolve(path, choice) } }
                    status = if (result) "冲突已处理" else "冲突处理未完成，稍后重试"
                }
                if (result && synced.isNotEmpty()) {
                    val configuration = NativeSyncConfiguration.load(context, workspace)
                    passGeneration = request
                    sync = clientFor(workspace, configuration)
                    result = sync.resolveConflicts(synced.associate { it.key to it.value }, onIdle(cancelled), cancelled)
                    status = sync.status
                }
                publish(status, true, request)
                conflictKey = UNKNOWN
                publishConflicts(workspace, sync ?: client)
            } catch (error: Exception) {
                status = error.message ?: status
            }
            handler.post { if (!closed && root == workspace) done(result, status) }
            if (result) request()
        }
    }

    private fun clientFor(workspace: File, configuration: NativeSyncConfiguration): NativeSyncClient =
        client?.takeIf { activeConfiguration == configuration } ?: NativeSyncClient(
            workspace, configuration.endpoint, configuration.token,
            statusChanged = ::logStatus,
            transport = NativeSyncAddressTransport(configuration, ::logStatus),
            transferChanged = { value ->
                val request = passGeneration
                handler.post {
                    if (!closed && foreground && root == workspace && generation.get() == request) feedback.transfer(value)
                }
            },
        ).also { client = it; activeConfiguration = configuration }

    private fun onIdle(cancelled: () -> Boolean): (() -> Unit) -> Boolean = { action ->
        if (cancelled()) false else {
            val task = FutureTask { if (cancelled()) false else applyIncoming(action) }
            check(handler.post(task)) { "无法调度同步接收" }
            task.get()
        }
    }

    /** Worker thread only. */
    private fun publishConflicts(workspace: File, sync: NativeSyncClient?) {
        val marker = File(workspace, ".mojian-sync/conflict.json")
        val synced = if (marker.isFile) runCatching { marker.readText(Charsets.UTF_8) }.getOrDefault(UNKNOWN) else null
        val editor = EditorConflictStore(workspace)
        val key = "${synced ?: ""}\u0001${sync != null}\u0001${editor.signature()}"
        if (key == conflictKey && synced != UNKNOWN) return
        var complete = true
        val items = (if (synced == null || sync == null) emptyList() else runCatching { sync.conflictReview() }.getOrElse { error ->
            complete = false
            android.util.Log.e("MojianSync", "Conflict review unavailable", error); emptyList()
        }) + runCatching { editor.items() }.getOrElse { error ->
            complete = false
            android.util.Log.e("MojianSync", "Editor conflict review unavailable", error); emptyList()
        }
        val index = ConflictIndex(items)
        conflictKey = if (complete) key else UNKNOWN
        handler.post { if (!closed && root == workspace) conflictsChanged(index) }
    }

    @Volatile private var lastLoggedStatus: String? = null

    // Route probing and no-op checks are useful diagnostics but should not flash on the canvas.
    private fun logStatus(value: String) {
        if (value != lastLoggedStatus) {
            lastLoggedStatus = value
            android.util.Log.i("MojianSync", "status: $value")
        }
    }

    private fun publish(value: String, visible: Boolean, request: Long) {
        logStatus(value)
        handler.post { if (!closed && foreground && generation.get() == request) feedback.result(value, visible) }
    }

    private companion object { const val UNKNOWN = "\u0000unknown" }

    override fun close() {
        closed = true
        pause()
        worker.shutdown()
    }
}
