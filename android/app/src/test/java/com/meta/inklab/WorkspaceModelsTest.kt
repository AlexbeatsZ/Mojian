package com.meta.inklab

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkspaceModelsTest {
    @Test
    fun selectingAndCreatingFoldersKeepTheOpenPage() {
        val library = NotebookLibrary.sample()
        val before = library.captureLocation()
        val root = checkNotNull(library.addFolder(null, "Projects"))
        var parent = root
        repeat(15) { depth -> parent = checkNotNull(library.addFolder(parent, "Level $depth")) }

        assertTrue(library.selectManagementFolder(parent))
        assertEquals(before, library.captureLocation())
        assertEquals(16, library.findFolder(parent)?.path?.size)
        assertTrue(library.findFolder(parent)?.pages?.isEmpty() == true)

        val restored = checkNotNull(NotebookLibrary.fromJson(library.toJsonString()))
        assertEquals(parent, restored.selectedFolderId)
        assertEquals(before, restored.captureLocation())
    }

    @Test
    fun deletingTheLastTopFolderRoundTripsAnEmptyLibrary() {
        val library = NotebookLibrary.sample()
        checkNotNull(library.deleteFolder(library.activeNotebookId))
        library.clearOpenPage()

        val restored = checkNotNull(NotebookLibrary.fromJson(library.toJsonString()))
        assertTrue(restored.folders().isEmpty())
        assertTrue(restored.captureLocation().pageId.isEmpty())
        assertNull(restored.deleteFolder("missing"))
    }

    @Test
    fun movingAndCopyingFoldersFollowIdsAndKeepIndependentContents() {
        val library = NotebookLibrary.sample()
        val top = library.activeNotebookId
        val adjacent = checkNotNull(library.addFolder(null, "Projects"))
        assertTrue(library.moveFolder("section-notein", adjacent))
        assertEquals(adjacent, library.findPage("page-format")?.folder?.notebook?.id)

        val copy = checkNotNull(library.copyFolder("section-notein", top))
        val copiedFolder = checkNotNull(library.findFolder(copy.id))
        assertNotEquals("section-notein", copiedFolder.id)
        assertTrue(copy.pages.all { (source, target) -> source.page.id != target.id })
        copiedFolder.rename("Copy")
        assertEquals("Notein 兼容", library.findFolder("section-notein")?.title)
    }

    @Test
    fun persistedLibraryKeepsManualOrderNamesAndCollapsedDescendants() {
        val library = NotebookLibrary.sample()
        checkNotNull(library.findFolder("section-ink")).rename("笔迹")
        checkNotNull(library.findFolder("section-product")).expanded = false
        assertTrue(library.movePageToFolder("page-flow", "section-product", "page-overview", after = false))
        checkNotNull(library.findFolder("section-product")).expanded = false

        val restored = checkNotNull(NotebookLibrary.fromJson(library.toJsonString()))
        assertEquals("笔迹", restored.findFolder("section-ink")?.title)
        assertFalse(checkNotNull(restored.findFolder("section-product")).expanded)
        assertEquals(listOf("page-flow", "page-overview"), restored.findFolder("section-product")?.pages?.map { it.id })
    }

    @Test
    fun crossFolderManualOrderAndDeletionAffectOnlyTheTargetPage() {
        val library = NotebookLibrary.sample()
        val destination = checkNotNull(library.findFolder("section-study"))
        assertTrue(library.openPage("page-reading"))
        val before = library.captureLocation()

        assertTrue(library.movePageToFolder("page-flow", destination.id, "page-reading", after = false))
        assertEquals(listOf("page-flow", "page-reading"), destination.pages.map { it.id })
        assertEquals(before, library.captureLocation())
        assertEquals("page-flow", destination.notebook.deletePage(destination.id, "page-flow")?.id)
        assertNull(library.findPage("page-flow"))
        assertEquals(before, library.captureLocation())
    }
}
