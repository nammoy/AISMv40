package com.app.aisheildme.namtran.tier3_negotiator.orchestrator

import com.app.aisheildme.namtran.tier2_vault.data.local.db.AppDatabase
import com.app.aisheildme.namtran.tier2_vault.data.local.db.newVaultDb
import com.app.aisheildme.namtran.tier2_vault.data.local.db.sql
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.IndividualUserEntity
import com.app.aisheildme.namtran.tier2_vault.gateway.RoomTaskVault
import com.app.aisheildme.namtran.tier3_negotiator.TaskState
import com.app.aisheildme.namtran.tier3_negotiator.TaskState.CANCELLED
import com.app.aisheildme.namtran.tier3_negotiator.TaskState.COMPLETED
import com.app.aisheildme.namtran.tier3_negotiator.TaskState.FAILED
import com.app.aisheildme.namtran.tier3_negotiator.TaskState.RUNNING
import com.app.aisheildme.namtran.tier3_negotiator.TaskState.WAITING_FOR_USER
import com.app.aisheildme.namtran.tier3_negotiator.memory.Speaker
import com.app.aisheildme.namtran.tier3_negotiator.memory.TaskContext
import com.app.aisheildme.namtran.tier3_negotiator.router.Industry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TaskEngineTest {

    private lateinit var db: AppDatabase
    private lateinit var store: TaskStore
    private lateinit var engine: TaskEngine
    private var userId = 0L

    @Before fun setUp() = runTest {
        db = newVaultDb()
        store = TaskStore(RoomTaskVault(db.negotiatorTaskDao()))
        engine = TaskEngine(store)
        userId = db.coreDao().insertUser(IndividualUserEntity(external_user_uuid = "u1", first_name = "Ada", last_name = "Lovelace"))
    }

    @After fun tearDown() = db.close()

    // ---------------------------------------------------------------- state machine

    @Test fun transition_table_matches_the_design() {
        val expected = mapOf(
            RUNNING to setOf(WAITING_FOR_USER, COMPLETED, FAILED, CANCELLED),
            WAITING_FOR_USER to setOf(RUNNING, CANCELLED, FAILED),
            COMPLETED to emptySet(),
            FAILED to emptySet(),
            CANCELLED to emptySet(),
        )
        for (from in TaskState.entries) for (to in TaskState.entries) {
            assertEquals("$from -> $to", to in expected.getValue(from), TaskTransitions.isAllowed(from, to))
        }
        assertEquals(setOf(COMPLETED, FAILED, CANCELLED), TaskState.entries.filter(TaskTransitions::isFinal).toSet())
    }

    @Test fun allowed_transitions_are_saved() = runTest {
        val task = engine.create(userId, "When is my next appointment?")
        val waiting = engine.transition(task, WAITING_FOR_USER) { copy(pendingPrompt = "Which doctor?") }
        val running = engine.transition(waiting, RUNNING) { copy(pendingPrompt = null) }
        engine.transition(running, COMPLETED) { copy(resultText = "Tuesday") }

        val saved = store.get(task.taskId)!!
        assertEquals(COMPLETED, saved.state)
        assertEquals("Tuesday", saved.resultText)
        assertNull(saved.pendingPrompt)
    }

    @Test fun forbidden_transitions_throw_and_change_nothing() = runTest {
        val task = engine.create(userId, "Q")
        val done = engine.transition(task, COMPLETED)
        for (to in TaskState.entries) {
            assertThrows(IllegalTaskTransitionException::class.java) { kotlinx.coroutines.runBlocking { engine.transition(done, to) } }
        }
        assertThrows(IllegalTaskTransitionException::class.java) {
            kotlinx.coroutines.runBlocking { engine.transition(task, RUNNING) }
        }
        assertEquals(COMPLETED, store.get(task.taskId)!!.state)
    }

    @Test fun update_cannot_change_state() = runTest {
        val task = engine.create(userId, "Q")
        assertThrows(IllegalStateException::class.java) {
            kotlinx.coroutines.runBlocking { engine.update(task) { copy(state = COMPLETED) } }
        }
    }

    @Test fun unknown_task_throws() = runTest {
        assertThrows(TaskNotFoundException::class.java) {
            kotlinx.coroutines.runBlocking { engine.withTask("missing") { } }
        }
    }

    // ---------------------------------------------------------------- store

    @Test fun record_round_trips_through_the_vault() = runTest {
        val task = engine.create(userId, "What medications am I on?")
        val context = TaskContext().withSlots(mapOf("when" to "today")).withResult("count", "3").withTurn(Speaker.USER, "hi")
        engine.update(task) { copy(industry = Industry.HEALTHCARE, intent = "LIST_MEDICATIONS", context = context) }

        val saved = store.get(task.taskId)!!
        assertEquals(Industry.HEALTHCARE, saved.industry)
        assertEquals("LIST_MEDICATIONS", saved.intent)
        assertEquals(context, saved.context)
        assertEquals(userId, saved.userId)
    }

    @Test fun observe_lists_the_users_tasks() = runTest {
        val a = engine.create(userId, "first")
        engine.transition(a, COMPLETED)
        engine.create(userId, "second")

        val summaries = store.observe(userId).first()
        assertEquals(setOf("first", "second"), summaries.map { it.title }.toSet())
        assertTrue(summaries.all { it.updatedAtEpochMs > 0 })
    }

    @Test fun deleting_the_user_deletes_their_tasks() = runTest {
        engine.create(userId, "Q")
        db.coreDao().deleteUser(userId)
        assertTrue(store.inState(RUNNING).isEmpty())
    }

    @Test fun status_column_rejects_unknown_values() {
        assertThrows(Exception::class.java) {
            db.sql.execSQL(
                "INSERT INTO negotiator_task (task_id, user_id, title, status) VALUES ('x', $userId, 't', 'DREAMING')",
            )
        }
    }

    // ---------------------------------------------------------------- restart recovery

    @Test fun recovery_fails_running_tasks_and_keeps_waiting_ones() = runTest {
        val running = engine.create(userId, "interrupted")
        val waiting = engine.transition(engine.create(userId, "waiting"), WAITING_FOR_USER) { copy(pendingPrompt = "Which one?") }
        val done = engine.transition(engine.create(userId, "done"), COMPLETED)

        // A new engine stands in for the app after a restart.
        val restarted = TaskEngine(store)
        assertEquals(1, restarted.recoverInterrupted())

        val failed = store.get(running.taskId)!!
        assertEquals(FAILED, failed.state)
        assertEquals(TaskEngine.INTERRUPTED, failed.failureReason)
        assertEquals(WAITING_FOR_USER, store.get(waiting.taskId)!!.state)
        assertEquals("Which one?", store.get(waiting.taskId)!!.pendingPrompt)
        assertEquals(COMPLETED, store.get(done.taskId)!!.state)
        assertFalse(store.inState(RUNNING).any())
    }
}
