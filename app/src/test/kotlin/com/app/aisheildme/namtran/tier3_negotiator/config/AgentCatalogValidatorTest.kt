package com.app.aisheildme.namtran.tier3_negotiator.config

import com.app.aisheildme.namtran.tier3_negotiator.config.db.AgentConfigRows
import com.app.aisheildme.namtran.tier3_negotiator.config.db.AgentRegistryEntity
import com.app.aisheildme.namtran.tier3_negotiator.config.db.AgentToolMappingEntity
import com.app.aisheildme.namtran.tier3_negotiator.config.db.ExampleKind
import com.app.aisheildme.namtran.tier3_negotiator.config.db.IntentExampleEntity
import com.app.aisheildme.namtran.tier3_negotiator.config.db.IntentRegistryEntity
import com.app.aisheildme.namtran.tier3_negotiator.config.db.PolicyEffect
import com.app.aisheildme.namtran.tier3_negotiator.config.db.PolicyRuleEntity
import com.app.aisheildme.namtran.tier3_negotiator.config.db.PolicyScopeType
import com.app.aisheildme.namtran.tier3_negotiator.config.db.PromptPurpose
import com.app.aisheildme.namtran.tier3_negotiator.config.db.PromptTemplateEntity
import com.app.aisheildme.namtran.tier3_negotiator.config.db.SideEffect
import com.app.aisheildme.namtran.tier3_negotiator.config.db.StepType
import com.app.aisheildme.namtran.tier3_negotiator.config.db.ToolKind
import com.app.aisheildme.namtran.tier3_negotiator.config.db.ToolRegistryEntity
import com.app.aisheildme.namtran.tier3_negotiator.config.db.WorkflowStepEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentCatalogValidatorTest {

    private val base: AgentConfigRows = RealSeed.rows

    private fun issues(rows: AgentConfigRows, validator: AgentCatalogValidator = AgentCatalogValidator()) =
        validator.validate(AgentCatalog.from(rows))

    private fun assertError(rows: AgentConfigRows, fragment: String, agent: String? = null, validator: AgentCatalogValidator = AgentCatalogValidator()) {
        val found = issues(rows, validator)
        val match = found.firstOrNull { it.severity == CatalogIssue.Severity.ERROR && fragment in it.message }
        assertTrue("Expected an error containing '$fragment', got:\n${found.joinToString("\n")}", match != null)
        if (agent != null) assertEquals(agent, match!!.agentCode)
    }

    private fun AgentConfigRows.editIntent(code: String, edit: (IntentRegistryEntity) -> IntentRegistryEntity) =
        copy(intents = intents.map { if (it.intent_code == code) edit(it) else it })

    @Test fun unknown_slot_is_an_error_for_that_agent() =
        assertError(base.editIntent("BANKING.SPENDING_SUMMARY") { it.copy(slots = """["merchant"]""") }, "unknown slot merchant", "BANKING")

    @Test fun unknown_vault_domain_is_an_error() =
        assertError(base.copy(agents = base.agents.map { if (it.agent_code == "RETAIL") it.copy(vault_domains = """["SHOPPING"]""") else it }), "unknown vault domain SHOPPING", "RETAIL")

    @Test fun intent_without_terms_is_an_error() =
        assertError(base.copy(examples = base.examples.filterNot { it.intent_code == "HEALTHCARE.LIST_ALLERGIES" && it.kind == ExampleKind.TERM_ALL }), "no TERM_ALL terms", "HEALTHCARE")

    @Test fun terms_that_the_normalizer_would_never_produce_are_errors() {
        val bad = IntentExampleEntity(9_999, "HEALTHCARE.LIST_ALLERGIES", ExampleKind.TERM_ANY, text = "Allergic?")
        assertError(base.copy(examples = base.examples + bad), "term \"Allergic?\"", "HEALTHCARE")
    }

    @Test fun few_shot_example_for_an_unknown_intent_is_an_error() {
        val bad = IntentExampleEntity(9_999, "HEALTHCARE.ORDER_PIZZA", ExampleKind.FEW_SHOT, text = "pizza please", confidence = 0.9f)
        assertError(base.copy(examples = base.examples + bad), "unknown intent HEALTHCARE.ORDER_PIZZA")
    }

    @Test fun few_shot_slot_the_intent_does_not_declare_is_an_error() {
        val bad = IntentExampleEntity(9_999, "HEALTHCARE.LIST_ALLERGIES", ExampleKind.FEW_SHOT, text = "allergies today", expected_slots = """{"time_range":"today"}""")
        assertError(base.copy(examples = base.examples + bad), "uses slot time_range", "HEALTHCARE")
    }

    @Test fun tools_mappings_and_workflows_are_checked() {
        val read = tool("vault.health.allergies", SideEffect.NONE, domain = "PERSONAL_HEALTH", categories = """["health.allergies"]""")
        val notify = tool("local.notify", SideEffect.LOCAL)
        val rows = base.copy(
            tools = listOf(read, notify),
            agentTools = listOf(AgentToolMappingEntity("HEALTHCARE", read.tool_code, """["LOCAL_ANSWER"]""", 3)),
            workflowSteps = listOf(
                WorkflowStepEntity("wf.allergies", 1, StepType.TOOL, tool_code = read.tool_code),
                WorkflowStepEntity("wf.allergies", 2, StepType.TOOL, tool_code = notify.tool_code, on_fail = "GOTO:7"),
            ),
        ).editIntent("HEALTHCARE.LIST_ALLERGIES") { it.copy(workflow_code = "wf.allergies") }

        val found = issues(rows).map { it.message }
        assertTrue(found.any { "is read-only but its workflow calls local.notify (LOCAL)" in it })
        assertTrue(found.any { "calls local.notify, which is not granted" in it })
        assertTrue(found.any { "on_fail GOTO:7 points to no step" in it })
        assertFalse("the granted read tool is fine", found.any { "vault.health.allergies" in it })
    }

    @Test fun outbound_tools_must_require_approval() =
        assertError(base.copy(tools = listOf(tool("vendor.send", SideEffect.OUTBOUND, approval = false))), "must require approval")

    @Test fun tool_categories_must_exist_and_belong_to_the_tools_domain() {
        assertError(base.copy(tools = listOf(tool("t1", SideEffect.NONE, domain = "BANKING", categories = """["finance.bitcoin"]"""))), "unknown data category finance.bitcoin")
        assertError(base.copy(tools = listOf(tool("t2", SideEffect.NONE, domain = "BANKING", categories = """["health.allergies"]"""))), "does not belong to BANKING")
    }

    @Test fun agent_may_not_use_a_tool_outside_its_vault_domains() {
        val bank = tool("vault.banking.tx", SideEffect.NONE, domain = "BANKING", categories = """["finance.transactions"]""")
        val rows = base.copy(tools = listOf(bank), agentTools = listOf(AgentToolMappingEntity("HEALTHCARE", bank.tool_code, """["LOCAL_ANSWER"]""", 1)))
        assertError(rows, "reads BANKING, which is not one of the agent's vault domains", "HEALTHCARE")
    }

    @Test fun unknown_purpose_is_an_error() {
        val read = tool("vault.health.allergies", SideEffect.NONE, domain = "PERSONAL_HEALTH")
        val rows = base.copy(tools = listOf(read), agentTools = listOf(AgentToolMappingEntity("HEALTHCARE", read.tool_code, """["SELL_DATA"]""", 1)))
        assertError(rows, "unknown purpose SELL_DATA", "HEALTHCARE")
    }

    @Test fun tool_implementations_are_checked_once_bound() {
        val rows = base // the real seed: its tools are bound under their own codes
        assertError(rows, "no compiled tool is bound", validator = AgentCatalogValidator(toolImplKeys = setOf("something.else")))
        assertTrue(issues(rows, AgentCatalogValidator(toolImplKeys = null)).isEmpty())
    }

    @Test fun a_prompt_needs_exactly_one_active_version() {
        val second = base.prompts.first { it.template_code == "router.classify" }.copy(version = 2)
        assertError(base.copy(prompts = base.prompts + second), "router.classify has 2 active versions")
    }

    @Test fun malformed_placeholders_are_errors() {
        val bad = PromptTemplateEntity("x.bad", 1, null, PromptPurpose.DRAFT, "Hello {{User Name}}", 0.5f, 50)
        assertError(base.copy(prompts = base.prompts + bad), "malformed placeholder {{User Name}}")
    }

    @Test fun policy_rules_must_name_something_real() {
        val rule = PolicyRuleEntity("r1", PolicyScopeType.CATEGORY, "health.dna", PolicyEffect.DENY, reason = "no")
        assertError(base.copy(policyRules = listOf(rule)), "unknown category health.dna")
        val ok = PolicyRuleEntity("r2", PolicyScopeType.AGENT, "BANKING", PolicyEffect.ASK_USER, reason = "ask first")
        assertTrue(issues(base.copy(policyRules = listOf(ok))).isEmpty())
    }

    @Test fun policy_rule_params_are_checked() {
        fun rule(effect: PolicyEffect, params: String) = PolicyRuleEntity("p-$effect", PolicyScopeType.AGENT, "HEALTHCARE", effect, params, reason = "test")
        assertError(base.copy(policyRules = listOf(rule(PolicyEffect.WITHHOLD_CATEGORY, "{}"))), "WITHHOLD_CATEGORY needs params.category")
        assertError(base.copy(policyRules = listOf(rule(PolicyEffect.WITHHOLD_CATEGORY, """{"category":"health.dna"}"""))), "WITHHOLD_CATEGORY needs params.category")
        assertError(base.copy(policyRules = listOf(rule(PolicyEffect.LIMIT, """{"max_records":0}"""))), "LIMIT needs params.max_records")
        assertError(base.copy(policyRules = listOf(rule(PolicyEffect.LIMIT, """{"max_records":"lots"}"""))), "LIMIT needs params.max_records")
        val ok = listOf(
            rule(PolicyEffect.WITHHOLD_CATEGORY, """{"category":"health.providers"}"""),
            rule(PolicyEffect.LIMIT, """{"max_records":3}"""),
        )
        assertTrue(issues(base.copy(policyRules = ok)).isEmpty())
    }

    @Test fun any_agent_code_can_be_routed_to_since_2_0f() {
        val travel = AgentRegistryEntity("TRAVEL", "Travel", "Trips", """["RESERVATION"]""", sort_order = 9)
        val found = issues(base.copy(agents = base.agents + travel))
        assertFalse(found.any { it.agentCode == "TRAVEL" && (it.severity == CatalogIssue.Severity.ERROR || "Industry" in it.message) })
    }

    @Test fun agents_with_errors_are_switched_off_and_the_others_stay_on() {
        val rows = base.editIntent("BANKING.SPENDING_SUMMARY") { it.copy(slots = """["merchant"]""") }
        val catalog = AgentCatalog.from(rows)
        val failing = AgentCatalogValidator.failingAgents(AgentCatalogValidator().validate(catalog))
        assertEquals(setOf("BANKING"), failing)
        val disabled = catalog.disabling(failing)
        assertEquals(listOf("HEALTHCARE", "RETAIL", "INSURANCE"), disabled.agents.filter { it.enabled }.map { it.code })
    }

    private fun tool(
        code: String,
        effect: SideEffect,
        domain: String? = null,
        categories: String = "[]",
        approval: Boolean = effect == SideEffect.OUTBOUND,
    ) = ToolRegistryEntity(
        tool_code = code,
        kind = if (effect == SideEffect.OUTBOUND) ToolKind.VENDOR_REQUEST else ToolKind.VAULT_READ,
        description = code,
        vault_domain = domain,
        data_categories = categories,
        side_effect = effect,
        requires_approval = approval,
        impl_key = code,
    )

    // ---- Router checks (step 2.0b) ----

    @Test fun an_intent_name_used_by_two_agents_is_an_error_for_the_second() =
        assertError(base.editIntent("BANKING.ACCOUNT_BALANCE") { it.copy(name = "LIST_ALLERGIES") }, "intent name LIST_ALLERGIES is also used by HEALTHCARE", "BANKING")

    @Test fun a_missing_routing_prompt_is_an_error() =
        assertError(base.copy(prompts = base.prompts.filterNot { it.template_code == "router.retry" }), "routing prompt router.retry is missing")

    @Test fun a_routing_prompt_with_other_placeholders_is_an_error() =
        assertError(
            base.copy(prompts = base.prompts.map { if (it.template_code == "router.classify") it.copy(body = it.body.replace("{{examples}}", "")) else it }),
            "routing prompt router.classify must use exactly",
        )

    // ---- Workflow runner checks (step 2.0d) ----

    @Test fun workflow_steps_are_checked_against_outputs_slots_and_the_condition_grammar() {
        val catalog = AgentCatalog.from(base)
        val wf = catalog.intent("HEALTHCARE.LIST_DOCTORS")!!.workflowCode!!
        val tool = catalog.workflows.getValue(wf).single()
        fun step(no: Int, type: StepType, out: String? = null, condition: String? = null, inputs: Map<String, String> = emptyMap(), prompt: String? = null, next: Int? = null) =
            CatalogStep(wf, no, type, if (type == StepType.TOOL) tool.toolCode else null, prompt, inputs, out, condition, "FAIL", next)
        val steps = listOf(
            tool.copy(outputKey = "Found"),
            step(2, StepType.TOOL, inputs = mapOf("doctor_name" to "out.doctor")),
            step(3, StepType.BRANCH, condition = "count(found) => 1", next = 5),
            step(4, StepType.BRANCH, condition = "empty(nothing)"),
            step(5, StepType.ANSWER, condition = "slot(time_range) present"),
            step(6, StepType.ANSWER, prompt = "healthcare.booking_not_yet"),
        )
        val withPlaceholder = catalog.copy(
            workflows = catalog.workflows + (wf to steps),
            prompts = catalog.prompts.map { if (it.code == "healthcare.booking_not_yet") it.copy(body = it.body + " {{when}}") else it },
        )
        val messages = AgentCatalogValidator().validate(withPlaceholder).filter { it.severity == CatalogIssue.Severity.ERROR }.map { it.message }
        val w = "HEALTHCARE.LIST_DOCTORS: workflow $wf step"
        listOf(
            "$w 1: output_key Found must be lowercase letters, digits and _",
            "$w 2 reads out.doctor, which no step of the workflow produces",
            "$w 3: condition \"count(found) => 1\" isn't one of empty(x), count(x) > n, slot(x) present|missing, yes(x)",
            "$w 4: condition reads nothing, which no step produces",
            "$w 4: a BRANCH step needs a next step to jump to",
            "$w 5: condition reads slot time_range, which the intent doesn't declare",
            "$w 6: prompt healthcare.booking_not_yet uses {{when}}, which is neither an output of the workflow nor a slot",
        ).forEach { assertTrue("Missing: $it\nGot:\n${messages.joinToString("\n")}", it in messages) }

        val clean = AgentCatalogValidator().validate(catalog).filter { it.severity == CatalogIssue.Severity.ERROR }
        assertTrue(clean.joinToString("\n"), clean.isEmpty())
    }
}