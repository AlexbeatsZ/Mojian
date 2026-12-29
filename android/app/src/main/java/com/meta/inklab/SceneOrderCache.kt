package com.meta.inklab

internal class SceneOrderCache<T : Any> {
    private var source: Any? = null
    private var contentRevision = Long.MIN_VALUE
    private var strokeRevision = Long.MIN_VALUE
    private var value: T? = null

    fun get(source: Any, contentRevision: Long, strokeRevision: Long, prepare: () -> T): T {
        if (this.source !== source || this.contentRevision != contentRevision || this.strokeRevision != strokeRevision) {
            val prepared = prepare()
            this.source = source
            this.contentRevision = contentRevision
            this.strokeRevision = strokeRevision
            value = prepared
        }
        return checkNotNull(value)
    }
}
