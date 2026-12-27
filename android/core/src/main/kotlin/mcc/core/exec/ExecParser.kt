package mcc.core.exec

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull

/** v0.6: parses the one JSON line of `mcc-exec.sh ... --json` (MCC 3.1.8.1). Tolerant: unknown keys are ignored. */
object ExecParser {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    /** the last line of stdout that is a JSON object (MCC may print a warning line before it) */
    fun envelope(stdout: String): JsonObject? = stdout.lines().map { it.trim() }.filter { it.startsWith("{") }.asReversed()
        .firstNotNullOfOrNull { runCatching { json.parseToJsonElement(it) as? JsonObject }.getOrNull() }

    fun <T> reply(rc: Int?, stdout: String, pick: (JsonObject) -> T?): ExecReply<T> {
        val o = envelope(stdout) ?: return ExecReply(rc, false, null, null, null, null)
        val ok = o.bool("ok") ?: (rc == 0)
        return ExecReply(rc, ok && (rc == null || rc == 0), o.str("mcc"), o.str("bridge"), o.str("error"),
            runCatching { pick(o) }.getOrNull(), runCatching { tz(o) }.getOrNull(), o.str("reason"))
    }

    /** Refuse a truncated final record even if an earlier diagnostic line was JSON. */
    internal fun finalEnvelope(stdout: String): JsonObject? =
        stdout.lineSequence().lastOrNull { it.isNotBlank() }?.let { runCatching { Json.parseToJsonElement(it) as? JsonObject }.getOrNull() }

    /** The same strict status envelope resolves a legacy answer's identity or restores a question after a lost reply. */
    fun checkedStatus(key: String, rc: Int?, stdout: String, questionHistory: Boolean): ExecTask? {
        val o = finalEnvelope(stdout) ?: return null
        if (rc != 0 || o["ok"] != JsonPrimitive(true) || o["cmd"] != JsonPrimitive("status")) return null
        val rawTask = o.obj("task") ?: return null
        val t = task(rawTask)
        if (t.captureId.isBlank() || t.taskId.isNullOrBlank()) return null
        val exact = t.taskId == key || t.captureId == key
        if (!exact && (questionHistory || !(t.captureId.startsWith(key) || t.captureId.removePrefix("cap-").startsWith(key)))) return null
        if (!questionHistory) return t

        val e = t.execution ?: return null
        val p = e.plan ?: return null
        val q = p.question ?: return null
        val rawPlan = rawTask.obj("execution")?.obj("plan") ?: return null
        val rawQ = rawPlan.obj("question") ?: return null
        val entries = rawQ["postponements"] as? JsonArray ?: return null
        val wordings = rawQ["wordings"] as? JsonArray ?: return null
        if (e.taskId != t.taskId || p.sha256.length != 64 || !ExecCommand.PLAN_RX.matches(p.sha256) ||
            !Notice.PQ_RX.matches(q.questionId) || "executed_utc" !in rawPlan || "answered" !in rawQ) return null
        if (rawPlan["executed_utc"] != JsonNull && mcc.core.time.MccTime.parse(p.executedUtc) == null) return null
        if (rawQ["answered"] != JsonNull && q.answered?.answer !in setOf("yes", "no")) return null
        if (q.answered == null && p.executedUtc == null && !e.waitsPlan) return null
        if (wordings.isEmpty() || wordings.size != q.wordings.size || q.wordings.any { it.n <= 0 || it.text.isBlank() }) return null
        if (entries.size != q.postponements.size || q.postponements.any { it.n <= 0 || it.wording == null || it.wording <= 0 ||
                it.by != "user" || mcc.core.time.MccTime.parse(it.until) == null || mcc.core.time.MccTime.parse(it.ts) == null }) return null
        return t
    }

    /** Check MCC's command, request identity and the effect or refusal it attests. */
    fun planAnswer(cmd: ExecCommand.PlanAnswer, rc: Int?, stdout: String, expectedTaskId: String? = null): ExecReply<Execution>? {
        val o = finalEnvelope(stdout) ?: return null
        if ("requested_id" in o && o["requested_id"] != JsonPrimitive(cmd.id)) return null
        if (o["cmd"] != JsonPrimitive(cmd.verb) || rc == null || o["ok"] != JsonPrimitive(rc == 0)) return null
        val rep = reply(rc, o.toString(), ::executionOf)
        if (!rep.ok && rep.value == null) return rep.takeIf { !it.error.isNullOrBlank() && "execution" !in o }
        val e = rep.value ?: return null
        val p = e.plan ?: return null
        // Imported task IDs need not resemble their capture ID. The input key can also be a unique prefix.
        if (e.taskId.isNullOrBlank() || (expectedTaskId != null && expectedTaskId != e.taskId) ||
            (expectedTaskId == null && "requested_id" !in o && cmd.id != e.taskId)) return null
        if (p.sha256.length != 64 || !ExecCommand.PLAN_RX.matches(p.sha256) ||
            cmd.plan?.let { !p.sha256.startsWith(it) } == true ||
            cmd.questionId?.let { it != p.question?.questionId } == true) return null
        val matches = when (cmd) {
            is ExecCommand.Approve -> p.approvedBy == "user" && !p.executedUtc.isNullOrBlank() &&
                ((rc == 0 && e.status == "done_pending_confirm") ||
                    (rc == 1 && e.waitingFor == "ops_failed" && e.steps.any { it.ok == false }))
            is ExecCommand.Reject -> rep.ok && e.status == "rejected" &&
                (p.question == null || p.question.answered?.answer == "no")
            is ExecCommand.Postpone -> rep.ok && e.waitsPlan &&
                p.question?.postponements?.lastOrNull()?.let { it.until == cmd.until && it.by == "user" } == true
            is ExecCommand.Rephrase -> rep.ok && e.waitsPlan &&
                p.question?.wordings?.lastOrNull()?.let { it.n == cmd.wording + 1 && it.text.isNotBlank() } == true
        }
        return rep.takeIf { matches }
    }

    // ---- shapes ------------------------------------------------------------------------------------------------
    fun task(o: JsonObject): ExecTask = ExecTask(
        captureId = o.str("capture_id") ?: "", taskId = o.str("task_id"), summary = o.str("summary"),
        quadrant = o.str("quadrant"), deadline = o.str("deadline"), taskStatus = o.str("task_status"),
        execution = o.obj("execution")?.let(::execution),
        createdAt = o.str("created_at"), createdDisplay = o.str("created_display"),
        updatedAt = o.str("updated_at"), updatedDisplay = o.str("updated_display"), timeline = events(o),
    )

    /** 3.1.8.2 history[] of `status` / `list` / `history`: only the timed shape {at, event, text, source, display} */
    fun events(o: JsonObject): List<TimedEvent> = o.objs("history").filter { it.containsKey("text") || it.containsKey("at") }.map {
        TimedEvent(it.str("at")?.takeIf { a -> a.isNotBlank() }, it.str("event"), it.str("text") ?: it.str("event") ?: "?",
            it.str("source"), it.str("display"))
    }

    /** 3.1.8.2 `history <id>` */
    fun history(o: JsonObject): ItemHistory? = o.str("capture_id")?.let { id ->
        ItemHistory(id, o.str("kind"), o.str("summary"), o.str("created_at"), o.str("created_display"),
            o.str("updated_at"), o.str("updated_display"), events(o))
    }

    /** 3.1.8.2 envelope `tz` (object); older MCC: null */
    fun tz(o: JsonObject): TzInfo? = o.obj("tz")?.let {
        TzInfo(it.str("tz"), it.str("source"), it.bool("fallback_utc") == true, it.str("default"), it.str("label"), it.str("problem"),
            o.str("now_utc"), o.str("now_display"))
    }

    fun execution(o: JsonObject): Execution = Execution(
        taskId = o.str("task_id"), route = o.str("route"), routeVia = o.str("route_via"), routeReason = o.str("route_reason"),
        template = o.str("template"), templateVia = o.str("template_via"), action = o.str("action"),
        targetAgent = o.str("target_agent"), status = o.str("status"), waitingFor = o.str("waiting_for"),
        question = o.str("question"), plan = o.obj("plan")?.let(::plan),
        steps = o.objs("steps").map { ExecStep(it.int("n") ?: 0, it.str("kind"), it.str("tool"), it.bool("ok"), it.str("error")) },
        handoffs = o.objs("handoffs").map(::handoff),
        replies = o.objs("replies").map { AgentReply(it.str("handoff_id"), it.str("kind"), it.str("from_agent"), it.str("text"), it.str("received_utc"),
            it.str("relay"), it.any("bus_ref")) },
        questions = o.objs("questions").mapNotNull { q ->
            val id = q.str("question_id") ?: return@mapNotNull null
            AgentQuestion(id, q.str("handoff_id"), q.str("from_agent"), q.str("addressee"), q.str("text") ?: "",
                q.str("asked_utc"), q.str("answered_utc"), q.str("state"))
        },
        confirmation = o.obj("confirmation")?.let(::confirmation),
        history = o.objs("history").map { HistoryRow(it.str("ts"), it.str("status"), it.str("authority"), it.str("note")) },
        updatedUtc = o.str("updated_utc"),
    )

    fun plan(o: JsonObject): ExecPlan = ExecPlan(
        action = o.str("action"),
        ops = o.objs("ops").map { op ->
            PlanOp(op.int("n") ?: 0, op.str("tool") ?: "?",
                op.obj("args")?.mapNotNull { (k, v) -> (v as? JsonPrimitive)?.takeIf { it !is JsonNull }?.let { k to it.content } }?.toMap() ?: emptyMap(),
                when (val deps = op["depends_on"]) {
                    is JsonPrimitive -> listOfNotNull(deps.intOrNull)
                    is JsonArray -> deps.mapNotNull { (it as? JsonPrimitive)?.intOrNull }
                    else -> emptyList()
                })
        },
        sha256 = o.str("sha256") ?: "",
        previews = o.objs("previews").map { PlanPreview(it.str("from"), it.str("to"), it.bool("dry_run") ?: true) },
        problems = o.strList("problems"), approvedUtc = o.str("approved_utc"), approvedBy = o.str("approved_by"),
        executedUtc = o.str("executed_utc"), question = o.obj("question")?.let(::planQuestion),
    )

    /** push buttons `plan.question` {question_id, asked_utc, expires_utc, wordings[], postponements[], answered} */
    fun planQuestion(q: JsonObject): PlanQuestion? = q.str("question_id")?.let { id ->
        PlanQuestion(id, q.str("asked_utc"), q.str("expires_utc"),
            q.objs("wordings").map { w -> PlanWording(w.int("n") ?: 0, w.str("style"), w.str("text") ?: "", w.str("ts"), w.str("by"),
                w.str("requested_by"), w.str("notification")) },
            q.objs("postponements").map { p -> PlanPostponement(p.int("n") ?: 0, p.str("ts"), p.str("until"), p.str("by"), p.int("wording")) },
            q.obj("answered")?.let { a -> PlanAnswered(a.str("answer"), a.str("ts"), a.str("by")) })
    }

    fun handoff(o: JsonObject) = Handoff(o.str("id") ?: "?", o.str("template"), o.str("target_agent"), o.str("outbox_file"),
        o.str("created_utc"), o.str("pushed_utc"))

    fun confirmation(o: JsonObject): Confirmation {
        val b = o.obj("basis")
        val v = o.obj("model_verdict")
        return Confirmation(o.str("confirmed_by"), o.str("mode"), o.str("mode_ru"), o.str("authority"), o.str("ts"),
            b?.str("ledger_receipt"), b?.str("witness_check"), b?.bool("user_decision"),
            v?.let { ModelVerdict(it.obj("model")?.str("id"), it.obj("model")?.str("version"), it.str("verdict"), it.str("reason")) })
    }

    fun priority(o: JsonObject?): PriorityScore? = o?.let {
        PriorityScore(it.int("min"), it.int("max"), it.int("score"), it.strList("unknown"), it.bool("complete") == true,
            it.bool("none") == true, it.str("confidence"),
            it.objs("parts").map { p -> PriorityPart(p.str("part") ?: "?", p.str("ru"), p.int("value")) })
    }

    fun agenda(o: JsonObject): Agenda? = o.obj("agenda")?.let { a ->
        Agenda(a.str("filter") ?: "all", a.int("count") ?: 0, a.objs("tasks").map { t ->
            AgendaRow(t.str("task_id"), t.str("capture_id") ?: "", t.str("quadrant_wire") ?: t.str("quadrant")?.lowercase(),
                t.str("deadline"), t.str("summary"), t.str("task_status"), t.str("task_status_ru"), t.str("proposal_state"),
                t.str("exec_status"), t.str("route"), t.str("confirmed_by"), t.bool("closed_by_model") == true,
                t.str("close_mark_ru"), priority(t.obj("priority")),
                t.str("created_at"), t.str("created_display"), t.str("updated_at"), t.str("updated_display"),
                t.str("block") ?: t.str("quadrant_wire"), t.int("rank"), t.str("rank_set_at"), t.str("rank_set_display"),
                t.strList("priority_words"), t.bool("has_card") == true, t.int("open_clarifications"), t.str("gist"))
        })
    }

    // ---- 3.1.9 meaning card ----------------------------------------------------------------------------------
    fun cardReply(o: JsonObject): CardReply = CardReply(o.str("capture_id"), o.obj("card")?.let(::card),
        o.int("card_history_count") ?: 0, o.str("raw_text"), o.str("punctuated_text"),
        o.obj("compose")?.str("error"), o.obj("answered")?.str("display"))

    fun card(c: JsonObject): MeaningCard? {
        if (c.str("format") != "mcc-card-1") return null
        val ch = c.obj("checks")
        // x_mccpipe.options_not_in_text: {clarification, option_index (from 1), option}; kept only when that place holds that text
        val nit = c.obj("x_mccpipe")?.objs("options_not_in_text").orEmpty()
        val notInText = { q: JsonObject -> val opts = q.strList("options")
            nit.filter { it.str("clarification") == q.str("id") }.mapNotNull { e -> e.int("option_index")?.takeIf { k ->
                k in 1..opts.size && (e.str("option") == null || e.str("option") == opts[k - 1]) } }.toSet() }
        return MeaningCard(
            "mcc-card-1", c.str("capture_id") ?: "", c.str("raw_text") ?: "", c.str("raw_sha256"), c.str("punctuated_text"),
            c.obj("punct")?.str("state"), c.obj("punct")?.str("reason"), c.obj("produced_by")?.str("kind"), c.obj("produced_by")?.str("model"),
            c.obj("gist")?.str("text"), c.obj("deadline")?.str("text"),
            c.objs("groups").map { g -> CardGroup(g.str("name") ?: "", g.objs("facts").mapNotNull { f ->
                f.str("id")?.let { CardFact(it, f.str("text") ?: "", qty(f.obj("quantity")), f.bool("needs_clarification") == true, spans(f)) } }, g.str("id")) },
            c.objs("tasks").mapNotNull { t -> t.str("id")?.let { id -> CardTask(id, t.int("n"), t.str("title") ?: id,
                t.objs("items").mapNotNull { i -> i.str("id")?.let { CardItem(it, i.str("name") ?: "", qty(i.obj("quantity")), spans(i)) } },
                t.strList("priority_words"), t.str("quadrant"), t.str("target_agent"), t.bool("needs_clarification") == true,
                t.strList("after"), spans(t)) } },
            c.objs("clarifications").mapNotNull { q -> q.str("id")?.let { id -> val a = q.obj("answer")
                Clarification(id, q.str("kind") ?: "unclear_word", q.str("question") ?: "", q.strList("options"), spans(q), q.strList("blocks"),
                    a?.str("text") ?: q.str("answer"), a?.int("option"), q.str("status") ?: "open", q.str("answered_at"),
                    q.str("answered_display"), q.str("reason"), q.str("kind_given"), q.str("by") ?: q.str("asked_by"),
                    q.strList("asked_by"), q.str("agreement"), q.strList("kinds"),
                    q.obj("other_question")?.let { o -> o.str("question")?.let { OtherQuestion(o.str("by"), o.str("kind"), it) } },
                    notInText(q)) } },
            ch?.let { CardChecks(it.bool("ok") == true, it.int("words"), (it["uncovered"] as? JsonArray)?.size ?: 0, it.int("open_clarifications") ?: 0) },
            c.strList("warnings") + c.objs("warnings").mapNotNull { it.str("text") ?: it.str("code") },
            c.objs("history").map { h -> CardEvent(h.str("at"), h.str("event") ?: "", h.str("display"), cardEventRu(h)) },
            c.str("created_display"),
            c.objs("buckets").mapNotNull { b -> (b.str("name") ?: b.str("bucket"))?.let { CardBucket(it, spans(b), b.str("id")) } },
            Parse071.suggestions(c), c.str("suggest"),
        )
    }

    private fun cardEventRu(h: JsonObject): String = when (h.str("event")) {
        "created" -> "card created by " + (CardLabels.PRODUCED_RU[h.str("by")] ?: h.str("by") ?: "?")
        "accepted" -> "MCC checks · " + (if (h.bool("checks_ok") == true) "no questions" else "open clarifications · " + (h.int("open_clarifications") ?: 0))
        "answered" -> "user reply to ${h.str("clarification_id") ?: "?"}: “${h.obj("answer")?.str("text") ?: ""}”" +
            (h.obj("previous")?.str("text")?.let { " (previously “$it”)" } ?: "")
        "answer_carried" -> "reply carried over from the previous card · ${h.str("clarification_id") ?: "?"}"
        "suggestion_accepted" -> "proposal ${h.str("suggestion_id") ?: "?"} became a task" + (h.str("task_id")?.let { " $it" } ?: "")
        "suggestion_carried" -> "accepted proposal carried over from the previous card · ${h.str("suggestion_id") ?: "?"}"
        else -> h.str("text") ?: h.str("event") ?: ""
    }

    private fun spans(o: JsonObject): List<Span> = o.objs("source_spans").map { Span(it.int("start"), it.int("end"), it.str("quote") ?: "") }
    private fun qty(q: JsonObject?): Quantity? = q?.let {
        Quantity(it.any("total"), it.str("unit"), it.objs("parts").map { p -> QPart(p.str("kind") ?: "", p.any("count") ?: "?") },
            it.obj("remainder")?.any("count"), it.obj("remainder")?.str("note"))
    }

    fun tasks(o: JsonObject): List<ExecTask> = (o.objs("tasks") + o.objs("started")).map(::task)
    fun status(o: JsonObject): ExecTask? = o.obj("task")?.let(::task)
    fun executionOf(o: JsonObject): Execution? = o.obj("execution")?.let(::execution)

    fun templates(o: JsonObject) = TemplateSet(
        o.objs("templates").mapNotNull { t -> t.str("id")?.let { HandoffTemplate(it, t.str("agent"), t.str("title") ?: it, t.str("ask")) } },
        o.obj("local_actions")?.strList("read") ?: emptyList(), o.obj("local_actions")?.strList("write") ?: emptyList())

    fun statuses(o: JsonObject): List<StatusDef> = o.objs("statuses").mapNotNull { s ->
        val c = s.str("code") ?: return@mapNotNull null
        StatusDef(c, s.str("label_ru") ?: c, s.str("who"), s.str("action"))
    }

    fun outbox(o: JsonObject): List<OutboxRow> = o.objs("pending").mapNotNull { r ->
        r.str("id")?.let { OutboxRow(it, r.str("file"), r.str("template"), r.str("target_agent"), r.str("created_utc")) }
    }

    fun notice(n: JsonObject) = Notice(n.str("format"), n.str("task_id"), n.str("capture_id"), n.str("title") ?: "MCC",
        n.str("text") ?: "", n.objs("actions").mapNotNull { it.str("label") }, n.str("created_utc") ?: n.str("ts"),
        n.str("question_id"), n.str("kind"), n.str("file"),
        // push buttons plan question: the app maps an action id to its own fixed method and never runs text from the file
        actionIds = n.objs("actions").mapNotNull { it.str("id") }, questionType = n.str("question_type"), planSha = n.str("plan_sha"),
        wording = n.int("wording"), wordingsMax = n.int("wordings_max"), question = n.str("question"), brief = n.str("brief"),
        summary = n.str("summary"), askedUtc = n.str("asked_utc"), expiresUtc = n.str("expires_utc"),
        planGeneration = n.int("plan_generation"), bindsQuestionId = n["binds_question_id"] == JsonPrimitive(true))

    fun notifications(o: JsonObject): List<Notice> = o.objs("notifications").map(::notice)

    fun trash(o: JsonObject): List<TrashRow> = o.objs("trash").mapNotNull { t ->
        t.str("trash_id")?.let { TrashRow(it, t.str("original_path"), t.str("trashed_utc"), t.str("trash_until"), t.str("restored_utc"),
            t.str("task_id"), t.bool("expired") == true) }
    }

    /** 0.7.1 (MCC 3.1.10) envelope `task_trash` {days, rows[], note} */
    fun taskTrash(o: JsonObject): TaskTrash? = o.obj("task_trash")?.let { t ->
        TaskTrash(t.int("days") ?: mcc.core.v080.TrashPeriod.DEFAULT, t.objs("rows").mapNotNull { r ->
            r.str("capture_id")?.let { id ->
                val st = r.str("state") ?: "trashed"
                TaskTrashRow(id, r.str("task_id"), r.str("summary") ?: id, r.str("quadrant"), st,
                    r.str("state_ru") ?: if (st == "delete_requested") "deletion requested" else "in task trash",
                    r.str("at"), r.str("at_display"), r.str("until"), r.bool("expired") == true, r.str("handoff_id"), r.str("to"))
            }
        }, t.str("note"))
    }

    fun taskTrashResult(o: JsonObject): TaskTrashResult? {
        val r = o.obj("result") ?: return null
        val tt = r.obj("task_trash")
        return TaskTrashResult(r.str("capture_id"), tt?.str("state"), tt?.str("state_ru"), tt?.str("handoff_id") ?: r.str("withdraw_handoff_id"),
            r.str("restored_from"), taskTrash(o))
    }

    fun autoReview(o: JsonObject): AutoReview? = o.obj("auto_review")?.let { a ->
        AutoReview(a.bool("enabled") == true, a.str("mode_id"), a.str("version"), a["scope"]?.takeIf { it !is JsonNull }?.toString(),
            a.str("responsibility"), a.str("note"), a.obj("enabled_by")?.str("kind"))
    }

    fun rule(o: JsonObject): RuleMode? = o.obj("rule")?.let { r ->
        RuleMode(r.bool("enabled") == true, r.str("rule_id") ?: r.str("id"), r.str("version") ?: r.str("rule_version"),
            r["scope"]?.takeIf { it !is JsonNull }?.toString(), r.str("note"))
    }

    fun passport(o: JsonObject): PassportFile? = o.obj("passport")?.let { p ->
        p.str("path")?.let { PassportFile(it, p.str("passport_id"), p.str("sha256"), p.int("known_count"), p.strList("report")) }
    }

    fun preview(o: JsonObject): PassportPreviewData? = o.obj("preview")?.let { p ->
        PassportPreviewData(p.bool("ok") == true, p.str("file"), p.str("sha256"), p.str("passport_id"), p.strList("errors"),
            p.objs("items").mapNotNull { i ->
                i.str("id")?.let { PassportRow(it, i.str("kind"), i.str("section"), i.str("summary") ?: it, i.str("status") ?: "ok",
                    i.str("conflict"), i.str("reason"), i.bool("default_checked") == true) }
            },
            p.strList("report"), p.bool("already_applied") == true, p.str("delta_sha256"),
            p.obj("counts")?.mapNotNull { (k, v) -> (v as? JsonPrimitive)?.intOrNull?.let { k to it } }?.toMap() ?: emptyMap())
    }

    fun langPacks(o: JsonObject): LangPacks? = o.obj("lang_packs")?.let { l ->
        LangPacks(mcc.core.vocab.LangCanon.ordered(l.strList("active")), l.objs("packs").mapNotNull { p ->
            p.str("lang")?.takeIf { it in mcc.core.vocab.LangCanon.CODES }?.let { LangPack(it, p.str("name"), p.str("version"), p.bool("ok") == true, p.strList("problems")) }
        }, chosen = l.bool("chosen"), source = l.str("source"),
            otherPacksActive = l.strList("active").any { it !in mcc.core.vocab.LangCanon.CODES })
    }

    /** `mcc-capture.sh --split=FILE` text */
    fun split(rc: Int?, stdout: String): SplitReply {
        val lines = stdout.lines().map { it.trim() }.filter { it.isNotEmpty() }
        return SplitReply(rc, rc == 0, lines.firstOrNull { it.startsWith("Split") } ?: lines.firstOrNull(),
            lines.filter { it.startsWith("task:") }.map { it.removePrefix("task:").trim() },
            lines.filter { it.startsWith("warning:") }.map { it.removePrefix("warning:").trim() }, stdout)
    }

    /** the fixed token check prints "MCC_TOKEN present|missing" */
    fun tokenPresent(stdout: String): Boolean? = stdout.lines().map { it.trim() }.firstOrNull { it.startsWith(ExecCommand.TOKEN_MARK) }
        ?.let { it.endsWith("present") }

    // ---- helpers -----------------------------------------------------------------------------------------------
    private fun JsonObject.str(k: String): String? = (this[k] as? JsonPrimitive)?.let { if (it is JsonNull) null else it.content }
    private fun JsonObject.any(k: String): String? = when (val v = this[k]) {
        null, is JsonNull -> null; is JsonPrimitive -> v.content; else -> v.toString() }
    private fun JsonObject.bool(k: String): Boolean? = (this[k] as? JsonPrimitive)?.booleanOrNull
    private fun JsonObject.int(k: String): Int? = (this[k] as? JsonPrimitive)?.intOrNull
    private fun JsonObject.obj(k: String): JsonObject? = this[k] as? JsonObject
    private fun JsonObject.objs(k: String): List<JsonObject> = (this[k] as? JsonArray)?.filterIsInstance<JsonObject>() ?: emptyList()
    private fun JsonObject.strList(k: String): List<String> =
        (this[k] as? JsonArray)?.mapNotNull { e: JsonElement -> (e as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content } ?: emptyList()
}
