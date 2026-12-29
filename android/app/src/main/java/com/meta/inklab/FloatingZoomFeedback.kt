package com.meta.inklab

/** Hold through a pinch or mouse zoom. Bursts of discrete steps share one pending timeout. */
internal class FloatingZoomFeedback(
    private val now: () -> Long,
    private val schedule: (Long, Runnable) -> Unit,
    private val cancel: (Runnable) -> Unit,
    private val render: (Boolean) -> Unit,
) {
    private var visible = false
    private var held = false
    private var deadline = 0L
    private val timeout = object : Runnable {
        override fun run() {
            val remaining = deadline - now()
            if (remaining > 0) schedule(remaining, this) else setVisible(false)
        }
    }

    private fun setVisible(value: Boolean) {
        if (visible == value) return
        visible = value
        render(value)
    }

    fun reveal() {
        if (held) return
        deadline = now() + DISPLAY_MS
        if (!visible) schedule(DISPLAY_MS, timeout)
        setVisible(true)
    }

    fun beginZoom() {
        if (held) return
        held = true
        if (visible) cancel(timeout)
        setVisible(true)
    }

    fun endZoom() {
        if (!held) return
        held = false
        deadline = now() + DISPLAY_MS
        schedule(DISPLAY_MS, timeout)
    }

    fun reset() {
        if (visible && !held) cancel(timeout)
        held = false
        setVisible(false)
    }

    private companion object { const val DISPLAY_MS = 3500L }
}
