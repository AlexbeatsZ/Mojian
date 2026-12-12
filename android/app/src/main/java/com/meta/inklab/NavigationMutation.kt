package com.meta.inklab

class NavigationMutation {
    internal val metadataSources = mutableMapOf<String, String>()
    internal val stagedCopyAssets = mutableMapOf<String, java.io.File>()
    private val cleanup = mutableListOf<() -> Unit>()

    fun afterCommit(action: () -> Unit) { cleanup += action }

    fun commit(publish: () -> Unit) {
        publish()
        cleanup.forEach { it() }
        cleanup.clear()
    }
}
