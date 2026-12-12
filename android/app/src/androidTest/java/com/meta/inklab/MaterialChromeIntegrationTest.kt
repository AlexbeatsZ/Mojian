package com.meta.inklab

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import android.widget.LinearLayout
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID

/** Run only on the disposable emulator clone, never over the user's sole installed product. */
class MaterialChromeIntegrationTest {
    @Test fun compactSingleTreeFullPageAndLiveColorsRenderWithOfficialLoading() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        check(android.os.Build.FINGERPRINT.contains("generic") || android.os.Build.MODEL.contains("sdk")) { "Use a disposable emulator" }
        val root = File(context.filesDir, "material-fixture-${UUID.randomUUID()}")
        val folder = File(root, "Chemistry/物理化学").apply { mkdirs() }
        File(root, ".mojian").mkdirs()
        File(root, "Chemistry/.mojian-folder.json").writeText("""{"version":3,"id":"book-material","sortKey":"a0"}""")
        File(folder, ".mojian-folder.json").writeText("""{"version":3,"id":"folder-material","sortKey":"a0"}""")
        val page = JSONObject().put("createdAt", "2026-12-03T00:00:00Z").put("updatedAt", "2026-12-03T00:00:00Z")
            .put("appearance", SharedWorkspaceCodec.encodeAppearance(PageViewSettings(), null))
        File(folder, "相平衡与化学势.mojian").writeText(PageFileFormat.compose("page-material", "a0", page,
            JSONObject().put("revision", 1).put("strokes", JSONArray()).put("objects", JSONArray())).toString())
        File(root, "Chemistry/直接页面.mojian").writeText(PageFileFormat.compose("page-direct", "a0", page,
            JSONObject().put("revision", 1).put("strokes", JSONArray()).put("objects", JSONArray())).toString())
        val preferences = context.getSharedPreferences("workspace-options", 0)
        preferences.edit().putString("sharedWorkspaceRoot", root.absolutePath).commit()
        ChromeAppearance().save(context)
        val output = File(context.getExternalFilesDir(null), "material-verification").apply { mkdirs() }
        fun field(activity: MainActivity, name: String): Any = MainActivity::class.java.getDeclaredField(name).apply { isAccessible = true }.get(activity)!!
        fun call(activity: MainActivity, name: String, types: Array<Class<*>> = emptyArray(), vararg args: Any) {
            MainActivity::class.java.getDeclaredMethod(name, *types).apply { isAccessible = true }.invoke(activity, *args)
        }
        fun capture(activity: MainActivity, name: String) {
            val view = activity.window.decorView
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bitmap))
            File(output, name).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
        }
        try {
            ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java)).use { scenario ->
                instrumentation.waitForIdleSync()
                scenario.onActivity { activity ->
                    val tree = field(activity, "sectionList") as LinearLayout
                    val pageRow = (0 until tree.childCount).map(tree::getChildAt)
                        .single { it.contentDescription == "直接页面" }
                    assertTrue(pageRow.performClick())
                }
                var pageReady = false
                repeat(30) {
                    scenario.onActivity { activity ->
                        val feedback = field(activity, "pageLoadingFeedback") as PageLoadingFeedback
                        pageReady = !feedback.active
                    }
                    if (!pageReady) Thread.sleep(100)
                }
                check(pageReady) { "Fixture page did not finish loading" }
                scenario.onActivity { activity ->
                    val boundKey = field(activity, "boundPageKey")
                    assertEquals("page-direct", boundKey.javaClass.getDeclaredField("pageId").apply { isAccessible = true }.get(boundKey))
                    val density = activity.resources.displayMetrics.density
                    assertEquals(34f, (field(activity, "ribbonTabs") as View).height / density, .6f)
                    assertEquals(50f, (field(activity, "drawingRibbon") as View).height / density, .6f)
                    val tree = field(activity, "sectionList") as LinearLayout
                    val labels = (0 until tree.childCount).map { tree.getChildAt(it).contentDescription?.toString() }
                    assertTrue(labels.containsAll(listOf("Chemistry", "直接页面", "物理化学", "相平衡与化学势")))
                    assertEquals(1, labels.count { it == "Chemistry" })
                    assertTrue((field(activity, "addPageButton") as View).isEnabled)
                    val workspace = field(activity, "workspaceChrome") as MaterialWorkspaceLayout
                    assertEquals("Only tree and canvas belong in the editor", 2, workspace.childCount)
                    val rail = field(activity, "navigationRail") as View
                    assertEquals(32f, rail.width / density, .6f)
                    assertEquals(rail, (field(activity, "sectionPaneToggle") as View).parent)
                    assertFalse((field(activity, "sectionScroll") as View).isVerticalScrollBarEnabled)
                    val lock = field(activity, "floatingZoomLock") as android.view.ViewGroup
                    assertTrue(lock.getChildAt(0) is android.widget.ImageView)
                    fun lockPixels(): IntArray {
                        val drawable = (lock.getChildAt(0) as android.widget.ImageView).drawable.constantState!!.newDrawable().mutate()
                        val bitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
                        drawable.setBounds(0, 0, 32, 32)
                        drawable.draw(Canvas(bitmap))
                        return IntArray(32 * 32).also { bitmap.getPixels(it, 0, 32, 0, 0, 32, 32); bitmap.recycle() }
                    }
                    val beforeLock = field(activity, "zoomLocked") as Boolean
                    val beforeGlyph = lockPixels()
                    assertTrue(lock.performClick())
                    assertEquals(!beforeLock, field(activity, "zoomLocked"))
                    assertEquals(if (beforeLock) "锁定缩放" else "解锁缩放", lock.contentDescription)
                    assertFalse(beforeGlyph.contentEquals(lockPixels()))
                    assertTrue(lock.performClick())
                    assertEquals(beforeLock, field(activity, "zoomLocked"))
                    val tabs = field(activity, "ribbonTabs") as LinearLayout
                    assertEquals(listOf("开始", "插入", "绘图", "视图"),
                        (0 until tabs.childCount).map(tabs::getChildAt).filterIsInstance<android.widget.TextView>().map { it.text.toString() })
                    val notes = field(activity, "sectionPaneToggle") as View
                    assertEquals("笔记", notes.contentDescription)
                    val settings = field(activity, "settingsDestinationButton") as View
                    assertTrue(settings.performClick())
                    assertEquals(View.GONE, (field(activity, "rootLayout") as View).visibility)
                    assertEquals(View.VISIBLE, rail.visibility)
                    assertTrue(notes.performClick())
                    assertEquals(View.VISIBLE, (field(activity, "rootLayout") as View).visibility)
                    assertEquals(boundKey, field(activity, "boundPageKey"))
                    assertEquals(labels, (0 until tree.childCount).map { tree.getChildAt(it).contentDescription?.toString() })
                    if (android.os.Build.VERSION.SDK_INT >= 33) {
                        assertTrue(settings.performClick())
                        (field(activity, "settingsBackCallback") as android.window.OnBackInvokedCallback).onBackInvoked()
                        assertEquals(View.VISIBLE, (field(activity, "rootLayout") as View).visibility)
                    }
                    capture(activity, "android-normal-dark.png")
                    call(activity, "setFullPageMode", arrayOf(Boolean::class.javaPrimitiveType!!), true)
                    assertEquals(View.GONE, (field(activity, "ribbonTabs") as View).visibility)
                    assertEquals(View.VISIBLE, rail.visibility)
                    assertEquals(View.GONE, (field(activity, "drawingRibbon") as View).visibility)
                    assertEquals(View.VISIBLE, (field(activity, "floatingToolbox") as View).visibility)
                    call(activity, "applyChromeAppearance", arrayOf(ChromeAppearance::class.java), ChromeAppearance("custom", Color.parseColor("#307B62"), "light"))
                }
                instrumentation.waitForIdleSync()
                scenario.onActivity { activity ->
                    val palette = field(activity, "chromePalette") as ChromePalette
                    assertEquals(palette.text, (field(activity, "floatingZoomLabel") as android.widget.TextView).currentTextColor)
                    assertEquals(Color.parseColor("#196B52"), palette.primary)
                    if (com.google.android.material.color.DynamicColors.isDynamicColorAvailable()) {
                        val light = ChromePalette.create(activity, ChromeAppearance("system", mode = "light"))
                        val dark = ChromePalette.create(activity, ChromeAppearance("system", mode = "dark"))
                        assertNotEquals("System palette must support independent light/dark modes", light.surface, dark.surface)
                        assertTrue(Color.luminance(light.surface) > Color.luminance(dark.surface))
                    }
                    val floating = field(activity, "floatingToolbox") as View
                    val actions = field(activity, "fullPageToggle") as View
                    val floatingBounds = android.graphics.Rect()
                    val actionBounds = android.graphics.Rect()
                    floating.getGlobalVisibleRect(floatingBounds)
                    actions.getGlobalVisibleRect(actionBounds)
                    check(!android.graphics.Rect.intersects(floatingBounds, actionBounds)) {
                        "Floating tools overlap canvas actions: $floatingBounds / $actionBounds"
                    }
                    capture(activity, "android-fullpage-light.png")
                    assertTrue((field(activity, "sectionPaneToggle") as View).performClick())
                    assertTrue((field(activity, "workspaceChrome") as MaterialWorkspaceLayout).drawerOpen)
                }
                instrumentation.waitForIdleSync()
                scenario.onActivity { activity ->
                    capture(activity, "android-file-tree-light.png")
                    (field(activity, "workspaceChrome") as MaterialWorkspaceLayout).dismissDrawer()
                    call(activity, "ensurePageLoadingOverlay")
                    call(activity, "renderPageLoading", arrayOf(PageLoadingFeedback.Visual::class.java), PageLoadingFeedback.Visual.PROGRESS)
                    assertTrue(field(activity, "pageLoadingProgress") is com.google.android.material.loadingindicator.LoadingIndicator)
                }
                Thread.sleep(400)
                scenario.onActivity { capture(it, "android-loading-first.png") }
                Thread.sleep(250)
                scenario.onActivity { capture(it, "android-loading-next.png") }
                assertFalse(File(output, "android-loading-first.png").readBytes().contentEquals(File(output, "android-loading-next.png").readBytes()))
                scenario.onActivity { activity ->
                    call(activity, "endPageLoading")
                    val library = field(activity, "notebookLibrary") as NotebookLibrary
                    library.selectManagementFolder(library.activeNotebookId)
                    call(activity, "setFullPageMode", arrayOf(Boolean::class.javaPrimitiveType!!), false)
                    call(activity, "renderWorkspace")
                    assertTrue((field(activity, "addPageButton") as View).performClick())
                }
                instrumentation.waitForIdleSync()
                scenario.onActivity { activity ->
                    fun descendants(view: View): Sequence<View> = sequence {
                        yield(view)
                        if (view is android.view.ViewGroup)
                            for (index in 0 until view.childCount) yieldAll(descendants(view.getChildAt(index)))
                    }
                    val create = android.view.inspector.WindowInspector.getGlobalWindowViews().asSequence()
                        .flatMap(::descendants).filterIsInstance<android.widget.TextView>()
                        .single { it.text?.toString() == "创建" }
                    val palette = field(activity, "chromePalette") as ChromePalette
                    assertTrue(create is com.google.android.material.button.MaterialButton)
                    assertEquals(palette.onPrimary, create.currentTextColor)
                    assertEquals(palette.primary, create.backgroundTintList!!.defaultColor)
                    assertTrue(androidx.core.graphics.ColorUtils.calculateContrast(create.currentTextColor, palette.primary) >= 4.5)
                    assertTrue(create.height >= 48 * activity.resources.displayMetrics.density - 1)
                    assertTrue(create.performClick())
                }
                instrumentation.waitForIdleSync()
                var created = false
                repeat(30) {
                    scenario.onActivity { activity ->
                        val book = (field(activity, "notebookLibrary") as NotebookLibrary).activeNotebook()
                        created = book.selectedPageId != "page-direct" && book.selectedPageSectionId == book.id &&
                            !(field(activity, "pageLoadingFeedback") as PageLoadingFeedback).active
                    }
                    if (!created) Thread.sleep(100)
                }
                assertTrue("Top-folder new-page dialog must create a direct page", created)
                assertEquals(2, File(root, "Chemistry").listFiles()!!.count { it.extension == "mojian" })
            }
        } finally {
            preferences.edit().remove("sharedWorkspaceRoot").commit()
            root.deleteRecursively()
        }
    }
}
