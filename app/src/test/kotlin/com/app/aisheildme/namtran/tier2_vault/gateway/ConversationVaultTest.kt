package com.app.aisheildme.namtran.tier2_vault.gateway

import com.app.aisheildme.namtran.tier2_vault.data.local.db.AppDatabase
import com.app.aisheildme.namtran.tier2_vault.data.local.db.newVaultDb
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.ConversationRole
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.ConversationTurnEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.ExecutionLogEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.ExecutionStatus
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.IndividualUserEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.NegotiatorTaskEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.NegotiatorTaskStatus
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ConversationVaultTest {

    /** "Now" is 1 Dec 2026, so the retention cut-off is 2 Sep 2026. */
    private val clock = Clock.fixed(Instant.parse("2026-12-01T12:00:00Z"), ZoneOffset.UTC)
    private lateinit var db: AppDatabase
    private lateinit var vault: ConversationVault
    private var ada = 0L
    private var bob = 0L

    @Before fun setUp() = runTest {
        db = newVaultDb()
        vault = RoomConversationVault(db.conversationDao(), clock)
        ada = db.coreDao().insertUser(IndividualUserEntity(first_name = "Ada", last_name = "Lovelace"))
        bob = db.coreDao().insertUser(IndividualUserEntity(first_name = "Bob", last_name = "Byte"))
        db.negotiatorTaskDao().insert(NegotiatorTaskEntity("t1", ada, "q", NegotiatorTaskStatus.COMPLETED))
        db.negotiatorTaskDao().insert(NegotiatorTaskEntity("t2", bob, "q", NegotiatorTaskStatus.COMPLETED))
    }

    @After fun tearDown() = db.close()

    private fun turn(user: Long, text: String, at: String, role: ConversationRole = ConversationRole.USER) =
        ConversationTurnEntity(conversation_id = "c1", user_id = user, task_id = null, role = role, text = text, created_at = at)

    @Test fun recent_turns_are_the_newest_in_order_and_per_user() = runTest {
        vault.addTurn(turn(ada, "one", "2026-11-30 10:00:00"))
        vault.addTurn(turn(ada, "two", "2026-11-30 10:00:01", ConversationRole.ASSISTANT))
        vault.addTurn(turn(ada, "three", "2026-11-30 10:00:02"))
        vault.addTurn(turn(bob, "bob's", "2026-11-30 10:00:03"))

        assertEquals(listOf("two", "three"), vault.recentTurns(ada, 2).map { it.text })
        assertEquals(listOf("one", "two", "three"), vault.recentTurns(ada, 50).map { it.text })
        assertEquals(listOf("bob's"), vault.recentTurns(bob, 50).map { it.text })
    }

    @Test fun turns_older_than_the_retention_period_are_dropped() = runTest {
        db.conversationDao().insertTurn(turn(bob, "bob's old one", "2026-01-01 00:00:00"))
        vault.addTurn(turn(ada, "too old", "2026-09-01 23:59:59"))
        vault.addTurn(turn(ada, "kept", "2026-09-02 12:00:00"))
        assertEquals(listOf("kept"), vault.recentTurns(ada, 50).map { it.text })
        assertEquals("Pruning is per user, on that user's next turn", 1, vault.recentTurns(bob, 50).size)
        vault.addTurn(turn(bob, "new", "2026-11-30 10:00:00"))
        assertEquals(listOf("new"), vault.recentTurns(bob, 50).map { it.text })
    }

    @Test fun clearing_removes_only_that_users_turns() = runTest {
        vault.addTurn(turn(ada, "a", "2026-11-30 10:00:00"))
        vault.addTurn(turn(ada, "b", "2026-11-30 10:00:01"))
        vault.addTurn(turn(bob, "c", "2026-11-30 10:00:02"))
        assertEquals(2, vault.clearTurns(ada))
        assertTrue(vault.recentTurns(ada, 50).isEmpty())
        assertEquals(1, vault.recentTurns(bob, 50).size)
    }

    @Test fun steps_are_listed_per_user_newest_first() = runTest {
        fun step(task: String, no: Int) = ExecutionLogEntity(
            task_id = task, agent_code = "HEALTHCARE", intent_code = "HEALTHCARE.LIST_DOCTORS", workflow_code = "w",
            step_no = no, step_type = "TOOL", status = ExecutionStatus.OK, record_count = 2, duration_ms = 4,
        )
        vault.logStep(step("t1", 1))
        vault.logStep(step("t2", 1))
        vault.logStep(step("t1", 2))
        assertEquals(listOf(2, 1), vault.recentSteps(ada, 10).map { it.step_no })
        assertEquals(listOf("t2"), vault.recentSteps(bob, 10).map { it.task_id })
    }
}
