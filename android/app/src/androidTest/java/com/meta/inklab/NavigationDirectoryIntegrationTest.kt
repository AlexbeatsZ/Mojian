package com.meta.inklab

import android.app.Activity
import android.app.Instrumentation
import android.app.UiAutomation
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inspector.WindowInspector
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.core.view.children
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Exercises the activity and real folder store on a disposable emulator. */
class NavigationDirectoryIntegrationTest {
    @Test
    fun treeDropMovesIntoAnEmptyFolderAndIntoTheTopFolder() = withLibrary { scenario, root ->
        lateinit var originalSession: Any
        var scale = 0f
        scenario.onActivity { activity ->
            val tree = field(activity, "navigationPane") as View
            if (!tree.isShown) (field(activity, "workspaceChrome") as MaterialWorkspaceLayout).toggleDrawer()
            originalSession = checkNotNull(field(activity, "boundPageKey"))
            val viewport = field(activity, "viewport") as ViewportState
            call(activity, "setZoomScale", arrayOf(Float::class.javaPrimitiveType!!), 2f)
            scale = viewport.scale
            (field(activity, "textInputLayer") as CanvasTextInputLayer).appendEditors(listOf(snapshot("Before moving")))
        }
        waitUntil(scenario) { (field(it, "navigationPane") as View).isShown }
        dragTreeRow(scenario, "Original", "Target")
        waitUntil(scenario) { File(root, "Book/Target/Original.mojian").isFile }
        assertFalse(File(root, "Book/Source/Original.mojian").exists())
        dragTreeRow(scenario, "Original", "Book")
        waitUntil(scenario) { File(root, "Book/Original.mojian").isFile }
        assertFalse(File(root, "Book/Target/Original.mojian").exists())
        scenario.onActivity { activity ->
            assertSame(originalSession, field(activity, "boundPageKey"))
            assertEquals(scale, (field(activity, "viewport") as ViewportState).scale, 0.0001f)
            val text = field(activity, "textInputLayer") as CanvasTextInputLayer
            assertEquals("Before moving", text.snapshotEditors().single().text.toString())
            assertEquals(true, call(activity, "undoPageEdit", emptyArray()))
            assertTrue(text.snapshotEditors().isEmpty())
        }
    }

    @Test
    fun folderSelectionDoesNotOpenItsFirstPageAndCreationUsesTheSelectedFolder() = withLibrary { scenario, root ->
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val automation = instrumentation.uiAutomation
        val output = File(instrumentation.targetContext.getExternalFilesDir(null), "folder-management").apply { mkdirs() }
        fun input(command: String) {
            val descriptor = automation.executeShellCommand(command)
            android.os.ParcelFileDescriptor.AutoCloseInputStream(descriptor).bufferedReader().use { it.readText() }
        }
        fun screenshot(name: String, readyText: String? = null) {
            if (readyText != null) awaitWindowText(automation, readyText)
            captureNativeScreenshot(automation, output, name)
        }
        fun clickText(label: String) {
            val bounds = android.graphics.Rect()
            awaitWindowText(automation, label).getBoundsInScreen(bounds)
            input("input tap ${bounds.centerX()} ${bounds.centerY()}")
        }
        fun checkTextRole(label: String, role: Int, chromePrimary: Boolean = false) {
            scenario.onActivity { activity ->
                val text = visibleText(label)
                assertEquals(label, activity.resources.getDimension(role), text.textSize, .75f)
                val glyphHeight = text.paint.fontMetricsInt.run { bottom - top }
                assertTrue("$label needs $glyphHeight px in a ${text.height} px control", glyphHeight <= text.height)
                if (chromePrimary) {
                    val palette = field(activity, "chromePalette") as ChromePalette
                    assertEquals(palette.onPrimary, text.currentTextColor)
                    val contrast = androidx.core.graphics.ColorUtils.calculateContrast(palette.onPrimary, palette.primary)
                    assertTrue("Create button contrast: $contrast", contrast >= 4.5)
                }
                File(output, "typography.txt").appendText(
                    "$label: ${text.textSize}px, ${text.height}px control; fontScale=${activity.resources.configuration.fontScale}\n",
                )
            }
        }
        File(output, "typography.txt").writeText("")
        lateinit var originalSession: Any
        var targetFolderCenter = 0 to 0
        var targetArrowCenter = 0 to 0
        scenario.onActivity { activity ->
            val tree = field(activity, "navigationPane") as View
            if (!tree.isShown) (field(activity, "workspaceChrome") as MaterialWorkspaceLayout).toggleDrawer()
            originalSession = checkNotNull(field(activity, "boundPageKey"))
            val density = activity.resources.displayMetrics.density
            val position = (field(activity, "viewport") as ViewportState).viewToDocument(226f * density, 110f * density)
            (field(activity, "textInputLayer") as CanvasTextInputLayer).appendEditors(listOf(
                CanvasTextSnapshot("Still editing Original", position.x, position.y, 300, 80, 1f, 0f, 1f),
            ))
        }
        waitUntil(scenario) { (field(it, "navigationPane") as View).isShown }
        scenario.onActivity { activity ->
            val tree = field(activity, "sectionList") as LinearLayout
            val folder = tree.children.single { it.contentDescription == "Other" }
            val arrow = (folder as LinearLayout).getChildAt(0)
            val density = activity.resources.displayMetrics.density
            val bounds = android.graphics.Rect()
            assertTrue(folder.getGlobalVisibleRect(bounds))
            targetFolderCenter = bounds.centerX() to bounds.centerY()
            val arrowBounds = android.graphics.Rect()
            assertTrue(arrow.getGlobalVisibleRect(arrowBounds))
            targetArrowCenter = arrowBounds.centerX() to arrowBounds.centerY()
            File(output, "geometry.txt").writeText("density=$density folder=$bounds arrow=$arrowBounds " +
                "tree=${(field(activity, "navigationPane") as View).width}×${(field(activity, "navigationPane") as View).height} px\n")
        }
        input("input tap ${targetFolderCenter.first} ${targetFolderCenter.second}")
        waitUntil(scenario) { library(it).selectedFolderId == OTHER }
        checkTextRole("Other", R.dimen.ui_text_compact)
        scenario.onActivity { activity ->
            assertEquals(PAGE, library(activity).captureLocation().pageId)
            assertSame(originalSession, field(activity, "boundPageKey"))
            assertEquals("Still editing Original",
                (field(activity, "textInputLayer") as CanvasTextInputLayer).snapshotEditors().single().text.toString())
            val tree = field(activity, "sectionList") as LinearLayout
            val empty = tree.children.single { it.contentDescription == "Target" } as LinearLayout
            assertFalse(empty.getChildAt(0).isClickable)
        }
        val (arrowX, arrowY) = targetArrowCenter
        input("input tap $arrowX $arrowY")
        waitUntil(scenario) { library(it).findFolder(OTHER)?.expanded == false }
        scenario.onActivity { activity ->
            assertEquals(OTHER, library(activity).selectedFolderId)
            assertSame(originalSession, field(activity, "boundPageKey"))
        }
        input("input tap $arrowX $arrowY")
        waitUntil(scenario) { library(it).findFolder(OTHER)?.expanded == true }
        screenshot("selected-folder-active-original-page")

        val (x, y) = targetFolderCenter
        input("input swipe $x $y $x $y 800")
        val menuBounds = android.graphics.Rect()
        awaitWindowText(automation, "删除").getBoundsInScreen(menuBounds)
        checkTextRole("删除", R.dimen.ui_text_body)
        scenario.onActivity {
            for (label in listOf("与其他文件夹合并…", "复制指向文件夹的链接")) {
                val menuText = visibleText(label)
                val layout = checkNotNull(menuText.layout)
                val lastLine = layout.lineCount - 1
                assertEquals(label, label.length, layout.getLineEnd(lastLine))
                assertTrue(label, layout.getLineBottom(lastLine) <= menuText.height)
            }
        }
        File(output, "geometry.txt").appendText("visible menu label=$menuBounds\n")
        screenshot("top-folder-menu")
        clickText("新建子文件夹")
        screenshot("create-folder-dialog", "新建子文件夹")
        checkTextRole("新建子文件夹", R.dimen.ui_text_dialog_title)
        checkTextRole("创建", R.dimen.ui_text_body)
        clickText("取消")
        waitUntil(scenario) { it.hasWindowFocus() && (field(it, "navigationPane") as View).isShown }
        automation.waitForIdle(100, 4000)
        input("input swipe $x $y $x $y 800")
        clickText("删除")
        screenshot("delete-folder-confirmation", "删除文件夹？")
        scenario.onActivity { activity ->
            val palette = field(activity, "chromePalette") as ChromePalette
            val delete = visibleText("删除") as com.google.android.material.button.MaterialButton
            assertEquals(palette.error, delete.backgroundTintList?.defaultColor)
            assertEquals(palette.onError, delete.currentTextColor)
        }
        clickText("取消")
        assertTrue(File(root, "Other/First.mojian").isFile)

        waitUntil(scenario) { it.hasWindowFocus() && (field(it, "navigationPane") as View).isShown }
        scenario.onActivity { activity ->
            assertTrue((field(activity, "addPageButton") as View).performClick())
        }
        screenshot("new-page-dialog", "新建页面")
        checkTextRole("新建页面", R.dimen.ui_text_dialog_title)
        checkTextRole("页", R.dimen.ui_text_body)
        checkTextRole("PDF", R.dimen.ui_text_body)
        checkTextRole("创建", R.dimen.ui_text_body, chromePrimary = true)
        clickText("创建")
        waitUntil(scenario) { File(root, "Other/无标题页.mojian").isFile && !(field(it, "pageLoadingFeedback") as PageLoadingFeedback).active }
        assertTrue(File(root, "Book/Source/Original.mojian").readText().contains("Still editing Original"))
    }

    @Test
    fun startupRecoveryActionsRemainReachable() {
        check(Build.FINGERPRINT.contains("generic") || Build.MODEL.contains("sdk")) { "Use a disposable emulator" }
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val automation = instrumentation.uiAutomation
        val prefs = context.getSharedPreferences("workspace-options", 0)
        val rootKey = "sharedWorkspaceRoot"
        val noticeKey = "legacy-v2-notice"
        val previousRoot = prefs.getString(rootKey, null)
        val previousNotice = prefs.getString(noticeKey, null)
        val root = File(context.filesDir, "startup-fixture-${UUID.randomUUID()}").apply { mkdirs() }
        val output = File(context.getExternalFilesDir(null), "startup-verification").apply { mkdirs() }
        fun launch() = ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java))
        fun scrollToActions(scenario: ActivityScenario<MainActivity>) {
            scenario.onActivity { activity ->
                val content = activity.findViewById<android.view.ViewGroup>(android.R.id.content)
                val scroll = content.children.filterIsInstance<ScrollView>().single()
                if (scroll.canScrollVertically(1)) scroll.fullScroll(View.FOCUS_DOWN)
            }
            instrumentation.waitForIdleSync()
        }
        try {
            assertTrue(prefs.edit().remove(rootKey).commit())
            launch().use {
                awaitWindowText(automation, "选择笔记文件夹")
                awaitWindowText(automation, "选择文件夹")
                captureNativeScreenshot(automation, output, "choose-folder")
            }
            val missing = generateSequence(root) { File(it, "不存在的隔离测试目录") }.elementAt(18)
            assertTrue(prefs.edit().putString(rootKey, missing.path).commit())
            launch().use { scenario ->
                awaitWindowText(automation, "无法打开笔记库")
                scrollToActions(scenario)
                awaitWindowText(automation, "管理存储权限")
                scenario.onActivity {
                    listOf("重新加载", "选择其他笔记文件夹", "管理存储权限").map(::visibleText).forEach(::fullyVisibleBounds)
                }
                captureNativeScreenshot(automation, output, "load-failure-actions")
            }

            // An empty checkpoint enters initial receive. The absent dedicated marker blocks network I/O.
            File(root, ".mojian-sync").mkdirs()
            File(root, ".mojian-sync/state.json").writeText("{}")
            val notice = List(10) { "备份：合成测试笔记 ${it + 1}" }.joinToString("\n")
            assertTrue(prefs.edit().putString(rootKey, root.path).putString(noticeKey, notice).commit())
            launch().use { scenario ->
                waitUntil(scenario) { runCatching { visibleText("重试") }.isSuccess }
                scrollToActions(scenario)
                awaitWindowText(automation, "重试")
                scenario.onActivity { fullyVisibleBounds(visibleText("重试")) }
                captureNativeScreenshot(automation, output, "first-receive-actions")
            }
        } finally {
            prefs.edit().putString(rootKey, previousRoot).putString(noticeKey, previousNotice).commit()
            root.deleteRecursively()
        }
    }

    @Test
    fun changingAppearanceWhileSettingsIsOpenKeepsTheTreeScrollAndEditor() = withLibrary { scenario, _ ->
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val previous = ChromeAppearance.load(context)
        val output = File(context.getExternalFilesDir(null), "folder-management").apply { mkdirs() }
        lateinit var originalSession: Any
        lateinit var originalLocation: WorkspaceLocation
        var originalScroll = 0
        val green = 0xFF307B62.toInt()
        val lightGreen = ChromeAppearance(source = "custom", seed = green, mode = "light")
        val automation = instrumentation.uiAutomation

        fun focusedViews() = WindowInspector.getGlobalWindowViews().lastOrNull { it.hasWindowFocus() }
            ?.let(::descendants).orEmpty()
        fun press(label: String) {
            assertTrue(awaitWindowText(automation, label).performAction(AccessibilityNodeInfo.ACTION_CLICK))
        }
        fun shortcutScroll() = focusedViews().filterIsInstance<ScrollView>()
            .singleOrNull { scroll -> descendants(scroll).any { it is SeekBar } }
        fun appearanceScroll() = focusedViews().filterIsInstance<ScrollView>().singleOrNull()
        fun awaitShortcutLayout() = waitUntil(scenario) {
            shortcutScroll()?.run { isLaidOut && !isLayoutRequested } == true
        }
        fun pressOption(label: String) {
            fun optionControl() = focusedViews().filterIsInstance<ScrollView>()
                .firstOrNull()?.let(::descendants)?.filterIsInstance<TextView>()
                ?.singleOrNull { it.text.toString() == label }
            waitUntil(scenario) { optionControl()?.run { isLaidOut && !isLayoutRequested } == true }
            scenario.onActivity {
                val item = checkNotNull(optionControl())
                item.requestRectangleOnScreen(android.graphics.Rect(0, 0, item.width, item.height), true)
                fullyVisibleBounds(item)
                assertTrue(item.height >= item.context.settingsDp(48))
            }
            press(label)
        }

        try {
            scenario.onActivity { activity ->
                call(activity, "applyChromeAppearance", arrayOf(ChromeAppearance::class.java), lightGreen)
                library(activity).activeNotebook().sections.addAll(
                    List(48) { SectionNode("appearance-folder-$it", "测试文件夹 $it") },
                )
                assertTrue(library(activity).selectManagementFolder(TARGET))
                originalLocation = library(activity).captureLocation()
                call(activity, "renderSections", emptyArray())
                if (!(field(activity, "navigationPane") as View).isShown) {
                    (field(activity, "workspaceChrome") as MaterialWorkspaceLayout).toggleDrawer()
                }
                originalSession = checkNotNull(field(activity, "boundPageKey"))
            }
            waitUntil(scenario) { (field(it, "sectionScroll") as ScrollView).canScrollVertically(1) }
            scenario.onActivity { activity ->
                val tree = field(activity, "sectionScroll") as ScrollView
                tree.scrollTo(0, tree.height)
                originalScroll = tree.scrollY
                assertTrue(originalScroll > 0)
                assertTrue((field(activity, "settingsDestinationButton") as View).performClick())
                assertEquals(View.GONE, (field(activity, "rootLayout") as View).visibility)
            }

            fun backstageNavigation(activity: MainActivity): ScrollView =
                (field(activity, "settingsPane") as LinearLayout).getChildAt(0) as ScrollView
            waitUntil(scenario) { backstageNavigation(it).isLaidOut && !backstageNavigation(it).isLayoutRequested }
            var backstageOffset = 0
            scenario.onActivity { activity ->
                val nav = backstageNavigation(activity)
                nav.scrollTo(0, nav.getChildAt(0).height)
                backstageOffset = nav.scrollY
            }
            press("选项")
            awaitWindowText(automation, "墨笺选项")
            pressOption("快捷键")
            awaitWindowText(automation, "触控笔")
            awaitShortcutLayout()

            var shortcutOffset = 0
            scenario.onActivity { activity ->
                val scroll = checkNotNull(shortcutScroll())
                scroll.scrollTo(0, 12)
                shortcutOffset = scroll.scrollY
                assertTrue(shortcutOffset > 0)
                val palette = field(activity, "chromePalette") as ChromePalette
                assertTrue(palette.primary != ChromePalette.create(activity, ChromeAppearance(mode = "light")).primary)
                descendants(scroll).filterIsInstance<SeekBar>().forEach { assertNativeSeekBarColor(it, palette) }
            }

            pressOption("外观")
            awaitWindowText(automation, "颜色来源")
            waitUntil(scenario) { appearanceScroll()?.run { isLaidOut && !isLayoutRequested } == true }
            var appearanceOffset = 0
            scenario.onActivity {
                val scroll = checkNotNull(appearanceScroll())
                scroll.scrollTo(0, scroll.getChildAt(0).height)
                appearanceOffset = scroll.scrollY
            }
            press("深色")
            awaitWindowText(automation, "浅色")
            waitUntil(scenario) { appearanceScroll()?.run { isLaidOut && !isLayoutRequested } == true }
            assertEquals(lightGreen.copy(mode = "dark"), ChromeAppearance.load(context))
            scenario.onActivity {
                assertEquals(appearanceOffset, checkNotNull(appearanceScroll()).scrollY)
                fullyVisibleBounds(visibleText("浅色"))
            }
            press("浅色")
            awaitWindowText(automation, "深色")
            waitUntil(scenario) { appearanceScroll()?.run { isLaidOut && !isLayoutRequested } == true }
            assertEquals(lightGreen, ChromeAppearance.load(context))
            scenario.onActivity {
                assertEquals(appearanceOffset, checkNotNull(appearanceScroll()).scrollY)
                fullyVisibleBounds(visibleText("深色"))
            }
            captureNativeScreenshot(automation, output, "appearance-choices-light")
            instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
            awaitWindowText(automation, "触控笔")
            awaitShortcutLayout()
            scenario.onActivity { activity ->
                val scroll = checkNotNull(shortcutScroll())
                assertEquals(shortcutOffset, scroll.scrollY)
                val palette = field(activity, "chromePalette") as ChromePalette
                val sliders = descendants(scroll).filterIsInstance<SeekBar>().toList()
                assertEquals(listOf("双击间隔", "按住阈值"), sliders.map { it.contentDescription.toString() })
                sliders.forEach { assertNativeSeekBarColor(it, palette) }
            }
            captureNativeScreenshot(automation, output, "options-shortcuts-light")
            instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
            waitUntil(scenario) { it.hasWindowFocus() }
            scenario.onActivity { activity ->
                assertEquals(backstageOffset, backstageNavigation(activity).scrollY)
                assertTrue((field(activity, "sectionPaneToggle") as View).performClick())
            }
            waitUntil(scenario) { (field(it, "sectionScroll") as ScrollView).scrollY == originalScroll }
            scenario.onActivity { activity ->
                val palette = field(activity, "chromePalette") as ChromePalette
                assertSame(originalSession, field(activity, "boundPageKey"))
                assertEquals(originalLocation, library(activity).captureLocation())
                assertEquals(TARGET, library(activity).selectedFolderId)
                assertTrue(androidx.core.view.WindowCompat.getInsetsController(activity.window, activity.window.decorView).isAppearanceLightStatusBars)
                assertEquals(palette.muted, (field(activity, "nativeSyncStatusView") as TextView).currentTextColor)
                val chip = field(activity, "conflictChip") as TextView
                assertEquals(ConflictMark.MODIFY.colorForBackground(palette.high), chip.currentTextColor)
            }
            captureNativeScreenshot(automation, output, "tree-scroll-light")
        } finally {
            previous.save(context)
        }
    }

    @Test
    fun toolParameterPopupsKeepTheLastSliderUsable() = withLibrary { scenario, _ ->
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val automation = instrumentation.uiAutomation
        val output = File(context.getExternalFilesDir(null), "tool-parameters").apply { mkdirs() }
        val previousAppearance = ChromeAppearance.load(context)
        val preferences = context.getSharedPreferences("workspace-options", 0)
        val previousShelf = preferences.getString("tool-shelf", null)
        val appearance = ChromeAppearance("custom", 0xFF307B62.toInt(), "light")
        lateinit var eraser: ToolPreset

        fun pressCommand(isCommand: (View) -> Boolean) {
            fun command(activity: MainActivity) = descendants(field(activity, "drawingRibbon") as View)
                .singleOrNull { it.isClickable && isCommand(it) }
            waitUntil(scenario) { activity ->
                activity.hasWindowFocus() && command(activity)?.run { isLaidOut && !isLayoutRequested } == true
            }
            scenario.onActivity { activity ->
                val button = checkNotNull(command(activity))
                button.requestRectangleOnScreen(android.graphics.Rect(0, 0, button.width, button.height), true)
                fullyVisibleBounds(button)
                assertTrue(button.performClick())
            }
        }

        fun slider(label: String) = WindowInspector.getGlobalWindowViews()
            .filter { it.hasWindowFocus() }.asSequence().flatMap(::descendants)
            .filterIsInstance<SeekBar>().singleOrNull { it.contentDescription.toString() == label }

        fun visibleSlider(label: String): SeekBar = checkNotNull(slider(label)).also { fullyVisibleBounds(it) }

        try {
            scenario.onActivity { activity ->
                call(activity, "applyChromeAppearance", arrayOf(ChromeAppearance::class.java), appearance)
                val shelf = field(activity, "toolShelf") as ToolShelf
                eraser = shelf.pressureEraser
                assertTrue(visibleText("绘图").performClick())
            }
            var eraserWasSelected = false
            scenario.onActivity { activity ->
                eraserWasSelected = (field(activity, "toolShelf") as ToolShelf).selectedId == eraser.id
            }
            if (!eraserWasSelected) pressCommand { it.tag == eraser.id }
            pressCommand { it.tag == eraser.id }

            val finalParameter = "触发路程上限"
            waitUntil(scenario) { slider(finalParameter)?.run { isLaidOut && !isLayoutRequested } == true }
            var previousProgress = 0
            var touchX = 0f
            var touchY = 0f
            scenario.onActivity { activity ->
                val seekBar = checkNotNull(slider(finalParameter))
                val scroll = generateSequence(seekBar.parent) { it.parent }
                    .filterIsInstance<ScrollView>().first()
                val previousScroll = scroll.scrollY
                val visible = android.graphics.Rect()
                val needsScroll = !seekBar.getGlobalVisibleRect(visible) || visible.height() < seekBar.height
                seekBar.requestRectangleOnScreen(android.graphics.Rect(0, 0, seekBar.width, seekBar.height), true)
                if (needsScroll) assertTrue(scroll.scrollY > previousScroll)
                visibleSlider(finalParameter)

                val palette = field(activity, "chromePalette") as ChromePalette
                assertNativeSeekBarColor(seekBar, palette)
                previousProgress = seekBar.progress
                val location = IntArray(2)
                seekBar.getLocationOnScreen(location)
                val fraction = if (previousProgress < seekBar.max / 2) .8f else .2f
                touchX = location[0] + seekBar.width * fraction
                touchY = location[1] + seekBar.height - 3f
            }

            val down = SystemClock.uptimeMillis()
            for (action in intArrayOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, touchX, touchY, 0)
                event.source = InputDevice.SOURCE_TOUCHSCREEN
                try {
                    assertTrue(automation.injectInputEvent(event, true))
                } finally {
                    event.recycle()
                }
            }
            waitUntil(scenario) { slider(finalParameter)?.progress?.let { it != previousProgress } == true }
            scenario.onActivity {
                val seekBar = visibleSlider(finalParameter)
                val value = (seekBar.progress + 1) / 10f
                assertEquals(value, eraser.pressureEraseTravelLimitMm, .001f)
                fullyVisibleBounds(visibleText("$finalParameter $value mm"))
            }
            captureNativeScreenshot(automation, output, "eraser-last-slider")

            instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
            repeat(2) { pressCommand { it.contentDescription?.toString() == "触控笔抓手" } }
            val sensitivity = "移动灵敏度"
            waitUntil(scenario) { slider(sensitivity)?.run { isLaidOut && !isLayoutRequested } == true }
            scenario.onActivity { activity ->
                val seekBar = checkNotNull(slider(sensitivity))
                seekBar.requestRectangleOnScreen(android.graphics.Rect(0, 0, seekBar.width, seekBar.height), true)
                assertNativeSeekBarColor(visibleSlider(sensitivity), field(activity, "chromePalette") as ChromePalette)
                fullyVisibleBounds(visibleText("$sensitivity ${seekBar.progress + 25}%"))
            }
            captureNativeScreenshot(automation, output, "panorama-sensitivity-slider")
        } finally {
            previousAppearance.save(context)
            preferences.edit().putString("tool-shelf", previousShelf).commit()
        }
    }

    @Test
    fun exportDialogAndExistingShortcutUseTheCurrentFolder() = withLibrary { scenario, _ ->
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val monitor = object : Instrumentation.ActivityMonitor() {
            var title: String? = null
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                if (intent.action != Intent.ACTION_CREATE_DOCUMENT) return null
                title = intent.getStringExtra(Intent.EXTRA_TITLE)
                return Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
            }
        }
        instrumentation.addMonitor(monitor)
        try {
            scenario.onActivity { activity ->
                assertTrue(library(activity).selectManagementFolder(TARGET))
                assertEquals(PAGE, library(activity).captureLocation().pageId)
                call(activity, "showExportDialog", arrayOf(Boolean::class.javaPrimitiveType!!), false)
            }
            val automation = instrumentation.uiAutomation
            awaitWindowText(automation, "导出")
            val output = File(instrumentation.targetContext.getExternalFilesDir(null), "folder-management").apply { mkdirs() }
            captureNativeScreenshot(automation, output, "export-scopes")
            awaitWindowText(automation, "当前页")
            awaitWindowText(automation, "当前文件夹")
            assertTrue(checkNotNull(automation.rootInActiveWindow).findAccessibilityNodeInfosByText("整个笔记本").isEmpty())
            scenario.onActivity {
                val labels = listOf("分页预览", "取消", "导出…")
                val buttons = labels.map(::visibleText)
                val initial = buttons.map(::fullyVisibleBounds)
                val footer = buttons.first().parent as DialogActionBar
                val content = footer.parent as LinearLayout
                val options = content.children.filterIsInstance<ScrollView>().single()
                assertTrue(options.canScrollVertically(1))
                options.fullScroll(View.FOCUS_DOWN)
                assertEquals(initial, buttons.map(::fullyVisibleBounds))
                val margins = listOf("0", "6", "12", "20").map(::visibleText)
                assertTrue(margins.all { it.lineCount == 1 && it.gravity == android.view.Gravity.CENTER })
                assertEquals(1, margins.map { it.height }.distinct().size)
            }
            captureNativeScreenshot(automation, output, "export-scrolled")
            assertTrue(awaitWindowText(automation, "取消").performAction(AccessibilityNodeInfo.ACTION_CLICK))
            waitUntil(scenario) { it.hasWindowFocus() }
            scenario.onActivity { activity ->
                assertEquals(true, call(activity, "executeShortcutAction", arrayOf(String::class.java), "file:export-notebook"))
            }
            assertEquals("Target.mjn", monitor.title)
        } finally {
            instrumentation.removeMonitor(monitor)
        }
    }

    @Test
    fun conflictActionsFitAndUseSemanticRoles() = withLibrary { scenario, root ->
        val version = File(root, "synthetic-conflict.json").apply { writeText("{}") }
        val entry = ConflictEntry(NativeSyncConflictItem("library.json", "modify", version, version, null), "合成冲突", null, null)
        scenario.onActivity { activity ->
            val bar = field(activity, "conflictReviewBar") as ConflictReviewBar
            bar.bind(entry)
            bar.visibility = View.VISIBLE
            for (appearance in listOf(ChromeAppearance(mode = "light"), ChromeAppearance(mode = "dark"))) {
                val colors = ChromePalette.create(activity, appearance)
                for (mark in ConflictMark.entries) {
                    for (background in listOf(colors.low, colors.selected)) {
                        val contrast = androidx.core.graphics.ColorUtils.calculateContrast(mark.colorForBackground(background), background)
                        assertTrue("${appearance.mode} ${mark.letter} on ${background.toUInt().toString(16)}: $contrast", contrast >= 4.5)
                    }
                }
            }
            call(activity, "showConflictDialog", arrayOf(ConflictEntry::class.java), entry)
        }
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val automation = instrumentation.uiAutomation
        awaitWindowText(automation, "两边都要")
        val output = File(instrumentation.targetContext.getExternalFilesDir(null), "folder-management").apply { mkdirs() }
        captureNativeScreenshot(automation, output, "conflict-dialog")
        scenario.onActivity { activity ->
            val palette = field(activity, "chromePalette") as ChromePalette
            val both = visibleText("两边都要") as com.google.android.material.button.MaterialButton
            val local = visibleText("保留本机") as com.google.android.material.button.MaterialButton
            assertEquals(palette.primary, both.backgroundTintList?.defaultColor)
            assertEquals(palette.selected, local.backgroundTintList?.defaultColor)
        }
        instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        waitUntil(scenario) { it.hasWindowFocus() }
        captureNativeScreenshot(automation, output, "conflict-review-bar")
        scenario.onActivity {
            listOf("保留本机", "采用服务器", "两边都要").map(::visibleText).forEach(::fullyVisibleBounds)
        }
    }

    @Test
    fun nativeExportPreviewKeepsDarkPaperWhilePrintPreviewRendersWhite() = withLibrary { scenario, _ ->
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val automation = instrumentation.uiAutomation
        val context = instrumentation.targetContext
        val output = File(context.getExternalFilesDir(null), "folder-management").apply { mkdirs() }
        fun preview(printing: Boolean, name: String): Int {
            scenario.onActivity { activity ->
                call(activity, "showExportDialog", arrayOf(Boolean::class.javaPrimitiveType!!), printing)
            }
            awaitWindowText(automation, "分页预览")
            waitUntil(scenario) { visibleText("分页预览").isEnabled }
            scenario.onActivity { assertTrue(visibleText("分页预览").performClick()) }
            val deadline = SystemClock.uptimeMillis() + 12_000
            var darkPixels = 0
            while (SystemClock.uptimeMillis() < deadline) {
                if (automation.rootInActiveWindow?.packageName == "com.android.printspooler") {
                    val bitmap = checkNotNull(automation.takeScreenshot())
                    try {
                        val width = bitmap.width / 3
                        val height = bitmap.height / 3
                        val pixels = IntArray(width * height)
                        bitmap.getPixels(pixels, 0, width, width, bitmap.height / 2, width, height)
                        darkPixels = pixels.count { it == PageColor.WHITE.darkArgb }
                        val whitePixels = pixels.count { it == android.graphics.Color.WHITE }
                        val rendered = if (printing) whitePixels >= pixels.size / 5 else darkPixels >= pixels.size / 10
                        if (rendered) break
                    } finally { bitmap.recycle() }
                }
                SystemClock.sleep(150)
            }
            check(automation.rootInActiveWindow?.packageName == "com.android.printspooler")
            captureNativeScreenshot(automation, output, name)
            instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
            waitUntil(scenario) { it.hasWindowFocus() }
            return darkPixels
        }
        val exportDark = preview(printing = false, "native-export-preview")
        val printDark = preview(printing = true, "native-print-preview")
        assertTrue("Export preview must retain dark paper: export=$exportDark print=$printDark", exportDark > printDark + 1000)
    }

    @Test
    fun movingTheLivePageAcrossTopFoldersKeepsSplitSlotsViewportAndHistory() = withLibrary { scenario, root ->
        lateinit var session: Any
        var scale = 0f
        scenario.onActivity { activity ->
            val tree = field(activity, "navigationPane") as View
            if (!tree.isShown) (field(activity, "workspaceChrome") as MaterialWorkspaceLayout).toggleDrawer()
            call(activity, "enterSplitView", emptyArray())
            call(activity, "setZoomScale", arrayOf(Float::class.javaPrimitiveType!!), 2f)
            scale = (field(activity, "viewport") as ViewportState).scale
            session = checkNotNull(field(activity, "boundPageKey"))
            (field(activity, "textInputLayer") as CanvasTextInputLayer).appendEditors(listOf(snapshot("Crossed folders")))
        }
        dragTreeRow(scenario, "Original", "Other")
        waitUntil(scenario) { File(root, "Other/Original.mojian").isFile }
        scenario.onActivity { activity ->
            assertSame(session, field(activity, "boundPageKey"))
            assertEquals(scale, (field(activity, "viewport") as ViewportState).scale, 0.0001f)
            val split = field(activity, "splitViewState") as SplitViewState
            SplitPaneSide.entries.forEach { side ->
                assertEquals(OTHER, split.location(side)?.notebookId)
                assertEquals(PAGE, split.location(side)?.pageId)
            }
            assertEquals(true, call(activity, "undoPageEdit", emptyArray()))
            assertTrue((field(activity, "textInputLayer") as CanvasTextInputLayer).snapshotEditors().isEmpty())
        }
    }

    @Test
    fun renameMoveAndMergeRollBackWhenTheLibraryChangedExternally() = withLibrary { scenario, root ->
        File(root, "Book/External").mkdir()
        scenario.onActivity { activity ->
            val originalLocation = library(activity).captureLocation()
            call(activity, "renameNavigationPage",
                arrayOf(String::class.java, String::class.java), PAGE, "Rejected")
            assertEquals("Original", library(activity).activeNotebook().page(SOURCE, PAGE)?.title)
            assertFalse(changeFolder(activity) {
                checkNotNull(it.findFolder(SOURCE)).rename("Rejected folder")
                true
            })
            assertFalse(changeFolder(activity) { it.movePageToFolder(PAGE, TARGET) })
            assertFalse(changeFolder(activity) { it.mergeFolder(SOURCE, TARGET) })
            val current = library(activity).activeNotebook()
            assertEquals("Source", current.section(SOURCE)?.title)
            assertEquals(listOf(PAGE), current.section(SOURCE)?.pages?.map { it.id })
            assertTrue(current.section(TARGET)?.pages?.isEmpty() == true)
            assertEquals(originalLocation, library(activity).captureLocation())
            assertTrue(File(root, "Book/Source/Original.mojian").isFile)
            assertTrue(File(root, "Book/External").isDirectory)
        }
    }

    @Test
    fun pendingDirectoryOperationYieldsToNewerCanvasEdits() = withLibrary { scenario, root ->
        withBlockedPageWrite(scenario) { activity ->
            val text = field(activity, "textInputLayer") as CanvasTextInputLayer
            text.appendEditors(listOf(snapshot("First edit")))
            assertTrue(changeFolder(activity) { it.activeNotebook().renamePage(SOURCE, PAGE, "Cancelled") })
            assertEquals(true, field(activity, "directorySavePending"))
            text.appendEditors(listOf(snapshot("Newer edit")))
        }
        waitUntil(scenario) { field(it, "directorySavePending") == false }
        scenario.onActivity { activity ->
            val text = field(activity, "textInputLayer") as CanvasTextInputLayer
            assertEquals(listOf("First edit", "Newer edit"), text.snapshotEditors().map { it.text.toString() })
            assertEquals("Original", library(activity).activeNotebook().page(SOURCE, PAGE)?.title)
            assertTrue(File(root, "Book/Source/Original.mojian").isFile)
            assertFalse(File(root, "Book/Source/Cancelled.mojian").exists())
            assertTrue(changeFolder(activity) { it.activeNotebook().renamePage(SOURCE, PAGE, "Retry") })
        }
        waitUntil(scenario) { field(it, "directorySavePending") == false }
        assertTrue(File(root, "Book/Source/Retry.mojian").readText().contains("Newer edit"))
    }

    @Test
    fun refreshingTheTextPreviewDoesNotCancelAPendingRename() = withLibrary { scenario, root ->
        withBlockedPageWrite(scenario) { activity ->
            val text = field(activity, "textInputLayer") as CanvasTextInputLayer
            text.appendEditors(listOf(snapshot("Current text")))
            assertTrue(changeFolder(activity) { it.activeNotebook().renamePage(SOURCE, PAGE, "Renamed") })
            assertEquals(true, field(activity, "directorySavePending"))
            val revision = field(activity, "sceneContentRevision") as Long
            text.onPreviewChanged?.invoke()
            assertEquals(revision + 1, field(activity, "sceneContentRevision"))
        }
        waitUntil(scenario) { field(it, "directorySavePending") == false }
        assertTrue(File(root, "Book/Source/Renamed.mojian").readText().contains("Current text"))
    }

    @Test
    fun pendingStructureRecoveryLocksPageMetadataWritesAndKeepsStagedPdf() = withLibrary { scenario, root ->
        scenario.onActivity { activity ->
            val repository = field(activity, "pageContentRepository") as PageContentRepository
            val stagedPage = repository.folder.pendingFile("pdf-page-test").apply { parentFile!!.mkdirs(); writeText("{}") }
            val stagedAsset = File(repository.assetDirectory(BOOK, "pdf-page-test"), "source.pdf").apply { writeText("staged") }
            File(root, ".mojian/structure-transaction/pending").mkdirs()

            call(activity, "persistPageViewSettings", arrayOf(Boolean::class.javaPrimitiveType!!), true)
            assertEquals(false, field(activity, "workspaceLoaded"))
            assertEquals(null, field(activity, "boundPageKey"))
            val attemptedCleanup = runCatching { repository.deletePageData(BOOK, "pdf-page-test") }
            assertTrue(attemptedCleanup.isFailure)
            assertTrue(stagedPage.isFile)
            assertEquals("staged", stagedAsset.readText())
        }
    }

    @Test
    fun periodicRefreshReturnsWithoutWaitingForThePageMonitor() = withLibrary { scenario, _ ->
        waitUntil(scenario) { field(it, "checkingWorkspace") == false }
        withBlockedPageWrite(scenario) { activity ->
            val refresh = field(activity, "syncRefresh") as Runnable
            (call(activity, "getMainHandler", emptyArray()) as android.os.Handler).removeCallbacks(refresh)
            val started = SystemClock.uptimeMillis()
            refresh.run()
            assertTrue("Polling blocked the UI", SystemClock.uptimeMillis() - started < 500)
            assertEquals(true, field(activity, "checkingWorkspace"))
        }
        waitUntil(scenario) { field(it, "checkingWorkspace") == false }
    }

    @Test
    fun backgroundRefreshLocksEditorWhenTheStructureJournalIsPending() = withLibrary { scenario, root ->
        scenario.onActivity { activity ->
            File(root, ".mojian/structure-transaction/pending").mkdirs()
            val boolean = Boolean::class.javaPrimitiveType!!
            call(activity, "refreshSharedWorkspace", arrayOf(boolean, boolean), false, false)
            assertEquals(false, field(activity, "workspaceLoaded"))
            assertEquals(null, field(activity, "boundPageKey"))
        }
    }

    private fun withBlockedPageWrite(scenario: ActivityScenario<MainActivity>, action: (MainActivity) -> Unit) {
        lateinit var repository: PageContentRepository
        scenario.onActivity { repository = field(it, "pageContentRepository") as PageContentRepository }
        val holding = CountDownLatch(1)
        val release = CountDownLatch(1)
        val guard = thread(name = "navigation-page-write-test") {
            synchronized(repository) {
                holding.countDown()
                check(release.await(10, TimeUnit.SECONDS))
            }
        }
        try {
            assertTrue(holding.await(5, TimeUnit.SECONDS))
            scenario.onActivity { action(it) }
        } finally {
            release.countDown()
            guard.join()
        }
    }

    private fun withLibrary(action: (ActivityScenario<MainActivity>, File) -> Unit) {
        check(Build.FINGERPRINT.contains("generic") || Build.MODEL.contains("sdk")) { "Use a disposable emulator" }
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.filesDir, "navigation-fixture-${UUID.randomUUID()}").apply { mkdirs() }
        val prefs = context.getSharedPreferences("workspace-options", 0)
        val location = mapOf(
            "sharedWorkspaceRoot" to root.absolutePath,
            "active-notebook-id" to BOOK,
            "focused-section-id" to SOURCE,
            "selected-page-id" to PAGE,
        )
        val previous = (location.keys + "workspace-navigation").associateWith { prefs.getString(it, null) }
        val fixture = NotebookLibrary(mutableListOf(NotebookWorkspace(BOOK, "Book", mutableListOf(
            SectionNode(SOURCE, "Source", mutableListOf(NotePage(PAGE, "Original"))),
            SectionNode(TARGET, "Target"),
        )), NotebookWorkspace(OTHER, "Other", mutableListOf(
            SectionNode(OTHER, "Other", mutableListOf(NotePage("other-page", "First"))),
        ))))
        try {
            FolderLibrary(root).apply(SharedWorkspaceCodec.encodeLibrary(fixture, JSONObject().put("version", 2)))
            assertTrue(prefs.edit().remove("workspace-navigation").apply { location.forEach { (key, value) -> putString(key, value) } }.commit())
            ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java)).use { scenario ->
                waitUntil(scenario) { field(it, "boundPageKey") != null && !(field(it, "pageLoadingFeedback") as PageLoadingFeedback).active }
                action(scenario, root)
            }
        } finally {
            prefs.edit().apply { previous.forEach { (key, value) -> putString(key, value) } }.commit()
            root.deleteRecursively()
        }
    }

    private fun changeFolder(activity: MainActivity, action: (NotebookLibrary) -> Boolean): Boolean {
        val command = { action(library(activity)) }
        return call(activity, "runDirectoryMutation", arrayOf(Function0::class.java), command) as Boolean
    }

    private fun snapshot(text: String) = CanvasTextSnapshot(text, 120f, 160f, 240, 80, 1f, 0f, 1f)

    private fun dragTreeRow(scenario: ActivityScenario<MainActivity>, source: String, target: String) {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        automation.waitForIdle(50L, 5000L)
        waitUntil(scenario) { activity ->
            val list = field(activity, "sectionList") as LinearLayout
            activity.hasWindowFocus() && list.isShown && !list.isLayoutRequested &&
                list.children.count { it.contentDescription in listOf(source, target) && it.isLaidOut && it.width > 0 && it.height > 0 } == 2
        }
        lateinit var from: Pair<Float, Float>
        lateinit var to: Pair<Float, Float>
        var dragDistance = 0f
        scenario.onActivity { activity ->
            val list = field(activity, "sectionList") as LinearLayout
            fun center(label: String): Pair<Float, Float> {
                val row = list.children.single { it.contentDescription == label }
                val location = IntArray(2)
                row.getLocationOnScreen(location)
                return location[0] + row.width / 2f to location[1] + row.height / 2f
            }
            from = center(source)
            to = center(target)
            dragDistance = ViewConfiguration.get(activity).scaledTouchSlop * 2f
        }
        val started = SystemClock.uptimeMillis()
        fun inject(action: Int, x: Float, y: Float) {
            val event = MotionEvent.obtain(started, SystemClock.uptimeMillis(), action, x, y, 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            try { assertTrue(automation.injectInputEvent(event, true)) } finally { event.recycle() }
        }
        inject(MotionEvent.ACTION_DOWN, from.first, from.second)
        Thread.sleep((180L + ViewConfiguration.getLongPressTimeout()) / 2)
        inject(MotionEvent.ACTION_MOVE, from.first + dragDistance, from.second)
        Thread.sleep(100)
        inject(MotionEvent.ACTION_MOVE, to.first, to.second)
        Thread.sleep(100)
        inject(MotionEvent.ACTION_UP, to.first, to.second)
    }

    private fun awaitWindowText(automation: UiAutomation, label: String): AccessibilityNodeInfo {
        val deadline = SystemClock.uptimeMillis() + 4000
        while (SystemClock.uptimeMillis() < deadline) {
            val match = automation.rootInActiveWindow?.findAccessibilityNodeInfosByText(label)
                ?.firstOrNull { it.text?.toString() == label && it.isVisibleToUser }
            if (match != null) return match
            SystemClock.sleep(50)
        }
        error("Missing visible dialog text: $label")
    }

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is android.view.ViewGroup) view.children.forEach { yieldAll(descendants(it)) }
    }

    private fun visibleText(label: String): TextView =
        WindowInspector.getGlobalWindowViews().asReversed()
            .asSequence().flatMap(::descendants).filterIsInstance<TextView>()
            .first { it.isShown && it.text?.toString() == label }

    private fun assertNativeSeekBarColor(slider: SeekBar, palette: ChromePalette) {
        val touchTarget = slider.context.settingsDp(48)
        assertTrue(slider.width >= touchTarget && slider.height >= touchTarget)
        fun hasAccentPixels(): Boolean {
            val bitmap = Bitmap.createBitmap(slider.width, slider.height, Bitmap.Config.ARGB_8888)
            return try {
                slider.draw(Canvas(bitmap))
                val pixels = IntArray(slider.width * slider.height)
                bitmap.getPixels(pixels, 0, slider.width, 0, 0, slider.width, slider.height)
                pixels.any { it == palette.primary }
            } finally {
                bitmap.recycle()
            }
        }
        assertTrue("Enabled ${slider.contentDescription} must draw the custom accent", hasAccentPixels())
        slider.isEnabled = false
        try {
            assertFalse("Disabled ${slider.contentDescription} must draw a disabled tint", hasAccentPixels())
        } finally {
            slider.isEnabled = true
        }
    }

    private fun fullyVisibleBounds(view: View): android.graphics.Rect = android.graphics.Rect().also { bounds ->
        assertTrue(view.getGlobalVisibleRect(bounds))
        assertEquals(view.width, bounds.width())
        assertEquals(view.height, bounds.height())
    }

    private fun captureNativeScreenshot(automation: UiAutomation, output: File, name: String) {
        // Accessibility exposes the opened window before its Material enter transition ends.
        SystemClock.sleep(500)
        automation.waitForIdle(50, 4000)
        val bitmap = checkNotNull(automation.takeScreenshot())
        try {
            File(output, "$name.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        } finally { bitmap.recycle() }
    }

    private fun library(activity: MainActivity) = field(activity, "notebookLibrary") as NotebookLibrary

    private fun field(activity: MainActivity, name: String) =
        MainActivity::class.java.getDeclaredField(name).apply { isAccessible = true }.get(activity)

    private fun call(activity: MainActivity, name: String, types: Array<Class<*>>, vararg arguments: Any) =
        MainActivity::class.java.getDeclaredMethod(name, *types).apply { isAccessible = true }.invoke(activity, *arguments)

    private fun waitUntil(scenario: ActivityScenario<MainActivity>, condition: (MainActivity) -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 12_000
        while (SystemClock.uptimeMillis() < deadline) {
            var ready = false
            scenario.onActivity { ready = condition(it) }
            if (ready) return
            Thread.sleep(50)
        }
        error("Activity did not finish navigation")
    }

    companion object {
        private const val BOOK = "book-navigation"
        private const val SOURCE = "section-source"
        private const val TARGET = "section-target"
        private const val PAGE = "page-source"
        private const val OTHER = "book-other"
    }
}
