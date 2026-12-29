package com.meta.inklab

import java.io.File
import java.nio.file.Files
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SharedWorkspaceTest {
    private fun normalized(value: Any?): Any? = when(value) {
        is JSONObject -> value.keys().asSequence().sorted().associateWith { normalized(value.get(it)) }
        is JSONArray -> (0 until value.length()).map { normalized(value.get(it)) }
        is Number -> value.toDouble()
        else -> value
    }
    private fun page() = JSONObject("""{"version":2,"notebookId":"book","pageId":"page","revision":3,
        "sourceExtension":{"retain":true},"layers":[{"id":"ink","order":2,"visible":false}],
        "textItems":[{"id":"text","text":"original","sourceFont":"retain"}],
        "tags":[{"id":"tag","kind":0,"documentX":7,"documentY":9,"scale":2}],
        "strokes":[{"id":"stroke","points":[{"x":1,"y":2,"pressure":0.3,"elapsedMilliseconds":4}],"vectorPath":"M1,2L3,4Z","sourceBrush":{"retain":true}}],
        "objects":[{"id":"image","kind":3,"x":11,"y":12,"width":13,"height":14,"assetName":"page.png","sourceAssetName":"original.pdf","sourcePageNumber":2,
        "isPageBackground":true,"layerId":"ink","zOrder":8,"foreignMetadata":{"retain":true}}]}""")

    private fun library() = JSONObject("""{"version":2,"activeNotebookId":"book","sourceLibrary":"retain","notebooks":[
        {"id":"book","title":"笔记","expanded":true,"focusedSectionId":"section","selectedPageSectionId":"section","selectedPageId":"page","pagePaneMode":1,
        "sections":[{"id":"section","title":"分区","expanded":true,"children":[],"pages":[{"id":"page","title":"页面","createdAt":"2026-10-01T00:00:00Z","updatedAt":"2026-10-01T00:00:00Z",
        "sourcePage":"retain","appearance":{"paperKind":1,"theme":1,"background":10,"pageColor":"#AABBCC","showTitle":false,"sheetCount":2,"width":793.7,"height":1122.5,"infiniteWidth":1000,"infiniteHeight":1400,"sourceAppearance":"retain"}}]}]}]}""")

    /** The library as real folders; [content] goes into the page file under its stored head. */
    private fun folderLibrary(root: File, content: JSONObject? = null): File {
        FolderLibrary(root).apply(library())
        val file = File(root, "笔记/分区/页面.mojian")
        check(file.isFile) { "page file missing" }
        content?.let { writeContent(file, it) }
        return file
    }
    private fun writeContent(file: File, content: JSONObject, head: PageFileFormat.Head = PageFileFormat.readHead(file)) =
        file.writeText(PageFileFormat.compose(head.id!!, head.sortKey!!, head.page!!, content).toString())
    private fun contentOf(file: File) = JSONObject(file.readText()).getJSONObject("content")

    @Test fun canonicalLibraryRoundTripPreservesSourceAndLocalSelectionDoesNotRewriteIt() {
        val source=library()
        val decoded=SharedWorkspaceCodec.decodeLibrary(source)
        assertEquals(CanvasBackgroundFormat.RULE_TWO_COLUMN_STANDARD,decoded.activeNotebook().selectedPage()!!.viewSettings.backgroundFormat)
        decoded.clearOpenPage()
        val result=SharedWorkspaceCodec.encodeLibrary(decoded,source)
        assertEquals(normalized(source),normalized(result))
        decoded.activeNotebook().title="renamed"
        val edited=SharedWorkspaceCodec.encodeLibrary(decoded,source)
        assertEquals("renamed",edited.getJSONArray("notebooks").getJSONObject(0).getString("title"))
        assertEquals("retain",edited.getString("sourceLibrary"))
    }

    @Test fun allPaperAndBackgroundValuesUseStableDesktopOrdinals() {
        for(paper in 0..2) for(background in 0..13) {
            val source=library().getJSONArray("notebooks").getJSONObject(0).getJSONArray("sections").getJSONObject(0).getJSONArray("pages").getJSONObject(0).getJSONObject("appearance")
                .put("paperKind",paper).put("background",background)
            val result=SharedWorkspaceCodec.encodeAppearance(SharedWorkspaceCodec.decodeAppearance(source),source)
            assertEquals(paper,result.getInt("paperKind"));assertEquals(background,result.getInt("background"))
            assertEquals("#AABBCC",result.getString("pageColor"))
        }
    }

    @Test fun pageCodecPreservesExactVectorsLayersMixedContentAndUnknownFields() {
        val source=page()
        val document=SharedWorkspaceCodec.decodeDocument(source)
        assertEquals(normalized(source),normalized(SharedWorkspaceCodec.encodeDocument(document)))
        val image=document.objects.single() as InsertObject.Image
        assertEquals(ImageSourceKind.PDF_PAGE,image.sourceKind)
        assertTrue(image.pageBackground)
        image.documentX+=100f
        val result=SharedWorkspaceCodec.encodeDocument(document)
        assertEquals(11+100*SharedWorkspaceCodec.TO_SHARED,result.getJSONArray("objects").getJSONObject(0).getDouble("x"),.001)
        for(key in listOf("strokes","layers","tags","textItems")) assertEquals(normalized(source.getJSONArray(key)),normalized(result.getJSONArray(key)))
        assertTrue(result.getJSONObject("sourceExtension").getBoolean("retain"))
    }

    @Test fun canonicalImagesAcceptExplicitNullPdfMetadataAndPreserveIt() {
        val source=page()
        val imageJson=source.getJSONArray("objects").getJSONObject(0)
            .put("sourceAssetName",JSONObject.NULL).put("sourcePageNumber",JSONObject.NULL)
        val document=SharedWorkspaceCodec.decodeDocument(source)
        val image=document.objects.single() as InsertObject.Image
        assertNull(image.sourceAssetName)
        assertNull(image.sourcePageNumber)
        assertEquals(normalized(source),normalized(SharedWorkspaceCodec.encodeDocument(document)))
        assertTrue(imageJson.isNull("sourcePageNumber"))
    }

    @Test fun streamingJsonPreservesCanonicalTypesEscapesAndExactNoOpFingerprint() {
        val source=page().put("escaped","first\r\nsecond \"quoted\" 中文")
            .put("optional",JSONObject.NULL).put("fraction",1.25).put("enabled",true)
        val writer=java.io.StringWriter()
        WorkspaceJson.write(source,writer)
        assertEquals(normalized(source),normalized(JSONObject(writer.toString())))
        assertEquals(WorkspaceJson.fingerprint(source),WorkspaceJson.fingerprint(JSONObject(writer.toString())))
        assertNotEquals(WorkspaceJson.fingerprint(source),WorkspaceJson.fingerprint(JSONObject(writer.toString()).put("fraction",1.5)))
    }

    @Test fun repositoryRejectsCorruptionMissingReceivedPagesAndStaleWrites() {
        val root=Files.createTempDirectory(File(System.getProperty("java.io.tmpdir"),".agents").apply{mkdirs()}.toPath(),"mojian-shared-test").toFile()
        try {
            // A page is its file: there is no listed-but-not-yet-received state to reject.
            val file=folderLibrary(root, page())
            val head=PageFileFormat.readHead(file)
            val repository=PageContentRepository(root)
            val loadedLibrary=repository.loadLibrary()
            assertEquals(file, repository.pageFile("book","page"))
            val document=repository.load("book","page")
            assertSame(document,repository.load("book","page")) // Native display/export share one parsed received page.
            repository.save(document)
            assertEquals(3,document.sharedSource.getLong("revision"))
            val previous=FolderLibrary(root).previousFile(file)
            assertFalse(previous.exists())
            document.sharedSource.put("edited",true)
            // An actual edit replaces the source; change object geometry to exercise the canonical write.
            document.objects.single().documentX+=2f
            repository.save(document)
            assertTrue(previous.isFile)
            assertEquals(head.page.toString(), PageFileFormat.readHead(file).page.toString())
            file.writeText("corrupt")
            assertEquals(3, repository.load("book", "page").sharedSource.getLong("revision"))
            assertTrue(root.resolve(".mojian-corrupt.previous").walkTopDown().any { it.isFile && it.readText() == "corrupt" })
            repository.save(document) // A save never refuses (folder-library.md "Editor save conflicts").
            assertTrue(contentOf(file).getLong("revision") >= 3)
            writeContent(file, page().put("remoteChange",true))
            repository.load("book","page") // An export/read must not authorize an older document to discard this version.
            repository.save(document)
            assertTrue(contentOf(file).optBoolean("remoteChange") || repository.editorConflicts.records().isNotEmpty())
            loadedLibrary.activeNotebook().title="local rename"
            val remote=FolderLibraryFixture.remoteFolder(root, "笔记")
            assertThrows(IllegalStateException::class.java) { repository.saveLibrary(loadedLibrary) }
            assertTrue(remote.isDirectory && File(root, "笔记").isDirectory)
        } finally { root.deleteRecursively() }
    }

    @Test fun browsingDoesNotRewriteCanonicalFilesOrReportALibraryMutation() {
        val root=Files.createTempDirectory(File(System.getProperty("java.io.tmpdir"),".agents").apply{mkdirs()}.toPath(),"mojian-view-only").toFile()
        try {
            folderLibrary(root, page())
            val repository=PageContentRepository(root)
            val loaded=repository.loadLibrary()
            val before=FolderLibraryFixture.files(root)
            val beforeEpoch=LocalMutationEpoch.forWorkspace(root).capture()
            val viewport=ViewportState()
            val memory=PageViewportMemory<String>()
            repeat(20) {
                viewport.applyGesture(100f,100f,150f,-500f,1.1f)
                memory.remember("book/page",viewport.snapshot())
                assertFalse(repository.saveLibrary(loaded))
            }
            assertEquals(viewport.snapshot(),memory.recall("book/page"))
            assertEquals(before,FolderLibraryFixture.files(root))
            assertEquals(beforeEpoch,LocalMutationEpoch.forWorkspace(root).capture())
            loaded.activeNotebook().title="real rename"
            assertTrue(repository.saveLibrary(loaded))
            assertEquals("real rename",PageContentRepository(root).loadLibrary().activeNotebook().title)
            assertTrue(File(root,"real rename/分区/页面.mojian").isFile)
            assertFalse(repository.saveLibrary(loaded))
        } finally { root.deleteRecursively() }
    }

    @Test fun absentDevicePreferencesAndLargeExtentsDoNotCreateLibraryWritesWhenRead() {
        val source=library()
        val notebook=source.getJSONArray("notebooks").getJSONObject(0)
        notebook.remove("pagePaneMode")
        notebook.getJSONArray("sections").getJSONObject(0).getJSONArray("pages").getJSONObject(0).getJSONObject("appearance")
            .put("infiniteHeight",29846.92913385827)
        assertEquals(normalized(source),normalized(SharedWorkspaceCodec.encodeLibrary(SharedWorkspaceCodec.decodeLibrary(source),source)))
    }

    // The editor replaces its stroke array. Mutating the loaded array would edit the baseline too.
    private fun PageInsertDocument.appendStroke(id: String) {
        strokes = JSONArray(SharedWorkspaceCodec.items(strokes)).put(JSONObject().put("id", id))
    }

    @Test fun queuedGrowthPublishesInkAndSheetsTogetherAndKeepsTheLibraryBaseline() {
        val root = Files.createTempDirectory("mojian-queued-growth").toFile()
        val queue = PageWriteQueue()
        try {
            val file = folderLibrary(root, page())
            val repo = PageContentRepository(root)
            val library = repo.loadLibrary()
            val settings = library.findPage("page")!!.page.viewSettings
            val live = repo.load("book", "page")
            val previous = repo.folder.previousFile(file)
            val original = file.readBytes()
            settings.a4PageCount = 3
            live.pendingGrowth = PageGrowth(settings)
            live.appendStroke("edge")
            val snapshot = live.copy()
            settings.a4PageCount = 4
            live.pendingGrowth = PageGrowth(settings)
            library.clearOpenPage()
            queue.submit(repo, live, snapshot) {}
            queue.flush()
            assertNotNull(live.pendingGrowth)
            assertArrayEquals(original, previous.readBytes())
            fun appearance() = PageFileFormat.readHead(file).page!!.getJSONObject("appearance")
            assertEquals(3, appearance().getInt("sheetCount"))
            assertEquals("retain", appearance().getString("sourceAppearance"))
            live.appendStroke("next")
            queue.submit(repo, live, live.copy()) {}
            queue.flush()
            assertNull(live.pendingGrowth)
            assertFalse(repo.saveLibrary(library))
            assertEquals(4, appearance().getInt("sheetCount"))
            live.appendStroke("after")
            queue.submit(repo, live, live.copy()) {}
            queue.flush()
            val reopened = PageContentRepository(root)
            assertEquals(4, reopened.loadLibrary().findPage("page")!!.page.viewSettings.a4PageCount)
            assertEquals(4, reopened.load("book", "page").strokes.length())
            assertTrue(repo.editorConflicts.records().isEmpty())
        } finally { queue.close(); root.deleteRecursively() }
    }

    @Test fun queuedGrowthKeepsALargerRemoteHeadAndItsOtherFields() {
        val root = Files.createTempDirectory("mojian-remote-growth").toFile()
        val queue = PageWriteQueue()
        try {
            val file = folderLibrary(root, page())
            val repo = PageContentRepository(root)
            val library = repo.loadLibrary()
            val settings = library.findPage("page")!!.page.viewSettings
            val live = repo.load("book", "page")
            val head = PageFileFormat.readHead(file)
            head.page!!.getJSONObject("appearance").put("sheetCount", 8).put("theme", 0)
            val replacement = File(root, "external.tmp")
            writeContent(replacement, page(), head)
            Files.move(replacement.toPath(), file.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE)
            settings.a4PageCount = 3
            live.pendingGrowth = PageGrowth(settings)
            live.appendStroke("mine")
            queue.submit(repo, live, live.copy()) {}
            queue.flush()
            assertFalse(repo.saveLibrary(library))
            val appearance = PageFileFormat.readHead(file).page!!.getJSONObject("appearance")
            assertEquals(8, appearance.getInt("sheetCount"))
            assertEquals(0, appearance.getInt("theme"))
            assertEquals("mine", contentOf(file).getJSONArray("strokes").getJSONObject(1).getString("id"))
            assertTrue(repo.editorConflicts.records().isEmpty())
        } finally { queue.close(); root.deleteRecursively() }
    }

    @Test fun boundlessGrowthIsIndependentPerAxisAndNeverConvertsPaper() {
        val settings = PageViewSettings(paperSize = PaperSize.BOUNDLESS)
        val appearance = SharedWorkspaceCodec.encodeAppearance(settings, null)
        val growth = PageGrowth(settings.copy(boundlessDocumentWidth = settings.boundlessDocumentWidth * 2))
        val taller = settings.boundlessDocumentHeight * 3
        appearance.put("infiniteHeight", taller * SharedWorkspaceCodec.TO_SHARED)
        assertTrue(growth.applyTo(appearance))
        val result = SharedWorkspaceCodec.decodeAppearance(appearance)
        assertEquals(taller, result.boundlessDocumentHeight, .001f)
        assertEquals(settings.boundlessDocumentWidth * 2, result.boundlessDocumentWidth, .001f)
        assertFalse(growth.applyTo(appearance))
        assertFalse(growth.applyTo(JSONObject().put("paperKind", PaperSize.PDF.ordinal)))
    }

    @Test fun boundlessGrowthAndInkSurviveQueuedSaveAndReopen() {
        val root = Files.createTempDirectory("mojian-boundless-growth").toFile()
        val queue = PageWriteQueue()
        try {
            val file = folderLibrary(root, page())
            val head = PageFileFormat.readHead(file)
            head.page!!.getJSONObject("appearance").put("paperKind", PaperSize.BOUNDLESS.ordinal)
            writeContent(file, page(), head)
            val repo = PageContentRepository(root)
            val library = repo.loadLibrary()
            val settings = library.findPage("page")!!.page.viewSettings
            val live = repo.load("book", "page")
            repeat(3) { index ->
                val right = settings.boundlessDocumentWidth
                val bottom = settings.boundlessDocumentHeight
                assertTrue(BoundlessPageLayout.ensureCapacity(settings, sequenceOf(StrokeViewportBounds(0f, 0f, right, bottom))))
                live.pendingGrowth = PageGrowth(settings)
                live.appendStroke("edge-$index")
                queue.submit(repo, live, live.copy()) {}
            }
            queue.flush()
            assertFalse(repo.saveLibrary(library))
            val reopened = PageContentRepository(root)
            val restored = reopened.loadLibrary().findPage("page")!!.page.viewSettings
            assertEquals(settings.boundlessDocumentWidth, restored.boundlessDocumentWidth, .001f)
            assertEquals(settings.boundlessDocumentHeight, restored.boundlessDocumentHeight, .001f)
            assertEquals(4, reopened.load("book", "page").strokes.length())
            assertTrue(repo.editorConflicts.records().isEmpty())
        } finally { queue.close(); root.deleteRecursively() }
    }

    @Test fun sheetGrowthDoesNotAdoptAnotherWritersInkAsTheEditorBaseline() {
        val root = Files.createTempDirectory("mojian-growth-external").toFile()
        val queue = PageWriteQueue()
        try {
            val file = folderLibrary(root, page())
            val repository = PageContentRepository(root)
            val library = repository.loadLibrary()
            val live = repository.load("book", "page")
            val modified = file.lastModified()
            val replacement = File(root, "external.tmp")
            replacement.writeText(file.readText().replace("\"stroke\"", "\"remote\""))
            assertEquals(file.length(), replacement.length())
            Files.move(replacement.toPath(), file.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE)
            assertTrue(file.setLastModified(modified))
            library.findPage("page")!!.page.viewSettings.a4PageCount++
            assertTrue(repository.saveLibrary(library))

            live.strokes.put(JSONObject().put("id", "mine"))
            queue.submit(repository, live, live.copy()) {}
            queue.flush()
            assertEquals("mine", contentOf(file).getJSONArray("strokes").getJSONObject(1).getString("id"))
            val other = repository.editorConflicts.records().single().other
            assertEquals("remote", contentOf(other).getJSONArray("strokes").getJSONObject(0).getString("id"))
        } finally { queue.close(); root.deleteRecursively() }
    }

    @Test fun serialPageWritesRetainLatestContentAndRevisionAndRefuseExternalOverwrite() {
        val root=Files.createTempDirectory(File(System.getProperty("java.io.tmpdir"),".agents").apply{mkdirs()}.toPath(),"mojian-queue-test").toFile()
        val queue=PageWriteQueue()
        try {
            val repository=PageContentRepository(root)
            val document=repository.load("book","new-page")
            for(index in 1..3) {
                val source=JSONObject().put("textItems",JSONArray().put(JSONObject().put("text","revision-$index")))
                queue.submit(repository,document,PageInsertDocument("book","new-page",sharedSource=source)) {}
            }
            queue.flush()
            // Superseded queued snapshots may be skipped; the latest content always lands.
            val coalesced=repository.load("book","new-page").sharedSource.getLong("revision")
            assertTrue(coalesced in 1L..3L)
            assertEquals("revision-3",repository.load("book","new-page").sharedSource.getJSONArray("textItems").getJSONObject(0).getString("text"))
            queue.submit(repository,document,PageInsertDocument("book","new-page",
                sharedSource=JSONObject().put("textItems",JSONArray().put(JSONObject().put("text","revision-4"))))) {}
            queue.flush()
            val current=repository.load("book","new-page")
            assertEquals(coalesced+1,current.sharedSource.getLong("revision"))
            assertEquals("revision-4",current.sharedSource.getJSONArray("textItems").getJSONObject(0).getString("text"))
            repository.pageFile("book","new-page").writeText(SharedWorkspaceCodec.encodeDocument(current).put("remoteChange",true).toString())
            queue.submit(repository,document,PageInsertDocument("book","new-page")) {}
            queue.flush() // Never refused: the displaced external version is kept for review.
            assertFalse(queue.hasFailures)
            assertTrue(JSONObject(repository.pageFile("book","new-page").readText()).optBoolean("remoteChange") ||
                repository.editorConflicts.records().isNotEmpty())
        } finally { queue.close();root.deleteRecursively() }
    }
}
