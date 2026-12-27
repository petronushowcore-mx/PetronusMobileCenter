package mcc.core

import java.time.Instant
import mcc.core.agenda.DecisionItem
import mcc.core.agenda.DecisionOption
import mcc.core.agenda.DecisionQuestion
import mcc.core.agenda.OurAgendaItem
import mcc.core.board.BoardFilter
import mcc.core.board.BoardGrouping
import mcc.core.board.BoardLook
import mcc.core.board.BoardSummary
import mcc.core.board.BoardText
import mcc.core.board.BoardView
import mcc.core.ui.BoardRoutes
import mcc.core.ui.ModuleRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Check board filters, grouping, summary and routing independently. */
class BoardViewTest {
    private fun item(anchor: String?, title: String = "Task", product: String? = null, chat: String? = null,
                     products: List<String> = emptyList(), waitsForMe: Boolean? = null, kind: String = "user",
                     executor: String? = null, withheld: Boolean = false) =
        OurAgendaItem(anchor = anchor, title = title, kind = kind, clarify = false, executor = executor, waits = null,
            quadrant = null, sha256 = "a".repeat(64), changedAt = null, date = null, anchorAmbiguous = false,
            suggestedQuadrant = null, product = product, chat = chat, waitsForMe = waitsForMe, issue = null, line = 1,
            withheld = withheld, products = products)

    private val byProduct = BoardLook(BoardGrouping.PRODUCT)
    private val byChat = BoardLook(BoardGrouping.CHAT)
    private val plain = BoardLook(BoardGrouping.NONE)

    // ---- the groups ---------------------------------------------------------------------------------------------
    @Test fun byProductAnItemWithoutAProductGoesToItsOwnGroup() {
        assertEquals("Home", BoardView.group(item("a", product = "Home"), byProduct))
        assertEquals("an item without a product", "No product", BoardView.group(item("b"), byProduct))
        assertEquals("a blank name is no product", "No product", BoardView.group(item("c", product = "  "), byProduct))
    }

    @Test fun byChatAnItemWithoutAChatGoesToItsOwnGroup() {
        assertEquals("Math", BoardView.group(item("a", chat = "Math"), byChat))
        assertEquals("an item without a chat", "No chat", BoardView.group(item("b", product = "Home"), byChat))
        assertEquals("a blank name is no chat", "No chat", BoardView.group(item("c", chat = " "), byChat))
    }

    @Test fun withoutGroupsNoCardHasAGroup() {
        assertNull(BoardView.group(item("a", product = "Home", chat = "Math"), plain))
        assertNull("not even a withheld one", BoardView.group(item(null, withheld = true), plain))
    }

    @Test fun anItemOfSeveralProductsStandsUnderAllTheirNamesAndUnderTheChosenOne() {
        val both = item("a", product = "Beta", products = listOf("Alpha", "Beta"))
        assertEquals("each name once, by name", "Alpha · Beta", BoardView.group(both, byProduct))
        assertEquals("while the filter names a product, the card stands under it",
            "Beta", BoardView.group(both, BoardLook(BoardGrouping.PRODUCT, BoardFilter(product = "Beta"))))
    }

    @Test fun aWithheldItemStandsUnderItsOwnHeading() {
        val hidden = item(null, title = "Hidden on phone", product = "Home", chat = "Math", withheld = true)
        assertEquals("Hidden on phone", BoardView.group(hidden, byProduct))
        assertEquals("Hidden on phone", BoardView.group(hidden, byChat))
    }

    @Test fun aGroupStandsWhereItsFirstRowStandsAndTheRowsKeepTheirOrder() {
        // The board keeps the newest card’s group first regardless of alphabetical order.
        val rows = listOf("n1" to "Home", "n2" to "Errands", "n3" to "Home", "n4" to null, "n5" to "Errands")
        assertEquals(listOf("Home" to listOf("n1", "n3"), "Errands" to listOf("n2", "n5"), null to listOf("n4")),
            BoardView.grouped(rows) { it.second }.map { (name, cards) -> name to cards.map { it.first } })
    }

    // ---- the filters --------------------------------------------------------------------------------------------
    @Test fun theSearchLooksIntoTheTaskAndWhatStandsNextToItOnTheCard() {
        val row = item("agenda-bank", title = "Call the bank", product = "Home", chat = "Math", executor = "Assignee One")
        fun found(words: String) = BoardView.passes(row, BoardFilter(search = words))
        assertTrue("the task's text, whatever the case of the letters", found("BANK"))
        assertTrue("spaces around the words do not count", found("  bank "))
        assertTrue("the chat", found("math")); assertTrue("the executor", found("one"))
        assertTrue("the anchor", found("agenda-bank")); assertTrue("the product", found("home"))
        assertFalse("words that stand nowhere on the card", found("supplier"))
    }

    @Test fun ofAWithheldItemTheSearchSeesOnlyTheWordsTheBoardShows() {
        val hidden = item(null, title = "Secret task", product = "Home", chat = "Math", withheld = true)
        assertTrue(BoardView.passes(hidden, BoardFilter(search = "on phone")))
        assertFalse("its own text is not on the phone's board", BoardView.passes(hidden, BoardFilter(search = "Secret")))
    }

    @Test fun theBoardShowsTheUsersItemsOnlyAndShowCountsThem() {
        val rows = listOf(item("a"), item("b", kind = "auto"), item("c", kind = "unknown"), item("d"))
        assertEquals("automatic items appear on the Automation screen", listOf("a", "d"),
            BoardView.visible(rows, BoardFilter()).map { it.anchor })
    }

    @Test fun theFilterOfTheProductKeepsTheCardsOfThatProduct() {
        val rows = listOf(item("a", product = "Home"), item("b", product = "Errands"), item("c", products = listOf("Errands", "Home")), item("d"))
        assertEquals(listOf("a", "c"), BoardView.visible(rows, BoardFilter(product = "Home")).map { it.anchor })
    }

    @Test fun theFilterOfTheChatKeepsTheCardsOfThatChat() {
        val rows = listOf(item("a", chat = "Math"), item("b", chat = "Opus"), item("c"))
        assertEquals(listOf("a"), BoardView.visible(rows, BoardFilter(chat = "Math")).map { it.anchor })
    }

    @Test fun onlyWhatWaitsForMeKeepsTheCardsTheBoardSaysSoOf() {
        val rows = listOf(item("a", waitsForMe = true), item("b", waitsForMe = false), item("c"))
        assertEquals("an unknown status differs from waiting", listOf("a"), BoardView.visible(rows, BoardFilter(mine = true)).map { it.anchor })
    }

    @Test fun theFilterOfWhatWaitsForMeNeedsTheBoardToSayItOfSomeCard() {
        assertTrue("the board says it of some card", BoardView.mineKnown(listOf(item("a", waitsForMe = false), item("c"))))
        assertFalse("a board that says it of no card gives the filter nothing to go by", BoardView.mineKnown(listOf(item("c"), item("d"))))
    }

    @Test fun theButtonOfTheFiltersCountsTheSetOnes() {
        assertEquals(4, BoardFilter(search = "bank", product = "Home", chat = "Opus", mine = true).activeCount)
        assertEquals("a blank search is no filter", 1, BoardFilter(search = "  ", mine = true).activeCount)
        assertEquals(0, BoardFilter().activeCount)
    }

    private val named = listOf(item("a", product = "Home", chat = "Opus"), item("b", product = "Errands", chat = "Math"),
        item("c", products = listOf("Home", "Archive"), chat = "Opus"), item("d", product = "Automatic", chat = "Robot", kind = "auto"),
        item(null, product = "Secret", chat = "Secret", withheld = true))

    @Test fun theProductsTheFilterOffersAreTheOnesOnTheUsersCards() {
        assertEquals("each once, by name; not of the automatic items, not of a withheld one",
            listOf("Archive", "Errands", "Home"), BoardView.productChoices(named))
    }

    @Test fun theChatsTheFilterOffersAreTheOnesOnTheUsersCards() {
        assertEquals("each once, by name; not of the automatic items, not of a withheld one",
            listOf("Math", "Opus"), BoardView.chatChoices(named))
    }

    @Test fun anUnknownGroupingIsTheOneTheBoardAlwaysHad() {
        assertEquals(BoardGrouping.PRODUCT, BoardGrouping.parse(null))
        assertEquals(BoardGrouping.PRODUCT, BoardGrouping.parse("by colour"))
        for (g in BoardGrouping.entries) assertEquals("the kept code gives the grouping back", g, BoardGrouping.parse(g.code))
        assertEquals(listOf("By product", "By chat", "No grouping"), BoardGrouping.entries.map { it.label })
    }

    // ---- the lines of the rows ------------------------------------------------------------------------------------
    @Test fun theRowOfTheRequestsCountsWhatWasNotAppliedAndWhatIsOnItsWay() {
        assertEquals("3 discrepancies · 1 in transit", BoardText.requests(3, 1))
        assertEquals("1 discrepancy", BoardText.requests(1, 0))
        assertEquals("5 discrepancies · 12 in transit", BoardText.requests(5, 12))
        assertEquals("2 in transit", BoardText.requests(0, 2))
        assertEquals("No discrepancies", BoardText.requests(0, 0))
    }

    @Test fun theRowOfTheAutomationSaysWhatWasNotMeasuredInsteadOfZero() {
        assertEquals("2 markers awaiting distribution · open tasks 163", BoardText.automation(2, 163))
        assertEquals("1 marker awaiting distribution · open tasks 0", BoardText.automation(1, 0))
        assertEquals("5 markers awaiting distribution · open tasks unavailable", BoardText.automation(5, null))
        assertEquals("pending marker count unavailable · open tasks 4", BoardText.automation(null, 4))
    }

    @Test fun thereIsSomethingToDispatchWhenAMarkerWaitsOrAnAutomaticTaskIsOpen() {
        assertTrue(BoardText.dispatchable(2, 0)); assertTrue(BoardText.dispatchable(0, 3)); assertTrue(BoardText.dispatchable(1, null))
        assertFalse("nothing waits and nothing is open", BoardText.dispatchable(0, 0))
        assertFalse(BoardText.dispatchable(0, null))
        assertFalse("markers that were not measured are not sent as zero", BoardText.dispatchable(null, 7))
    }

    private fun question(vararg labels: String, text: String = "How do you like the new board?") =
        DecisionQuestion(text, "", false, labels.map { DecisionOption(it, "") })
    private fun asked(vararg questions: DecisionQuestion, withheld: Boolean = false) =
        DecisionItem("q-20261118T170000-a1b2c3", "client", "Chat", null, null, questions.toList(), withheld)

    @Test fun aQuestionInOneLineIsItsBeginningAndTheNumberOfItsOptions() {
        val three = BoardText.question(asked(question("Show edits", "Start work", "Reply in writing")))
        assertEquals("How do you like the new board?", three.head); assertEquals("3 options", three.choice)
        assertEquals("How do you like the new board? · 3 options", three.text)
        assertEquals("5 options", BoardText.question(asked(question("a", "b", "c", "d", "e"))).choice)
    }

    @Test fun twoShortOptionsAreNamedInTheLineAndLongOnesAreCounted() {
        assertEquals("yes / no", BoardText.question(asked(question("Yes", "No"))).choice)
        assertEquals("2 options", BoardText.question(asked(question("Yes (recommended)", "No, suggest another way"))).choice)
    }

    @Test fun ofSeveralQuestionsTheLineGivesTheFirstAndTheirNumber() {
        val two = BoardText.question(asked(question("Yes", "No", text = "First question?"), question("A", "B", text = "Second?")))
        assertEquals("First question?", two.head)
        assertEquals("2 questions", two.choice)
    }

    @Test fun aQuestionTheFilterHidSaysSoAndNamesNoChoice() {
        val hidden = BoardText.question(asked(withheld = true))
        assertEquals("Question hidden by filter", hidden.head); assertNull(hidden.choice); assertEquals("Question hidden by filter", hidden.text)
    }

    @Test fun howLongAQuestionWaitsIsSaidInWords() {
        val now = Instant.parse("2026-11-19T12:00:00Z")
        assertEquals("now", BoardText.waited("2026-11-19T11:59:30Z", now))
        assertEquals("4 min", BoardText.waited("2026-11-19T11:56:00Z", now))
        assertEquals("59 min", BoardText.waited("2026-11-19T11:01:00Z", now))
        assertEquals("1 h 0 min", BoardText.waited("2026-11-19T11:00:00Z", now))
        assertEquals("2 h 5 min", BoardText.waited("2026-11-19T09:55:00Z", now))
        assertEquals("3 d", BoardText.waited("2026-11-16T10:00:00Z", now))
        assertEquals("a time with its zone", "30 min", BoardText.waited("2026-11-19T12:30:00+01:00", now))
        assertNull("no time, no words", BoardText.waited(null, now))
        assertNull("a text that is not a time", BoardText.waited("yesterday", now))
    }

    // ---- the screens the board leads to ---------------------------------------------------------------------------
    @Test fun theScreensOfTheBoardAreRoutesWithoutAMenuItemThatLightAgendaAndShowBack() {
        assertEquals(9, BoardRoutes.ALL.size)
        for (route in BoardRoutes.ALL) {
            val module = ModuleRegistry.byRoute(route)
            assertTrue("$route is a route of the app", module != null)
            assertFalse("$route is not an item of the menu", module!!.drawer)
            assertEquals("$route keeps Agenda active in the bottom bar", "agenda", ModuleRegistry.tabFor(route))
            assertTrue("$route shows Back", ModuleRegistry.showBack(route, hasPrev = true))
        }
        assertEquals(listOf("Awaiting a decision", "Run manually", "Auto-reply", "Split in bulk", "Edit task", "Agenda requests", "Task", "Subtask", "Automation"),
            BoardRoutes.ALL.map { ModuleRegistry.byRoute(it)!!.title })
    }

    @Test fun aTaskIsNamedInTheRouteByItsAnchor() {
        assertEquals("our-agenda/task/agenda-2026-bank", BoardRoutes.task("agenda-2026-bank"))
        assertEquals("our-agenda/edit/agenda-2026-bank", BoardRoutes.edit("agenda-2026-bank"))
        assertEquals("the route's own pattern takes the anchor as its argument",
            BoardRoutes.TASK, BoardRoutes.task("x").replace("/x", "/{" + BoardRoutes.ANCHOR + "}"))
        assertEquals(BoardRoutes.EDIT, BoardRoutes.edit("x").replace("/x", "/{" + BoardRoutes.ANCHOR + "}"))
        for (bad in listOf("", "Agenda", "a/b", "a b", "-a", "a?b"))
            assertTrue("“$bad” is not an anchor", runCatching { BoardRoutes.task(bad) }.isFailure && runCatching { BoardRoutes.edit(bad) }.isFailure)
    }

    // 0.8.25: the one row on the very top of the board
    @Test fun theSummaryCountsTheUsersTasksByTheirPlace() {
        val now = Instant.parse("2026-11-19T12:00:00Z")
        val rows = listOf(
            item("q1").copy(quadrant = "Q1"),
            item("taken").copy(quadrant = "Q2", claimActive = true),
            item("stale", executor = "chat").copy(quadrant = "Q2", claimActive = false),
            item("raw"),
            item("ask").copy(clarify = true, quadrant = "Q3"),
            item("mine", waitsForMe = true).copy(quadrant = "Q1"),
            item("sleep").copy(quadrant = "Q1", pausedUntil = "2026-11-20T00:00:00Z", claimActive = true),
            item("woke").copy(quadrant = "Q4", pausedUntil = "2026-11-18T00:00:00Z"),
            item("robot", kind = "auto").copy(claimActive = true),
            item("hidden", withheld = true).copy(claimActive = true, quadrant = "Q1"))
        // “mine” is marked as waiting for the user: the number of the questions does not grow by it. “sleep” is held by
        // an executor but stands on a pause; “robot” is not the user's task; “hidden” is hidden on the phone and in work
        assertEquals(BoardSummary(total = 9, inWork = 2, paused = 1, waits = 2, unsorted = 2), BoardView.summary(rows, 2, now))
        assertEquals(listOf("taken", "hidden"), BoardView.inWork(rows, now).map { it.anchor })
        assertEquals("a board that says nothing of claims has nothing in work", 0,
            BoardView.summary(listOf(item("a").copy(quadrant = "Q1"), item("b", executor = "chat")), 0, now).inWork)
    }

    // 0.8.25: a filter kept on the phone holds the name of a chat; the chat was renamed
    @Test fun aKeptChoiceOfAChatFollowsTheRenameOfThatChat() {
        val registry = listOf(mcc.core.agenda.ChatName("c-opus", "Agenda Opus", listOf("Opus Ultra helper")),
            mcc.core.agenda.ChatName("c-mobile", "Mobile chat"))
        val kept = BoardLook(BoardGrouping.CHAT, BoardFilter(search = "release", product = "MCC", chat = "Opus Ultra helper", mine = true))
        assertEquals("the chat is called by its name of today, the rest of the look stays",
            BoardLook(BoardGrouping.CHAT, BoardFilter(search = "release", product = "MCC", chat = "Agenda Opus", mine = true)), kept.renamed(registry))
        val today = BoardLook(filter = BoardFilter(chat = "Mobile chat"))
        assertEquals("a name of today is left as it is", today, today.renamed(registry))
        assertEquals("a look without a chat is left as it is", BoardLook(BoardGrouping.NONE), BoardLook(BoardGrouping.NONE).renamed(registry))
        assertEquals("without a registry nothing is renamed", kept, kept.renamed(emptyList()))
    }
}
