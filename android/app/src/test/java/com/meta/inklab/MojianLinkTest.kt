package com.meta.inklab

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class MojianLinkTest {
    @Test fun sharedPredecessorsAndCanonicalLinksRoundTrip() {
        val fixture = JSONObject(javaClass.getResource("/fixtures/mojian-links.json")!!.readText())
        for (item in SharedWorkspaceCodec.items(fixture.getJSONArray("valid"))) {
            val link = MojianLink(item.getString("notebook"), item.getString("section"),
                if (item.isNull("page")) null else item.getString("page"))
            assertEquals(item.getString("canonical"), link.encode())
            assertEquals(link, MojianLink.parse(link.encode()))
            assertEquals(link, MojianLink.parse(item.getString("legacy")))
        }
        val invalid = fixture.getJSONArray("invalid")
        for (i in 0 until invalid.length()) assertNull(MojianLink.parse(invalid.getString(i)))
    }

    @Test fun staleFolderHintFindsPageInCurrentFolderAndRootAndSelectsEmptyFolder() {
        val original = SectionNode("original", "Original", mutableListOf(NotePage("page", "Page")))
        val destination = SectionNode("destination", "Destination")
        val notebook = NotebookWorkspace("book", "Book", mutableListOf(original, destination))
        val library = NotebookLibrary(mutableListOf(notebook))
        val link = MojianLink(notebook.id, original.id, "page")

        assertTrue(notebook.movePage(original.id, "page", destination.id))
        assertEquals(destination.id, notebook.pageLocation("page", original.id)?.first?.id)
        assertTrue(library.selectLink(link))
        assertEquals(destination.id, notebook.selectedPageSectionId)

        notebook.rootPagesSection(create = true)
        assertTrue(notebook.movePage(destination.id, "page", notebook.id))
        assertTrue(library.selectLink(link))
        assertEquals(notebook.id, notebook.selectedPageSectionId)
        assertEquals("page", notebook.selectedPageId)

        assertTrue(library.selectLink(MojianLink(notebook.id, destination.id)))
        assertEquals(destination.id, library.selectedFolderId)
        assertEquals("page", notebook.selectedPageId)
        assertFalse(library.selectLink(MojianLink(notebook.id, original.id, "deleted")))
        assertEquals(destination.id, library.selectedFolderId)
    }
}
