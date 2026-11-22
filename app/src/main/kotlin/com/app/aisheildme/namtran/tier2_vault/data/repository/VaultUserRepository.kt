package com.app.aisheildme.namtran.tier2_vault.data.repository

import androidx.room.withTransaction
import com.app.aisheildme.namtran.tier2_vault.data.local.SessionStore
import com.app.aisheildme.namtran.tier2_vault.data.local.db.AppDatabase
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.ContactType
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.IndividualUserEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.UserContactMethodEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.VaultTime
import com.app.aisheildme.namtran.tier2_vault.domain.model.User
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Bridges the server account (SessionStore / Firebase-independent) to the local 3NF vault.
 * individual_user.external_user_uuid holds the server user id, so several accounts on one device
 * each get their own vault rows and nothing is deleted on logout.
 */
@Singleton
class VaultUserRepository @Inject constructor(
    private val db: AppDatabase,
    private val sessionStore: SessionStore,
) {
    private val dao = db.coreDao()
    private val mutex = Mutex()

    /** Local user_id for the signed-in account, creating/refreshing the row; null if signed out. */
    suspend fun currentUserId(): Long? {
        val user = sessionStore.currentUser() ?: return null
        if (user.id == 0) return null
        return ensureUser(user)
    }

    suspend fun ensureUser(user: User): Long = mutex.withLock {
        db.withTransaction {
            val externalId = user.id.toString()
            val existing = dao.userByExternalId(externalId)
            val userId = if (existing == null) {
                dao.insertUser(
                    IndividualUserEntity(
                        external_user_uuid = externalId,
                        first_name = user.firstname.trim(),
                        last_name = user.lastname.trim(),
                        date_of_birth = user.dob?.takeIf { it.isNotBlank() },
                        gender_code = user.gender?.takeIf { it.isNotBlank() },
                    ),
                )
            } else {
                val refreshed = existing.copy(
                    first_name = user.firstname.trim().ifEmpty { existing.first_name },
                    last_name = user.lastname.trim().ifEmpty { existing.last_name },
                    date_of_birth = user.dob?.takeIf { it.isNotBlank() } ?: existing.date_of_birth,
                    gender_code = user.gender?.takeIf { it.isNotBlank() } ?: existing.gender_code,
                )
                if (refreshed != existing) dao.updateUser(refreshed.copy(updated_at = VaultTime.now()))
                existing.user_id
            }
            // UNIQUE(user_id, contact_type, contact_value) + INSERT OR IGNORE keeps this idempotent.
            user.email.takeIf { it.isNotBlank() }?.let {
                dao.insertContact(
                    UserContactMethodEntity(
                        user_id = userId,
                        contact_type = ContactType.EMAIL,
                        contact_value = it.trim(),
                        is_primary = true,
                    ),
                )
            }
            user.mobileNo?.takeIf { it.isNotBlank() }?.let {
                dao.insertContact(
                    UserContactMethodEntity(
                        user_id = userId,
                        contact_type = ContactType.MOBILE,
                        contact_value = it.trim(),
                    ),
                )
            }
            userId
        }
    }
}
