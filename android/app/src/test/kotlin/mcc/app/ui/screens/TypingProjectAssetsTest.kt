package mcc.app.ui.screens

import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class TypingProjectAssetsTest {
    @Test fun onlyLocalPackagedFilesAreMapped() {
        val root = TypingAssets.origin + "/"
        assertEquals("typing/index.html", TypingAssets.path(Uri.parse(root + "index.html#/stats")))
        assertEquals("typing/mobile.js", TypingAssets.path(Uri.parse(root + "mobile.js")))
        val app = RuntimeEnvironment.getApplication()
        val view = mcc.app.programs.ProgramStore.install(app, "klavish") { name ->
            requireNotNull(javaClass.getResourceAsStream("/pack-56/" + name))
        }
        val files = view.pieces.getValue("klavish").entries.filter { it.startsWith("typing/assets/") }
            .map { it.removePrefix("typing/assets/") }
        assertTrue(files.isNotEmpty())
        for (file in files) {
            val path = TypingAssets.path(Uri.parse(root + "assets/" + file))
            assertNotNull(file, path)
            mcc.app.programs.ProgramStore.open(app, "klavish", path!!).use { assertTrue(it.read() >= 0) }
        }
        listOf("https://external.test/index.html", "file:///android_asset/typing/index.html",
            "content://mcc/typing", root + "%2e%2e/index.html", root + "assets/../index.html",
            root + "index.html?file=x", root + "exports/progress.json", root + "assets/file.html")
            .forEach { assertNull(it, TypingAssets.path(Uri.parse(it))) }
    }
}
