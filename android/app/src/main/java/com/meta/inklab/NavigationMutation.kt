package com.meta.inklab

import java.io.File

class NavigationMutation {
    private val metadataSources = mutableMapOf<String, String>()
    private val stagedCopyAssets = mutableMapOf<String, File>()
    private val cleanup = mutableListOf<() -> Unit>()

    internal fun stageCopy(copy: LibraryCopy?, library: NotebookLibrary, repository: PageContentRepository): Boolean {
        if (copy == null) return false
        metadataSources.putAll(copy.metadataSources)
        val firstPage = copy.pages.firstOrNull()?.second ?: return true
        val toNotebook = checkNotNull(library.findPage(firstPage.id)).folder.notebook.id
        for ((source, target) in copy.pages) {
            val fromNotebook = source.folder.notebook.id
            val sourcePdf = source.page.pdfPage?.let { pdf ->
                repository.assetDirectory(fromNotebook, pdf.sourceOwnerPageId).resolve(pdf.sourceAssetName)
            }
            val staged = if (repository.isShared) repository.root.resolve(".mojian/pending-copy-assets/${target.id}") else null
            stagedCopyAssets[target.id] = staged ?: repository.assetDirectory(toNotebook, target.id)
            repository.copyPageData(fromNotebook, source.page.id, toNotebook, target.id, listOfNotNull(sourcePdf), staged)
        }
        return true
    }

    internal fun publishLibrary(repository: PageContentRepository, library: NotebookLibrary) {
        repository.saveLibrary(library, metadataSources, stagedCopyAssets)
    }

    internal fun rollbackStagedCopies(repository: PageContentRepository, error: Exception) {
        stagedCopyAssets.forEach { (pageId, assets) ->
            runCatching {
                repository.deletePageData("", pageId)
                check(assets.deleteRecursively())
            }.onFailure(error::addSuppressed)
        }
    }

    fun afterCommit(action: () -> Unit) { cleanup += action }

    fun commit(publish: () -> Unit) {
        publish()
        cleanup.forEach { it() }
        cleanup.clear()
    }
}
