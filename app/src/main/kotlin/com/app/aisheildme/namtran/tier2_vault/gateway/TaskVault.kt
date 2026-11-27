package com.app.aisheildme.namtran.tier2_vault.gateway

import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.NegotiatorTaskDao
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.NegotiatorTaskEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.NegotiatorTaskStatus
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Where Tier 3 keeps the state of its running tasks. It sits beside [VaultGateway]: task state is
 * the negotiator's own working memory, not user data, so it needs no consent check, but it lives in
 * the same encrypted vault so it survives process death and never leaves the device.
 */
interface TaskVault {
    suspend fun insert(task: NegotiatorTaskEntity)
    suspend fun update(task: NegotiatorTaskEntity)
    suspend fun byId(taskId: String): NegotiatorTaskEntity?
    fun observeForUser(userId: Long): Flow<List<NegotiatorTaskEntity>>
    suspend fun withStatus(status: NegotiatorTaskStatus): List<NegotiatorTaskEntity>
}

@Singleton
class RoomTaskVault @Inject constructor(
    private val dao: NegotiatorTaskDao,
) : TaskVault {
    override suspend fun insert(task: NegotiatorTaskEntity) = dao.insert(task)
    override suspend fun update(task: NegotiatorTaskEntity) = dao.update(task)
    override suspend fun byId(taskId: String) = dao.byId(taskId)
    override fun observeForUser(userId: Long) = dao.observeForUser(userId)
    override suspend fun withStatus(status: NegotiatorTaskStatus) = dao.withStatus(status)
}
