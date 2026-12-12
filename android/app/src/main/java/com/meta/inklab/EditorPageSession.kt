package com.meta.inklab

import android.graphics.Color
import androidx.ink.strokes.Stroke
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors

internal data class PageSessionKey(val pageId: String)

internal data class LoadedCanvasPage(val document: PageInsertDocument?, val strokes: List<Stroke>)

/** Serializes durable page reads and remembers local viewports across content rebinding. */
internal class EditorPageSession(private val deliver: (() -> Unit) -> Unit) {
    private val worker = Executors.newSingleThreadExecutor()
    private val loader = LatestPageLoader<PageSessionKey?, LoadedCanvasPage>(worker, deliver)
    private val viewports = PageViewportMemory<PageSessionKey>()
    private var fallbackKey: PageSessionKey? = null

    val isLoading: Boolean get() = loader.isLoading
    val loadingKey: PageSessionKey? get() = loader.loadingKey

    fun load(
        key: PageSessionKey?,
        notebookId: String,
        repository: PageContentRepository,
        dark: Boolean,
        writes: PageWriteQueue,
        releaseLiveContent: () -> Unit,
        completed: (Result<LoadedCanvasPage>) -> Unit,
    ) {
        loader.load(key, prepare = prepare@ { isCurrent ->
            writes.flush()
            check(isCurrent()) { "Page request superseded" }
            if (key == null) return@prepare LoadedCanvasPage(null, emptyList())

            // Wait on the worker until UI has released the previous page, before allocating new JSON.
            val released = CompletableFuture<Unit>()
            deliver {
                runCatching { if (isCurrent()) releaseLiveContent() }
                    .onSuccess { released.complete(Unit) }
                    .onFailure { released.completeExceptionally(it) }
            }
            released.get()
            check(isCurrent()) { "Page request superseded" }
            val document = repository.load(notebookId, key.pageId)
            val strokes = (0 until document.strokes.length()).map { index ->
                check(isCurrent()) { "Page request superseded" }
                val source = document.strokes.getJSONObject(index)
                SharedStrokeCodec.decode(source, { color ->
                    if (color == InkPalette.BLACK && dark) Color.rgb(239, 239, 239) else color.argb
                }, SharedSceneOrder.visible(document.sharedSource, source))
            }
            strokes.forEach { stroke ->
                check(isCurrent()) { "Page request superseded" }
                SharedStrokeCodec.path(stroke)
            }
            LoadedCanvasPage(document, strokes)
        }, completed = completed)
    }

    fun rememberViewport(key: PageSessionKey, viewport: ViewportSnapshot) = viewports.remember(key, viewport)

    fun viewport(key: PageSessionKey): ViewportSnapshot? = viewports.recall(key)

    fun retainPages(pageIds: Set<String>) {
        viewports.retainKeys { it.pageId in pageIds }
    }

    fun rememberFallback(key: PageSessionKey) {
        fallbackKey = key
    }

    fun takeFallback(): PageSessionKey? = fallbackKey.also { fallbackKey = null }

    fun clearFallback() {
        fallbackKey = null
    }

    fun cancelLoad() = loader.cancel()

    fun close() {
        cancelLoad()
        worker.shutdown()
    }
}
