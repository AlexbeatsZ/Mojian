package com.meta.inklab

import java.io.File
import java.nio.file.Files
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class FolderRootPageTest {
    @Test fun topFolderPagesRoundTripRenameMoveAndKeepContent() {
        val root = Files.createTempDirectory(File(System.getProperty("java.io.tmpdir"), ".agents").apply { mkdirs() }.toPath(), "mojian-root-pages").toFile()
        try {
            FolderLibraryFixture.copyTo(root)
            val repository = PageContentRepository(root)
            val library = repository.loadLibrary()
            val book = library.activeNotebook()
            val child = book.sections.first()
            assertTrue(library.selectManagementFolder(book.id))
            val page = NotePage("direct-test", "直接页面")
            library.findFolder(book.id)!!.mutablePages() += page
            assertTrue(library.openPage(page.id))
            repository.saveLibrary(library)
            assertEquals(File(root, "${book.title}/直接页面.mojian"), repository.pageFile(book.id, page.id))
            val document = repository.load(book.id, page.id)
            document.sharedSource.put("textItems", JSONArray().put(JSONObject().put("id", "root-text").put("text", "direct content")))
            repository.save(document)
            assertTrue(library.movePageToFolder(page.id, child.id))
            repository.saveLibrary(library)
            assertTrue(library.movePageToFolder(page.id, book.id))
            book.title = "改名文件夹"
            assertTrue(book.renamePage(book.id, page.id, "改名页面"))
            repository.saveLibrary(library)
            val reread = PageContentRepository(root)
            val loadedLibrary = reread.loadLibrary()
            val loaded = loadedLibrary.activeNotebook()
            assertEquals(page.id, loaded.rootPagesSection()!!.pages.single().id)
            assertEquals(File(root, "改名文件夹/改名页面.mojian"), reread.pageFile(book.id, page.id))
            assertEquals("direct content", reread.load(book.id, page.id).sharedSource.getJSONArray("textItems").getJSONObject(0).getString("text"))
            assertFalse(File(root, "改名文件夹/改名文件夹").exists())
            assertEquals(listOf(book.id, child.id), loadedLibrary.folders().map { it.id })
            val copied = checkNotNull(loadedLibrary.copyPageToFolder(page.id, book.id))
            assertNotNull(loaded.deletePage(book.id, copied.id))
        } finally { root.deleteRecursively() }
    }
}
