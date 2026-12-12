package com.meta.inklab

import android.app.Activity
import android.app.Instrumentation
import android.app.UiAutomation
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.LinearLayout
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
        File(output, "geometry.txt").appendText("visible menu label=$menuBounds\n")
        screenshot("top-folder-menu")
        clickText("新建子文件夹")
        screenshot("create-folder-dialog", "新建子文件夹")
        clickText("取消")
        waitUntil(scenario) { it.hasWindowFocus() && (field(it, "navigationPane") as View).isShown }
        automation.waitForIdle(100, 4000)
        input("input swipe $x $y $x $y 800")
        clickText("删除")
        screenshot("delete-folder-confirmation", "删除文件夹？")
        clickText("取消")
        assertTrue(File(root, "Other/First.mojian").isFile)

        waitUntil(scenario) { it.hasWindowFocus() && (field(it, "navigationPane") as View).isShown }
        scenario.onActivity { activity ->
            assertTrue((field(activity, "addPageButton") as View).performClick())
        }
        screenshot("new-page-dialog", "新建页面")
        clickText("创建")
        waitUntil(scenario) { File(root, "Other/无标题页.mojian").isFile && !(field(it, "pageLoadingFeedback") as PageLoadingFeedback).active }
        assertTrue(File(root, "Book/Source/Original.mojian").readText().contains("Still editing Original"))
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
            assertFalse(changeFolder(activity) { it.renameSection(SOURCE, "Rejected folder") })
            assertFalse(changeFolder(activity) { it.movePage(SOURCE, PAGE, TARGET) })
            assertFalse(changeFolder(activity) { it.mergeSectionInto(SOURCE, TARGET) })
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
            assertTrue(changeFolder(activity) { it.renamePage(SOURCE, PAGE, "Cancelled") })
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
            assertTrue(changeFolder(activity) { it.renamePage(SOURCE, PAGE, "Retry") })
        }
        waitUntil(scenario) { field(it, "directorySavePending") == false }
        assertTrue(File(root, "Book/Source/Retry.mojian").readText().contains("Newer edit"))
    }

    @Test
    fun refreshingTheTextPreviewDoesNotCancelAPendingRename() = withLibrary { scenario, root ->
        withBlockedPageWrite(scenario) { activity ->
            val text = field(activity, "textInputLayer") as CanvasTextInputLayer
            text.appendEditors(listOf(snapshot("Current text")))
            assertTrue(changeFolder(activity) { it.renamePage(SOURCE, PAGE, "Renamed") })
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

    private fun changeFolder(activity: MainActivity, action: (NotebookWorkspace) -> Boolean): Boolean {
        val command = { action(library(activity).activeNotebook()) }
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
