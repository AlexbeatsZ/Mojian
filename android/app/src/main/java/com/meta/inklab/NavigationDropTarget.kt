package com.meta.inklab

internal sealed interface NavigationRowTag {
    val notebookId: String
    val sectionId: String
}

internal data class SectionRowTag(
    override val notebookId: String,
    override val sectionId: String,
) : NavigationRowTag

internal data class PageRowTag(
    override val notebookId: String,
    override val sectionId: String,
    val pageId: String,
) : NavigationRowTag

internal data class NavigationDropTarget(val row: NavigationRowTag, val after: Boolean) {
    fun pageDestination(source: PageRowTag): PageDropDestination? {
        if (row.notebookId != source.notebookId) return null
        return when (row) {
            is SectionRowTag -> PageDropDestination.IntoFolder(row.sectionId)
            is PageRowTag -> if (row.pageId == source.pageId) null
                else PageDropDestination.AdjacentPage(row.sectionId, row.pageId, after)
        }
    }

    companion object {
        fun hit(row: NavigationRowTag, x: Float, y: Float, left: Int, top: Int, right: Int, bottom: Int): NavigationDropTarget? {
            if (x < left || x >= right || y < top || y >= bottom) return null
            return NavigationDropTarget(row, y >= top + (bottom - top) / 2f)
        }
    }
}

internal sealed interface PageDropDestination {
    fun move(notebook: NotebookWorkspace, source: PageRowTag): Boolean

    data class IntoFolder(val sectionId: String) : PageDropDestination {
        override fun move(notebook: NotebookWorkspace, source: PageRowTag): Boolean =
            notebook.movePage(source.sectionId, source.pageId, sectionId)
    }

    data class AdjacentPage(val sectionId: String, val pageId: String, val after: Boolean) : PageDropDestination {
        override fun move(notebook: NotebookWorkspace, source: PageRowTag): Boolean =
            notebook.movePageAdjacent(source.sectionId, source.pageId, sectionId, pageId, after)
    }
}
