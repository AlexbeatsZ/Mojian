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

internal data class NavigationDropTarget(val row: NavigationRowTag, val after: Boolean, val insideFolder: Boolean) {
    fun pageDestination(source: PageRowTag): PageDropDestination? {
        return when (row) {
            is SectionRowTag -> PageDropDestination.IntoFolder(row.sectionId)
            is PageRowTag -> if (row.pageId == source.pageId) null
                else PageDropDestination.AdjacentPage(row.sectionId, row.pageId, after)
        }
    }

    companion object {
        fun hit(row: NavigationRowTag, x: Float, y: Float, left: Int, top: Int, right: Int, bottom: Int): NavigationDropTarget? {
            if (x < left || x >= right || y < top || y >= bottom) return null
            val fraction = (y - top) / (bottom - top)
            return NavigationDropTarget(row, fraction >= .5f, fraction in 0.25f..0.75f)
        }
    }
}

internal sealed interface PageDropDestination {
    fun move(library: NotebookLibrary, source: PageRowTag): Boolean

    data class IntoFolder(val sectionId: String) : PageDropDestination {
        override fun move(library: NotebookLibrary, source: PageRowTag): Boolean =
            library.movePageToFolder(source.pageId, sectionId)
    }

    data class AdjacentPage(val sectionId: String, val pageId: String, val after: Boolean) : PageDropDestination {
        override fun move(library: NotebookLibrary, source: PageRowTag): Boolean =
            library.movePageToFolder(source.pageId, sectionId, pageId, after)
    }
}
