package mcc.app.debug.i18n

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import mcc.app.BuildConfig
import mcc.app.ui.theme.MccTheme
import java.util.Locale

/** Debug preview. Use the section extra to select home, chat, journal, settings or glyphs. */
class I18nActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!BuildConfig.DEBUG) { finish(); return }
        val sys = Locale.getDefault()
        val lang = UiLangSetting(UiLang.byCode(intent.getStringExtra("lang"))).effective(sys.language, sys.script, sys.country)
        val mock = I18nSynthetic.Mock()
        val section = I18nSection.of(intent.getStringExtra("section"))
        // Run glyph diagnostics only for the glyphs section.
        val glyphs = if (section == I18nSection.GLYPHS) GlyphDiagAndroid.run(applicationContext) else emptyList()
        setContent { MccTheme { I18nMockScreen(mock, lang, section, glyphs) } }
    }
}
