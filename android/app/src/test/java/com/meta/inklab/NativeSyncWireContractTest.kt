package com.meta.inklab

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class NativeSyncWireContractTest {
    private fun repository(): File {
        var directory: File? = File(requireNotNull(System.getProperty("user.dir"))).absoluteFile
        while (directory != null) {
            if (File(directory, "sync-server/test/fixtures/v1-wire.json").isFile) return directory
            directory = directory.parentFile
        }
        error("Cannot locate shared sync-server/test/fixtures/v1-wire.json from working directory")
    }

    private fun isolated(action: (File) -> Unit) {
        val parent = File(System.getProperty("java.io.tmpdir"), ".agents").apply { mkdirs() }
        val root = Files.createTempDirectory(parent.toPath(), "mojian-sync-wire").toFile()
        try { action(root) } finally { root.deleteRecursively() }
    }

    @Test fun consumesSharedServerFixtureForUploadReceiptAndDeletion() = isolated { root ->
        val fixture = JSONObject(File(repository(), "sync-server/test/fixtures/v1-wire.json").readText(Charsets.UTF_8))
        assertEquals("mojian-sync/v1", fixture.getString("protocol"))
        val content = File(root, "content").apply { writeText(fixture.getString("utf8"), Charsets.UTF_8) }
        assertEquals(fixture.getString("hash"), NativeSyncFiles.hash(content))
        val commit = fixture.getJSONObject("commit")
        val receipt = NativeSyncManifest.parse(fixture.getJSONObject("receipt"))
        val changes = NativeSyncFiles.changes(commit.getJSONArray("changes"))
        assertTrue(NativeSyncFiles.validId(commit.getString("deviceId")))
        assertEquals(commit.getString("workspaceId"), receipt.workspaceId)
        assertEquals(commit.getString("operationId"), receipt.operationId)
        assertEquals(changes.map { it.path }.toSet(), receipt.files.keys)
        changes.forEach { change ->
            assertEquals(0L, change.expectedVersion)
            assertEquals(change.hash, receipt.files.getValue(change.path).hash)
            assertEquals(1L, receipt.files.getValue(change.path).version)
        }
        val deletion = fixture.getJSONObject("deletion")
        val tombstone = NativeSyncManifest.parse(fixture.getJSONObject("deletionReceipt"))
        assertEquals(deletion.getString("operationId"), tombstone.operationId)
        NativeSyncFiles.changes(deletion.getJSONArray("changes")).forEach { change ->
            assertEquals(1L, change.expectedVersion)
            assertNull(change.hash)
            assertNull(tombstone.files.getValue(change.path).hash)
            assertEquals(2L, tombstone.files.getValue(change.path).version)
        }
    }

    @Test fun consumesSharedCorePlanTrace() {
        val fixture = JSONObject(File(repository(),
            "sync-server/node_modules/@alexbeatsz/file-sync-core/test/fixtures/sync-golden-traces.json").readText())
        fun JSONObject.hash(key: String) = if (isNull(key)) null else getString(key)
        fun JSONObject.entry(key: String) = optJSONObject(key)?.let { NativeSyncEntry(it.hash("hash"), it.getLong("version")) }
        val traces = fixture.getJSONArray("traces")
        for (i in 0 until traces.length()) {
            val trace = traces.getJSONObject(i)
            val steps = trace.getJSONArray("steps")
            for (j in 0 until steps.length()) {
                val step = steps.getJSONObject(j)
                val input = step.getJSONObject("event")
                if (input.getString("type") != "plan") continue
                val basis = input.entry("base")
                val local = input.hash("localHash")
                val remote = input.entry("remote")
                val blocked = input.getJSONArray("blockedGroups")
                val actual = if ((0 until blocked.length()).any { blocked.getString(it) == input.getString("group") }) "blocked"
                else when (NativeSyncDecisions.decideEntry(basis, local, remote)) {
                    NativeSyncDecision.Equal -> if (basis == remote) "no_change" else "adopt"
                    NativeSyncDecision.Receive -> "download"
                    NativeSyncDecision.Upload -> "upload"
                    NativeSyncDecision.Conflict -> "conflict"
                    NativeSyncDecision.Failed -> "failed"
                }
                val expected = step.getJSONObject("expected")
                assertEquals(trace.getString("id"), expected.getString("decision"), actual)
                if (actual == "upload") assertEquals(expected.getLong("expectedVersion"), remote?.version ?: 0L)
            }
        }
    }

    private fun withServer(action: (File, String, String) -> Unit) = isolated { directory ->
        val serverModule = File(repository(), "sync-server/server.mjs").toURI().toString()
        val token = "isolated-native-sync-test-token-0123456789"
        val script = """
            const { createSyncServer, prefix } = await import(process.env.MOJIAN_TEST_MODULE);
            const service = await createSyncServer({root: process.env.MOJIAN_TEST_DATA, token: process.env.MOJIAN_TEST_TOKEN});
            service.server.listen(0, '127.0.0.1', () => console.log('http://127.0.0.1:' + service.server.address().port + prefix));
            process.stdin.resume();
            process.stdin.once('data', async () => { await service.close(); process.exit(0); });
        """.trimIndent()
        val builder = ProcessBuilder("node", "--input-type=module", "-e", script)
            .redirectError(File(directory, "server-stderr.log"))
        builder.environment().putAll(mapOf("MOJIAN_TEST_MODULE" to serverModule,
            "MOJIAN_TEST_DATA" to File(directory, "server").path, "MOJIAN_TEST_TOKEN" to token))
        val process = builder.start()
        val reader = Executors.newSingleThreadExecutor()
        try {
            val endpoint = reader.submit<String> { process.inputStream.bufferedReader().readLine() }.get(15, TimeUnit.SECONDS)
            require(endpoint != null && endpoint.startsWith("http://127.0.0.1:")) { "Node server did not announce loopback endpoint" }
            action(directory, endpoint, token)
        } finally {
            runCatching { process.outputStream.write(1); process.outputStream.flush() }
            if (!process.waitFor(5, TimeUnit.SECONDS)) { process.destroyForcibly(); process.waitFor(5, TimeUnit.SECONDS) }
            reader.shutdownNow()
        }
    }

    @Test fun realNodeServerSupportsTwoHttpClientsRoundtripAndTombstone() = withServer { directory, endpoint, token ->
        fun workspace(name: String) = File(directory, name).apply {
            mkdirs(); File(this, ".mojian-native-workspace").writeText("isolated test")
            File(this, "测试本").mkdirs()
            File(this, "测试本/.mojian-folder.json").writeText("""{"version":3,"id":"isolated-notebook","sortKey":"a0"}""")
        }
        val firstRoot = workspace("first")
        val secondRoot = workspace("second")
        val first = NativeSyncClient(firstRoot, endpoint, token)
        val second = NativeSyncClient(secondRoot, endpoint, token)
        val idle: (() -> Unit) -> Boolean = { action -> action(); true }
        val path = "测试本/分区/页面.mojian"
        fun page(text: String) = """{"version":3,"id":"wire-page","sortKey":"a0","page":{},"content":{"text":"$text"}}"""
        val firstPage = NativeSyncFiles.safeFile(firstRoot, path).apply { parentFile!!.mkdirs(); writeText(page("first-device-content")) }
        first.sync(idle)
        second.sync(idle)
        val secondPage = NativeSyncFiles.safeFile(secondRoot, path)
        assertTrue("${first.status}; ${second.status}", secondPage.isFile)
        assertEquals(page("first-device-content"), secondPage.readText())
        assertTrue(File(secondRoot, "测试本/分区").isDirectory)
        secondPage.writeText(page("second-device-edit"))
        second.sync(idle)
        first.sync(idle)
        assertEquals("${first.status}; ${second.status}", page("second-device-edit"), firstPage.readText())
        assertTrue(secondPage.delete())
        second.sync(idle)
        first.sync(idle)
        assertFalse("${first.status}; ${second.status}", firstPage.exists())
        val remote = NativeSyncHttpTransport(endpoint, token).manifest { false }
        assertNull(remote.files.getValue(path).hash)
        assertEquals(3L, remote.files.getValue(path).version)
        assertEquals(NativeSyncFiles.DIRECTORY, remote.files.getValue("测试本/分区").hash)
        val asset = NativeSyncFiles.safeFile(firstRoot, ".mojian/assets/wire-page/attachment.pdf")
        asset.parentFile!!.mkdirs()
        asset.writeBytes(ByteArray(8 * 1024 * 1024 + 391) { (it % 193).toByte() })
        val hash = requireNotNull(NativeSyncFiles.hash(asset))
        val partial = java.net.URL(endpoint.trimEnd('/') + "/uploads/$hash").openConnection() as java.net.HttpURLConnection
        try {
            val chunk = 8 * 1024 * 1024
            partial.requestMethod = "PUT"
            partial.doOutput = true
            partial.setRequestProperty("Authorization", "Bearer $token")
            partial.setRequestProperty("Content-Range", "bytes 0-${chunk - 1}/${asset.length()}")
            partial.setFixedLengthStreamingMode(chunk)
            partial.outputStream.use { sink -> asset.inputStream().use { sink.write(it.readNBytes(chunk)) } }
            assertTrue("Partial upload returned HTTP ${partial.responseCode}", partial.responseCode in 200..299)
        } finally { partial.disconnect() }
        first.sync(idle)
        second.sync(idle)
        assertEquals(second.status, hash, NativeSyncFiles.hash(File(secondRoot, ".mojian/assets/wire-page/attachment.pdf")))
        assertFalse(first.hasPendingIncoming)
        assertFalse(second.hasPendingIncoming)
    }

    @Test fun singleOnlineWriterGrowsSheetsAndCreatesPagesWithoutConflicts() = withServer { directory, endpoint, token ->
        val root = File(directory, "tablet").apply {
            mkdirs()
            File(this, ".mojian-native-workspace").writeText("isolated test")
        }
        FolderLibrary(root).apply(JSONObject("""{"version":2,"notebooks":[{"id":"book","title":"本","sections":[
            {"id":"section","title":"作业","children":[],"pages":[]}]}]}"""))
        val repo = PageContentRepository(root)
        val library = repo.loadLibrary()
        val queue = PageWriteQueue()
        var alerts = 0
        repo.onEditorConflict = { alerts++ }
        val statuses = mutableListOf<String>()
        val http = NativeSyncHttpTransport(endpoint, token)
        var duringCommit: (() -> Unit)? = null
        val transport = object : NativeSyncTransport by http {
            override fun commit(request: JSONObject, cancelled: () -> Boolean): NativeSyncManifest {
                val receipt = http.commit(request, cancelled)
                duringCommit?.invoke()
                return receipt
            }
        }
        val client = NativeSyncClient(root, endpoint, token, { statuses.add(it) }, transport)
        fun sync() {
            client.sync({ it(); true })
            assertEquals("Editor conflict while online", 0, alerts)
            assertTrue(EditorConflictStore(root).records().isEmpty())
            assertTrue(client.conflictReview().isEmpty())
            assertFalse(statuses.any { "冲突" in it })
            assertTrue(client.status, client.status.startsWith("本轮已同步") || client.status.startsWith("本地已保存"))
        }
        try {
            sync()
            repeat(3) { index ->
                val page = NotePage("page-$index", "作业 $index", viewSettings = PageViewSettings(paperSize = PaperSize.A4))
                library.findFolder("section")!!.mutablePages().add(page)
                assertTrue(library.openPage(page.id))
                assertTrue(repo.saveLibrary(library))
                sync()
                val live = repo.load("book", page.id)
                val file = repo.pageFile("book", page.id)
                val strokes = mutableListOf<JSONObject>()
                fun write(y: Float) {
                    strokes += JSONObject().put("id", "s-${strokes.size}").put("widthMm", .37f)
                        .put("points", JSONArray().put(JSONObject().put("x", 123.45f).put("y", y)))
                    live.strokes = JSONArray(strokes)
                    live.sharedSource = JSONObject().apply { live.sharedSource.keys().forEach { put(it, live.sharedSource.get(it)) } }
                    SharedContentCodec.save(live, emptyList(), emptyList())
                    queue.submit(repo, live, live.copy()) {}
                    queue.flush()
                }
                write(100f)
                sync()
                repeat(4) { sheet ->
                    // Metadata drift seen during a background page poll before the next pen-down.
                    assertTrue(file.setLastModified(1700000000000L + sheet * 1000))
                    assertFalse(repo.pageChanged("book", page.id))
                    val bottom = A4PageLayout.pageBottom(sheet) - 1
                    page.viewSettings.a4PageCount = A4PageLayout.requiredPageCount(bottom, page.viewSettings.a4PageCount)
                    assertEquals(sheet + 2, page.viewSettings.a4PageCount)
                    assertTrue(repo.saveLibrary(library))
                    // The sheet count has reached the server, but the editor saves again before the receipt arrives.
                    duringCommit = { write(bottom) }
                    sync()
                    duringCommit = null
                    assertEquals(2 + sheet * 2, strokes.size)
                    write(A4PageLayout.pageTop(sheet + 1) + 100f)
                    sync()
                    assertTrue(client.status, client.status.startsWith("本轮已同步"))
                }
                val reopened = PageContentRepository(root)
                assertEquals(5, reopened.loadLibrary().findPage(page.id)!!.page.viewSettings.a4PageCount)
                val ink = reopened.load("book", page.id).strokes
                assertEquals(9, ink.length())
                for (i in 0 until ink.length()) assertEquals("s-$i", ink.getJSONObject(i).getString("id"))
                val remote = http.manifest { false }.files.getValue(file.relativeTo(root).invariantSeparatorsPath)
                assertEquals(NativeSyncFiles.hash(file), remote.hash)
            }
        } finally { queue.close() }
    }
}
