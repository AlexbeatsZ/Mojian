package com.meta.inklab

import org.json.JSONArray
import org.json.JSONObject

data class PdfPageInfo(
    val sourceOwnerPageId: String,
    val sourceAssetName: String,
    val renderedAssetName: String,
    val sourceDocumentName: String,
    val pageNumber: Int,
    val pageCount: Int,
    val widthPoints: Float,
    val heightPoints: Float,
)

data class NotePage(
    val id: String,
    var title: String,
    val subtitle: String = "刚刚",
    val viewSettings: PageViewSettings = PageViewSettings(),
    var pdfPage: PdfPageInfo? = null,
)

data class WorkspaceLocation(
    val notebookId: String,
    val focusedSectionId: String?,
    val selectedPageSectionId: String,
    val pageId: String,
)

data class SectionNode(
    val id: String,
    var title: String,
    val pages: MutableList<NotePage> = mutableListOf(),
    val children: MutableList<SectionNode> = mutableListOf(),
    var expanded: Boolean = true,
)

class NotebookWorkspace(
    val id: String,
    var title: String,
    val sections: MutableList<SectionNode>,
    var expanded: Boolean = true,
) {
    var focusedSectionId: String? = sections.firstOrNull { it.id != id }?.id
        private set

    val selectedSectionId: String
        get() = focusedSectionId ?: id

    var selectedPageSectionId: String = focusedSectionId.orEmpty()
        private set

    var selectedPageId: String = focusedSectionId?.let { findSection(it) }?.pages?.firstOrNull()?.id.orEmpty()
        private set

    fun allSections(): List<SectionNode> {
        val result = mutableListOf<SectionNode>()
        fun visit(nodes: List<SectionNode>) {
            for (node in nodes) {
                result += node
                visit(node.children)
            }
        }
        visit(sections)
        return result
    }

    fun section(id: String): SectionNode? = findSection(id)

    /** Internal adapter only: its id equals the top folder and no extra folder is stored or shown. */
    fun rootPagesSection(create: Boolean = false): SectionNode? {
        sections.firstOrNull { it.id == id }?.let { it.title = title; return it }
        if (!create) return null
        return SectionNode(id, title).also { sections.add(0, it) }
    }

    fun page(sectionId: String, pageId: String): NotePage? =
        findSection(sectionId)?.pages?.firstOrNull { it.id == pageId }

    internal fun pageLocation(pageId: String, sectionHint: String): Pair<SectionNode, NotePage>? {
        val hint = if (sectionHint == id) rootPagesSection() else findSection(sectionHint)
        hint?.pages?.firstOrNull { it.id == pageId }?.let { return hint to it }
        for (section in allSections()) {
            val page = section.pages.firstOrNull { it.id == pageId } ?: continue
            return section to page
        }
        return null
    }

    fun selectedPage(): NotePage? =
        findSection(selectedPageSectionId)?.pages?.firstOrNull { it.id == selectedPageId }

    fun captureLocation(): WorkspaceLocation =
        WorkspaceLocation(id, focusedSectionId, selectedPageSectionId, selectedPageId)

    fun restoreLocation(location: WorkspaceLocation): Boolean {
        if (location.notebookId != id) return false
        if (location.pageId.isEmpty()) {
            focusedSectionId = location.focusedSectionId?.takeIf { findSection(it) != null }
            selectedPageSectionId = location.selectedPageSectionId.takeIf { findSection(it) != null }.orEmpty()
            selectedPageId = ""
            return true
        }
        val owner = findSection(location.selectedPageSectionId) ?: return false
        if (owner.pages.none { it.id == location.pageId }) return false
        focusedSectionId = location.focusedSectionId?.takeIf { findSection(it) != null }
        selectedPageSectionId = owner.id
        selectedPageId = location.pageId
        return true
    }

    internal fun clearOpenPage() {
        focusedSectionId = null
        selectedPageSectionId = ""
        selectedPageId = ""
    }

    fun renamePage(sectionId: String, pageId: String, title: String): Boolean {
        val page = page(sectionId, pageId) ?: return false
        val normalized = title.trim()
        if (normalized.isEmpty()) return false
        page.title = normalized
        return true
    }

    fun deletePage(sectionId: String, pageId: String): NotePage? {
        val section = findSection(sectionId) ?: return null
        val index = section.pages.indexOfFirst { it.id == pageId }
        if (index < 0) return null
        val removed = section.pages.removeAt(index)
        if (selectedPageSectionId == sectionId && selectedPageId == pageId) {
            val replacement = section.pages.getOrNull(index) ?: section.pages.getOrNull(index - 1)
            if (replacement != null) {
                selectedPageSectionId = sectionId
                selectedPageId = replacement.id
            } else {
                clearOpenPage()
            }
        }
        return removed
    }

    private fun findSection(id: String): SectionNode? {
        if (id == this.id) return rootPagesSection()
        fun search(nodes: List<SectionNode>): SectionNode? {
            for (node in nodes) {
                if (node.id == id) return node
                search(node.children)?.let { return it }
            }
            return null
        }
        return search(sections)
    }

    fun toJson(): JSONObject =
        JSONObject().apply {
            put("id", id)
            put("title", title)
            put("expanded", expanded)
            put("focusedSectionId", focusedSectionId ?: JSONObject.NULL)
            put("selectedPageSectionId", selectedPageSectionId)
            put("selectedPageId", selectedPageId)
            put("sections", sections.toJson())
        }

    companion object {
        fun fromJson(json: JSONObject): NotebookWorkspace {
            val workspace =
                NotebookWorkspace(
                    id = json.getString("id"),
                    title = json.optString("title", "文件夹"),
                    sections = json.optJSONArray("sections").toSections(),
                    expanded = json.optBoolean("expanded", true),
                )
            val focused = if (json.has("focusedSectionId")) json.optString("focusedSectionId").takeIf(String::isNotEmpty)
                else workspace.focusedSectionId
            val folderId = json.optString("selectedPageSectionId", focused ?: workspace.id)
            val pageId = json.optString("selectedPageId", workspace.section(folderId)?.pages?.firstOrNull()?.id.orEmpty())
            if (!workspace.restoreLocation(WorkspaceLocation(workspace.id, focused, folderId, pageId))) workspace.clearOpenPage()
            return workspace
        }

        fun sample(): NotebookWorkspace =
            NotebookWorkspace(
                id = "notebook-personal",
                title = "我的笔记",
                sections =
                    mutableListOf(
                        SectionNode(
                            id = "section-product",
                            title = "产品设计",
                            pages = mutableListOf(NotePage("page-overview", "界面与交互"), NotePage("page-flow", "操作流程")),
                            children =
                                mutableListOf(
                                    SectionNode(
                                        id = "section-notein",
                                        title = "Notein 兼容",
                                        pages = mutableListOf(NotePage("page-format", "格式研究")),
                                        children =
                                            mutableListOf(
                                                SectionNode(
                                                    id = "section-ink",
                                                    title = "笔迹引擎",
                                                    pages = mutableListOf(NotePage("page-brush", "钢笔手感"), NotePage("page-latency", "延迟观察")),
                                                ),
                                            ),
                                    ),
                                    SectionNode("section-ideas", "灵感", mutableListOf(NotePage("page-ideas", "随手记录"))),
                                ),
                        ),
                        SectionNode("section-study", "学习", mutableListOf(NotePage("page-reading", "阅读笔记"))),
                    ),
            )
    }
}

class NotebookLibrary(
    val notebooks: MutableList<NotebookWorkspace>,
) {
    private val emptyWorkspace = NotebookWorkspace("", "", mutableListOf())
    internal var selectedFolderId: String? = null
    var activeNotebookId: String = notebooks.firstOrNull()?.id.orEmpty()
        private set

    fun activeNotebook(): NotebookWorkspace =
        notebooks.firstOrNull { it.id == activeNotebookId } ?: notebooks.firstOrNull() ?: emptyWorkspace

    fun captureLocation(): WorkspaceLocation = activeNotebook().captureLocation()

    internal fun resolveLocation(location: WorkspaceLocation): WorkspaceLocation? {
        if (location.pageId.isEmpty()) {
            val notebookId = notebooks.firstOrNull { it.id == location.notebookId }?.id
                ?: activeNotebook().id
            return WorkspaceLocation(notebookId, null, "", "")
        }
        val source = findPage(location.pageId) ?: return null
        val notebookId = source.folder.notebook.id
        val folderId = source.folder.id
        if (notebookId == location.notebookId && folderId == location.selectedPageSectionId) return location
        return WorkspaceLocation(notebookId, folderId.takeUnless { it == notebookId }, folderId, location.pageId)
    }

    fun restoreLocation(location: WorkspaceLocation): Boolean {
        if (location.pageId.isNotEmpty()) {
            val resolved = resolveLocation(location) ?: return false
            val notebook = notebooks.first { it.id == resolved.notebookId }
            if (!notebook.restoreLocation(resolved)) return false
            return selectNotebook(notebook.id)
        }
        if (notebooks.isEmpty()) return location.notebookId.isEmpty()
        if (!selectNotebook(location.notebookId)) return false
        return activeNotebook().restoreLocation(location)
    }

    fun selectNotebook(id: String): Boolean {
        if (notebooks.none { it.id == id }) return false
        activeNotebookId = id
        return true
    }

    internal fun clearOpenPage() {
        activeNotebookId = activeNotebook().id
        activeNotebook().clearOpenPage()
    }

    fun toJsonString(): String =
        JSONObject()
            .put("version", 1)
            .put("activeNotebookId", activeNotebookId)
            .put("selectedFolderId", selectedFolderId ?: JSONObject.NULL)
            .put("notebooks", JSONArray().apply { notebooks.forEach { put(it.toJson()) } })
            .toString()

    companion object {
        fun fromJson(value: String): NotebookLibrary? =
            runCatching {
                val root = JSONObject(value)
                val source = root.getJSONArray("notebooks")
                val notebooks = MutableList(source.length()) { index -> NotebookWorkspace.fromJson(source.getJSONObject(index)) }
                NotebookLibrary(notebooks).also { library ->
                    root.optString("activeNotebookId").takeIf(String::isNotEmpty)?.let(library::selectNotebook)
                    if (!root.isNull("selectedFolderId")) library.selectedFolderId = root.getString("selectedFolderId")
                }
            }.getOrNull()

        fun sample(): NotebookLibrary =
            NotebookLibrary(
                mutableListOf(
                    NotebookWorkspace.sample(),
                ),
            )
    }
}

private fun List<SectionNode>.toJson(): JSONArray =
    JSONArray().apply {
        this@toJson.forEach { section ->
            put(
                JSONObject()
                    .put("id", section.id)
                    .put("title", section.title)
                    .put("expanded", section.expanded)
                    .put(
                        "pages",
                        JSONArray().apply {
                            section.pages.forEach { page ->
                                put(
                                    JSONObject()
                                        .put("id", page.id)
                                        .put("title", page.title)
                                        .put("subtitle", page.subtitle)
                                        .put("viewSettings", page.viewSettings.toJson())
                                        .apply {
                                            page.pdfPage?.let { pdf ->
                                                put(
                                                    "pdfPage",
                                                    JSONObject()
                                                        .put("sourceOwnerPageId", pdf.sourceOwnerPageId)
                                                        .put("sourceAssetName", pdf.sourceAssetName)
                                                        .put("renderedAssetName", pdf.renderedAssetName)
                                                        .put("sourceDocumentName", pdf.sourceDocumentName)
                                                        .put("pageNumber", pdf.pageNumber)
                                                        .put("pageCount", pdf.pageCount)
                                                        .put("widthPoints", pdf.widthPoints.toDouble())
                                                        .put("heightPoints", pdf.heightPoints.toDouble()),
                                                )
                                            }
                                        },
                                )
                            }
                        },
                    )
                    .put("children", section.children.toJson()),
            )
        }
    }

private fun JSONArray?.toSections(): MutableList<SectionNode> {
    if (this == null) return mutableListOf()
    return MutableList(length()) { index ->
        val json = getJSONObject(index)
        val pagesJson = json.optJSONArray("pages") ?: JSONArray()
        SectionNode(
            id = json.getString("id"),
            title = json.optString("title", "文件夹"),
            pages =
                MutableList(pagesJson.length()) { pageIndex ->
                    val page = pagesJson.getJSONObject(pageIndex)
                    val pdf = page.optJSONObject("pdfPage")
                    NotePage(
                        id = page.getString("id"),
                        title = page.optString("title", "无标题页"),
                        subtitle = page.optString("subtitle", "刚刚"),
                        viewSettings = page.optJSONObject("viewSettings")?.let(PageViewSettings::fromJson) ?: PageViewSettings(),
                        pdfPage =
                            pdf?.let {
                                PdfPageInfo(
                                    sourceOwnerPageId = it.getString("sourceOwnerPageId"),
                                    sourceAssetName = it.getString("sourceAssetName"),
                                    renderedAssetName = it.getString("renderedAssetName"),
                                    sourceDocumentName = it.getString("sourceDocumentName"),
                                    pageNumber = it.getInt("pageNumber"),
                                    pageCount = it.getInt("pageCount"),
                                    widthPoints = it.getDouble("widthPoints").toFloat(),
                                    heightPoints = it.getDouble("heightPoints").toFloat(),
                                )
                            },
                    )
                },
            children = json.optJSONArray("children").toSections(),
            expanded = json.optBoolean("expanded", true),
        )
    }
}
