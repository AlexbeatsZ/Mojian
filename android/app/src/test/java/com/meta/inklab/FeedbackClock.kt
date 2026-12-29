package com.meta.inklab

internal class FeedbackClock {
    var now = 0L
    val tasks = mutableListOf<Pair<Long, Runnable>>()
    fun schedule(delay: Long, task: Runnable) { tasks += now + delay to task }
    fun cancel(task: Runnable) { tasks.removeAll { it.second === task } }
    fun advance(ms: Long) {
        now += ms
        val due = tasks.filter { it.first <= now }
        tasks.removeAll(due)
        due.forEach { it.second.run() }
    }
}
