package com.meta.inklab

/** Stable page IDs identify pages within a notebook; a section ID identifies a folder or hints at a page location. */
internal data class MojianLink(val notebookId: String, val sectionId: String, val pageId: String? = null) {
    fun encode(): String {
        val folder = "mojian://open/notebook/$notebookId/section/$sectionId"
        return if (pageId == null) folder else "$folder/page/$pageId"
    }

    companion object {
        private val id = "[A-Za-z0-9_-](?:[A-Za-z0-9._-]{0,237}[A-Za-z0-9_-])?"
        private val uri = Regex("mojian://(?:open/notebook|notebook)/($id)/section/($id)(?:/page/($id))?")

        fun parse(value: String?): MojianLink? {
            val match = value?.let(uri::matchEntire) ?: return null
            return MojianLink(match.groupValues[1], match.groupValues[2], match.groups[3]?.value)
        }
    }
}

internal fun NotebookLibrary.selectLink(link: MojianLink): Boolean {
    val notebook = notebooks.firstOrNull { it.id == link.notebookId } ?: return false
    val sectionId = if (link.pageId == null) link.sectionId
        else notebook.pageLocation(link.pageId, link.sectionId)?.first?.id ?: return false
    if (sectionId == notebook.id) notebook.focusNotebook()
    else if (!notebook.selectSection(sectionId)) return false
    if (link.pageId != null && !notebook.selectPage(sectionId, link.pageId)) return false
    selectNotebook(notebook.id)
    return true
}
