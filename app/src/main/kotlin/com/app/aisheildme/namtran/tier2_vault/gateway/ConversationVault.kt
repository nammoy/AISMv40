package com.app.aisheildme.namtran.tier2_vault.gateway

import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.ConversationDao
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.ConversationTurnEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.ExecutionLogEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.VaultTime
import java.time.Clock
import java.time.Duration
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Tier 3's chat history and step log (vault v8). Like [TaskVault] these are the negotiator's own
 * records, so no consent check, but they stay in the encrypted vault and never leave the device.
 * The step log records what ran, never data values.
 */
interface ConversationVault {
    /** Adds one turn, and drops [userId]'s turns older than the retention period. */
    suspend fun addTurn(turn: ConversationTurnEntity)

    /** The newest [limit] turns, oldest first, for restoring the chat. */
    suspend fun recentTurns(userId: Long, limit: Int): List<ConversationTurnEntity>

    /** "Clear conversation history": deletes every turn of [userId]. Returns how many. */
    suspend fun clearTurns(userId: Long): Int

    suspend fun logStep(row: ExecutionLogEntity)

    /** The newest [limit] step rows of [userId]'s tasks, newest first. */
    suspend fun recentSteps(userId: Long, limit: Int): List<ExecutionLogEntity>

    companion object {
        /** How long chat turns are kept (design default: 90 days). */
        val RETENTION: Duration = Duration.ofDays(90)

        /** Keeps nothing: for tests and code paths that don't record history. */
        val NONE = object : ConversationVault {
            override suspend fun addTurn(turn: ConversationTurnEntity) = Unit
            override suspend fun recentTurns(userId: Long, limit: Int) = emptyList<ConversationTurnEntity>()
            override suspend fun clearTurns(userId: Long) = 0
            override suspend fun logStep(row: ExecutionLogEntity) = Unit
            override suspend fun recentSteps(userId: Long, limit: Int) = emptyList<ExecutionLogEntity>()
        }
    }
}

@Singleton
class RoomConversationVault @Inject constructor(
    private val dao: ConversationDao,
    private val clock: Clock,
) : ConversationVault {

    override suspend fun addTurn(turn: ConversationTurnEntity) {
        dao.insertTurn(turn)
        dao.deleteTurnsBefore(turn.user_id, VaultTime.fromEpochMs(clock.instant().minus(ConversationVault.RETENTION).toEpochMilli()))
    }

    override suspend fun recentTurns(userId: Long, limit: Int) = dao.recentTurns(userId, limit)
    override suspend fun clearTurns(userId: Long) = dao.clearTurns(userId)
    override suspend fun logStep(row: ExecutionLogEntity) { dao.insertExecution(row) }
    override suspend fun recentSteps(userId: Long, limit: Int) = dao.recentExecutions(userId, limit)
}
