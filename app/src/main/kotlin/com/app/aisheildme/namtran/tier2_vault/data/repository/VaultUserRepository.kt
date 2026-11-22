package com.app.aisheildme.namtran.tier2_vault.data.repository

import com.app.aisheildme.namtran.tier2_vault.account.AccountVault
import com.app.aisheildme.namtran.tier2_vault.data.local.SessionStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.mapLatest
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Resolves the signed-in local account to the `individual_user.user_id` that owns its 3NF vault
 * records. Each on-device account has exactly one vault user (`local_account.user_id`).
 */
@Singleton
class VaultUserRepository @Inject constructor(
    private val sessionStore: SessionStore,
    private val accounts: AccountVault,
) {
    /** Local user_id for the signed-in account; null if signed out. */
    suspend fun currentUserId(): Long? =
        sessionStore.currentAccountId()?.let { accounts.vaultUserId(it) }

    /** Follows sign-in and sign-out; emits null while signed out. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val userId: Flow<Long?> = sessionStore.accountId.mapLatest { id ->
        id?.let { accounts.vaultUserId(it) }
    }
}
