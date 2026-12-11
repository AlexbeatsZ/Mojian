package com.meta.inklab

import java.io.File
import java.io.IOException
import java.nio.file.Files
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class FolderMutationJournalTest {
    private fun withLibrary(test: (File, FolderLibrary, JSONObject) -> Unit) {
        val root = Files.createTempDirectory("mojian-folder-mutation").toFile()
        try {
            val folder = FolderLibrary(root)
            val library = JSONObject("""{"version":2,"notebooks":[
                {"id":"book","title":"Book","sections":[
                    {"id":"book","title":"Book","pages":[{"id":"a","title":"A","appearance":{},"foreignPage":{"saved":1}},{"id":"b","title":"B","appearance":{}}]},
                    {"id":"nested","title":"Nested","pages":[{"id":"c","title":"C","appearance":{}}]}
                ]},
                {"id":"keep","title":"Keep","sections":[]}
            ]}""")
            folder.apply(library)
            val content = File(root, "Book/A.mojian")
            content.writeText(JSONObject(content.readText()).apply {
                getJSONObject("content").put("foreignContent", "keep")
            }.toString())
            val asset = File(root, ".mojian/assets/a/image.png").apply { parentFile!!.mkdirs() }
            asset.writeBytes(byteArrayOf(1, 2, 3))
            test(root, folder, folder.read())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun interruptedNestedMovesRecoverBeforeNewReaderAndBlockRealSyncScan() = withLibrary { root, folder, library ->
        val original = File(root, "Book/A.mojian").readBytes()
        val book = library.getJSONArray("notebooks").getJSONObject(0)
        val nested = book.getJSONArray("sections").getJSONObject(1)
        book.put("title", "RenamedBook")
        val a = book.getJSONArray("sections").getJSONObject(0).getJSONArray("pages").getJSONObject(0)
        a.put("title", "RenamedA").put("foreignPage", JSONObject().put("saved", 2))
        nested.put("title", "RenamedNested")
        val writes = mutableListOf<String>()
        assertThrows(AssertionError::class.java) {
            folder.apply(library, afterWrite = { target, from ->
                if (from == null && target.name == "RenamedA.mojian") {
                    assertTrue(File(root, "RenamedBook/RenamedA.mojian").isFile)
                    assertFalse(File(root, "Book").exists())
                    throw AssertionError("process interrupted after moving one page and rewriting its head")
                }
                writes += target.name
            })
        }
        assertTrue(writes.contains("RenamedA.mojian"))
        assertTrue(FolderMutationJournal.recoveryRequired(root))
        assertNull(LocalMutationEpoch.forWorkspace(root).capture())
        assertThrows(IOException::class.java) { NativeSyncClient.scanWorkspace(root) }
        assertThrows(IOException::class.java) { PageContentRepository(root).pageFile("book", "a") }
        val moved = File(root, "RenamedBook/RenamedA.mojian")
        // A remount can change the file key and Android can change a renamed file's mtime at any time.
        val remounted = File(root, "remount.tmp")
        Files.copy(moved.toPath(), remounted.toPath())
        Files.move(remounted.toPath(), moved.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        moved.setLastModified(1000)

        val restarted = FolderLibrary(root)
        restarted.read()
        assertArrayEquals(original, File(root, "Book/A.mojian").readBytes())
        assertEquals(File(root, "Book/B.mojian"), restarted.pagePath("b"))
        assertEquals(File(root, "Book/Nested/C.mojian"), restarted.pagePath("c"))
        assertArrayEquals(byteArrayOf(1, 2, 3), File(root, ".mojian/assets/a/image.png").readBytes())
        assertFalse(FolderMutationJournal.recoveryRequired(root))
        assertFalse(File(root, "RenamedBook").exists())
        assertTrue(NativeSyncClient.scanWorkspace(root).containsKey("Book/Nested/C.mojian"))
        assertEquals(restarted.read().toString(), FolderLibrary(root).read().toString())
    }

    @Test fun secondDeletionFailureRestoresPagesWithAssetsAndCanBeRetried() = withLibrary { root, folder, library ->
        val book = library.getJSONArray("notebooks").getJSONObject(0)
        val original = File(root, "Book/A.mojian").readBytes()
        val unrelated = File(root, "Book/Nested/original.txt").apply { writeText("outside Mojian") }
        library.getJSONArray("notebooks").remove(0)
        val before = LocalMutationEpoch.forWorkspace(root).capture()!!
        assertThrows(IOException::class.java) {
            folder.apply(library, beforeDelete = { file ->
                if (file.name == "B.mojian") {
                    assertFalse(File(root, "Book/A.mojian").exists())
                    assertFalse(File(root, ".mojian/assets/a").exists())
                    throw IOException("fail before second page")
                }
            })
        }
        assertFalse(FolderMutationJournal.recoveryRequired(root))
        assertFalse(LocalMutationEpoch.forWorkspace(root).publishIfUnchanged(before) { fail("published stale scan") })
        assertArrayEquals(original, File(root, "Book/A.mojian").readBytes())
        assertArrayEquals(byteArrayOf(1, 2, 3), File(root, ".mojian/assets/a/image.png").readBytes())
        assertEquals("outside Mojian", unrelated.readText())
        assertEquals(book.getString("id"), FolderLibrary(root).read().getJSONArray("notebooks").getJSONObject(0).getString("id"))

        folder.apply(library)
        assertFalse(File(root, "Book").exists())
        assertFalse(File(root, ".mojian/assets/a").exists())
        val archived = File(root, ".mojian/structure-recovery").walkTopDown().single { it.name == "original.txt" }
        assertEquals("outside Mojian", archived.readText())
        assertFalse(NativeSyncClient.scanWorkspace(root).keys.any { "structure-recovery" in it })
    }

    @Test fun rollbackRefusesOccupiedOriginalPathAndResumesAfterCollisionIsRemoved() = withLibrary { root, folder, library ->
        val a = File(root, "Book/A.mojian")
        val original = a.readBytes()
        library.getJSONArray("notebooks").remove(0)
        assertThrows(IOException::class.java) {
            folder.apply(library, beforeDelete = { file ->
                if (file.name == "B.mojian") {
                    a.writeText("new external page")
                    throw IOException("fail before second page")
                }
            })
        }
        assertEquals("new external page", a.readText())
        assertThrows(IOException::class.java) { FolderLibrary(root).read() }
        assertThrows(IOException::class.java) { NativeSyncClient.scanWorkspace(root) }

        Files.move(a.toPath(), File(root, "external-copy.txt").toPath())
        FolderLibrary(root).read()
        assertArrayEquals(original, a.readBytes())
        assertArrayEquals(byteArrayOf(1, 2, 3), File(root, ".mojian/assets/a/image.png").readBytes())
        assertEquals("new external page", File(root, "external-copy.txt").readText())
    }

    @Test fun pagesSwapNamesWithoutSwappingObservedPageVersions() = withLibrary { root, _, _ ->
        val repository = PageContentRepository(root)
        val library = repository.loadLibrary()
        val book = library.notebooks.first { it.id == "book" }
        val pages = book.sections.first { it.id == "book" }.pages
        val a = repository.load("book", "a")
        val b = repository.load("book", "b")
        pages.first { it.id == "a" }.title = "B"
        pages.first { it.id == "b" }.title = "A"

        assertTrue(repository.saveLibrary(library))

        assertEquals("a", PageFileFormat.readHead(File(root, "Book/B.mojian")).id)
        assertEquals("b", PageFileFormat.readHead(File(root, "Book/A.mojian")).id)
        assertSame(a, repository.load("book", "a"))
        assertSame(b, repository.load("book", "b"))
    }

    @Test fun failedMergeRestoresRemovedParentAndRetryMovesRetainedChild() = withLibrary { root, folder, library ->
        val notebooks = library.getJSONArray("notebooks")
        val book = notebooks.getJSONObject(0)
        val keep = notebooks.getJSONObject(1)
        val nested = book.getJSONArray("sections").getJSONObject(1)
        val c = nested.getJSONArray("pages").getJSONObject(0)
        val bytes = File(root, "Book/Nested/C.mojian").readBytes()
        File(root, "Book/notes.txt").writeText("keep")
        keep.put("sections", org.json.JSONArray().put(nested))
        c.put("title", "Updated C")
        notebooks.remove(0)

        assertThrows(IOException::class.java) {
            folder.apply(library, afterWrite = { _, _ -> throw IOException("fail after retained page is moved") })
        }
        assertArrayEquals(bytes, File(root, "Book/Nested/C.mojian").readBytes())
        assertEquals("keep", File(root, "Book/notes.txt").readText())

        folder.apply(library)
        assertArrayEquals(bytes, File(root, "Keep/Nested/Updated C.mojian").readBytes())
        assertFalse(File(root, "Book").exists())
        assertEquals("keep", File(root, ".mojian/structure-recovery").walkTopDown().single { it.name == "notes.txt" }.readText())
    }

    @Test fun cleanupPreservesAnUnlistedFileInAStagedFolder() = withLibrary { root, _, _ ->
        val directory = File(root, ".mojian/structure-transaction/cleanup-123")
        val item = File(directory, "item-12345678-1234-1234-1234-123456789012").apply { mkdirs() }
        val old = File(item, "staged.mojian").apply { writeText("discard") }
        val other = File(item, "external.txt").apply { writeText("preserve") }
        File(directory, "cleanup.json").writeText(org.json.JSONArray()
            .put(old.relativeTo(directory).invariantSeparatorsPath).put(item.name).toString())
        FolderLibrary(root).read()
        assertFalse(old.exists())
        assertEquals("preserve", other.readText())
    }
}
