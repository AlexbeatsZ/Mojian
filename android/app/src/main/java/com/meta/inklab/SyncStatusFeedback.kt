package com.meta.inklab

/** Keep the last result until a real transfer lasts long enough to warrant progress. */
internal class SyncStatusFeedback(
    private val schedule: (Long, Runnable) -> Unit,
    private val cancel: (Runnable) -> Unit,
    private val render: (String, Boolean) -> Unit,
) {
    private var pending: String? = null
    private val reveal = Runnable {
        val value = pending ?: return@Runnable
        pending = null
        render(value, true)
    }

    fun transfer(value: String) {
        if (pending == null) schedule(500L, reveal)
        pending = value
    }

    fun result(value: String, visible: Boolean) {
        cancelPending()
        render(value, visible)
    }

    fun cancelPending() {
        if (pending == null) return
        pending = null
        cancel(reveal)
    }
}
