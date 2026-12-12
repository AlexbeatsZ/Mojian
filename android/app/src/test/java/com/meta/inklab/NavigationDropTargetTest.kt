package com.meta.inklab

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NavigationDropTargetTest {
    private val source = PageRowTag("book-source", "section-source", "page-source")
    private val sibling = PageRowTag(source.notebookId, source.sectionId, "page-sibling")

    @Test
    fun pageHalvesResolveBeforeAndAfterUsingOnlyTheHitRow() {
        assertEquals(PageDropDestination.AdjacentPage(sibling.sectionId, sibling.pageId, false),
            hit(sibling, y = 27f)?.pageDestination(source))
        assertEquals(PageDropDestination.AdjacentPage(sibling.sectionId, sibling.pageId, true),
            hit(sibling, y = 28f)?.pageDestination(source))
        assertNull(hit(sibling, x = 4f))
        assertNull(hit(sibling, x = 191f))
        assertNull(hit(sibling, y = 9f))
        assertNull(hit(sibling, y = 46f))
        assertNull(hit(source)?.pageDestination(source))
        assertEquals(PageDropDestination.AdjacentPage(sibling.sectionId, sibling.pageId, false),
            hit(sibling.copy(notebookId = "book-active"))?.pageDestination(source))
        assertEquals(PageDropDestination.IntoFolder("section-foreign"),
            hit(SectionRowTag("book-active", "section-foreign"))?.pageDestination(source))
    }

    @Test
    fun emptyAndTopFoldersAcceptPagesWithoutUsingTheActiveNotebook() {
        val outgoing = SectionNode(source.sectionId, "Source", mutableListOf(NotePage(source.pageId, "Page")))
        val empty = SectionNode("section-empty", "Empty")
        val owner = NotebookWorkspace(source.notebookId, "Inactive", mutableListOf(outgoing, empty))
        val active = NotebookWorkspace("book-active", "Active", mutableListOf())
        val library = NotebookLibrary(mutableListOf(active, owner))

        val intoEmpty = hit(SectionRowTag(owner.id, empty.id))?.pageDestination(source)
        assertEquals(PageDropDestination.IntoFolder(empty.id), intoEmpty)
        assertTrue(intoEmpty!!.move(library, source))
        assertEquals(listOf(source.pageId), empty.pages.map { it.id })
        assertTrue(outgoing.pages.isEmpty())

        val fromEmpty = source.copy(sectionId = empty.id)
        val intoTop = hit(SectionRowTag(owner.id, owner.id), y = 42f)?.pageDestination(fromEmpty)
        assertEquals(PageDropDestination.IntoFolder(owner.id), intoTop)
        assertTrue(intoTop!!.move(library, fromEmpty))
        assertEquals(source.pageId, owner.rootPagesSection()?.pages?.single()?.id)
        assertTrue(empty.pages.isEmpty())
        assertEquals(active.id, library.activeNotebookId)
    }

    @Test
    fun adjacentDropsReorderWithinAFolderAndAdoptAnotherPagesFolder() {
        val first = NotePage(source.pageId, "First")
        val second = NotePage(sibling.pageId, "Second")
        val from = SectionNode(source.sectionId, "Source", mutableListOf(first, second))
        val foreign = NotePage("page-foreign", "Other page")
        val to = SectionNode("section-target", "Destination", mutableListOf(foreign))
        val notebook = NotebookWorkspace(source.notebookId, "Owner", mutableListOf(from, to))

        val library = NotebookLibrary(mutableListOf(notebook))
        assertTrue(hit(sibling, y = 42f)!!.pageDestination(source)!!.move(library, source))
        assertEquals(listOf(second.id, first.id), from.pages.map { it.id })
        val target = PageRowTag(source.notebookId, to.id, foreign.id)
        assertTrue(hit(target, y = 12f)!!.pageDestination(source)!!.move(library, source))
        assertEquals(listOf(second.id), from.pages.map { it.id })
        assertEquals(listOf(first.id, foreign.id), to.pages.map { it.id })
    }

    private fun hit(row: NavigationRowTag, x: Float = 60f, y: Float = 20f) =
        NavigationDropTarget.hit(row, x, y, left = 5, top = 10, right = 191, bottom = 46)
}
