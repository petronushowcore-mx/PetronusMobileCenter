package mcc.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import mcc.core.exec.Pipeline
import mcc.core.mcc.BridgeParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class AgendaSummaryTest {
    private fun item(id: String, status: String) =
        BridgeParser.item(Json.parseToJsonElement("""{"id":"$id","status":"$status","text":"t $id"}""").jsonObject)

    // The Agenda list is empty, with three records queued on the phone.
    private val three = listOf(item("a1", "queued"), item("a2", "queued"), item("a3", "pending"), item("a4", "cancelled"))

    @Test fun summaryCountsPhoneQueue() {
        val left = Pipeline.phoneOnly(emptySet(), three)
        assertEquals(3, left.size)
        val s = Pipeline.summary(emptyList(), Instant.EPOCH, 24 * 60, left.size)
        assertEquals(3, s.phoneQueued)
        assertTrue(Pipeline.totalLine(s), "queued on phone · 3" in Pipeline.totalLine(s))
    }
    @Test fun inAgendaNotCounted() {
        assertEquals(listOf("a3"), Pipeline.phoneOnly(setOf("a1", "a2"), three).map { it.id })
    }
    @Test fun emptyLineMentionsQueue() {
        val l = Pipeline.emptyLine(true, 3)!!
        assertTrue(l, "(3)" in l && "on phone" in l)
        assertEquals("No tasks in Agenda yet.", Pipeline.emptyLine(true, 0))
        assertNull(Pipeline.emptyLine(false, 3))
        assertEquals(false, "on phone" in Pipeline.totalLine(Pipeline.summary(emptyList(), Instant.EPOCH, 24 * 60, 0)))
    }
}
