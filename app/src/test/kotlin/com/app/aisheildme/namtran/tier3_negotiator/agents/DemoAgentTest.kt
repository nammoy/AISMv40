package com.app.aisheildme.namtran.tier3_negotiator.agents

import com.app.aisheildme.namtran.tier2_vault.data.local.db.AppDatabase
import com.app.aisheildme.namtran.tier2_vault.data.local.db.newVaultDb
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.AiDecision
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.ExecutionStatus
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.IndividualUserEntity
import com.app.aisheildme.namtran.tier2_vault.dev.HealthSampleData
import com.app.aisheildme.namtran.tier2_vault.gateway.RoomConversationVault
import com.app.aisheildme.namtran.tier2_vault.gateway.RoomHealthVault
import com.app.aisheildme.namtran.tier2_vault.gateway.RoomTaskVault
import com.app.aisheildme.namtran.tier2_vault.gateway.RoomVaultGateway
import com.app.aisheildme.namtran.tier3_negotiator.TaskUpdate
import com.app.aisheildme.namtran.tier3_negotiator.UserAnswer
import com.app.aisheildme.namtran.tier3_negotiator.UserInput
import com.app.aisheildme.namtran.tier3_negotiator.agents.healthcare.HealthTools
import com.app.aisheildme.namtran.tier3_negotiator.config.AgentCatalog
import com.app.aisheildme.namtran.tier3_negotiator.config.AgentCatalogValidator
import com.app.aisheildme.namtran.tier3_negotiator.config.CatalogIssue
import com.app.aisheildme.namtran.tier3_negotiator.config.CatalogPolicyRule
import com.app.aisheildme.namtran.tier3_negotiator.config.MapSource
import com.app.aisheildme.namtran.tier3_negotiator.config.db.PolicyEffect
import com.app.aisheildme.namtran.tier3_negotiator.config.db.PolicyScopeType
import com.app.aisheildme.namtran.tier3_negotiator.config.seed.AgentConfigSeedParser
import com.app.aisheildme.namtran.tier3_negotiator.orchestrator.CatalogHandlerRegistry
import com.app.aisheildme.namtran.tier3_negotiator.orchestrator.CurrentUser
import com.app.aisheildme.namtran.tier3_negotiator.orchestrator.Orchestrator
import com.app.aisheildme.namtran.tier3_negotiator.orchestrator.TaskEngine
import com.app.aisheildme.namtran.tier3_negotiator.orchestrator.TaskStore
import com.app.aisheildme.namtran.tier3_negotiator.orchestrator.UnsupportedRequestHandler
import com.app.aisheildme.namtran.tier3_negotiator.policy.PolicyEngine
import com.app.aisheildme.namtran.tier3_negotiator.policy.PolicyGate
import com.app.aisheildme.namtran.tier3_negotiator.policy.PolicyRuleOverlay
import com.app.aisheildme.namtran.tier3_negotiator.router.IntentRouter
import com.app.aisheildme.namtran.tier3_negotiator.router.IntentSchema
import com.app.aisheildme.namtran.tier3_negotiator.router.IntentSchemaSource
import com.app.aisheildme.namtran.tier3_negotiator.router.RuleRouter
import com.app.aisheildme.namtran.tier3_negotiator.tools.AgentTool
import com.app.aisheildme.namtran.tier3_negotiator.workflow.WorkflowRunner
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.time.Clock
import java.time.Instant
import java.time.ZoneId

/**
 * Exit criterion of step 2.0f: a "Demo" agent that exists only in a seed file (test resources,
 * `agent_config/agents/demo.json`) answers end to end: the rule router finds it, the catalog
 * registry hands it to the generic agent, its workflow asks, reads the vault, branches and answers,
 * and its own policy rule (LIMIT 1) applies. No engine code knows the word DEMO.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DemoAgentTest {

    private val clock = Clock.fixed(Instant.parse("2026-12-01T17:00:00Z"), ZoneId.of("America/New_York"))
    private lateinit var db: AppDatabase
    private lateinit var tools: Map<String, AgentTool>
    private var userId = 0L

    @Before fun setUp() = runTest {
        db = newVaultDb()
        userId = db.coreDao().insertUser(IndividualUserEntity(first_name = "Ada", last_name = "Lovelace"))
        tools = HealthTools.all(RoomHealthVault(db.clinicalDao()), clock)
        HealthSampleData(db, clock).add(userId)
    }

    @After fun tearDown() = db.close()

    /** The real seed files plus demo.json, as the app would load them. */
    private fun demoCatalog(): AgentCatalog {
        val source = MapSource.copyOfReal()
        val manifest = source.files.getValue(AgentConfigSeedParser.MANIFEST)
        source.files[AgentConfigSeedParser.MANIFEST] = manifest.replace("\"agents/insurance.json\",", "\"agents/insurance.json\",\n    \"agents/demo.json\",")
        source.files[DEMO_FILE] = File("src/test/resources/agent_config/$DEMO_FILE").readText()
        return AgentCatalog.from(AgentConfigSeedParser.parse(source))
    }

    private fun orchestrator(catalog: AgentCatalog): Orchestrator {
        val store = TaskStore(RoomTaskVault(db.negotiatorTaskDao()))
        val schema = IntentSchema(catalog)
        val rules = RuleRouter(IntentSchemaSource { schema })
        return Orchestrator(
            engine = TaskEngine(store),
            store = store,
            router = IntentRouter { rules.classify(it, schema) },
            handlers = CatalogHandlerRegistry({ catalog }, tools, emptyMap(), UnsupportedRequestHandler()),
            gate = PolicyGate(RoomVaultGateway(db.coreDao()), PolicyEngine(), PolicyRuleOverlay { catalog.policyRules }),
            currentUser = CurrentUser { userId },
            conversations = RoomConversationVault(db.conversationDao(), clock),
        )
    }

    /** Asks [question], answers the demo's question with [reply], and returns the last update. */
    private suspend fun TestScope.converse(o: Orchestrator, question: String, reply: String): Pair<String, TaskUpdate> {
        val asked = o.submit(UserInput(question)).take(2).toList().last() as TaskUpdate.NeedsAnswer
        assertEquals("Demo: which doctor? Give me a last name.", asked.question)
        val followed = async(start = CoroutineStart.UNDISPATCHED) { o.follow(asked.taskId).toList() }
        o.respond(asked.taskId, UserAnswer.Text(reply))
        return asked.taskId to followed.await().last()
    }

    @Test fun the_demo_seed_is_valid_and_routable() {
        val catalog = demoCatalog()
        val errors = AgentCatalogValidator().validate(catalog).filter { it.severity == CatalogIssue.Severity.ERROR }
        assertTrue(errors.joinToString("\n"), errors.isEmpty())
        val schema = IntentSchema(catalog)
        val route = RuleRouter(IntentSchemaSource { schema }).classify("Run the demo please", schema)
        assertEquals("DEMO", route.industry?.name)
        assertEquals("PICK_DOCTOR", route.intent)
        assertEquals(1, catalog.policyRules.count { it.scopeValue == "DEMO" })
    }

    @Test fun the_demo_agent_answers_end_to_end_with_no_engine_change() = runTest {
        val o = orchestrator(demoCatalog())

        val (taskId, done) = converse(o, "Run the demo please", "Okafor")
        assertEquals(
            "Demo found: Dr. Marcus Okafor, cardiology, Lakeview Heart Center (sample), (555) 010-2002, okafor@sample-heart.test.",
            (done as TaskUpdate.Completed).answer,
        )
        assertEquals("Processed on-device · source: your vault (1 doctor record)", done.provenance)

        // The branch: an unknown name takes the other answer.
        val (_, none) = converse(o, "demo", "Zhivago")
        assertEquals("Demo: no doctor called Zhivago in your vault.", (none as TaskUpdate.Completed).answer)

        // Every step is in the execution log under the DEMO agent; the policy rule is in the audit reason.
        val steps = db.conversationDao().executionsForTask(taskId)
        assertTrue(steps.all { it.agent_code == "DEMO" && it.intent_code == "DEMO.PICK_DOCTOR" })
        assertEquals(listOf("ASK_USER", "TOOL", "BRANCH", "ANSWER"), steps.map { it.step_type })
        val audit = db.coreDao().aiRequests(userId)
        assertTrue(audit.all { it.ai_decision == AiDecision.APPROVE })
        assertTrue(audit.first().decision_reason, audit.all { "demo.one_doctor" in it.decision_reason.orEmpty() })
    }

    @Test fun a_deny_rule_in_config_blocks_the_demo_agent() = runTest {
        val base = demoCatalog()
        val deny = CatalogPolicyRule("demo.off", PolicyScopeType.AGENT, "DEMO", PolicyEffect.DENY, JsonObject(emptyMap()), 10, "demo switched off", true)
        val o = orchestrator(base.copy(policyRules = listOf(deny) + base.policyRules))

        // Consent is decided before the first step, so the demo doesn't even ask its question.
        val failed = o.submit(UserInput("Run the demo please")).toList().last() as TaskUpdate.Failed
        assertTrue(failed.reason, "demo switched off" in failed.reason)
        assertEquals(AiDecision.DENY, db.coreDao().aiRequests(userId).single().ai_decision)
        assertTrue(db.conversationDao().executionsForTask(failed.taskId).isEmpty())
        // Healthcare is not affected by a rule scoped to the demo agent.
        val healthcare = o.submit(UserInput("When is my next appointment?")).toList().last()
        assertTrue(healthcare.toString(), healthcare is TaskUpdate.Completed)
    }

    @Test fun a_limit_rule_stops_a_tool_that_returns_too_many_records() = runTest {
        val base = demoCatalog()
        val limit = CatalogPolicyRule(
            "doctors.one", PolicyScopeType.TOOL, "vault.health.doctors", PolicyEffect.LIMIT,
            JsonObject(mapOf(PolicyRuleOverlay.MAX_RECORDS to JsonPrimitive(1))), 0, "one doctor at a time", true,
        )
        val o = orchestrator(base.copy(policyRules = base.policyRules + limit))

        // The user has 4 doctors; listing them all would break the limit.
        val all = o.submit(UserInput("Who are my doctors?")).toList().last()
        val failed = all as TaskUpdate.Failed
        assertTrue(failed.reason, "more records than your policy allows (1)" in failed.reason)
        val logged = db.conversationDao().executionsForTask(failed.taskId).single()
        assertEquals(ExecutionStatus.DENIED, logged.status)
        assertEquals(WorkflowRunner.E_LIMIT, logged.error_code)

        // One named doctor is within it.
        val one = o.submit(UserInput("Who is Dr. Okafor?")).toList().last()
        assertTrue(one.toString(), one is TaskUpdate.Completed)
    }

    companion object {
        const val DEMO_FILE = "agents/demo.json"
    }
}
