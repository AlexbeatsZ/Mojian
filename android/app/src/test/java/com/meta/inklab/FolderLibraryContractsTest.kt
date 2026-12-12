package com.meta.inklab

import java.io.File
import java.io.IOException
import java.nio.file.Files
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class FolderLibraryContractsTest {
    @Test fun generatedNamesFitFilesBackupsAndSync() = withRoot { root ->
        val fixture = JSONObject(javaClass.getResource("/fixtures/folder-library.json")!!.readText())
        for (item in SharedWorkspaceCodec.items(fixture.getJSONArray("names"))) {
            assertEquals(item.getString("name"), FolderNames.storable(item.getString("title")))
        }
        val folder = FolderLibrary(root)
        for (item in SharedWorkspaceCodec.items(fixture.getJSONArray("generatedPaths"))) {
            val text = item.getString("text")
            val title = text.repeat(item.getInt("repeat"))
            val suffix = item.getString("suffix")
            val expected = item.getJSONArray("expectedStemRepeats")
            val taken = mutableSetOf<String>()
            repeat(expected.length()) { index ->
                val name = FolderNames.unique(FolderNames.storable(title), suffix, taken)
                assertTrue(FolderNames.represents(name, title, suffix))
                assertEquals(text.repeat(expected.getInt(index)) + (if (index == 0) "" else " (${index + 1})") + suffix, name)
                val relative = "Book/$name"
                assertTrue(NativeSyncFiles.validPath(relative))
                val file = File(root, relative)
                folder.atomicWrite(file) { it.write("old") }
                folder.atomicWrite(file) { it.write("new") }
                assertEquals("old", folder.previousFile(file).readText())
                assertEquals("new", file.readText())
            }
        }
        assertFalse(FolderNames.represents("note (999999999999).mojian", "note", ".mojian"))
        assertTrue(FolderNames.represents("note (999999999999).mojian", "note (999999999999)", ".mojian"))
    }

    @Test fun overlongTreeFailsBeforeAnyDeletion() = withRoot { root ->
        val original = File(root, "Book/Keep.mojian")
        val folder = FolderLibrary(root)
        val bytes = PageFileFormat.compose("keep", "a0", JSONObject(), JSONObject()).toString()
        folder.atomicWrite(original) { it.write(bytes) }
        val library = folder.read()
        val notebook = library.getJSONArray("notebooks").getJSONObject(0)
        var descendants = JSONArray()
        for (n in 8 downTo 0) {
            descendants = JSONArray().put(JSONObject().put("id", "section-$n").put("title", "x".repeat(120))
                .put("pages", JSONArray()).put("children", descendants))
        }
        notebook.put("sections", descendants)

        assertThrows(IllegalStateException::class.java) { folder.apply(library) }
        assertEquals(bytes, original.readText())
        assertFalse(File(original.parentFile, "x".repeat(120)).exists())
    }

    @Test fun externalCopyOwnsImagesAttachmentsAndItsOwnPdfAfterReload() = withRoot { root ->
        val folder = FolderLibrary(root)
        val owner = "page-original"
        val originals = mapOf("preview.png" to "preview", "original.png" to "source", "file.bin" to "attachment", "source.pdf" to "pdf")
        originals.forEach { (name, value) ->
            File(folder.assetDirectory(owner), name).apply { parentFile!!.mkdirs(); writeText(value) }
        }
        val pdf = JSONObject().put("sourceOwnerPageId", owner).put("sourceAssetName", "source.pdf")
            .put("pageNumber", 1).put("widthPoints", 720).put("heightPoints", 960)
        val content = JSONObject().put("objects", JSONArray()
            .put(JSONObject().put("assetName", "preview.png").put("sourceAssetName", "original.png"))
            .put(JSONObject().put("assetName", "file.bin"))).put("futureField", "kept")
        val original = File(root, "Book/Original.mojian")
        folder.atomicWrite(original) { it.write(PageFileFormat.compose(owner, "a0", JSONObject().put("pdfPage", pdf), content).toString()) }
        folder.read()
        val copy = original.copyTo(File(original.parentFile, "A-Copy.mojian"))
        folder.read()

        val head = PageFileFormat.readHead(copy)
        val copyId = head.id!!
        assertNotEquals(owner, copyId)
        assertEquals(owner, PageFileFormat.readHead(original).id)
        assertEquals(copyId, head.page!!.getJSONObject("pdfPage").getString("sourceOwnerPageId"))
        originals.forEach { (name, value) ->
            assertEquals(value, File(folder.assetDirectory(copyId), name).readText())
            assertEquals(value, File(folder.assetDirectory(owner), name).readText())
        }
        assertEquals("kept", JSONObject(copy.readText()).getJSONObject("content").getString("futureField"))
        assertEquals(copy, FolderLibrary(root).let { it.read(); it.pagePath(copyId) })
    }

    @Test fun externalPdfCopyKeepsSharedOwnerAndCopiesObjectSource() = withRoot { root ->
        val folder = FolderLibrary(root)
        val owner = "page-source-owner"
        val original = File(root, "Book/Original.mojian")
        File(folder.assetDirectory(owner), "source.pdf").apply { parentFile!!.mkdirs(); writeText("shared PDF") }
        val metadata = JSONObject().put("pdfPage", JSONObject().put("sourceOwnerPageId", owner).put("sourceAssetName", "source.pdf"))
        val content = JSONObject().put("objects", JSONArray().put(JSONObject().put("sourceAssetName", "source.pdf")))
        folder.atomicWrite(original) { it.write(PageFileFormat.compose("original", "a0", metadata, content).toString()) }
        folder.read()
        val copy = original.copyTo(File(original.parentFile, "A-Copy.mojian"))
        folder.read()

        val head = PageFileFormat.readHead(copy)
        assertNotEquals("original", head.id)
        assertEquals(owner, head.page!!.getJSONObject("pdfPage").getString("sourceOwnerPageId"))
        assertEquals("shared PDF", File(folder.assetDirectory(head.id!!), "source.pdf").readText())
        assertEquals("shared PDF", File(folder.assetDirectory(owner), "source.pdf").readText())
    }

    @Test fun corruptedAdoptedPageRecoversIdentityWithPendingReceiptAndOtherCopies() = withRoot { root ->
        val folder = FolderLibrary(root)
        val id = "page-original"
        val original = File(root, "Book/Z-Original.mojian")
        val pdf = JSONObject().put("sourceOwnerPageId", id).put("sourceAssetName", "source.pdf")
        val bytes = PageFileFormat.compose(id, "a0", JSONObject().put("pdfPage", pdf), JSONObject()).toString()
        folder.atomicWrite(original) { it.write(bytes) }
        File(folder.assetDirectory(id), "source.pdf").apply { parentFile!!.mkdirs(); writeText("original source") }
        folder.read()
        val copies = listOf("A", "B", "C").map { original.copyTo(File(original.parentFile, "$it.mojian")) }
        folder.read()
        val newIds = copies.map { PageFileFormat.readHead(it).id!! }
        assertEquals(4, (newIds + id).toSet().size)
        assertEquals(id, PageFileFormat.readHead(original).id)
        copies.zip(newIds).forEach { (file, copyId) ->
            val previous = PageFileFormat.readHead(folder.previousFile(file))
            assertEquals(copyId, previous.id)
            assertEquals(copyId, previous.page!!.getJSONObject("pdfPage").getString("sourceOwnerPageId"))
        }

        val damaged = copies.first()
        val damagedId = newIds.first()
        val receipt = File(root, ".mojian/duplicate-adoption/$damagedId").apply { mkdirs() }
        File(receipt, "page-path").writeText("Book/A.mojian")
        File(receipt, "original.mojian").writeText(bytes)
        damaged.writeText("{")

        // A second copy was interrupted between publishing its valid previous and current files.
        val interrupted = copies[1]
        val interruptedId = newIds[1]
        val interruptedReceipt = File(root, ".mojian/duplicate-adoption/$interruptedId").apply { mkdirs() }
        File(interruptedReceipt, "page-path").writeText("Book/B.mojian")
        File(interruptedReceipt, "original.mojian").writeText(bytes)
        interrupted.copyTo(File(interruptedReceipt, "page.mojian"))
        interrupted.writeText(bytes)
        val reopened = FolderLibrary(root)
        reopened.read()

        assertEquals(damaged, reopened.pagePath(damagedId))
        assertEquals("original source", File(reopened.assetDirectory(damagedId), "source.pdf").readText())
        assertFalse(receipt.exists())
        assertEquals(interruptedId, PageFileFormat.readHead(interrupted).id)
        assertEquals("original source", File(reopened.assetDirectory(interruptedId), "source.pdf").readText())
        assertFalse(interruptedReceipt.exists())
        assertEquals((newIds + id).toSet(), reopened.index.pages.keys)
    }

    @Test fun interruptedReceiptPreservesExternallyReplacedPageAndArchivesStaleBackup() = withRoot { root ->
        val folder = FolderLibrary(root)
        val id = "page-00000000000000000000000000000001"
        val current = File(root, "Book/Copy.mojian")
        val external = PageFileFormat.compose("external-page", "a0", JSONObject(), JSONObject()).toString()
        folder.atomicWrite(current) { it.write(external) }
        val backup = folder.previousFile(current)
        backup.parentFile!!.mkdirs()
        backup.writeText(PageFileFormat.compose(id, "a0", JSONObject(), JSONObject()).toString())
        val receipt = File(root, ".mojian/duplicate-adoption/$id").apply { mkdirs() }
        File(receipt, "page-path").writeText("Book/Copy.mojian")
        File(receipt, "page.mojian").writeText(backup.readText())
        File(receipt, "original.mojian").writeText(PageFileFormat.compose("page-original", "a0", JSONObject(), JSONObject()).toString())
        File(receipt, "previous.mojian").writeText(external)
        File(folder.assetDirectory(id), "image.png").apply { parentFile!!.mkdirs(); writeText("staged bytes") }

        folder.read()
        assertEquals(external, current.readText())
        assertEquals(external, backup.readText())
        assertEquals("staged bytes", File(root, ".mojian/duplicate-recovery/$id/published-assets/image.png").readText())
        assertEquals(id, PageFileFormat.readHead(File(root, ".mojian/duplicate-recovery/$id/unpublished-backup.mojian")).id)
    }

    @Test fun incompleteAssetClosureKeepsTheOldIdAndRetries() = withRoot { root ->
        val folder = FolderLibrary(root)
        val originalId = "page-original"
        val original = File(root, "Book/Original.mojian")
        val content = JSONObject().put("objects", JSONArray().put(JSONObject().put("assetName", "missing.png")))
        val metadata = JSONObject().put("appearance", SharedWorkspaceCodec.encodeAppearance(PageViewSettings(), null))
        folder.atomicWrite(original) { it.write(PageFileFormat.compose(originalId, "a0", metadata, content).toString()) }
        folder.read()
        val copy = original.copyTo(File(original.parentFile, "A-Copy.mojian"))
        val committed = folder.read()
        assertEquals(originalId, PageFileFormat.readHead(copy).id)
        val scan = NativeSyncHashCache()
        val scanned = scan.scan(root)
        assertTrue("Book/Original.mojian" in scanned)
        assertFalse("Book/A-Copy.mojian" in scanned)
        assertTrue(scan.failures.getValue("Book/A-Copy.mojian").contains("missing.png"))
        assertEquals(original, folder.pagePath(originalId))
        assertEquals(setOf(originalId), folder.index.pages.keys)
        val candidate = SharedWorkspaceCodec.decodeLibrary(committed)
        val book = candidate.activeNotebook()
        fun persist() = folder.apply(SharedWorkspaceCodec.encodeLibrary(candidate, committed))
        assertNotNull(candidate.addFolder(book.id, "Unrelated"))
        persist()
        assertTrue(File(root, "Book/Unrelated").isDirectory)
        book.title = "Rejected folder rename"
        val rename = assertThrows(IllegalStateException::class.java) { persist() }
        assertTrue(rename.message.orEmpty().contains("文件夹有复制页等待附件同步"))
        book.title = "Book"
        checkNotNull(book.deletePage(book.id, originalId))
        val deletion = assertThrows(IllegalStateException::class.java) { persist() }
        assertTrue(deletion.message.orEmpty().contains("该页有副本等待附件同步"))
        assertTrue(original.isFile)
        assertEquals(originalId, PageFileFormat.readHead(copy).id)
        File(folder.assetDirectory(originalId), "missing.png").apply { parentFile!!.mkdirs(); writeText("present") }
        assertTrue(folder.deferredDuplicateReady())
        folder.read()
        assertTrue("Book/A-Copy.mojian" in scan.scan(root))
        val copyId = PageFileFormat.readHead(copy).id!!
        assertNotEquals(originalId, copyId)
        assertEquals("present", File(folder.assetDirectory(copyId), "missing.png").readText())
    }

    @Test fun scanRejectsIncompleteAdoptionAndRereadPreservesUnpublishedAssets() = withRoot { root ->
        val folder = FolderLibrary(root)
        val id = "page-00000000000000000000000000000001"
        val receipt = File(root, ".mojian/duplicate-adoption/$id").apply { mkdirs() }
        val assets = folder.assetDirectory(id).apply { mkdirs() }
        File(assets, "unpublished.png").writeText("orphan")
        assertThrows(IOException::class.java) { NativeSyncHashCache().scan(root) }
        folder.read()
        assertFalse(receipt.exists())
        assertFalse(assets.exists())
        assertEquals("orphan", File(root, ".mojian/duplicate-recovery/$id/published-assets/unpublished.png").readText())
        assertTrue(NativeSyncHashCache().scan(root).keys.none { it.contains(id) })
    }

    @Test fun pendingAdoptionBlocksWritesThroughAnExistingRepositoryUntilReload() = withRoot { root ->
        val repo = PageContentRepository(root)
        val seed = SharedWorkspaceCodec.encodeLibrary(NotebookLibrary.sample(), JSONObject().put("version", 2))
        repo.folder.apply(seed)
        val book = repo.loadLibrary().activeNotebook()
        val page = book.allSections().first { it.pages.isNotEmpty() }.pages.first()
        val live = repo.load(book.id, page.id)
        val source = repo.pageFile(book.id, page.id)
        val original = source.readBytes()
        val id = "page-00000000000000000000000000000001"
        val receipt = File(root, ".mojian/duplicate-adoption/$id").apply { mkdirs() }
        assertThrows(IOException::class.java) { repo.save(live) }
        assertThrows(IOException::class.java) { repo.writeAsset(book.id, page.id, "blocked.dat") { it.write(1) } }
        assertArrayEquals(original, source.readBytes())
        assertTrue(receipt.isDirectory)
        assertNull(LocalMutationEpoch.forWorkspace(root).capture())

        repo.loadLibrary()
        assertFalse(receipt.exists())
        repo.save(repo.load(book.id, page.id))
        assertTrue(repo.writeAsset(book.id, page.id, "ready.dat") { it.write(1) }.isFile)
    }

    @Test fun movingAndCopyingAcrossTopFoldersPreservesPageAndDescriptorData() = withRoot { root ->
        val source = File(root, "Top/Page.mojian")
        val sourcePdf = JSONObject().put("sourceOwnerPageId", "page").put("sourceAssetName", "sample.pdf")
            .put("pdfFuture", "unknown")
        val appearance = JSONObject().put("appearanceFuture", "unknown")
        val meta = JSONObject().put("appearance", appearance).put("pdfPage", sourcePdf).put("headFuture", 4)
        val content = JSONObject().put("documentFuture", "unknown")
        val folder = FolderLibrary(root)
        folder.atomicWrite(source) { it.write(PageFileFormat.compose("page", "a0", meta, content).toString()) }
        File(root, "Top/.mojian-folder.json").writeText("""{"version":3,"id":"top","sortKey":"a0","descriptorFuture":"unknown"}""")
        File(root, "Top/Child").mkdir()
        File(root, "Other").mkdir()
        File(folder.assetDirectory("page"), "sample.pdf").apply { parentFile!!.mkdirs(); writeText("source bytes") }
        val repository = PageContentRepository(root)
        val library = repository.loadLibrary()
        val other = library.folders().single { it.label == "Other" }
        val child = library.folders().single { it.label == "Top / Child" }

        assertFalse(library.moveFolder("top", child.id))
        assertTrue(library.openPage("page"))
        val location = library.captureLocation()
        assertTrue(library.moveFolder("top", other.id))
        assertTrue(library.restoreLocation(location))
        assertEquals(other.id, library.captureLocation().notebookId)
        assertTrue(repository.saveLibrary(library))
        val moved = File(root, "Other/Top/Page.mojian")
        assertTrue(moved.isFile)
        assertEquals("unknown", JSONObject(File(moved.parentFile, FolderNames.DESCRIPTOR).readText()).getString("descriptorFuture"))
        assertEquals(4, PageFileFormat.readHead(moved).page!!.getInt("headFuture"))
        assertEquals("unknown", PageFileFormat.readHead(moved).page!!.getJSONObject("appearance").getString("appearanceFuture"))
        assertEquals("unknown", PageFileFormat.readHead(moved).page!!.getJSONObject("pdfPage").getString("pdfFuture"))
        assertEquals("unknown", JSONObject(moved.readText()).getJSONObject("content").getString("documentFuture"))

        val copy = library.copyFolder("top", null)!!
        val copiedPageId = copy.pages.single().second.id
        val staged = File(root, ".mojian/pending-copy-assets/$copiedPageId")
        repository.copyPageData(other.id, "page", copy.id, copiedPageId, stagedAssets = staged)
        assertTrue(repository.saveLibrary(library, copy.metadataSources, mapOf(copiedPageId to staged)))
        val copiedPage = File(root, "Top/Page.mojian")
        assertEquals(copy.id, repository.loadLibrary().findPage(copiedPageId)?.folder?.notebook?.id)
        assertNotEquals("page", PageFileFormat.readHead(copiedPage).id)
        assertEquals(copiedPageId, PageFileFormat.readHead(copiedPage).page!!.getJSONObject("pdfPage").getString("sourceOwnerPageId"))
        assertEquals("source bytes", File(folder.assetDirectory(copiedPageId), "sample.pdf").readText())
        assertEquals("source bytes", File(folder.assetDirectory("page"), "sample.pdf").readText())
        assertEquals("unknown", JSONObject(copiedPage.readText()).getJSONObject("content").getString("documentFuture"))
        assertEquals("unknown", JSONObject(File(root, "Top/.mojian-folder.json").readText()).getString("descriptorFuture"))

        assertTrue(library.moveFolder(child.id, null))
        assertTrue(library.mergeFolder("top", other.id))
        assertTrue(repository.saveLibrary(library))
        assertTrue(File(root, "Child/.mojian-folder.json").isFile)
        assertEquals("page", PageFileFormat.readHead(File(root, "Other/Page.mojian")).id)
    }

    @Test fun anInterruptedDeletionOrRecreationRollsBackTheEmptyMarker() = withRoot { root ->
        val top = File(root, "Only Folder").apply { mkdir() }
        val folder = FolderLibrary(root)
        val initial = folder.read()
        val journal = FolderMutationJournal(root)
        assertThrows(IOException::class.java) {
            journal.run {
                journal.stage(top)
                EmptyFolderLibrary.recordDeletion(root, journal)
                throw IOException("interrupted delete")
            }
        }
        assertTrue(top.isDirectory)
        assertFalse(EmptyFolderLibrary.wasDeletedLocally(root))

        folder.apply(JSONObject().put("notebooks", JSONArray()))
        assertTrue(EmptyFolderLibrary.wasDeletedLocally(root))
        assertTrue(PageContentRepository(root).loadLibrary().notebooks.isEmpty())
        assertThrows(IOException::class.java) {
            journal.run {
                journal.createFolder(top)
                EmptyFolderLibrary.clear(root, journal)
                throw IOException("interrupted recreation")
            }
        }
        assertFalse(top.exists())
        assertTrue(EmptyFolderLibrary.wasDeletedLocally(root))

        folder.apply(initial)
        assertTrue(top.isDirectory)
        assertFalse(EmptyFolderLibrary.wasDeletedLocally(root))
    }

    private fun withRoot(test: (File) -> Unit) {
        val parent = File(System.getProperty("java.io.tmpdir"), ".agents").apply { mkdirs() }
        val root = Files.createTempDirectory(parent.toPath(), "mojian-contracts").toFile()
        try { test(root) } finally { root.deleteRecursively() }
    }
}
