package com.meta.inklab

/** Stable page and folder IDs identify targets throughout the library. */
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
    val pageId = link.pageId ?: return selectManagementFolder(link.sectionId)
    val target = findPage(pageId) ?: return false
    selectedFolderId = target.folder.id
    return openPage(pageId)
}
