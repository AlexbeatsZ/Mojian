package com.meta.inklab

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.LruCache
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** One offline renderer per process. Editable source never passes back through HTML. */
object MarkdownTextRenderer {
    data class Preview(val bitmap: Bitmap, val width: Int, val height: Int)
    private val main = Handler(Looper.getMainLooper())
    private val cache = object : LruCache<String, Preview>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Preview) = value.bitmap.allocationByteCount
    }
    private data class Job(val key: String, val request: JSONObject, val callbacks: MutableList<(Preview?) -> Unit>)
    private val jobs = linkedMapOf<String, Job>()
    private var web: WebView? = null
    private var ready = false
    private var active: Job? = null
    private var sequence = 0L
    private val timeout = Runnable { ready = false; web?.destroy(); web = null; finish(null); if (jobs.isNotEmpty()) ensureWeb() }
    private var appContext: Context? = null

    fun supports(source: CharSequence) = source.contains('*') || source.contains('_') || source.contains('`') ||
        source.contains('|') || source.contains("~~") || source.contains('$') || source.contains("\\(") || source.contains("\\[") ||
        Regex("""(?m)(^#{1,6} |^[-*>] |^\d+\. |^```|\*\*|__|\[[^\]]+\]\(|^\|)""").containsMatchIn(source)
    private fun key(source: String, width: Int, fontSize: Float, dark: Boolean) = "$width/$fontSize/$dark/$source"
    fun cached(source: CharSequence, width: Int, fontSize: Float, dark: Boolean): Preview? =
        cache.get(key(source.toString(), width, fontSize, dark))

    fun render(context: Context, source: CharSequence, width: Int, fontSize: Float, dark: Boolean, callback: (Preview?) -> Unit) {
        val text = source.toString()
        if (!supports(text)) { callback(null); return }
        main.post {
            appContext = context.applicationContext
            val key = key(text, width, fontSize, dark)
            cache.get(key)?.let { callback(it); return@post }
            jobs[key]?.let { it.callbacks += callback; return@post }
            if (active?.key == key) { active!!.callbacks += callback; return@post }
            jobs[key] = Job(key, JSONObject().put("id", (++sequence).toString()).put("source", text)
                .put("width", width.coerceAtLeast(80)).put("fontSize", fontSize.toDouble()).put("dark", dark), mutableListOf(callback))
            ensureWeb()
            next()
        }
    }

    /** Export owns a background Looper; WebView itself always remains on main. */
    fun renderBlocking(context: Context, source: CharSequence, width: Int, fontSize: Float, dark: Boolean): Preview? {
        check(Looper.myLooper() != Looper.getMainLooper())
        if (!supports(source)) return null
        cached(source, width, fontSize, dark)?.let { return it }
        val completed = CountDownLatch(1)
        var preview: Preview? = null
        render(context, source, width, fontSize, dark) { preview = it; completed.countDown() }
        check(completed.await(35, TimeUnit.SECONDS)) { "文本渲染超时，请重试输出" }
        return checkNotNull(preview) { "文本渲染失败，请检查公式或图表" }
    }

    @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
    private fun ensureWeb() {
        if (web != null) return
        web = WebView(checkNotNull(appContext)).apply {
            setBackgroundColor(android.graphics.Color.TRANSPARENT)
            settings.javaScriptEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.blockNetworkLoads = true
            addJavascriptInterface(object {
                @JavascriptInterface fun complete(value: String) {
                    main.post {
                        val result = runCatching { JSONObject(value) }.getOrNull() ?: return@post
                        if (result.optString("id") != active?.request?.optString("id")) return@post
                        val preview = runCatching {
                            val bytes = Base64.decode(result.getString("png"), Base64.DEFAULT)
                            val bitmap = checkNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
                            Preview(bitmap, result.getInt("width"), result.getInt("height"))
                        }.getOrNull()
                        finish(preview)
                    }
                }
            }, "MojianRender")
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: android.webkit.WebResourceRequest) = true
                override fun onPageFinished(view: WebView, url: String) {
                    ready = true
                    main.removeCallbacks(timeout)
                    next()
                }
                override fun onRenderProcessGone(view: WebView, detail: android.webkit.RenderProcessGoneDetail): Boolean {
                    main.post {
                        if (web === view) {
                            runCatching { view.destroy() }
                            web = null
                            ready = false
                        }
                        finish(null)
                    }
                    return true
                }
            }
            loadDataWithBaseURL("https://mojian.invalid/", checkNotNull(appContext).assets.open("renderer.html")
                .bufferedReader().use { it.readText() }, "text/html", "UTF-8", null)
        }
        main.postDelayed(timeout, 30000)
    }

    private fun next() {
        if (!ready || active != null || jobs.isEmpty()) return
        val job = jobs.remove(jobs.keys.first())!!
        active = job
        val width = job.request.getInt("width")
        web!!.layout(0, 0, width, 8192)
        main.postDelayed(timeout, 30000)
        web!!.evaluateJavascript("window.renderMojian(${job.request})", null)
    }
    private fun finish(preview: Preview?) {
        val job = active
        active = null
        main.removeCallbacks(timeout)
        if (job != null) {
            if (preview != null) cache.put(job.key, preview)
            job.callbacks.forEach { it(preview) }
        }
        next()
    }
    private fun reset() { ready = false; web?.destroy(); web = null; if (jobs.isNotEmpty()) ensureWeb() }
}
