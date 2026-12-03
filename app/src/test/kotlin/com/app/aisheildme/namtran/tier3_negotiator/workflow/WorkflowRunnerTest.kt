package com.app.aisheildme.namtran.tier3_negotiator.workflow

import com.app.aisheildme.namtran.tier2_vault.data.ai.OnDeviceAiStatus
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.AiDecision
import com.app.aisheildme.namtran.tier3_negotiator.ApprovalRequest
import com.app.aisheildme.namtran.tier3_negotiator.UserAnswer
import com.app.aisheildme.namtran.tier3_negotiator.agents.healthcare.HealthTools
import com.app.aisheildme.namtran.tier3_negotiator.config.AgentCatalog
import com.app.aisheildme.namtran.tier3_negotiator.config.CatalogPrompt
import com.app.aisheildme.namtran.tier3_negotiator.config.CatalogStep
import com.app.aisheildme.namtran.tier3_negotiator.config.RealSeed
import com.app.aisheildme.namtran.tier3_negotiator.config.db.PromptPurpose
import com.app.aisheildme.namtran.tier3_negotiator.config.db.StepType
import com.app.aisheildme.namtran.tier3_negotiator.llm.LlmResult
import com.app.aisheildme.namtran.tier3_negotiator.llm.LlmRuntime
import com.app.aisheildme.namtran.tier3_negotiator.memory.TaskContext
import com.app.aisheildme.namtran.tier3_negotiator.orchestrator.StepResult
import com.app.aisheildme.namtran.tier3_negotiator.orchestrator.TaskScope
import com.app.aisheildme.namtran.tier3_negotiator.policy.PolicyDecision
import com.app.aisheildme.namtran.tier3_negotiator.router.Route
import com.app.aisheildme.namtran.tier3_negotiator.router.TestIntents.Healthcare
import com.app.aisheildme.namtran.tier3_negotiator.tools.AgentTool
import com.app.aisheildme.namtran.tier3_negotiator.tools.ToolCall
import com.app.aisheildme.namtran.tier3_negotiator.tools.ToolResult
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [WorkflowRunner] on the real seed catalog plus test workflows and prompts, with a recording
 * doctors tool in place of the vault read.
 */
class WorkflowRunnerTest {

    /** Answers "<n> doctors for <doctor_name>" with [records] records. */
    private class DoctorsTool(var records: Int = 2) : AgentTool {
        val calls = mutableListOf<ToolCall>()
        override suspend fun invoke(call: ToolCall): ToolResult {
            calls += call
            return ToolResult("$records doctors for ${call.args["doctor_name"] ?: "anyone"}", records, "doctor")
        }
    }

    private class FakeModel(private val reply: LlmResult) : LlmRuntime {
        val prompts = mutableListOf<String>()
        override suspend fun status() = OnDeviceAiStatus.Ready
        override suspend fun complete(prompt: String, temperature: Float, maxOutputTokens: Int, timeoutMs: Long): LlmResult {
            prompts += prompt
            return reply
        }
    }

    private val doctors = DoctorsTool()
    private val tools: Map<String, AgentTool> = mapOf(HealthTools.DOCTORS to doctors)

    private fun step(
        no: Int, type: StepType, tool: String? = null, prompt: String? = null, inputs: Map<String, String> = emptyMap(),
        out: String? = null, condition: String? = null, onFail: String = "FAIL", next: Int? = null,
    ) = CatalogStep(WF, no, type, tool, prompt, inputs, out, condition, onFail, next)

    private fun prompt(code: String, body: String) =
        CatalogPrompt(code, 1, "HEALTHCARE", PromptPurpose.ANSWER, body, 0.2f, 64, null, true)

    private val prompts = listOf(
        prompt("t.which", "Which doctor?"),
        prompt("t.found", "Found: {{found}}"),
        prompt("t.none", "No doctors."),
        prompt("t.share", "Share {{doctor}}'s details with the clinic?"),
        prompt("t.shared", "Shared {{doctor}}."),
        prompt("t.summarize", "Summarize: {{found}}"),
        prompt("t.summary", "Summary: {{summary}}"),
    )

    private fun catalog(vararg steps: CatalogStep): AgentCatalog =
        RealSeed.catalog.copy(prompts = RealSeed.catalog.prompts + prompts, workflows = RealSeed.catalog.workflows + (WF to steps.toList()))

    private fun runner(catalog: AgentCatalog, llm: LlmRuntime? = null) =
        WorkflowRunner(catalog, catalog.agent("HEALTHCARE")!!, tools, llm)

    private val consent = PolicyDecision(AiDecision.APPROVE, "consent ok", RealSeed.catalog.tool(HealthTools.DOCTORS)!!.dataCategories
        .mapNotNull(com.app.aisheildme.namtran.tier2_vault.gateway.DataCategory::fromCode).toSet(), emptySet())

    private val events = mutableListOf<StepEvent>()

    private fun scope(context: TaskContext = TaskContext(), slots: Map<String, String> = emptyMap()) =
        TaskScope("t1", 7L, Route(Healthcare.LIST_DOCTORS.industry, Healthcare.LIST_DOCTORS.name, slots, confidence = 1f), context, consent, StepLog { events += it })

    /** "<step> <type> <status> <records> <code>" per logged step. */
    private fun logged() = events.map { e -> listOfNotNull("${e.stepNo}", e.type.name, e.status.name, e.records?.toString(), e.errorCode).joinToString(" ") }

    // ---- Execution log (2.0e) ----

    @Test fun every_step_is_logged_with_what_ran_and_never_the_data() = runTest {
        val c = catalog(
            step(1, StepType.TOOL, tool = HealthTools.DOCTORS, out = "found"),
            step(2, StepType.BRANCH, condition = "empty(found)", next = 5),
            step(3, StepType.TOOL, tool = HealthTools.DOCTORS, condition = "slot(doctor_name) present"),
            step(4, StepType.ANSWER, prompt = "t.found"),
            step(5, StepType.ANSWER, prompt = "t.none"),
        )
        runner(c).start(scope(), WF)
        assertEquals(listOf("1 TOOL OK 2", "2 BRANCH OK", "3 TOOL SKIPPED", "4 ANSWER OK"), logged())
        assertEquals(HealthTools.DOCTORS, events[0].toolCode)
        assertEquals("t.found", events[3].promptCode)
        assertTrue("No step event carries a data value", events.none { it.toString().contains("doctors for") })
    }

    @Test fun refusals_are_logged_as_denied_or_failed_with_a_fixed_code() = runTest {
        val tooMany = catalog(
            step(1, StepType.TOOL, tool = HealthTools.DOCTORS),
            step(2, StepType.TOOL, tool = HealthTools.DOCTORS, onFail = "SKIP"),
            step(3, StepType.LLM, prompt = "t.which", out = "x", onFail = "SKIP"),
            step(4, StepType.ANSWER, prompt = "t.none"),
        )
        runner(tooMany).start(scope(), WF)
        assertEquals(listOf("1 TOOL OK 2", "2 TOOL DENIED MAX_CALLS", "3 LLM FAILED MODEL_UNAVAILABLE", "4 ANSWER OK"), logged())

        events.clear()
        WorkflowRunner(tooMany, tooMany.agent("HEALTHCARE")!!, emptyMap()).start(scope(), WF)
        assertEquals("1 TOOL FAILED NOT_INSTALLED", logged().first())
    }

    @Test fun waiting_steps_and_the_approval_outcome_are_logged() = runTest {
        val r = runner(catalog(*askThenApprove))
        val ask = r.start(scope(), WF) as StepResult.Ask
        val approval = r.resume(scope(ask.context!!), UserAnswer.Text("Okafor"), WF) as StepResult.NeedApproval
        r.resume(scope(approval.context!!), UserAnswer.Reject, WF)
        assertEquals(listOf("1 ASK_USER ASKED", "2 APPROVAL AWAITING_APPROVAL", "2 APPROVAL DENIED NOT_APPROVED"), logged())
    }

    // ---- Branches and conditions ----

    @Test fun a_branch_jumps_when_its_condition_holds() = runTest {
        val c = catalog(
            step(1, StepType.TOOL, tool = HealthTools.DOCTORS, out = "found"),
            step(2, StepType.BRANCH, condition = "empty(found)", next = 4),
            step(3, StepType.ANSWER, prompt = "t.found"),
            step(4, StepType.ANSWER, prompt = "t.none"),
        )
        assertEquals("Found: 2 doctors for anyone", (runner(c).start(scope(), WF) as StepResult.Answer).text)
        doctors.records = 0
        val none = runner(c).start(scope(), WF) as StepResult.Answer
        assertEquals("No doctors.", none.text)
        assertEquals("Processed on-device · source: your vault (no matching records)", none.provenance)
    }

    @Test fun a_false_condition_skips_the_step() = runTest {
        val c = catalog(
            step(1, StepType.TOOL, tool = HealthTools.DOCTORS, inputs = mapOf("doctor_name" to "slot.doctor_name"), out = "found", condition = "slot(doctor_name) present"),
            step(2, StepType.ANSWER, prompt = "t.none"),
        )
        val skipped = runner(c).start(scope(), WF) as StepResult.Answer
        assertTrue(doctors.calls.isEmpty())
        assertEquals(WorkflowRunner.NO_VAULT_DATA, skipped.provenance)

        runner(c).start(scope(slots = mapOf("doctor_name" to "Okafor")), WF)
        assertEquals(mapOf("doctor_name" to "Okafor"), doctors.calls.single().args)
    }

    @Test fun an_unreadable_condition_fails() = runTest {
        val c = catalog(step(1, StepType.ANSWER, prompt = "t.none", condition = "1 == 1"))
        assertEquals(StepResult.Fail("Workflow $WF step 1 has a condition I can't read."), runner(c).start(scope(), WF))
    }

    @Test fun a_goto_loop_stops_at_max_steps() = runTest {
        val c = catalog(
            step(1, StepType.BRANCH, condition = "slot(doctor_name) missing", next = 1),
            step(2, StepType.ANSWER, prompt = "t.none"),
        )
        assertEquals(StepResult.Fail("Workflow $WF ran more than ${WorkflowRunner.MAX_STEPS} steps; it may loop."), runner(c).start(scope(), WF))
    }

    // ---- on_fail ----

    @Test fun on_fail_skip_and_goto_carry_on_after_a_refused_tool() = runTest {
        val noTools = { c: AgentCatalog -> WorkflowRunner(c, c.agent("HEALTHCARE")!!, emptyMap()) }
        val skip = catalog(
            step(1, StepType.TOOL, tool = HealthTools.DOCTORS, out = "found", onFail = "SKIP"),
            step(2, StepType.ANSWER, prompt = "t.none"),
        )
        assertEquals("No doctors.", (noTools(skip).start(scope(), WF) as StepResult.Answer).text)

        val goto = catalog(
            step(1, StepType.TOOL, tool = HealthTools.DOCTORS, out = "found", onFail = "GOTO:3"),
            step(2, StepType.ANSWER, prompt = "t.found"),
            step(3, StepType.ANSWER, prompt = "t.none"),
        )
        assertEquals("No doctors.", (noTools(goto).start(scope(), WF) as StepResult.Answer).text)

        val fail = catalog(step(1, StepType.TOOL, tool = HealthTools.DOCTORS, out = "found"), step(2, StepType.ANSWER, prompt = "t.none"))
        assertEquals(StepResult.Fail("The tool ${HealthTools.DOCTORS} isn't installed in this version of the app."), noTools(fail).start(scope(), WF))
    }

    // ---- Asking the user ----

    private val askThenLook = arrayOf(
        step(1, StepType.ASK_USER, prompt = "t.which", out = "doctor"),
        step(2, StepType.TOOL, tool = HealthTools.DOCTORS, inputs = mapOf("doctor_name" to "out.doctor"), out = "found"),
        step(3, StepType.ANSWER, prompt = "t.found"),
    )

    @Test fun ask_user_waits_then_the_reply_feeds_later_steps() = runTest {
        val r = runner(catalog(*askThenLook))
        val ask = r.start(scope(), WF) as StepResult.Ask
        assertEquals("Which doctor?", ask.question)
        assertEquals(1, ask.context!!.workflow!!.waitingOn)
        assertEquals(2, ask.context!!.workflow!!.nextStep)
        assertTrue(doctors.calls.isEmpty())

        val answer = r.resume(scope(ask.context!!), UserAnswer.Text("  Okafor "), WF) as StepResult.Answer
        assertEquals("Found: 2 doctors for Okafor", answer.text)
        assertEquals(mapOf("doctor_name" to "Okafor"), doctors.calls.single().args)
        assertEquals("Processed on-device · source: your vault (2 doctor records)", answer.provenance)
        assertNull("Step outputs are dropped when the workflow ends", answer.context!!.workflow)
    }

    @Test fun a_blank_reply_asks_again_and_cancel_stops() = runTest {
        val r = runner(catalog(*askThenLook))
        val ask = r.start(scope(), WF) as StepResult.Ask
        assertEquals(ask, r.resume(scope(ask.context!!), UserAnswer.Text("   "), WF))
        assertEquals(StepResult.Fail(WorkflowRunner.CANCELLED), r.resume(scope(ask.context!!), UserAnswer.Cancel, WF))
        assertTrue(doctors.calls.isEmpty())
    }

    @Test fun resume_needs_a_waiting_step_of_the_same_workflow() = runTest {
        val r = runner(catalog(*askThenLook))
        assertEquals(StepResult.Fail(WorkflowRunner.NOTHING_TO_RESUME), r.resume(scope(), UserAnswer.Text("x"), WF))

        val ask = r.start(scope(), WF) as StepResult.Ask
        val changed = runner(catalog(step(1, StepType.ANSWER, prompt = "t.none")))
        assertEquals(StepResult.Fail(WorkflowRunner.NOTHING_TO_RESUME), changed.resume(scope(ask.context!!), UserAnswer.Text("x"), WF))
        val gone = runner(catalog(step(5, StepType.ANSWER, prompt = "t.none")))
        assertEquals(StepResult.Fail(WorkflowRunner.CHANGED), gone.resume(scope(ask.context!!), UserAnswer.Text("x"), WF))
        assertEquals(StepResult.Fail(WorkflowRunner.CHANGED), r.resume(scope(ask.context!!), UserAnswer.Text("x"), "other.workflow"))
    }

    // ---- Approval ----

    private val askThenApprove = arrayOf(
        step(1, StepType.ASK_USER, prompt = "t.which", out = "doctor"),
        step(2, StepType.APPROVAL, prompt = "t.share", inputs = mapOf("recipient" to "Lakeview Heart Center", "categories" to "health.providers, contact.phone")),
        step(3, StepType.ANSWER, prompt = "t.shared"),
        step(4, StepType.ANSWER, prompt = "t.none"),
    )

    @Test fun approval_shows_the_request_and_continues_when_approved() = runTest {
        val r = runner(catalog(*askThenApprove))
        val ask = r.start(scope(), WF) as StepResult.Ask
        val approval = r.resume(scope(ask.context!!), UserAnswer.Text("Okafor"), WF) as StepResult.NeedApproval
        assertEquals(
            ApprovalRequest("Lakeview Heart Center", "Share Okafor's details with the clinic?", listOf("health.providers", "contact.phone"), "consent ok"),
            approval.request,
        )
        assertEquals("Shared Okafor.", (r.resume(scope(approval.context!!), UserAnswer.Approve, WF) as StepResult.Answer).text)
        assertEquals("Shared Okafor.", (r.resume(scope(approval.context!!), UserAnswer.Text("yes please"), WF) as StepResult.Answer).text)
    }

    @Test fun a_rejected_approval_stops_or_follows_on_fail() = runTest {
        val r = runner(catalog(*askThenApprove))
        val ask = r.start(scope(), WF) as StepResult.Ask
        val approval = r.resume(scope(ask.context!!), UserAnswer.Text("Okafor"), WF) as StepResult.NeedApproval
        assertEquals(StepResult.Fail(WorkflowRunner.NOT_APPROVED), r.resume(scope(approval.context!!), UserAnswer.Reject, WF))
        assertEquals(StepResult.Fail(WorkflowRunner.NOT_APPROVED), r.resume(scope(approval.context!!), UserAnswer.Text("no"), WF))

        val steps = askThenApprove.toMutableList().also { it[1] = it[1].copy(onFail = "GOTO:4") }
        val goto = runner(catalog(*steps.toTypedArray()))
        assertEquals("No doctors.", (goto.resume(scope(approval.context!!), UserAnswer.Reject, WF) as StepResult.Answer).text)
    }

    // ---- The on-device model ----

    private val summarize = arrayOf(
        step(1, StepType.TOOL, tool = HealthTools.DOCTORS, out = "found"),
        step(2, StepType.LLM, prompt = "t.summarize", out = "summary"),
        step(3, StepType.ANSWER, prompt = "t.summary"),
    )

    @Test fun an_llm_step_gets_the_rendered_prompt_and_its_text_feeds_the_answer() = runTest {
        val model = FakeModel(LlmResult.Text("  two doctors  ", 5))
        val answer = runner(catalog(*summarize), model).start(scope(), WF) as StepResult.Answer
        assertEquals(listOf("Summarize: 2 doctors for anyone"), model.prompts)
        assertEquals("Summary: two doctors", answer.text)
    }

    @Test fun an_unavailable_model_fails_the_step_unless_on_fail_says_otherwise() = runTest {
        assertEquals(StepResult.Fail(WorkflowRunner.MODEL_UNAVAILABLE), runner(catalog(*summarize)).start(scope(), WF))
        val timedOut = FakeModel(LlmResult.TimedOut(20_000))
        assertEquals(StepResult.Fail(WorkflowRunner.MODEL_UNAVAILABLE), runner(catalog(*summarize), timedOut).start(scope(), WF))

        val skip = catalog(summarize[0], summarize[1].copy(onFail = "SKIP"), step(3, StepType.ANSWER, prompt = "t.found"))
        assertEquals("Found: 2 doctors for anyone", (runner(skip).start(scope(), WF) as StepResult.Answer).text)
    }

    @Test fun a_template_with_a_missing_value_fails_cleanly() = runTest {
        val c = catalog(step(1, StepType.ANSWER, prompt = "t.found"))
        assertEquals(StepResult.Fail("The template t.found needs found, which this request doesn't have."), runner(c).start(scope(), WF))
    }

    private companion object {
        const val WF = "test.workflow"
    }
}
