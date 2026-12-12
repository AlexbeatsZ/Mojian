package com.meta.inklab

import org.json.JSONObject

/** Device-local navigation stores identities and expansion flags without duplicating page content. */
object WorkspaceNavigationPreferences {
    fun encode(library: NotebookLibrary): String = JSONObject()
        .put("activeNotebookId", library.activeNotebookId)
        .put("selectedFolderId", library.selectedFolderId ?: JSONObject.NULL)
        .put("openPageId", library.captureLocation().pageId)
        .put("notebooks", JSONObject().apply {
            library.notebooks.forEach { notebook ->
                put(notebook.id, JSONObject().put("expanded", notebook.expanded)
                    .put("focusedSectionId", notebook.focusedSectionId ?: JSONObject.NULL)
                    .put("selectedPageSectionId", notebook.selectedPageSectionId)
                    .put("selectedPageId", notebook.selectedPageId)
                    .put("sections", JSONObject().apply {
                        notebook.allSections().forEach { put(it.id, it.expanded) }
                    }))
            }
        }).toString()

    fun restore(library: NotebookLibrary, text: String?) {
        val root = text?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return
        library.notebooks.forEach { notebook ->
            val state = root.optJSONObject("notebooks")?.optJSONObject(notebook.id) ?: return@forEach
            notebook.expanded = state.optBoolean("expanded", notebook.expanded)
            notebook.allSections().forEach { section ->
                val sections = state.optJSONObject("sections")
                if (sections?.has(section.id) == true) section.expanded = sections.getBoolean(section.id)
            }
            notebook.restoreLocation(WorkspaceLocation(
                notebook.id,
                state.optString("focusedSectionId").takeIf(String::isNotEmpty),
                state.optString("selectedPageSectionId"),
                state.optString("selectedPageId"),
            ))
        }
        library.selectNotebook(root.optString("activeNotebookId"))
        if (root.has("openPageId")) {
            val pageId = root.getString("openPageId")
            if (pageId.isEmpty() || !library.openPage(pageId)) library.clearOpenPage()
        }
        if (root.has("selectedFolderId")) {
            library.selectedFolderId = if (root.isNull("selectedFolderId")) null
                else root.getString("selectedFolderId").takeIf { library.findFolder(it) != null }
        } else {
            library.selectedFolderId = library.activeNotebook().focusedSectionId
                ?: library.activeNotebookId.takeIf(String::isNotEmpty)
        }
    }
}
