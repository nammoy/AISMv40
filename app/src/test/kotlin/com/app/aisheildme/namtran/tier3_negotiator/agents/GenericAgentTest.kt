package com.app.aisheildme.namtran.tier3_negotiator.agents

import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.AiDecision
import com.app.aisheildme.namtran.tier2_vault.gateway.DataCategory
import com.app.aisheildme.namtran.tier3_negotiator.UserAnswer
import com.app.aisheildme.namtran.tier3_negotiator.agents.healthcare.HealthTools
import com.app.aisheildme.namtran.tier3_negotiator.config.AgentCatalog
import com.app.aisheildme.namtran.tier3_negotiator.config.AgentCatalogValidator
import com.app.aisheildme.namtran.tier3_negotiator.config.CatalogAgent
import com.app.aisheildme.namtran.tier3_negotiator.config.CatalogStep
import com.app.aisheildme.namtran.tier3_negotiator.config.RealSeed
import com.app.aisheildme.namtran.tier3_negotiator.config.db.SideEffect
import com.app.aisheildme.namtran.tier3_negotiator.config.db.StepType
import com.app.aisheildme.namtran.tier3_negotiator.memory.TaskContext
import com.app.aisheildme.namtran.tier3_negotiator.orchestrator.CatalogHandlerRegistry
import com.app.aisheildme.namtran.tier3_negotiator.orchestrator.StepResult
import com.app.aisheildme.namtran.tier3_negotiator.orchestrator.TaskHandler
import com.app.aisheildme.namtran.tier3_negotiator.orchestrator.TaskScope
import com.app.aisheildme.namtran.tier3_negotiator.orchestrator.UnsupportedRequestHandler
import com.app.aisheildme.namtran.tier3_negotiator.policy.PolicyDecision
import com.app.aisheildme.namtran.tier3_negotiator.router.IntentKey
import com.app.aisheildme.namtran.tier3_negotiator.router.Route
import com.app.aisheildme.namtran.tier3_negotiator.router.TestIntents.Banking
import com.app.aisheildme.namtran.tier3_negotiator.router.TestIntents.Healthcare
import com.app.aisheildme.namtran.tier3_negotiator.tools.AgentTool
import com.app.aisheildme.namtran.tier3_negotiator.tools.ToolCall
import com.app.aisheildme.namtran.tier3_negotiator.tools.ToolResult
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [GenericAgent] and [CatalogHandlerRegistry] on the real seed files, with recording tools in place
 * of the vault reads. The rules here are the ones that stay in code whatever the configuration says.
 */
class GenericAgentTest {

    /** Records every call and answers "ok (<n>)". */
    private class RecordingTool(private val records: Int = 2) : AgentTool {
        val calls = mutableListOf<ToolCall>()
        override suspend fun invoke(call: ToolCall): ToolResult {
            calls += call
            return ToolResult("ok ($records)", records, "thing")
        }
    }

    private val recorders = HealthTools.run { listOf(NEXT_APPOINTMENT, APPOINTMENTS, MEDICATIONS, ALLERGIES, DOCTORS) }
        .associateWith { RecordingTool() }

    private fun agent(catalog: AgentCatalog = RealSeed.catalog, tools: Map<String, AgentTool> = recorders) =
        GenericAgent(catalog, catalog.agent("HEALTHCARE")!!, tools)

    private fun route(intent: IntentKey, slots: Map<String, String> = emptyMap()) = Route(intent.industry, intent.name, slots, confidence = 1f)

    private fun consent(vararg categories: DataCategory) = PolicyDecision(AiDecision.APPROVE, "test", categories.toSet(), emptySet())

    private suspend fun GenericAgent.run(intent: IntentKey, slots: Map<String, String> = emptyMap(), consent: PolicyDecision? = consentFor(intent)) =
        start(TaskScope("t1", 7L, route(intent, slots), TaskContext(), consent))

    private fun consentFor(intent: IntentKey) = PolicyDecision(AiDecision.APPROVE, "test", agent().needs(route(intent)).categories, emptySet())

    private fun HealthcareCatalog(edit: (CatalogAgent) -> CatalogAgent): AgentCatalog =
        RealSeed.catalog.copy(agents = RealSeed.catalog.agents.map { if (it.code == "HEALTHCARE") edit(it) else it })

    // ---- Needs and answers ----

    @Test fun needs_are_the_union_of_the_workflow_tools_declarations() {
        val needs = agent().needs(route(Healthcare.LIST_MEDICATIONS))
        assertEquals("PERSONAL_HEALTH", needs.domain?.name)
        assertEquals(setOf(DataCategory.HEALTH_MEDICATIONS, DataCategory.HEALTH_PROVIDERS), needs.categories)
        assertTrue(agent().needs(route(Healthcare.BOOK_APPOINTMENT)).isEmpty)
        assertTrue("An intent of another agent reads nothing", agent().needs(route(Banking.ACCOUNT_BALANCE)).isEmpty)
    }

    @Test fun slot_inputs_are_filled_from_the_route_and_absent_slots_are_left_out() = runTest {
        val tool = recorders.getValue(HealthTools.APPOINTMENTS)
        agent().run(Healthcare.LIST_APPOINTMENTS, mapOf("time_range" to "next_week"))
        agent().run(Healthcare.LIST_APPOINTMENTS)
        assertEquals(mapOf("time_range" to "next_week"), tool.calls[0].args)
        assertEquals(emptyMap<String, String>(), tool.calls[1].args)
        assertEquals("t1", tool.calls[0].taskId)
        assertEquals(7L, tool.calls[0].userId)
    }

    @Test fun a_tool_sees_only_the_categories_it_declares() = runTest {
        val tool = recorders.getValue(HealthTools.ALLERGIES)
        agent().run(Healthcare.LIST_ALLERGIES, consent = consent(DataCategory.HEALTH_ALLERGIES, DataCategory.HEALTH_MEDICATIONS))
        assertEquals(setOf(DataCategory.HEALTH_ALLERGIES), tool.calls.single().consent!!.allowed)
    }

    @Test fun no_consent_reaches_the_tool_as_none() = runTest {
        val tool = recorders.getValue(HealthTools.DOCTORS)
        agent().run(Healthcare.LIST_DOCTORS, consent = null)
        assertNull(tool.calls.single().consent)
    }

    @Test fun the_answer_names_its_source_and_only_the_allowed_categories() = runTest {
        val answer = agent().run(Healthcare.NEXT_APPOINTMENT, consent = consent(DataCategory.RESERVATION_DETAILS)) as StepResult.Answer
        assertEquals("ok (2)", answer.text)
        assertEquals("Processed on-device · source: your vault (2 thing records)", answer.provenance)
        assertEquals("DOCTOR", answer.domain?.name)
        assertEquals(setOf(DataCategory.RESERVATION_DETAILS), answer.categories)
    }

    @Test fun an_answer_step_uses_the_template_and_calls_no_tool() = runTest {
        val answer = agent().run(Healthcare.BOOK_APPOINTMENT, consent = null) as StepResult.Answer
        assertTrue(answer.text.startsWith("I can't book appointments yet."))
        assertEquals(GenericAgent.NO_VAULT_DATA, answer.provenance)
        assertTrue(recorders.values.all { it.calls.isEmpty() })
    }

    @Test fun resume_has_nothing_to_resume() = runTest {
        val result = agent().resume(TaskScope("t1", 7L, route(Healthcare.LIST_ALLERGIES), TaskContext()), UserAnswer.Text("yes"))
        assertTrue(result is StepResult.Fail)
    }

    // ---- Rules that stay in code ----

    @Test fun a_tool_not_granted_to_the_agent_is_never_called() = runTest {
        val catalog = HealthcareCatalog { it.copy(tools = it.tools.filterNot { g -> g.toolCode == HealthTools.ALLERGIES }) }
        val result = agent(catalog).run(Healthcare.LIST_ALLERGIES)
        assertEquals(StepResult.Fail("The Healthcare agent isn't allowed to use vault.health.allergies."), result)
        assertTrue(recorders.getValue(HealthTools.ALLERGIES).calls.isEmpty())
    }

    @Test fun a_grant_without_local_answer_is_not_enough() = runTest {
        val catalog = HealthcareCatalog { a -> a.copy(tools = a.tools.map { it.copy(purposes = listOf("VENDOR_SHARE")) }) }
        assertTrue(agent(catalog).run(Healthcare.LIST_ALLERGIES) is StepResult.Fail)
    }

    @Test fun a_switched_off_tool_is_never_called() = runTest {
        val catalog = RealSeed.catalog.copy(tools = RealSeed.catalog.tools.map { if (it.code == HealthTools.ALLERGIES) it.copy(enabled = false) else it })
        assertEquals(StepResult.Fail("The tool vault.health.allergies isn't available."), agent(catalog).run(Healthcare.LIST_ALLERGIES))
    }

    @Test fun a_tool_with_a_side_effect_is_refused_until_approvals_exist() = runTest {
        val catalog = RealSeed.catalog.copy(tools = RealSeed.catalog.tools.map { if (it.code == HealthTools.ALLERGIES) it.copy(sideEffect = SideEffect.LOCAL) else it })
        assertTrue(agent(catalog).run(Healthcare.LIST_ALLERGIES) is StepResult.Fail)
        assertTrue(recorders.getValue(HealthTools.ALLERGIES).calls.isEmpty())
    }

    @Test fun a_tool_with_no_compiled_code_fails_cleanly() = runTest {
        assertEquals(
            StepResult.Fail("The tool vault.health.allergies isn't installed in this version of the app."),
            agent(tools = emptyMap()).run(Healthcare.LIST_ALLERGIES),
        )
    }

    @Test fun a_tool_is_called_at_most_max_calls_per_task_times() = runTest {
        val workflow = RealSeed.catalog.intent("HEALTHCARE.LIST_ALLERGIES")!!.workflowCode!!
        val step = RealSeed.catalog.workflows.getValue(workflow).single()
        val twice = RealSeed.catalog.copy(workflows = RealSeed.catalog.workflows + (workflow to listOf(step, step.copy(stepNo = 2))))
        assertEquals(StepResult.Fail("The tool vault.health.allergies was called too many times."), agent(twice).run(Healthcare.LIST_ALLERGIES))
        assertEquals(1, recorders.getValue(HealthTools.ALLERGIES).calls.size)
    }

    @Test fun an_ask_user_step_waits_and_the_agent_resumes_it() = runTest {
        val workflow = RealSeed.catalog.intent("HEALTHCARE.LIST_ALLERGIES")!!.workflowCode!!
        val ask = CatalogStep(workflow, 1, StepType.ASK_USER, null, "healthcare.booking_not_yet", emptyMap(), "reply", null, "FAIL", null)
        val tool = RealSeed.catalog.workflows.getValue(workflow).single().copy(stepNo = 2)
        val catalog = RealSeed.catalog.copy(workflows = RealSeed.catalog.workflows + (workflow to listOf(ask, tool)))
        val question = agent(catalog).run(Healthcare.LIST_ALLERGIES) as StepResult.Ask
        assertTrue(question.question.startsWith("I can't book appointments yet."))
        assertTrue(recorders.getValue(HealthTools.ALLERGIES).calls.isEmpty())

        val scope = TaskScope("t1", 7L, route(Healthcare.LIST_ALLERGIES), question.context!!, consentFor(Healthcare.LIST_ALLERGIES))
        val answer = agent(catalog).resume(scope, UserAnswer.Text("ok")) as StepResult.Answer
        assertEquals("ok (2)", answer.text)
        assertEquals(1, recorders.getValue(HealthTools.ALLERGIES).calls.size)
    }

    // ---- Registry ----

    private val unsupported = UnsupportedRequestHandler()

    private fun registry(catalog: AgentCatalog = RealSeed.catalog, handlers: Map<String, TaskHandler> = emptyMap()) =
        CatalogHandlerRegistry({ catalog }, recorders, handlers, unsupported)

    @Test fun intents_with_a_workflow_run_on_the_generic_agent() = runTest {
        assertTrue(registry().handlerFor(route(Healthcare.LIST_ALLERGIES)) is GenericAgent)
    }

    @Test fun intents_without_a_workflow_and_unknown_routes_are_unsupported() = runTest {
        assertSame(unsupported, registry().handlerFor(route(Banking.ACCOUNT_BALANCE)))
        assertSame(unsupported, registry().handlerFor(Route(null, Route.UNKNOWN_INTENT, confidence = 0f)))
    }

    @Test fun a_switched_off_agent_is_unsupported() = runTest {
        val off = RealSeed.catalog.disabling(setOf("HEALTHCARE"))
        assertSame(unsupported, registry(off).handlerFor(route(Healthcare.LIST_ALLERGIES)))
    }

    @Test fun a_handler_key_picks_the_compiled_handler() = runTest {
        val custom = object : TaskHandler {
            override suspend fun start(scope: TaskScope) = StepResult.Fail("custom")
            override suspend fun resume(scope: TaskScope, answer: UserAnswer) = StepResult.Fail("custom")
        }
        val catalog = HealthcareCatalog { it.copy(handlerKey = "custom") }
        assertSame(custom, registry(catalog, mapOf("custom" to custom)).handlerFor(route(Healthcare.LIST_ALLERGIES)))
        assertSame(unsupported, registry(catalog).handlerFor(route(Healthcare.LIST_ALLERGIES)))
    }

    // ---- Validator ----

    @Test fun the_validator_catches_tool_and_workflow_mistakes() {
        val keys = recorders.keys
        val mixed = RealSeed.catalog.copy(workflows = RealSeed.catalog.workflows.mapValues { (code, steps) ->
            if (code == "healthcare.list_allergies") steps + steps.single().copy(stepNo = 2, toolCode = HealthTools.DOCTORS) else steps
        })
        val badSlot = RealSeed.catalog.copy(workflows = RealSeed.catalog.workflows.mapValues { (code, steps) ->
            if (code == "healthcare.list_allergies") listOf(steps.single().copy(inputMap = mapOf("doctor_name" to "slot.doctor_name"))) else steps
        })
        val messages = { catalog: AgentCatalog, k: Set<String> -> AgentCatalogValidator(toolImplKeys = k).validate(catalog).map { it.message } }

        assertTrue(messages(mixed, keys).any { it == "workflow healthcare.list_allergies reads more than one vault domain: DOCTOR, PERSONAL_HEALTH" })
        assertTrue(messages(badSlot, keys).any { it == "HEALTHCARE.LIST_ALLERGIES: workflow healthcare.list_allergies reads slot doctor_name, which the intent doesn't declare" })
        assertTrue(messages(RealSeed.catalog, keys - HealthTools.DOCTORS).contains("tool vault.health.doctors: no compiled tool is bound to vault.health.doctors"))
        assertTrue(messages(RealSeed.catalog, keys + "spare").contains("compiled tool spare has no tool_registry row"))
    }
}
