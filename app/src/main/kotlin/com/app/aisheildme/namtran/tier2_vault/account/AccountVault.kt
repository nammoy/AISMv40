package com.app.aisheildme.namtran.tier2_vault.account

import androidx.room.withTransaction
import com.app.aisheildme.namtran.core.common.AppException
import com.app.aisheildme.namtran.tier2_vault.data.local.db.AppDatabase
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.ContactType
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.IndividualUserEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.LocalAccountEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.UserContactMethodEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.VaultTime
import com.app.aisheildme.namtran.tier2_vault.domain.model.User
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.min

/**
 * On-device accounts, stored in the encrypted vault (`local_account`, 1:1 with `individual_user`).
 *
 * - Passwords and PINs are kept only as salted PBKDF2 hashes ([SecretHasher]).
 * - Failed attempts are counted in the database, so restarting the app doesn't reset a lockout.
 * - Nothing here touches the network.
 */
@Singleton
class AccountVault internal constructor(
    private val db: AppDatabase,
    private val json: Json,
    private val clock: () -> Long,
    private val passwordIterations: Int,
    private val pinIterations: Int,
) {

    @Inject
    constructor(db: AppDatabase, json: Json) :
        this(db, json, System::currentTimeMillis, SecretHasher.PASSWORD_ITERATIONS, SecretHasher.PIN_ITERATIONS)

    private val accounts get() = db.accountDao()
    private val core get() = db.coreDao()

    // ---- before sign-in ----

    /** Creates the account and its vault user. Returns the signed-in profile. */
    suspend fun create(email: String, password: String, draft: User): User = db.withTransaction {
        val normalized = normalize(email)
        if (accounts.byEmail(normalized) != null) {
            throw AppException("An account with this email already exists on this phone. Please sign in.")
        }
        val profile = draft.copy(
            firstname = draft.firstname.trim(),
            lastname = draft.lastname.trim(),
            email = normalized,
            apiToken = "",
            isEmailVerified = true,
            isPinSet = false,
        )
        // Adopt records the old server build stored for this email, if any.
        val userId = accounts.orphanUserIdForEmail(normalized)
            ?: core.insertUser(IndividualUserEntity(first_name = profile.firstname, last_name = profile.lastname))
        val salt = SecretHasher.newSalt()
        val accountId = accounts.insert(
            LocalAccountEntity(
                user_id = userId,
                email = normalized,
                password_salt = salt,
                password_hash = SecretHasher.hash(password, salt, passwordIterations),
                password_iterations = passwordIterations,
                profile_json = encode(profile),
            ),
        )
        syncVaultUser(userId, profile)
        profile.copy(id = accountId.toInt())
    }

    /** Checks the password. Returns the profile on success. */
    suspend fun authenticate(email: String, password: String): User {
        val account = accounts.byEmail(normalize(email)) ?: throw noLocalAccount()
        ensureNotLockedOut(account)
        val ok = SecretHasher.matches(password, account.password_salt, account.password_iterations, account.password_hash)
        recordAttempt(account.account_id, ok)
        if (!ok) throw AppException(WRONG_CREDENTIALS)
        return profileOf(account)
    }

    /** Whether the account for [email] can recover its password with its vault PIN. */
    suspend fun hasPin(email: String): Boolean =
        (accounts.byEmail(normalize(email)) ?: throw noLocalAccount()).pin_hash != null

    /** Step 1 of offline password recovery: prove ownership with the vault PIN. */
    suspend fun verifyPinForEmail(email: String, pin: String) {
        checkPin(accounts.byEmail(normalize(email)) ?: throw noLocalAccount(), pin)
    }

    /** Step 2 of recovery. Callers must only reach this after [verifyPinForEmail] succeeded. */
    suspend fun resetPassword(email: String, newPassword: String) {
        val account = accounts.byEmail(normalize(email)) ?: throw noLocalAccount()
        updatePassword(account, newPassword)
    }

    // ---- signed in ----

    suspend fun profile(accountId: Long): User? = accounts.byId(accountId)?.let(::profileOf)

    fun observeProfile(accountId: Long): Flow<User?> =
        accounts.observe(accountId).map { it?.let(::profileOf) }.distinctUntilChanged()

    /** The `individual_user.user_id` that owns this account's vault records. */
    suspend fun vaultUserId(accountId: Long): Long? = accounts.byId(accountId)?.user_id

    /** Saves profile fields. Identity and security flags stay owned by the vault. */
    suspend fun saveProfile(accountId: Long, profile: User): User = db.withTransaction {
        val account = accounts.byId(accountId) ?: throw notFound()
        val current = profileOf(account)
        val merged = profile.copy(
            id = current.id,
            email = account.email,
            apiToken = "",
            isEmailVerified = true,
            isPinSet = current.isPinSet,
        )
        accounts.update(account.copy(profile_json = encode(merged), updated_at = VaultTime.now()))
        syncVaultUser(account.user_id, merged)
        merged
    }

    suspend fun changePassword(accountId: Long, current: String, new: String) {
        val account = accounts.byId(accountId) ?: throw notFound()
        ensureNotLockedOut(account)
        val ok = SecretHasher.matches(current, account.password_salt, account.password_iterations, account.password_hash)
        recordAttempt(accountId, ok)
        if (!ok) throw AppException("Your current password is incorrect.")
        updatePassword(accounts.byId(accountId) ?: throw notFound(), new)
    }

    suspend fun setPin(accountId: Long, pin: String) {
        val account = accounts.byId(accountId) ?: throw notFound()
        val salt = SecretHasher.newSalt()
        accounts.update(
            account.copy(
                pin_salt = salt,
                pin_hash = SecretHasher.hash(pin, salt, pinIterations),
                pin_iterations = pinIterations,
                updated_at = VaultTime.now(),
            ),
        )
    }

    suspend fun verifyPin(accountId: Long, pin: String) {
        checkPin(accounts.byId(accountId) ?: throw notFound(), pin)
    }

    suspend fun changePin(accountId: Long, oldPin: String, newPin: String) {
        checkPin(accounts.byId(accountId) ?: throw notFound(), oldPin)
        setPin(accountId, newPin)
    }

    /** Deletes the account and, through ON DELETE CASCADE, every vault record of its user. */
    suspend fun delete(accountId: Long) = db.withTransaction {
        val account = accounts.byId(accountId) ?: return@withTransaction
        accounts.detachReservationParticipants(account.user_id)
        accounts.detachInsuranceMembers(account.user_id)
        core.deleteUser(account.user_id)
    }

    // ---- internals ----

    private suspend fun updatePassword(account: LocalAccountEntity, newPassword: String) {
        val salt = SecretHasher.newSalt()
        accounts.update(
            account.copy(
                password_salt = salt,
                password_hash = SecretHasher.hash(newPassword, salt, passwordIterations),
                password_iterations = passwordIterations,
                failed_attempts = 0,
                locked_until_ms = 0,
                updated_at = VaultTime.now(),
            ),
        )
    }

    private suspend fun checkPin(account: LocalAccountEntity, pin: String) {
        val salt = account.pin_salt
        val hash = account.pin_hash
        val iterations = account.pin_iterations
        if (salt == null || hash == null || iterations == null) {
            throw AppException("No vault PIN has been set for this account.")
        }
        ensureNotLockedOut(account)
        val ok = SecretHasher.matches(pin, salt, iterations, hash)
        recordAttempt(account.account_id, ok)
        if (!ok) throw AppException("Incorrect PIN.")
    }

    private fun ensureNotLockedOut(account: LocalAccountEntity) {
        val remainingMs = account.locked_until_ms - clock()
        if (remainingMs > 0) {
            val seconds = (remainingMs + 999) / 1000
            throw AppException("Too many attempts. Try again in ${formatWait(seconds)}.")
        }
    }

    /** Five free attempts, then a lockout that doubles each time (30 s up to 15 min). */
    private suspend fun recordAttempt(accountId: Long, success: Boolean) {
        val fresh = accounts.byId(accountId) ?: return
        if (success) {
            if (fresh.failed_attempts != 0 || fresh.locked_until_ms != 0L) {
                accounts.update(fresh.copy(failed_attempts = 0, locked_until_ms = 0))
            }
            return
        }
        val failures = fresh.failed_attempts + 1
        val lockedUntil = if (failures >= FREE_ATTEMPTS) {
            val step = failures - FREE_ATTEMPTS
            clock() + min(BASE_LOCKOUT_MS shl min(step, 10), MAX_LOCKOUT_MS)
        } else {
            0L
        }
        accounts.update(fresh.copy(failed_attempts = failures, locked_until_ms = lockedUntil))
    }

    /** Keeps the 3NF identity rows (name, birth date, gender, email and mobile) in step with the profile. */
    private suspend fun syncVaultUser(userId: Long, profile: User) {
        val existing = core.userById(userId) ?: return
        val refreshed = existing.copy(
            first_name = profile.firstname.trim().ifEmpty { existing.first_name },
            last_name = profile.lastname.trim().ifEmpty { existing.last_name },
            date_of_birth = profile.dob?.takeIf { it.isNotBlank() } ?: existing.date_of_birth,
            gender_code = profile.gender?.takeIf { it.isNotBlank() } ?: existing.gender_code,
        )
        if (refreshed != existing) core.updateUser(refreshed.copy(updated_at = VaultTime.now()))
        // UNIQUE(user_id, contact_type, contact_value) + INSERT OR IGNORE keeps these idempotent.
        profile.email.takeIf { it.isNotBlank() }?.let {
            core.insertContact(UserContactMethodEntity(user_id = userId, contact_type = ContactType.EMAIL, contact_value = it.trim(), is_primary = true))
        }
        profile.mobileNo?.takeIf { it.isNotBlank() }?.let {
            core.insertContact(UserContactMethodEntity(user_id = userId, contact_type = ContactType.MOBILE, contact_value = it.trim()))
        }
    }

    private fun profileOf(account: LocalAccountEntity): User =
        json.decodeFromString(User.serializer(), account.profile_json).copy(
            id = account.account_id.toInt(),
            email = account.email,
            apiToken = "",
            isEmailVerified = true,
            isPinSet = account.pin_hash != null,
        )

    private fun encode(user: User): String = json.encodeToString(User.serializer(), user)

    private fun normalize(email: String) = email.trim().lowercase()

    private fun notFound() = AppException("Account not found. Please sign in again.")

    /** Accounts from the old online version lived on a server and don't exist on this phone. */
    private fun noLocalAccount() = AppException(
        "There's no account for this email on this phone yet. Accounts from the old online " +
            "version don't carry over. Tap Sign up to create one (you can reuse the same email).",
    )

    private fun formatWait(seconds: Long): String =
        if (seconds < 60) "$seconds seconds" else "${(seconds + 59) / 60} minutes"

    internal companion object {
        const val WRONG_CREDENTIALS = "Email or password is incorrect."
        const val FREE_ATTEMPTS = 5
        const val BASE_LOCKOUT_MS = 30_000L
        const val MAX_LOCKOUT_MS = 15 * 60_000L
    }
}
