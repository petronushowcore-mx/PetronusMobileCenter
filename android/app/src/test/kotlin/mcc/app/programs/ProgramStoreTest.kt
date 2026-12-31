package mcc.app.programs

import java.io.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class ProgramStoreTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val dir get() = File(app.noBackupFilesDir, "program-packs-v1")
    private fun source(file: String) = requireNotNull(javaClass.getResourceAsStream("/pack-56/" + file))
    private fun install(id: String) = ProgramStore.install(app, id, ::source)
    private fun state() = ProgramStore.inventory(app)
    private fun failed(block: () -> Unit) {
        try { block() } catch (_: IOException) { return } catch (_: IllegalStateException) { return }
        fail("Operation was not rejected")
    }
    @Test fun zeroAndSharedDependencies() {
        val empty = state()
        assertTrue(empty.installed.isEmpty())
        assertTrue(empty.required(emptySet()).isEmpty())
        assertEquals(12, empty.programs.size)
        assertEquals(14, empty.pieces.size)
        assertEquals(7452831L, empty.bytes("money"))
        assertTrue(app.assets.list("projects/code").isNullOrEmpty())
        val first = install("money")
        val selection = File(dir, "selected.json")
        assertEquals("""["money"]""", selection.readText())
        assertEquals(21349L, first.bytes("sport"))
        val seen = mutableListOf<String>()
        val both = ProgramStore.install(app, "sport") { seen.add(it); source(it) }
        assertEquals(listOf(both.pieces.getValue("sport").file), seen)
        assertEquals("""["money","sport"]""", selection.readText())
        assertEquals(both.installed, state().requested)
        val marker = File(app.filesDir, "existing-diary")
        marker.writeText("keep")
        val removed = ProgramStore.remove(app, "money")
        assertEquals(setOf("sport"), removed.installed)
        assertEquals("""["sport"]""", selection.readText())
        assertFalse(File(dir, first.pieces.getValue("money").file).exists())
        ProgramStore.open(app, "sport", "projects/runtime/pyodide.js").use { assertTrue(it.read() >= 0) }
        failed { ProgramStore.open(app, "money", "projects/catalog.json").close() }
        failed { ProgramStore.open(app, "sport", "projects/code/money/finance.py").close() }
        failed { ProgramStore.open(app, "sport", "../selected.json").close() }
        ProgramStore.remove(app, "sport")
        assertEquals("[]", selection.readText())
        assertFalse(dir.listFiles()!!.any { it.name.endsWith(".zip") })
        assertEquals(setOf("money"), install("money").installed)
        val backup = File(dir, "selected.json.bak")
        check(selection.renameTo(backup))
        selection.writeText("[]")
        assertEquals(setOf("money"), state().installed)
        assertFalse(backup.exists())
        assertEquals("""["money"]""", selection.readText())
        assertEquals("keep", marker.readText())
    }
    @Test fun unfinishedAndCorruptInputs() {
        val name = state().pieces.getValue("money").file
        for (bad in listOf(byteArrayOf(1), source(name).use { it.readBytes() } + 0.toByte(),
            source(name).use { it.readBytes() }.also { it[4] = (it[4].toInt() xor 1).toByte() })) {
            failed { ProgramStore.install(app, "money") { if (it == name) bad.inputStream() else source(it) } }
            assertTrue(state().installed.isEmpty())
            assertFalse(dir.listFiles()!!.any { it.name.endsWith(".zip") || it.name.endsWith(".tmp") })
        }
        install("sport")
        failed { ProgramStore.install(app, "money") { throw IOException() } }
        assertEquals(setOf("sport"), state().installed)
        install("money")
        File(dir, name).writeBytes(byteArrayOf(1))
        assertEquals(setOf("sport"), state().installed)
    }
    @Test fun replacementPreservesChoiceUntilRemoved() {
        val both = install("money").let { install("sport") }
        val piece = both.pieces.getValue("money")
        val old = File(dir, "sport-" + piece.sha.take(16) + ".zip")
        check(File(dir, piece.file).renameTo(old))
        val unrelated = File(dir, "sport-0000000000000000.zip")
        unrelated.writeText("not ours")
        val view = state()
        assertEquals(setOf("sport"), view.installed)
        assertEquals(setOf("sport", "money"), view.requested)
        assertFalse(old.exists())
        assertTrue(unrelated.exists())
        failed { ProgramStore.open(app, "money", "projects/catalog.json").close() }
        failed { ProgramStore.install(app, "money") { throw IOException() } }
        assertEquals(view.requested, state().requested)
        val recovered = install("money")
        assertEquals(view.requested, recovered.installed)
        check(File(dir, piece.file).delete())
        assertTrue("money" in state().requested)
        ProgramStore.remove(app, "money")
        assertEquals(setOf("sport"), state().requested)
        assertEquals(setOf("sport"), state().installed)
        assertTrue(unrelated.exists())
    }

    private class Response(
        url: java.net.URL,
        val bytes: ByteArray,
        private val status: Int = 200,
        private val length: Long = bytes.size.toLong(),
        private val broken: Boolean = false
    ) : java.net.HttpURLConnection(url) {
        var closed = false
        var opened = false
        override fun connect() {}
        override fun usingProxy() = false
        override fun disconnect() { closed = true }
        override fun getResponseCode() = status
        override fun getContentLengthLong() = length
        override fun getInputStream(): InputStream {
            opened = true
            if (broken) throw java.net.SocketTimeoutException()
            return bytes.inputStream()
        }
    }

    private val endpoint = "https://packages.pmc.invalid/v1/"
    private fun payload(url: java.net.URL) =
        source(url.path.substringAfterLast('/')).use { it.readBytes() }

    @Test fun oneTapRemoveReinstallAndOfflineOpen() {
        val requests = mutableListOf<Response>()
        fun choose(id: String): Inventory {
            val task = ProgramDownload(endpoint) { url ->
                Response(url, payload(url)).also { requests.add(it) }
            }
            val expected = state().bytes(id)
            var previous = 0L
            val result = task.install(app, id) { done, total ->
                assertEquals(expected, total)
                assertTrue(done in previous..total)
                previous = done
            }
            assertEquals(expected, previous)
            return result
        }
        val db = File(app.filesDir, "my-workouts")
        db.writeText("one saved session")
        val first = choose("sport")
        val parts = first.required(setOf("sport")).map { first.pieces.getValue(it).file }.toSet()
        assertEquals(2, requests.size)
        assertEquals(parts.map { endpoint + it }.toSet(), requests.map { it.url.toString() }.toSet())
        requests.forEach {
            assertTrue(it.closed && it.opened)
            assertFalse(it.instanceFollowRedirects || it.useCaches)
            assertTrue(it.readTimeout > 0 && it.connectTimeout > 0)
            assertEquals("identity", it.getRequestProperty("Accept-Encoding"))
        }
        choose("sport")
        assertEquals(2, requests.size)
        choose("money")
        assertEquals(3, requests.size)
        ProgramStore.remove(app, "sport")
        assertEquals(setOf("money"), state().installed)
        assertFalse(File(dir, first.pieces.getValue("sport").file).exists())
        assertTrue(File(dir, first.pieces.getValue("py-runtime").file).exists())
        choose("sport")
        assertEquals(4, requests.size)
        assertEquals("/v1/" + first.pieces.getValue("sport").file, requests.last().url.path)
        ProgramStore.open(app, "sport", "projects/code/sport/sport_core/parser.py")
            .bufferedReader().use { assertTrue(it.readText().contains("burpees")) }
        assertEquals("one saved session", db.readText())
        ProgramStore.remove(app, "sport")
        ProgramStore.remove(app, "money")
        assertFalse(dir.listFiles()!!.any { it.name.endsWith(".zip") })
        assertEquals(setOf("sport"), choose("sport").installed)
        assertEquals(6, requests.size)
    }

    @Test fun errorsAndRetryKeepTheFirstProgram() {
        install("money")
        val prior = state()
        val name = prior.pieces.getValue("sport").file
        val good = source(name).use { it.readBytes() }
        val url = java.net.URL(endpoint + name)
        for (reply in listOf(
            Response(url, good, 404), Response(url, good, 302), Response(url, good, 503),
            Response(url, good, 206), Response(url, good, length = 0),
            Response(url, good, broken = true),
            Response(url, good.copyOf(good.size - 1), length = -1),
            Response(url, good + 1.toByte(), length = -1),
            Response(url, good.clone().also { it[1] = 0 })
        )) {
            failed { ProgramDownload(endpoint) { reply }.install(app, "sport") }
            assertTrue(reply.closed)
            assertEquals(prior.requested, state().requested)
            assertEquals(prior.installed, state().installed)
            assertFalse(File(dir, name).exists())
            assertFalse(dir.listFiles()!!.any { it.name.endsWith(".tmp") })
        }
        val ok = ProgramDownload(endpoint) { Response(it, good, length = -1) }.install(app, "sport")
        assertEquals(setOf("sport", "money"), ok.installed)
    }

    @Test fun interruptionAfterSharedFileAndCancellation() {
        var count = 0
        failed {
            ProgramDownload(endpoint) { url ->
                if (++count == 2) throw IOException("offline")
                Response(url, payload(url))
            }.install(app, "sport")
        }
        assertEquals(2, count)
        assertTrue(state().requested.isEmpty())
        assertFalse(dir.listFiles()!!.any { it.name.endsWith(".zip") || it.name.endsWith(".tmp") })
        val task = ProgramDownload(endpoint) { Response(it, payload(it)) }
        try {
            task.install(app, "money") { done, _ -> if (done > 0) task.cancel() }
            fail("cancelled selection was committed")
        } catch (_: java.util.concurrent.CancellationException) { }
        assertTrue(task.cancelled)
        assertTrue(state().installed.isEmpty())
        assertFalse(dir.listFiles()!!.any { it.name.endsWith(".zip") || it.name.endsWith(".tmp") })
        val retry = ProgramDownload(endpoint) { Response(it, payload(it)) }
        assertEquals(setOf("money"), retry.install(app, "money").installed)
        assertFalse(retry.cancel())
    }

    @Test fun onlyTrustedSourcesAndExactNames() {
        for (base in listOf("http://example.invalid/", "https://example.invalid/?x=1",
            "https://example.invalid/dir", "https://example.invalid/../", "https://example.invalid/#hash")) {
            try {
                ProgramDownload(base) { error("must not connect") }.install(app, "sport")
                fail("invalid source accepted")
            } catch (_: IllegalArgumentException) { }
        }
        failed { ProgramDownload("") { fail("missing endpoint"); throw AssertionError() }.install(app, "sport") }
        val valid = ProgramDownload(endpoint) { Response(it, payload(it)) }
        val view = valid.install(app, "klavish")
        assertTrue("klavish" in view.installed)
        val file = File(dir, view.pieces.getValue("klavish").file)
        check(file.delete())
        assertFalse("klavish" in state().installed)
        assertTrue("klavish" in state().requested)
        val missing = ProgramDownload(endpoint) { throw IOException() }
        failed { missing.install(app, "klavish") }
        assertTrue("klavish" in state().requested)
        val again = ProgramDownload(endpoint) { Response(it, payload(it)) }
        assertTrue("klavish" in again.install(app, "klavish").installed)
    }

    @Test fun englishDefaultAndLanguageFailureAreSafeOffline() {
        Language.select(app, "en") { error("English must be available offline") }
        Language.restore(app)
        assertEquals("en", Language.code)
        assertEquals("Settings", Language.text("Settings"))
        failed { Language.select(app, "ru") { byteArrayOf(1, 2).inputStream() } }
        assertEquals("en", Language.code)
        failed { Language.select(app, "ru") { throw IOException() } }
        Language.restore(app)
        assertEquals("en", Language.code)
        assertEquals("Language", Language.text("Language"))
        assertTrue(app.assets.list("").orEmpty().none { it.startsWith("ui-ru-") })
    }

    @Test fun languageDataUsesPinnedTranslationOnly() {
        val out = ByteArrayOutputStream()
        val data = """{"schema":1,"language":"ru","titles":{"Language":"Other"},"resources":{},"forms":{}}"""
        java.util.zip.ZipOutputStream(out).use { zip ->
            zip.putNextEntry(java.util.zip.ZipEntry("strings.json"))
            zip.write(data.toByteArray())
            zip.closeEntry()
        }
        val raw = out.toByteArray()
        val hash = java.security.MessageDigest.getInstance("SHA-256").digest(raw)
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        val piece = Piece("fixture.zip", raw.size.toLong(), hash, setOf("strings.json"))
        assertEquals("Other", Language.decode(raw, piece).first["Language"])
        failed { Language.decode(raw + 1.toByte(), piece) }
        failed { Language.decode(raw, piece.copy(sha = "0".repeat(64))) }
    }

    @Test fun wholeCatalogInstallsWithoutDuplicatesAndReclaimsSpace() {
        val catalog = state()
        val requests = mutableSetOf<String>()
        val chosen = mutableSetOf<String>()
        for (program in catalog.programs) {
            val downloader = ProgramDownload(endpoint) { url ->
                assertTrue(requests.add(url.path))
                Response(url, payload(url))
            }
            chosen += program.id
            assertEquals(chosen, downloader.install(app, program.id).installed)
            assertEquals(0L, state().bytes(program.id))
            for (file in program.parts.flatMap { catalog.pieces.getValue(it).entries }) {
                ProgramStore.open(app, program.id, file).use { it.read() }
            }
        }
        assertEquals(12, chosen.size)
        assertEquals(14, requests.size)
        for (program in catalog.programs.reversed()) {
            chosen -= program.id
            val after = ProgramStore.remove(app, program.id)
            assertEquals(chosen, after.installed)
            val want = after.required(chosen).map { after.pieces.getValue(it).file }.toSet()
            assertEquals(want, dir.listFiles()!!.filter { it.name.endsWith(".zip") }.map { it.name }.toSet())
        }
        assertTrue(state().requested.isEmpty())
    }

    @Test fun optionalLanguageCanBeSwitchedAndRestored() {
        org.junit.Assume.assumeTrue("Optional language pack required",
            javaClass.getResource("/locale-fixture/ui-ru-92d826fda9139e5e.zip") != null)
        Language.select(app, "en")
        var requests = 0
        try {
            Language.select(app, "ru") { p ->
                requests++
                requireNotNull(javaClass.getResourceAsStream("/locale-fixture/" + p.file))
            }
            assertEquals("ru", Language.code)
            assertNotEquals("Settings", Language.text("Settings"))
            assertNotEquals("Choose programs", Language.text("Choose programs"))
            val catalog = """{"sport":{"title":"Sport","actions":[{"title":"Train","argv":["Sport"],"fields":[]}]}}"""
            val translated = org.json.JSONObject(Language.catalog(catalog.byteInputStream()).bufferedReader().use { it.readText() })
            val sport = translated.getJSONObject("sport")
            assertNotEquals("Sport", sport.getString("title"))
            assertEquals("Sport", sport.getJSONArray("actions").getJSONObject(0).getJSONArray("argv").getString(0))
            Language.restore(app)
            assertEquals("ru", Language.code)
            Language.select(app, "en") { error("Offline switch") }
            assertEquals("Settings", Language.text("Settings"))
            Language.select(app, "ru") { error("Download must be cached") }
            assertEquals(1, requests)
        } finally { Language.select(app, "en") }
        Language.restore(app)
        assertEquals("en", Language.code)
    }

    @Test fun bothPlatesShareFilesAcrossRemovalAndReinstall() {
        val note = File(app.filesDir, "plate-sample")
        note.writeText("7.5 g")
        fun page(id: String, entry: String) {
            val html = ProgramStore.open(app, id, "plate-projects/" + entry)
                .bufferedReader().use { it.readText() }
            val main = requireNotNull(Regex("""src="\./(assets/index-[\w-]+\.js)""").find(html))
                .groupValues[1]
            val worker = state().pieces.getValue("plate-common").entries.single { it.contains("/foodClassifier.worker-") && it.endsWith(".js") }
            for (file in listOf("plate-projects/" + main, worker)) {
                ProgramStore.open(app, id, file).use { assertTrue(it.read() >= 0) }
            }
        }
        val only = install("tarelka")
        val shared = File(dir, only.pieces.getValue("plate-common").file)
        assertTrue(shared.isFile)
        assertEquals(only.pieces.getValue("tarelka_core").size, only.bytes("tarelka_core"))
        install("tarelka_core")
        page("tarelka", "plate.html")
        page("tarelka_core", "core.html")
        assertEquals(setOf("tarelka_core"), ProgramStore.remove(app, "tarelka").installed)
        failed { ProgramStore.open(app, "tarelka", "plate-projects/plate.html").close() }
        page("tarelka_core", "core.html")
        assertTrue(shared.isFile)
        ProgramStore.remove(app, "tarelka_core")
        assertFalse(shared.exists())
        install("tarelka")
        page("tarelka", "plate.html")
        assertEquals("7.5 g", note.readText())
    }

    @Test fun projectCatalogKeepsCommandsAndFieldsWhenSwitchingLanguage() {
        org.junit.Assume.assumeTrue("Optional language pack required",
            javaClass.getResource("/locale-fixture/ui-ru-92d826fda9139e5e.zip") != null)
        Language.select(app, "en")
        install("money")
        fun load() = ProgramStore.open(app, "money", "projects/catalog.json")
            .bufferedReader().use { it.readText() }
        val original = load()
        val plain = org.json.JSONObject(original)
        assertEquals(8, plain.length())
        try {
            Language.select(app, "ru") { p ->
                requireNotNull(javaClass.getResourceAsStream("/locale-fixture/" + p.file))
            }
            Language.restore(app)
            val localized = org.json.JSONObject(load())
            assertEquals(plain.length(), localized.length())
            var actions = 0
            var fields = 0
            for (key in plain.keys()) {
                val a = plain.getJSONObject(key)
                val b = localized.getJSONObject(key)
                assertFalse(a.has("uiLanguage") || a.has("uiText"))
                assertEquals("ru", b.getString("uiLanguage"))
                val ui = b.getJSONObject("uiText")
                assertEquals(39, ui.length())
                for (name in ui.keys()) {
                    val text = ui.getString(name)
                    assertTrue(text.isNotBlank())
                    if (name == "ID") assertEquals(name, text) else assertNotEquals(name, text)
                    if ("{n}" in name) assertTrue("{n}" in text)
                }
                assertEquals(a.getString("entry"), b.getString("entry"))
                assertNotEquals(a.getString("title"), b.getString("title"))
                val before = a.getJSONArray("actions")
                val after = b.getJSONArray("actions")
                assertEquals(before.length(), after.length())
                for (i in 0 until before.length()) {
                    val x = before.getJSONObject(i)
                    val y = after.getJSONObject(i)
                    actions++
                    assertEquals(x.getJSONArray("argv").toString(), y.getJSONArray("argv").toString())
                    assertEquals(x.optString("outputFile"), y.optString("outputFile"))
                    assertNotEquals(x.getString("title"), y.getString("title"))
                    val src = x.getJSONArray("fields")
                    val dst = y.getJSONArray("fields")
                    assertEquals(src.length(), dst.length())
                    for (j in 0 until src.length()) {
                        val left = src.getJSONObject(j)
                        val right = dst.getJSONObject(j)
                        fields++
                        for (name in listOf("id", "type", "options", "value", "default")) {
                            assertEquals(left.has(name), right.has(name))
                            assertEquals(left.opt(name)?.toString(), right.opt(name)?.toString())
                        }
                        assertNotEquals(left.getString("label"), right.getString("label"))
                    }
                }
            }
            assertEquals(43, actions)
            assertEquals(68, fields)
            val sample = """{"money":{"actions":[{"title":"Run","argv":["7.50"],"fields":[{"id":"amount","label":"Amount","value":7.5},{"id":"note","label":"Name","value":"7,50"}]}]}}"""
            val rendered = Language.catalog(sample.byteInputStream()).bufferedReader().use { it.readText() }
            val result = org.json.JSONObject(rendered).getJSONObject("money").getJSONArray("actions").getJSONObject(0)
            assertEquals("7.50", result.getJSONArray("argv").getString(0))
            val saved = result.getJSONArray("fields")
            assertTrue(saved.getJSONObject(0).get("value") is Number)
            assertEquals(7.5, saved.getJSONObject(0).getDouble("value"), 0.0)
            assertEquals("7,50", saved.getJSONObject(1).getString("value"))
        } finally {
            Language.select(app, "en") { error("English must stay offline") }
        }
        Language.restore(app)
        assertEquals(original, load())
    }
}
