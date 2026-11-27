package com.app.aisheildme.namtran.tier3_negotiator.orchestrator

import app.cash.turbine.test
import com.app.aisheildme.namtran.tier2_vault.data.local.db.AppDatabase
import com.app.aisheildme.namtran.tier2_vault.data.local.db.newVaultDb
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.AiDecision
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.AiRequestDomain
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.IndividualUserEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.VaultDomain
import com.app.aisheildme.namtran.tier2_vault.gateway.DataCategory
import com.app.aisheildme.namtran.tier2_vault.gateway.RoomTaskVault
import com.app.aisheildme.namtran.tier2_vault.gateway.RoomVaultGateway
import com.app.aisheildme.namtran.tier3_negotiator.TaskState
import com.app.aisheildme.namtran.tier3_negotiator.TaskUpdate
import com.app.aisheildme.namtran.tier3_negotiator.UserAnswer
import com.app.aisheildme.namtran.tier3_negotiator.UserInput
import com.app.aisheildme.namtran.tier3_negotiator.memory.Speaker
import com.app.aisheildme.namtran.tier3_negotiator.policy.PolicyEngine
import com.app.aisheildme.namtran.tier3_negotiator.policy.PolicyGate
import com.app.aisheildme.namtran.tier3_negotiator.router.Industry
import com.app.aisheildme.namtran.tier3_negotiator.router.IntentRouter
import com.app.aisheildme.namtran.tier3_negotiator.router.Route
import com.app.aisheildme.namtran.tier3_negotiator.router.StubRouter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class OrchestratorTest {

    private lateinit var db: AppDatabase
    private lateinit var store: TaskStore
    private var userId = 0L
    private var signedIn: Long? = null

    @Before fun setUp() = runTest {
        db = newVaultDb()
        store = TaskStore(RoomTaskVault(db.negotiatorTaskDao()))
        userId = db.coreDao().insertUser(IndividualUserEntity(external_user_uuid = "u1", first_name = "Ada", last_name = "Lovelace"))
        signedIn = userId
    }

    @After fun tearDown() = db.close()

    /** Routes "ask", "boom" and "leak" to [ScriptedHandler]; anything else is unknown. */
    private val scriptedRouter = IntentRouter { text ->
        when (text.lowercase()) {
            "ask", "boom", "leak" -> Route(Industry.HEALTHCARE, text.uppercase(), mapOf("said" to text), confidence = 1f)
            else -> Route.UNKNOWN
        }
    }

    private class ScriptedHandler : TaskHandler {
        override suspend fun start(scope: TaskScope): StepResult = when (scope.route.intent) {
            "ASK" -> StepResult.Ask("Which doctor?")
            "BOOM" -> error("handler crashed")
            "LEAK" -> StepResult.Answer(
                text = "Your bank balance is…",
                provenance = "vault",
                domain = VaultDomain.PERSONAL_HEALTH,
                categories = setOf(DataCategory.FINANCE_TRANSACTIONS),
            )
            else -> StepResult.Fail("unexpected")
        }

        override suspend fun resume(scope: TaskScope, answer: UserAnswer): StepResult = when (answer) {
            is UserAnswer.Text -> StepResult.Answer(
                text = "Your next visit with ${answer.text} is on Tuesday.",
                provenance = "Processed on-device · source: your vault",
                domain = VaultDomain.DOCTOR,
                categories = setOf(DataCategory.HEALTH_PROVIDERS),
            )
            else -> StepResult.Fail("unexpected answer")
        }
    }

    private fun orchestrator(router: IntentRouter = StubRouter()): Orchestrator {
        val scripted = ScriptedHandler()
        val unsupported = UnsupportedRequestHandler()
        return Orchestrator(
            engine = TaskEngine(store),
            store = store,
            router = router,
            handlers = HandlerRegistry { route -> if (route.isUnknown) unsupported else scripted },
            gate = PolicyGate(RoomVaultGateway(db.coreDao()), PolicyEngine()),
            currentUser = CurrentUser { signedIn },
        )
    }

    @Test fun unknown_request_is_answered_on_device_with_an_audit_row() = runTest {
        val updates = orchestrator().submit(UserInput("  What's the weather?  ")).toList()

        assertTrue(updates.first() is TaskUpdate.Progress)
        val done = updates.last() as TaskUpdate.Completed
        assertEquals(UnsupportedRequestHandler.REPLY, done.answer)
        assertEquals(UnsupportedRequestHandler.ON_DEVICE, done.provenance)
        assertTrue(updates.all { it.taskId == done.taskId })

        val audit = db.coreDao().aiRequests(userId).single()
        assertEquals(AiRequestDomain.GENERAL, audit.request_domain)
        assertEquals(AiDecision.APPROVE, audit.ai_decision)
        assertTrue(audit.decision_reason!!.startsWith("task=${done.taskId}"))

        val task = store.get(done.taskId)!!
        assertEquals(TaskState.COMPLETED, task.state)
        assertEquals("What's the weather?", task.title)
        assertEquals(listOf(Speaker.USER, Speaker.ASSISTANT), task.context.turns.map { it.speaker })
    }

    @Test fun signed_out_user_gets_a_failure_and_no_task() = runTest {
        signedIn = null
        val update = orchestrator().submit(UserInput("hello")).toList().single()
        assertEquals(Orchestrator.SIGNED_OUT, (update as TaskUpdate.Failed).reason)
        assertTrue(store.inState(TaskState.RUNNING).isEmpty())
        assertTrue(orchestrator().tasks().first().isEmpty())
    }

    @Test fun blank_input_is_rejected() = runTest {
        val update = orchestrator().submit(UserInput("   ")).toList().single()
        assertEquals(Orchestrator.EMPTY_INPUT, (update as TaskUpdate.Failed).reason)
    }

    @Test fun task_waits_for_an_answer_then_completes_in_the_same_flow() = runTest {
        val negotiator = orchestrator(scriptedRouter)
        negotiator.submit(UserInput("ask")).test {
            assertTrue(awaitItem() is TaskUpdate.Progress)
            val question = awaitItem() as TaskUpdate.NeedsAnswer
            assertEquals("Which doctor?", question.question)
            assertEquals(TaskState.WAITING_FOR_USER, store.get(question.taskId)!!.state)

            negotiator.respond(question.taskId, UserAnswer.Text("Dr. Lee"))

            assertTrue(awaitItem() is TaskUpdate.Progress)
            val done = awaitItem() as TaskUpdate.Completed
            assertEquals("Your next visit with Dr. Lee is on Tuesday.", done.answer)
            awaitComplete()

            val audit = db.coreDao().aiRequests(userId).single()
            assertEquals(AiRequestDomain.DOCTOR, audit.request_domain)
            assertEquals("health.providers", audit.requested_data)

            val task = store.get(done.taskId)!!
            assertEquals(TaskState.COMPLETED, task.state)
            assertEquals(mapOf("said" to "ask"), task.context.slots)
            assertEquals(4, task.context.turns.size)
        }
    }

    @Test fun cancelling_a_waiting_task_ends_the_flow() = runTest {
        val negotiator = orchestrator(scriptedRouter)
        negotiator.submit(UserInput("ask")).test {
            awaitItem()
            val question = awaitItem() as TaskUpdate.NeedsAnswer
            negotiator.respond(question.taskId, UserAnswer.Cancel)
            assertEquals(TaskUpdate.Cancelled(question.taskId), awaitItem())
            awaitComplete()
            assertEquals(TaskState.CANCELLED, store.get(question.taskId)!!.state)
        }
    }

    @Test fun answering_a_task_that_is_not_waiting_is_refused() = runTest {
        val negotiator = orchestrator()
        val done = negotiator.submit(UserInput("hi")).toList().last()
        try {
            negotiator.respond(done.taskId, UserAnswer.Text("more"))
            fail("expected IllegalStateException")
        } catch (e: IllegalStateException) {
            assertTrue(e.message!!.contains("COMPLETED"))
        }
    }

    @Test fun another_user_cannot_answer_a_task() = runTest {
        val negotiator = orchestrator(scriptedRouter)
        negotiator.submit(UserInput("ask")).test {
            awaitItem()
            val question = awaitItem() as TaskUpdate.NeedsAnswer
            signedIn = userId + 1
            try {
                negotiator.respond(question.taskId, UserAnswer.Text("Dr. Lee"))
                fail("expected IllegalStateException")
            } catch (e: IllegalStateException) {
                assertTrue(e.message!!.contains("another user"))
            }
            assertEquals(TaskState.WAITING_FOR_USER, store.get(question.taskId)!!.state)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test fun a_crashing_handler_fails_the_task_not_the_app() = runTest {
        val last = orchestrator(scriptedRouter).submit(UserInput("boom")).toList().last()
        assertEquals(Orchestrator.STEP_ERROR, (last as TaskUpdate.Failed).reason)
        assertEquals(TaskState.FAILED, store.get(last.taskId)!!.state)
    }

    @Test fun an_answer_the_policy_denies_is_never_shown() = runTest {
        val updates = orchestrator(scriptedRouter).submit(UserInput("leak")).toList()
        assertTrue(updates.none { it is TaskUpdate.Completed })
        val failed = updates.last() as TaskUpdate.Failed
        assertTrue(failed.reason.startsWith(Orchestrator.NOT_ALLOWED))

        val audit = db.coreDao().aiRequests(userId).single()
        assertEquals(AiDecision.DENY, audit.ai_decision)
        assertEquals(TaskState.FAILED, store.get(failed.taskId)!!.state)
    }

    @Test fun tasks_interrupted_by_a_restart_are_failed_on_first_use() = runTest {
        val leftOver = TaskEngine(store).create(userId, "left running")

        val summaries = orchestrator().tasks().first()

        assertEquals(TaskState.FAILED, summaries.single { it.taskId == leftOver.taskId }.state)
        assertEquals(TaskEngine.INTERRUPTED, store.get(leftOver.taskId)!!.failureReason)
    }

    @Test fun titles_are_one_short_line() {
        assertEquals("Short", Orchestrator.titleFor("Short\nsecond line"))
        val long = Orchestrator.titleFor("x".repeat(200))
        assertEquals(60, long.length)
        assertTrue(long.endsWith("…"))
    }
}
