package com.meta.inklab

internal class SceneOrderCache<T : Any> {
    private var source: Any? = null
    private var contentRevision = Long.MIN_VALUE
    private var value: T? = null

    fun get(source: Any, contentRevision: Long, prepare: () -> T): T {
        if (this.source !== source || this.contentRevision != contentRevision) {
            val prepared = prepare()
            this.source = source
            this.contentRevision = contentRevision
            value = prepared
        }
        return checkNotNull(value)
    }
}
