package com.meta.inklab

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.widget.EditText
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Disposable emulator only; never install instrumentation on the user's note app. */
class EditorExperienceIntegrationTest {
    @Test fun offlineRenderedTextRetainsEditableSource() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val done = CountDownLatch(1)
        var preview: MarkdownTextRenderer.Preview? = null
        val source = "# 文本框\n\n**加粗** 与 \$E=mc^2\$\n\n\$\$\\ce{H2O <=> H+ + OH-}\$\$\n\n```mermaid\nflowchart TD\n A[原料] --> B[产物]\n```"
        instrumentation.runOnMainSync {
            MarkdownTextRenderer.render(context, source, 420, 16f, false) { preview = it; done.countDown() }
        }
        assertTrue("Offline native WebView render timed out", done.await(35, TimeUnit.SECONDS))
        assertNotNull("Native WebView render failed", preview)
        assertTrue(preview!!.height > 150)
        val output = File(context.getExternalFilesDir(null), "editor-verification").apply { mkdirs() }
        File(output, "android-text-preview.png").outputStream().use { preview!!.bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        instrumentation.runOnMainSync {
            val layer = CanvasTextInputLayer(context, ViewportState())
            layer.replaceEditors(listOf(CanvasTextSnapshot(source, 60f, 60f, 420, 240, 1f, 0f, 1f)))
            layer.measure(View.MeasureSpec.makeMeasureSpec(1200, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
            layer.layout(0, 0, 1200, 800)
            assertTrue(layer.selectAt(70f, 70f))
            assertTrue(layer.editSelectedAt(70f, 70f, false))
            assertEquals(source, (layer.getChildAt(0) as EditText).text.toString())
            layer.endEditing()
            assertEquals(source, layer.snapshotEditors().single().text.toString())
        }
    }

    @Test fun creationRemembersTemplateInlineTitleAndCanvasZoomWork() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        check(android.os.Build.FINGERPRINT.contains("generic") || android.os.Build.MODEL.contains("sdk")) { "Use disposable emulator" }
        val root = File(context.filesDir, "editor-fixture-${UUID.randomUUID()}")
        val folder = File(root, "Chemistry").apply { mkdirs() }
        File(root, ".mojian").mkdirs()
        File(folder, FolderNames.DESCRIPTOR).writeText("""{"version":3,"id":"book-editor","sortKey":"a0"}""")
        val meta = JSONObject().put("appearance", SharedWorkspaceCodec.encodeAppearance(PageViewSettings(), null))
        File(folder, "初始页面.mojian").writeText(PageFileFormat.compose("page-editor", "a0", meta,
            JSONObject().put("strokes", JSONArray()).put("objects", JSONArray())).toString())
        val prefs = context.getSharedPreferences("workspace-options", 0)
        val initial = mapOf(
            "sharedWorkspaceRoot" to root.absolutePath,
            "workspace-navigation" to null,
            "active-notebook-id" to "book-editor",
            "focused-section-id" to "book-editor",
            "selected-page-id" to "page-editor",
        )
        val previous = initial.keys.associateWith { prefs.getString(it, null) }
        check(prefs.edit().apply { initial.forEach { (key, value) -> putString(key, value) } }.commit())
        fun field(activity: MainActivity, name: String) = MainActivity::class.java.getDeclaredField(name).apply { isAccessible = true }.get(activity)
        fun call(activity: MainActivity, name: String, types: Array<Class<*>> = emptyArray(), vararg arguments: Any) =
            MainActivity::class.java.getDeclaredMethod(name, *types).apply { isAccessible = true }.invoke(activity, *arguments)
        fun waitUntil(scenario: ActivityScenario<MainActivity>, condition: (MainActivity) -> Boolean) {
            val deadline = android.os.SystemClock.uptimeMillis() + 10000
            while (android.os.SystemClock.uptimeMillis() < deadline) {
                var ready = false
                scenario.onActivity { ready = condition(it) }
                if (ready) return
                Thread.sleep(100)
            }
            error("Editor operation timed out")
        }
        try {
            ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java)).use { scenario ->
                waitUntil(scenario) { (field(it, "boundPageKey") != null) && !(field(it, "pageLoadingFeedback") as PageLoadingFeedback).active }
                val template = PageViewSettings(paperSize = PaperSize.A4, pageColor = PageColor.BLUE, backgroundFormat = CanvasBackgroundFormat.DOTS_WIDE)
                scenario.onActivity { activity ->
                    call(activity, "createPageFromTemplate", arrayOf(String::class.java, PageViewSettings::class.java, kotlin.jvm.functions.Function0::class.java),
                        "book-editor", template, {})
                }
                waitUntil(scenario) { field(it, "pageCreationPending") == false && (field(it, "notebookLibrary") as NotebookLibrary).activeNotebook().selectedPageId != "page-editor" && (field(it, "lastPageTemplateSettings") as PageViewSettings).backgroundFormat == CanvasBackgroundFormat.DOTS_WIDE && !(field(it, "pageLoadingFeedback") as PageLoadingFeedback).active }
                scenario.onActivity { activity ->
                    val viewport = field(activity, "viewport") as ViewportState
                    val paper = field(activity, "paperContainer") as View
                    val now = android.os.SystemClock.uptimeMillis()
                    val surface = field(activity, "pageSurfaceForeground") as PageSurfaceView
                    val bounds = checkNotNull(surface.titleDocumentBounds())
                    val pointer = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER }
                    val coords = MotionEvent.PointerCoords().apply {
                        x = viewport.translationX + bounds.centerX() * viewport.scale
                        y = viewport.translationY + bounds.centerY() * viewport.scale
                    }
                    for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                        val event = MotionEvent.obtain(now, now + action, action, 1, arrayOf(pointer), arrayOf(coords),
                            0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
                        paper.dispatchTouchEvent(event)
                        event.recycle()
                    }
                    val editor = field(activity, "titleEditor") as EditText
                    assertEquals(viewport.translationX + surface.titleTextLeftDocumentX * viewport.scale, editor.x, .01f)
                    assertEquals(viewport.translationY + surface.titleTextTopDocumentY() * viewport.scale, editor.y, .01f)
                    editor.setText("模板与缩放")
                    call(activity, "finishTitleEditing")
                    call(activity, "setZoomScale", arrayOf(Float::class.javaPrimitiveType!!), 1f)
                    val zoom = (field(activity, "floatingZoomBar") as android.widget.HorizontalScrollView)
                        .getChildAt(0) as android.widget.LinearLayout
                    zoom.getChildAt(2).performClick(); zoom.getChildAt(2).performClick()
                    zoom.getChildAt(3).performClick()
                    assertEquals(true, field(activity, "zoomLocked"))
                    zoom.getChildAt(3).performClick()
                    assertEquals(false, field(activity, "zoomLocked"))
                    assertEquals(1.5f, (field(activity, "viewport") as ViewportState).scale, .00001f)
                    assertNotNull(field(activity, "floatingZoomLabel"))
                    assertTrue(File(folder, "模板与缩放.mojian").isFile)
                    assertEquals(CanvasBackgroundFormat.DOTS_WIDE, (field(activity, "appearancePreferences") as AppearancePreferences).newPage(field(activity, "lastPageTemplateSettings") as PageViewSettings).backgroundFormat)
                    val view = activity.window.decorView
                    val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
                    view.draw(Canvas(bitmap))
                    val output = File(context.getExternalFilesDir(null), "editor-verification").apply { mkdirs() }
                    File(output, "android-editor.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    bitmap.recycle()
                }
                Thread.sleep(3700)
                scenario.onActivity { activity ->
                    assertEquals(View.GONE, (field(activity, "floatingZoomBar") as View).visibility)
                    call(activity, "setZoomScale", arrayOf(Float::class.javaPrimitiveType!!), 1.5f)
                    assertEquals(View.VISIBLE, (field(activity, "floatingZoomBar") as View).visibility)
                }
            }
        } finally {
            prefs.edit().apply { previous.forEach { (key, value) -> putString(key, value) } }.commit()
            root.deleteRecursively()
        }
    }
}
