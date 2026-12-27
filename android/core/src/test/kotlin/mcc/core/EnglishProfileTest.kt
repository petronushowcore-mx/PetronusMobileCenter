package mcc.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import mcc.core.exec.ExecCommand
import mcc.core.exec.ExecParser
import mcc.core.speech.SpeechPlan
import mcc.core.vocab.LangCanon
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EnglishProfileTest {
    @Test fun recognitionChecksTheRequestedLocale() {
        assertTrue(SpeechPlan.supportsRequestedTag("en"))
        assertTrue(SpeechPlan.supportsRequestedTag("EN_us"))
        assertTrue(SpeechPlan.supportsRequestedTag(SpeechPlan.LANG))
        assertFalse(SpeechPlan.supportsRequestedTag("en-GB"))
        assertFalse(SpeechPlan.supportsRequestedTag("fr"))
    }

    @Test fun onlyEnglishIsSelectable() {
        assertEquals(listOf("en"), LangCanon.ordered(listOf("es", "en", "en")))
        assertTrue(runCatching { ExecCommand.LangPacksSet(listOf("en")) }.isSuccess)
        assertTrue(runCatching { ExecCommand.LangPacksSet(listOf("es")) }.isFailure)
        assertTrue(runCatching { ExecCommand.LangPacksSet(emptyList()) }.isFailure)
    }

    @Test fun anExternalSelectionCanBeReplaced() {
        val message = Json.parseToJsonElement(
            """{"lang_packs":{"active":["en","fr"],"packs":[{"lang":"en","ok":true},{"lang":"fr","ok":true}]}}"""
        ).jsonObject
        val packs = requireNotNull(ExecParser.langPacks(message))
        assertEquals(listOf("en"), packs.active)
        assertEquals(listOf("en"), packs.packs.map { it.lang })
        assertTrue(packs.otherPacksActive)
    }

    @Test fun confirmationUsesTheActionId() {
        val item = ExecParser.notice(Json.parseToJsonElement(
            """{"actions":[{"id":"confirm","label":"Accept result"}]}"""
        ).jsonObject)
        assertTrue(item.offersConfirmation)
        assertFalse(item.copy(kind = "question").offersConfirmation)
        assertFalse(item.copy(actions = listOf("Done"), actionIds = listOf("cancel")).offersConfirmation)
        assertTrue(item.copy(actions = listOf("Confirm"), actionIds = emptyList()).offersConfirmation)
    }
}
