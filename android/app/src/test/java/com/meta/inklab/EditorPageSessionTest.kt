package com.meta.inklab

import java.io.File
import java.nio.file.Files
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class EditorPageSessionTest {
    @Test
    fun supersededLoadCannotReleaseOrBindTheCurrentPage() {
        val directory = File(System.getProperty("java.io.tmpdir"), ".agents").apply { mkdirs() }
        val root = Files.createTempDirectory(directory.toPath(), "mojian-editor-session").toFile()
        val callbacks = LinkedBlockingQueue<() -> Unit>()
        val session = EditorPageSession { callbacks.add(it) }
        val writes = PageWriteQueue()
        val events = mutableListOf<String>()

        fun nextCallback() = checkNotNull(callbacks.poll(5, TimeUnit.SECONDS)) { "Editor callback was not posted" }

        try {
            val repository = PageContentRepository(root)
            val oldPage = PageSessionKey("old")
            val nextPage = PageSessionKey("current")
            session.load(oldPage, "notebook", repository, false, writes, { events += "old release" }) {
                events += "old completion"
            }
            val obsoleteRelease = nextCallback()
            session.load(nextPage, "notebook", repository, false, writes, { events += "current release" }) {
                events += checkNotNull(it.getOrThrow().document).pageId
            }
            obsoleteRelease()
            nextCallback()() // Rejected completion from the old request.
            val currentRelease = nextCallback()
            assertEquals(emptyList<String>(), events)
            assertEquals(nextPage, session.loadingKey)
            assertNull(callbacks.poll())
            currentRelease()
            assertEquals(listOf("current release"), events)
            nextCallback()()
            assertEquals(listOf("current release", "current"), events)
            assertFalse(session.isLoading)
        } finally {
            session.close()
            while (true) (callbacks.poll() ?: break).invoke()
            writes.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun directoryPublicationRetainsOnlySurvivingPageViewports() {
        val session = EditorPageSession { it() }
        try {
            val moved = PageSessionKey("moved")
            val deleted = PageSessionKey("deleted")
            val snapshot = ViewportSnapshot(2f, 50f, 60f)
            session.rememberViewport(moved, snapshot)
            session.rememberViewport(deleted, ViewportSnapshot(4f, 10f, 20f))
            session.retainPages(setOf(moved.pageId))
            assertEquals(snapshot, session.viewport(moved))
            assertNull(session.viewport(deleted))
        } finally {
            session.close()
        }
    }
}
