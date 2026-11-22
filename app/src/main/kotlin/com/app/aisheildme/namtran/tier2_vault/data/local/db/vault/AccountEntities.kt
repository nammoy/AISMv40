package com.app.aisheildme.namtran.tier2_vault.data.local.db.vault

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.ForeignKey.Companion.CASCADE
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

/*
 * LOCAL ACCOUNTS (v6). Not part of the 3NF schema file: this is the on-device sign-in that replaced
 * the old server login. One row per account, 1:1 with individual_user. Deleting the individual_user
 * row cascades here and to every vault table that references the user.
 *
 * Only salted PBKDF2 hashes of the password and PIN are stored. profile_json holds the app-level
 * profile (settings and the profile-setup fields that have no 3NF table yet); the whole database is
 * SQLCipher-encrypted.
 */
@Entity(
    tableName = "local_account",
    foreignKeys = [
        ForeignKey(IndividualUserEntity::class, ["user_id"], ["user_id"], onDelete = CASCADE),
    ],
    indices = [
        Index(value = ["email"], unique = true),
        Index(value = ["user_id"], unique = true),
    ],
)
data class LocalAccountEntity(
    @PrimaryKey(autoGenerate = true) val account_id: Long = 0,
    val user_id: Long,
    /** Trimmed and lower-cased. */
    val email: String,
    val password_salt: ByteArray,
    val password_hash: ByteArray,
    val password_iterations: Int,
    val pin_salt: ByteArray? = null,
    val pin_hash: ByteArray? = null,
    val pin_iterations: Int? = null,
    @ColumnInfo(defaultValue = "0") val failed_attempts: Int = 0,
    /** Epoch ms; 0 when not locked out. Persisted so restarting the app doesn't reset it. */
    @ColumnInfo(defaultValue = "0") val locked_until_ms: Long = 0,
    val profile_json: String,
    @ColumnInfo(defaultValue = "CURRENT_TIMESTAMP") val created_at: String = VaultTime.now(),
    @ColumnInfo(defaultValue = "CURRENT_TIMESTAMP") val updated_at: String = VaultTime.now(),
) {
    // ByteArray fields: compare by content so Room/Flow distinctness and tests behave.
    override fun equals(other: Any?): Boolean =
        other is LocalAccountEntity &&
            account_id == other.account_id &&
            user_id == other.user_id &&
            email == other.email &&
            password_salt.contentEquals(other.password_salt) &&
            password_hash.contentEquals(other.password_hash) &&
            password_iterations == other.password_iterations &&
            pin_salt.contentEquals(other.pin_salt) &&
            pin_hash.contentEquals(other.pin_hash) &&
            pin_iterations == other.pin_iterations &&
            failed_attempts == other.failed_attempts &&
            locked_until_ms == other.locked_until_ms &&
            profile_json == other.profile_json &&
            created_at == other.created_at &&
            updated_at == other.updated_at

    override fun hashCode(): Int = (account_id * 31 + email.hashCode()).toInt()
}

@Dao
interface AccountDao {
    @Insert suspend fun insert(account: LocalAccountEntity): Long
    @Update suspend fun update(account: LocalAccountEntity)

    @Query("SELECT * FROM local_account WHERE account_id = :accountId")
    suspend fun byId(accountId: Long): LocalAccountEntity?

    @Query("SELECT * FROM local_account WHERE email = :email")
    suspend fun byEmail(email: String): LocalAccountEntity?

    @Query("SELECT * FROM local_account WHERE account_id = :accountId")
    fun observe(accountId: Long): Flow<LocalAccountEntity?>

    /**
     * A vault user created by the old server build (same email, no local account yet), so a new
     * local account can adopt the records already stored for it instead of starting empty.
     */
    @Query(
        """SELECT u.user_id FROM individual_user u
           JOIN user_contact_method c ON c.user_id = u.user_id
           WHERE c.contact_type = 'EMAIL' AND lower(trim(c.contact_value)) = :email
             AND u.user_id NOT IN (SELECT user_id FROM local_account)
           ORDER BY u.user_id LIMIT 1""",
    )
    suspend fun orphanUserIdForEmail(email: String): Long?

    // Two optional user links have no ON DELETE action; clear them so deleting the user can't fail.
    @Query("UPDATE reservation_participant SET user_id = NULL WHERE user_id = :userId")
    suspend fun detachReservationParticipants(userId: Long)

    @Query("UPDATE insurance_member SET user_id = NULL WHERE user_id = :userId")
    suspend fun detachInsuranceMembers(userId: Long)
}
