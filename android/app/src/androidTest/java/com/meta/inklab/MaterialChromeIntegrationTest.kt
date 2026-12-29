package com.meta.inklab

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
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
        val previousToolbar = preferences.getString("full-page-toolbar", null)
        val toolbarIds = FullPageToolbarConfig.DEFAULT_IDS + listOf("home:bold", "draw:reading")
        preferences.edit().putString("sharedWorkspaceRoot", root.absolutePath)
            .putString("full-page-toolbar", toolbarIds.joinToString("\u001F")).commit()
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
        fun assertTouchTargets(row: ViewGroup) {
            val minimum = kotlin.math.ceil(48 * row.resources.displayMetrics.density).toInt()
            val targets = (0 until row.childCount).map(row::getChildAt)
                .filter { it.visibility == View.VISIBLE && it.isClickable }
            assertTrue("Expected toolbar controls", targets.isNotEmpty())
            val bounds = targets.map { target ->
                Rect().also {
                    target.getHitRect(it)
                    assertTrue("${target.contentDescription}: $it", it.width() >= minimum && it.height() >= minimum)
                    assertTrue("${target.contentDescription}: outside its toolbar", it.top >= 0 && it.bottom <= row.height)
                }
            }
            for (index in bounds.indices) {
                for (other in index + 1 until bounds.size) {
                    assertFalse("Toolbar targets overlap", Rect.intersects(bounds[index], bounds[other]))
                }
            }
        }
        fun assertCenteredToolbarIcon(control: View, tint: Int) {
            val button = control as ViewGroup
            val icon = button.getChildAt(0) as android.widget.ImageView
            assertTrue("${button.contentDescription}: horizontally centered",
                kotlin.math.abs(icon.left + icon.right - button.width) <= 2)
            assertTrue("${button.contentDescription}: vertically centered",
                kotlin.math.abs(icon.top + icon.bottom - button.height) <= 2)
            assertEquals(tint, icon.imageTintList?.defaultColor)
        }
        fun visibleBounds(view: View): Rect = Rect().also {
            assertTrue("${view.contentDescription}: expected visible bounds", view.getGlobalVisibleRect(it))
        }
        fun tapInsetEdge(activity: MainActivity, target: View, offsetX: Int = 1, offsetY: Int = 1) {
            val location = IntArray(2)
            target.getLocationInWindow(location)
            val now = SystemClock.uptimeMillis()
            val pointer = MotionEvent.PointerProperties().apply {
                id = 0
                toolType = MotionEvent.TOOL_TYPE_FINGER
            }
            val coordinates = MotionEvent.PointerCoords().apply {
                x = location[0].toFloat() + offsetX
                y = location[1].toFloat() + offsetY
                pressure = 1f
                size = 1f
            }
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val event = MotionEvent.obtain(now, now, action, 1, arrayOf(pointer), arrayOf(coordinates),
                    0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
                try {
                    assertTrue(activity.window.decorView.dispatchTouchEvent(event))
                } finally {
                    event.recycle()
                }
            }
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
                // Start closed on both tablet and phone, then open through the regular rail.
                scenario.onActivity { activity ->
                    if ((field(activity, "navigationPane") as View).isShown)
                        assertTrue((field(activity, "sectionPaneToggle") as View).performClick())
                }
                instrumentation.waitForIdleSync()
                var canvasWidth = 0
                scenario.onActivity { activity ->
                    assertFalse((field(activity, "navigationPane") as View).isShown)
                    canvasWidth = (field(activity, "workspaceChrome") as ViewGroup).getChildAt(0).width
                    tapInsetEdge(activity, field(activity, "sectionPaneToggle") as View)
                }
                instrumentation.waitForIdleSync()
                scenario.onActivity { activity ->
                    val rail = visibleBounds(field(activity, "navigationRail") as View)
                    val panel = visibleBounds(field(activity, "navigationPane") as View)
                    assertEquals(rail.right, panel.left)
                    assertEquals(rail.top, panel.top)
                    assertEquals(canvasWidth, (field(activity, "workspaceChrome") as ViewGroup).getChildAt(0).width)
                }
                for (tab in listOf("开始", "插入", "视图", "绘图")) {
                    scenario.onActivity { activity ->
                        val tabs = field(activity, "ribbonTabs") as LinearLayout
                        val button = (0 until tabs.childCount).map(tabs::getChildAt)
                            .filterIsInstance<android.widget.TextView>().single { it.text.toString() == tab }
                        assertTrue(button.performClick())
                    }
                    instrumentation.waitForIdleSync()
                    scenario.onActivity { activity ->
                        val ribbon = (field(activity, "drawingRibbon") as ViewGroup).getChildAt(0)
                        val scroller = if (ribbon is HorizontalScrollView) ribbon
                            else (ribbon as ViewGroup).getChildAt(0) as HorizontalScrollView
                        val row = scroller.getChildAt(0) as LinearLayout
                        assertTouchTargets(row)
                        scroller.scrollTo(row.width, 0)
                        val last = row.getChildAt(row.childCount - 1)
                        assertEquals("Last $tab command is reachable", last.width, visibleBounds(last).width())
                        scroller.scrollTo(0, 0)
                    }
                }
                scenario.onActivity { activity ->
                    val boundKey = field(activity, "boundPageKey")
                    assertEquals("page-direct", boundKey.javaClass.getDeclaredField("pageId").apply { isAccessible = true }.get(boundKey))
                    val density = activity.resources.displayMetrics.density
                    assertEquals(48f, (field(activity, "ribbonTabs") as View).height / density, .8f)
                    assertEquals(50f, (field(activity, "drawingRibbon") as View).height / density, .6f)
                    val tree = field(activity, "sectionList") as LinearLayout
                    val labels = (0 until tree.childCount).map { tree.getChildAt(it).contentDescription?.toString() }
                    assertTrue(labels.containsAll(listOf("Chemistry", "直接页面", "物理化学", "相平衡与化学势")))
                    assertEquals(1, labels.count { it == "Chemistry" })
                    assertTrue((field(activity, "addPageButton") as View).isEnabled)
                    val workspace = field(activity, "workspaceChrome") as MaterialWorkspaceLayout
                    assertEquals("Only tree and canvas belong in the editor", 2, workspace.childCount)
                    val rail = field(activity, "navigationRail") as ViewGroup
                    assertEquals(48f, rail.width / density, .8f)
                    assertTouchTargets(rail)
                    assertTouchTargets(field(activity, "ribbonTabs") as LinearLayout)
                    assertEquals(2, rail.childCount)
                    assertSame(rail, (field(activity, "sectionPaneToggle") as View).parent)
                    assertSame(rail, (field(activity, "settingsDestinationButton") as View).parent)
                    assertEquals(visibleBounds(field(activity, "drawingRibbon") as View).bottom, visibleBounds(rail).top)
                    assertEquals(visibleBounds(rail).right, visibleBounds(workspace).left)
                    assertEquals(workspace.height, rail.height)
                    assertFalse((field(activity, "floatingFileButton") as View).isShown)
                    assertFalse((field(activity, "sectionScroll") as View).isVerticalScrollBarEnabled)
                    val strip = field(activity, "floatingZoomBar") as View
                    assertEquals(View.GONE, strip.visibility)
                    val viewport = field(activity, "viewport") as ViewportState
                    val initial = viewport.snapshot()
                    val fingers = Array(2) { index -> MotionEvent.PointerProperties().apply {
                        id = index
                        toolType = MotionEvent.TOOL_TYPE_FINGER
                    } }
                    val downTime = SystemClock.uptimeMillis()
                    fun gesture(action: Int, left: Float, right: Float) {
                        val coords = Array(2) { index -> MotionEvent.PointerCoords().apply {
                            x = if (index == 0) left else right
                            y = 500f
                        } }
                        val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, 2, fingers, coords,
                            0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
                        try {
                            call(activity, "handleFingerGesture", arrayOf(MotionEvent::class.java), event)
                        } finally { event.recycle() }
                    }
                    gesture(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 100f, 300f)
                    repeat(60) { gesture(MotionEvent.ACTION_MOVE, 200f + it, 400f + it) }
                    assertEquals(initial.translationX + 59f, viewport.translationX, .01f)
                    assertEquals(View.GONE, strip.visibility)
                    gesture(MotionEvent.ACTION_MOVE, 170f, 550f)
                    assertEquals(View.VISIBLE, strip.visibility)
                    repeat(60) {
                        gesture(MotionEvent.ACTION_MOVE, 170f - it, 550f + it)
                        assertEquals(1f, strip.alpha, 0f)
                    }
                    gesture(MotionEvent.ACTION_CANCEL, 111f, 609f)
                    assertEquals(false, field(activity, "transformGestureActive"))
                    viewport.restore(initial)
                    call(activity, "applyViewportToLayers")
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
                    assertEquals(View.VISIBLE, strip.visibility)
                    assertEquals(1f, strip.alpha, 0f)
                    assertEquals(!beforeLock, field(activity, "zoomLocked"))
                    assertEquals(if (beforeLock) "锁定缩放" else "解锁缩放", lock.contentDescription)
                    assertFalse(beforeGlyph.contentEquals(lockPixels()))
                    assertTrue(lock.performClick())
                    assertEquals(beforeLock, field(activity, "zoomLocked"))
                    val tabs = field(activity, "ribbonTabs") as LinearLayout
                    assertEquals(listOf("开始", "插入", "绘图", "视图"),
                        (0 until tabs.childCount).map(tabs::getChildAt).filterIsInstance<android.widget.TextView>().map { it.text.toString() })
                    val notes = field(activity, "sectionPaneToggle") as View
                    assertEquals("文件", notes.contentDescription)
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
                    assertEquals(View.GONE, rail.visibility)
                    assertFalse(notes.isShown)
                    assertFalse(settings.isShown)
                    assertTrue((field(activity, "floatingFileButton") as View).isShown)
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
                    val file = field(activity, "floatingFileButton") as View
                    val editor = visibleBounds(field(activity, "rootLayout") as View)
                    assertEquals("文件", file.contentDescription)
                    assertEquals("退出整页视图", actions.contentDescription)
                    assertEquals(visibleBounds(file).top, actionBounds.top)
                    assertTrue(visibleBounds(file).left - editor.left < 8 * activity.resources.displayMetrics.density)
                    assertTrue(editor.right - actionBounds.right < 8 * activity.resources.displayMetrics.density)
                    assertFalse(Rect.intersects(visibleBounds(file), floatingBounds))
                    tapInsetEdge(activity, file)
                }
                instrumentation.waitForIdleSync()
                scenario.onActivity { activity ->
                    assertTrue((field(activity, "workspaceChrome") as MaterialWorkspaceLayout).drawerOpen)
                }
                Thread.sleep(M3Motion.MEDIUM_MS + 100)
                instrumentation.waitForIdleSync()
                scenario.onActivity { activity ->
                    val panel = visibleBounds(field(activity, "navigationPane") as View)
                    assertEquals(visibleBounds(field(activity, "rootLayout") as View).left, panel.left)
                    assertFalse((field(activity, "navigationRail") as View).isShown)
                    assertTrue(panel.top >= visibleBounds(field(activity, "floatingFileButton") as View).bottom)
                    assertTrue(panel.top >= visibleBounds(field(activity, "floatingToolbox") as View).bottom)
                    assertTrue(panel.top >= visibleBounds(field(activity, "fullPageToggle") as View).bottom)
                    capture(activity, "android-file-tree-light.png")
                    val addPage = field(activity, "addPageButton") as View
                    val treeToolbar = addPage.parent as ViewGroup
                    val palette = field(activity, "chromePalette") as ChromePalette
                    assertTouchTargets(treeToolbar)
                    assertEquals(listOf("新建文件夹", "新建页面", "全部折叠"),
                        (0 until treeToolbar.childCount).map { treeToolbar.getChildAt(it).contentDescription })
                    (0 until treeToolbar.childCount).forEach {
                        assertCenteredToolbarIcon(treeToolbar.getChildAt(it), palette.text)
                    }
                    val workspace = field(activity, "workspaceChrome") as MaterialWorkspaceLayout
                    val pane = field(activity, "navigationPane") as View
                    tapInsetEdge(activity, workspace, pane.right + 1, pane.top + 1)
                    assertFalse(workspace.drawerOpen)
                    call(activity, "enterSplitView")
                    call(activity, "toggleReadingView")
                    call(activity, "revealFloatingZoom")
                }
                instrumentation.waitForIdleSync()
                scenario.onActivity { activity ->
                    val toolbar = field(activity, "floatingToolbox") as HorizontalScrollView
                    val tools = toolbar.getChildAt(0) as LinearLayout
                    assertTouchTargets(tools)
                    assertTrue("The configured tools should overflow in split view", toolbar.canScrollHorizontally(1))
                    toolbar.scrollTo(tools.width, 0)
                    val reading = tools.getChildAt(tools.childCount - 1)
                    assertEquals("阅读视图", reading.contentDescription)
                    assertEquals(reading.width, visibleBounds(reading).width())
                    val actions = (field(activity, "fullPageToggle") as View).parent as ViewGroup
                    assertTouchTargets(actions)
                    assertFalse(Rect.intersects(visibleBounds(toolbar), visibleBounds(actions)))
                    val zoom = field(activity, "floatingZoomBar") as HorizontalScrollView
                    val zoomRow = zoom.getChildAt(0) as LinearLayout
                    assertTouchTargets(zoomRow)
                    val palette = field(activity, "chromePalette") as ChromePalette
                    assertCenteredToolbarIcon(zoomRow.getChildAt(0), palette.text)
                    assertCenteredToolbarIcon(zoomRow.getChildAt(2), palette.text)
                    zoom.scrollTo(zoomRow.width, 0)
                    val lock = field(activity, "floatingZoomLock") as View
                    assertEquals(lock.width, visibleBounds(lock).width())
                    assertTrue(field(activity, "readingViewEnabled") as Boolean)
                    tapInsetEdge(activity, reading)
                }
                instrumentation.waitForIdleSync()
                scenario.onActivity { activity ->
                    assertFalse(field(activity, "readingViewEnabled") as Boolean)
                    call(activity, "exitSplitView")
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
                    tapInsetEdge(activity, field(activity, "fullPageToggle") as View)
                }
                instrumentation.waitForIdleSync()
                scenario.onActivity { activity ->
                    assertTrue((field(activity, "navigationRail") as View).isShown)
                    assertFalse((field(activity, "floatingFileButton") as View).isShown)
                    assertFalse((field(activity, "floatingToolbox") as View).isShown)
                }
                instrumentation.waitForIdleSync()
                scenario.onActivity { activity ->
                    val library = field(activity, "notebookLibrary") as NotebookLibrary
                    library.selectManagementFolder(library.activeNotebookId)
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
                    val minimum = Math.round(48 * create.resources.displayMetrics.density)
                    val actions = create.parent as ViewGroup
                    val dialog = actions.parent as ViewGroup
                    val options = (0 until dialog.childCount).map(dialog::getChildAt).filterIsInstance<android.widget.ScrollView>().single()
                    assertTrue("Expected room to scroll the page options, height = ${options.height} px", options.height > 0)
                    val optionRows = options.getChildAt(0) as LinearLayout
                    options.scrollTo(0, optionRows.height)
                    val lastOption = optionRows.getChildAt(optionRows.childCount - 1)
                    assertEquals("The final option row is reachable", lastOption.height, visibleBounds(lastOption).height())
                    for (index in 0 until actions.childCount) {
                        val button = actions.getChildAt(index) as android.widget.TextView
                        val bounds = visibleBounds(button)
                        assertTrue(
                            "${button.text} is ${button.width} × ${button.height} px, visible = $bounds, minimum = $minimum px",
                            button.width >= minimum && button.height >= minimum &&
                                bounds.width() == button.width && bounds.height() == button.height,
                        )
                    }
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
            preferences.edit().remove("sharedWorkspaceRoot").putString("full-page-toolbar", previousToolbar).commit()
            root.deleteRecursively()
        }
    }
}
