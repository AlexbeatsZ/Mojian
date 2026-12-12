package com.meta.inklab

import java.util.UUID

/** A folder at any depth. A top folder's direct pages use the existing v3 adapter. */
internal class LibraryFolder(
    val notebook: NotebookWorkspace,
    val node: SectionNode?,
    val parentId: String?,
    val path: List<String>,
    private val siblings: MutableList<SectionNode>?,
) {
    val id get() = node?.id ?: notebook.id
    val title get() = node?.title ?: notebook.title
    val label get() = path.joinToString(" / ")
    val pages get() = node?.pages ?: notebook.rootPagesSection()?.pages.orEmpty()
    val children get() = node?.children ?: notebook.sections.filter { it.id != notebook.id }

    var expanded: Boolean
        get() = node?.expanded ?: notebook.expanded
        set(value) {
            if (node == null) notebook.expanded = value else node.expanded = value
        }

    fun mutablePages(): MutableList<NotePage> =
        node?.pages ?: checkNotNull(notebook.rootPagesSection(create = true)).pages

    fun appendFolder(folder: SectionNode, index: Int = Int.MAX_VALUE) {
        val target = node?.children ?: notebook.sections
        val offset = if (node == null && notebook.rootPagesSection() != null) 1 else 0
        target.add(index.coerceIn(0, target.size - offset) + offset, folder)
        expanded = true
    }

    fun siblingIndex(library: NotebookLibrary): Int = when {
        node == null -> library.notebooks.indexOf(notebook)
        parentId == notebook.id -> notebook.sections.filter { it.id != notebook.id }.indexOf(node)
        else -> checkNotNull(siblings).indexOf(node)
    }

    fun detach(library: NotebookLibrary): SectionNode {
        if (node != null) {
            checkNotNull(siblings).remove(node)
            return node
        }
        library.notebooks.remove(notebook)
        return SectionNode(id, title, pages.toMutableList(), children.toMutableList(), expanded)
    }

    fun rename(title: String) {
        if (node == null) notebook.title = title else node.title = title
    }

    private fun descendants(): Sequence<SectionNode> = sequence {
        suspend fun SequenceScope<SectionNode>.visit(folder: SectionNode) {
            yield(folder)
            folder.children.forEach { visit(it) }
        }
        this@LibraryFolder.children.forEach { visit(it) }
    }

    fun subtreeIds(): Set<String> = descendants().map(SectionNode::id).toSet() + id

    fun allPages(): List<NotePage> = pages + descendants().flatMap { it.pages.asSequence() }.toList()

    fun exportNode() = node ?: SectionNode(id, title, pages.toMutableList(), children.toMutableList(), expanded)
}

internal data class LibraryPage(val folder: LibraryFolder, val page: NotePage)

internal fun NotebookLibrary.folders(): List<LibraryFolder> = buildList {
    fun visit(book: NotebookWorkspace, nodes: MutableList<SectionNode>, parent: String, path: List<String>) {
        for (node in nodes) {
            if (node.id == book.id && parent == book.id) continue
            val childPath = path + node.title
            add(LibraryFolder(book, node, parent, childPath, nodes))
            visit(book, node.children, node.id, childPath)
        }
    }
    for (book in notebooks) {
        val path = listOf(book.title)
        add(LibraryFolder(book, null, null, path, null))
        visit(book, book.sections, book.id, path)
    }
}

internal fun NotebookLibrary.findFolder(id: String) = folders().firstOrNull { it.id == id }

internal fun NotebookLibrary.managementFolder(): LibraryFolder? =
    selectedFolderId?.let(::findFolder)

internal fun NotebookLibrary.selectManagementFolder(id: String): Boolean {
    if (findFolder(id) == null) return false
    selectedFolderId = id
    return true
}

internal fun NotebookLibrary.findPage(id: String): LibraryPage? {
    for (folder in folders()) {
        val page = folder.pages.firstOrNull { it.id == id } ?: continue
        return LibraryPage(folder, page)
    }
    return null
}

internal fun NotebookLibrary.openPage(id: String): Boolean {
    val page = findPage(id) ?: return false
    val folder = page.folder
    return restoreLocation(WorkspaceLocation(
        folder.notebook.id, folder.id.takeUnless { it == folder.notebook.id }, folder.id, id,
    ))
}

internal fun NotebookLibrary.canPlaceFolder(id: String, parentId: String?): Boolean {
    val source = findFolder(id) ?: return false
    if (parentId == null) return true
    return parentId !in source.subtreeIds() && findFolder(parentId) != null
}

private fun NotebookLibrary.insertFolder(folder: SectionNode, parent: LibraryFolder?, index: Int = Int.MAX_VALUE) {
    if (parent != null) {
        parent.appendFolder(folder, index)
        return
    }
    val sections = folder.children.toMutableList()
    if (folder.pages.isNotEmpty()) sections.add(0, SectionNode(folder.id, folder.title, folder.pages))
    notebooks.add(index.coerceIn(0, notebooks.size), NotebookWorkspace(folder.id, folder.title, sections, folder.expanded)
        .also { it.clearOpenPage() })
}

internal fun NotebookLibrary.addFolder(parentId: String?, title: String = "新建文件夹"): String? {
    val parent = if (parentId == null) null else findFolder(parentId) ?: return null
    val folder = SectionNode("folder-${UUID.randomUUID()}", title)
    insertFolder(folder, parent)
    return folder.id
}

internal fun NotebookLibrary.moveFolder(id: String, parentId: String?, index: Int = Int.MAX_VALUE): Boolean {
    val source = findFolder(id) ?: return false
    if (!canPlaceFolder(id, parentId)) return false
    val parent = parentId?.let(::findFolder)
    val adjusted = if (source.parentId == parentId && source.siblingIndex(this) < index) index - 1 else index
    insertFolder(source.detach(this), parent, adjusted)
    return true
}

internal fun NotebookLibrary.moveFolderAdjacent(id: String, targetId: String, after: Boolean): Boolean {
    if (id == targetId) return false
    val target = findFolder(targetId) ?: return false
    return moveFolder(id, target.parentId, target.siblingIndex(this) + if (after) 1 else 0)
}

internal fun NotebookLibrary.mergeFolder(id: String, targetId: String): Boolean {
    val source = findFolder(id) ?: return false
    if (!canPlaceFolder(id, targetId)) return false
    val target = findFolder(targetId) ?: return false
    val removed = source.detach(this)
    if (removed.pages.isNotEmpty()) target.mutablePages().addAll(removed.pages)
    removed.children.forEach { target.appendFolder(it) }
    return true
}


internal fun NotebookLibrary.deleteFolder(id: String) = findFolder(id)?.detach(this)

internal fun NotebookLibrary.movePageToFolder(id: String, targetId: String, beforeOrAfter: String? = null, after: Boolean = true): Boolean {
    val source = findPage(id) ?: return false
    val target = findFolder(targetId) ?: return false
    if (beforeOrAfter == id) return false
    val sourceIndex = source.folder.pages.indexOf(source.page)
    val targetIndex = if (beforeOrAfter == null) target.pages.size
        else target.pages.indexOfFirst { it.id == beforeOrAfter }.takeIf { it >= 0 }?.plus(if (after) 1 else 0) ?: return false
    val adjusted = if (source.folder.id == target.id && sourceIndex < targetIndex) targetIndex - 1 else targetIndex
    source.folder.mutablePages().removeAt(sourceIndex)
    target.mutablePages().add(adjusted, source.page)
    target.expanded = true
    return true
}

internal data class LibraryCopy(
    val id: String,
    val metadataSources: Map<String, String>,
    val pages: List<Pair<LibraryPage, NotePage>>,
)

private fun NotePage.copyForFolder(): NotePage {
    val id = "page-${UUID.randomUUID()}"
    return copy(id = id, viewSettings = viewSettings.copy(), pdfPage = pdfPage?.copy(sourceOwnerPageId = id))
}

internal fun NotebookLibrary.copyPageToFolder(id: String, targetId: String, afterPageId: String? = null): LibraryCopy? {
    val source = findPage(id) ?: return null
    val target = findFolder(targetId) ?: return null
    val index = if (afterPageId == null) target.pages.size
        else target.pages.indexOfFirst { it.id == afterPageId }.takeIf { it >= 0 }?.plus(1) ?: return null
    val copy = source.page.copyForFolder()
    target.mutablePages().add(index, copy)
    target.expanded = true
    return LibraryCopy(copy.id, mapOf(copy.id to id), listOf(source to copy))
}

internal fun NotebookLibrary.copyFolder(id: String, parentId: String?): LibraryCopy? {
    val source = findFolder(id) ?: return null
    if (!canPlaceFolder(id, parentId)) return null
    val parent = parentId?.let(::findFolder)
    val foldersById = folders().associateBy { it.id }
    val oldIds = mutableMapOf<String, String>()
    val copiedPages = mutableListOf<Pair<LibraryPage, NotePage>>()
    fun copyNode(node: SectionNode): SectionNode {
        val copy = SectionNode("folder-${UUID.randomUUID()}", node.title, expanded = node.expanded)
        oldIds[copy.id] = node.id
        node.pages.forEach { page ->
            val pageCopy = page.copyForFolder()
            oldIds[pageCopy.id] = page.id
            copy.pages += pageCopy
            copiedPages += LibraryPage(foldersById.getValue(node.id), page) to pageCopy
        }
        node.children.mapTo(copy.children, ::copyNode)
        return copy
    }
    val copy = copyNode(source.exportNode())
    insertFolder(copy, parent)
    return LibraryCopy(copy.id, oldIds, copiedPages)
}
