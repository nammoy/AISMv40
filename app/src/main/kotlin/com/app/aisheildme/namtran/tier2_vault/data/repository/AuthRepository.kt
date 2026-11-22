package com.app.aisheildme.namtran.tier2_vault.data.repository

import android.content.Context
import android.net.Uri
import com.app.aisheildme.namtran.core.common.AppException
import com.app.aisheildme.namtran.tier2_vault.account.AccountVault
import com.app.aisheildme.namtran.tier2_vault.data.local.SessionStore
import com.app.aisheildme.namtran.tier2_vault.data.local.VaultLock
import com.app.aisheildme.namtran.tier2_vault.domain.model.DriverLicense
import com.app.aisheildme.namtran.tier2_vault.domain.model.EmergencyContact
import com.app.aisheildme.namtran.tier2_vault.domain.model.FamilyDoctor
import com.app.aisheildme.namtran.tier2_vault.domain.model.InsuranceInfo
import com.app.aisheildme.namtran.tier2_vault.domain.model.PatientMedicalDetail
import com.app.aisheildme.namtran.tier2_vault.domain.model.User
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Local, offline accounts. Credentials are checked inside the encrypted vault ([AccountVault]);
 * only salted hashes are stored and nothing is sent anywhere.
 */
@Singleton
class AuthRepository @Inject constructor(
    private val accounts: AccountVault,
    private val sessionStore: SessionStore,
    private val vaultLock: VaultLock,
    @param:ApplicationContext private val context: Context,
) {

    private data class RecoveryGrant(val email: String, val expiresAt: Long)

    @Volatile
    private var recoveryGrant: RecoveryGrant? = null

    @Volatile
    private var legacyPurged = false

    /** The signed-in profile, following sign-in, sign-out and edits; null while signed out. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val user: Flow<User?> = sessionStore.accountId.flatMapLatest { id ->
        if (id == null) flowOf(null) else accounts.observeProfile(id)
    }

    suspend fun currentUser(): User? {
        if (!legacyPurged) {
            sessionStore.purgeLegacyData()
            legacyPurged = true
        }
        val id = sessionStore.currentAccountId() ?: return null
        val profile = accounts.profile(id)
        if (profile == null) sessionStore.setAccountId(null) // account row is gone
        return profile
    }

    suspend fun login(email: String, password: String): User {
        val user = accounts.authenticate(email, password)
        signIn(user)
        return user
    }

    /** Creates the account on this device and signs in. */
    suspend fun register(
        firstName: String,
        lastName: String,
        email: String,
        password: String,
        confirmPassword: String,
        profile: RegisterProfile? = null,
    ): User {
        if (password != confirmPassword) throw AppException("Passwords do not match")
        val draft = User(
            firstname = firstName,
            lastname = lastName,
            email = email,
            dob = profile?.dob,
            gender = profile?.gender,
            mobileNo = profile?.mobileNo,
            address = profile?.address,
            city = profile?.city,
            state = profile?.state,
            zipcode = profile?.zipcode,
        )
        val user = accounts.create(email, password, draft)
        signIn(user)
        return user
    }

    /** Whether this email can recover its password with the vault PIN. */
    suspend fun canRecoverWithPin(email: String): Boolean = accounts.hasPin(email)

    /**
     * Step 1 of offline password recovery. Returns the token for step 2 ([setNewPassword]),
     * which is honoured for the next 10 minutes only.
     */
    suspend fun verifyPinForReset(email: String, pin: String): String {
        accounts.verifyPinForEmail(email, pin)
        val normalized = email.trim().lowercase()
        recoveryGrant = RecoveryGrant(normalized, System.currentTimeMillis() + RECOVERY_WINDOW_MS)
        return normalized
    }

    suspend fun setNewPassword(token: String, newPassword: String, confirmPassword: String): String {
        if (newPassword != confirmPassword) throw AppException("Passwords do not match")
        val grant = recoveryGrant
        if (grant == null || grant.email != token || System.currentTimeMillis() > grant.expiresAt) {
            throw AppException("Please verify your PIN again before setting a new password.")
        }
        accounts.resetPassword(grant.email, newPassword)
        recoveryGrant = null
        return "Your password was reset. Please sign in."
    }

    suspend fun changePassword(currentPassword: String, newPassword: String, confirmPassword: String): String {
        if (newPassword != confirmPassword) throw AppException("Passwords do not match")
        accounts.changePassword(requireAccount(), currentPassword, newPassword)
        logout()
        return "Password changed. Please sign in again."
    }

    suspend fun setPin(pin: String, confirmPin: String): String {
        if (pin != confirmPin) throw AppException("PINs do not match")
        accounts.setPin(requireAccount(), pin)
        return "Vault PIN saved."
    }

    suspend fun resetPin(oldPin: String, pin: String, confirmPin: String): String {
        if (pin != confirmPin) throw AppException("PINs do not match")
        accounts.changePin(requireAccount(), oldPin, pin)
        return "Vault PIN changed."
    }

    suspend fun verifyPin(pin: String): String {
        accounts.verifyPin(requireAccount(), pin)
        vaultLock.markUnlocked()
        return "Vault unlocked."
    }

    fun isVaultUnlocked(pinExpiryMinutes: Int): Boolean = vaultLock.isUnlocked(pinExpiryMinutes)

    fun markVaultUnlocked() = vaultLock.markUnlocked()

    /** The vault is the source of truth; kept for callers that used to re-fetch from the server. */
    suspend fun refreshProfile(): User = currentUser() ?: throw AppException("Please sign in first.")

    suspend fun updateProfile(
        firstName: String? = null,
        lastName: String? = null,
        imageUrl: String? = null,
        pinExpiryTime: Int? = null,
        isEnableFaceId: Boolean? = null,
        isEnableBiometric: Boolean? = null,
        pushNotification: Boolean? = null,
    ): User = editProfile { user ->
        user.copy(
            firstname = firstName?.trim() ?: user.firstname,
            lastname = lastName?.trim() ?: user.lastname,
            name = null,
            imageUrl = imageUrl ?: user.imageUrl,
            pinExpiryTime = pinExpiryTime ?: user.pinExpiryTime,
            isEnableFaceId = isEnableFaceId ?: user.isEnableFaceId,
            isEnableBiometric = isEnableBiometric ?: user.isEnableBiometric,
            pushNotification = pushNotification ?: user.pushNotification,
        )
    }

    suspend fun saveProfileSetup(
        emergencyContact: EmergencyContact? = null,
        insurance: InsuranceInfo? = null,
        familyDoctor: FamilyDoctor? = null,
        driverLicense: DriverLicense? = null,
        medicalDetail: PatientMedicalDetail? = null,
        bloodGroup: String? = null,
    ): User? {
        val nothingToSave = listOfNotNull(
            emergencyContact?.takeUnless { it.isEmpty },
            insurance?.takeUnless { it.isEmpty },
            familyDoctor?.takeUnless { it.isEmpty },
            driverLicense?.takeUnless { it.isEmpty },
            medicalDetail?.takeUnless { it.isEmpty },
            bloodGroup?.takeIf { it.isNotBlank() },
        ).isEmpty()
        if (nothingToSave) return null

        return editProfile { user ->
            user.copy(
                emergencyContacts = emergencyContact?.takeUnless { it.isEmpty }
                    ?.let { listOf(it) + user.emergencyContacts.drop(1) }
                    ?: user.emergencyContacts,
                insurance = insurance?.takeUnless { it.isEmpty } ?: user.insurance,
                familyDoctor = familyDoctor?.takeUnless { it.isEmpty } ?: user.familyDoctor,
                driverLicense = driverLicense?.takeUnless { it.isEmpty } ?: user.driverLicense,
                patientMedicalDetail = medicalDetail?.takeUnless { it.isEmpty } ?: user.patientMedicalDetail,
                bloodGroup = bloodGroup?.trim()?.takeIf { it.isNotEmpty() } ?: user.bloodGroup,
            )
        }
    }

    suspend fun logout() {
        sessionStore.setAccountId(null)
        vaultLock.lock()
    }

    /** Permanently removes this account and everything it owns from the device. */
    suspend fun deleteAccount() {
        val accountId = requireAccount()
        accounts.delete(accountId)
        withContext(Dispatchers.IO) { avatarDir(accountId).deleteRecursively() }
        logout()
    }

    suspend fun setBiometricEnabled(enabled: Boolean) = sessionStore.setBiometricEnabled(enabled)

    /** Copies the chosen photo into app-private storage and returns its local URI. */
    suspend fun uploadAvatar(uri: Uri, fileName: String): String = withContext(Dispatchers.IO) {
        val accountId = requireAccount()
        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: throw AppException("Could not read the selected image.")
        if (bytes.size > MAX_AVATAR_BYTES) throw AppException("That image is too large (max 10 MB).")

        val dir = avatarDir(accountId).apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val extension = fileName.substringAfterLast('.', "jpg").take(5)
        val file = File(dir, "avatar_${System.currentTimeMillis()}.$extension")
        file.writeBytes(bytes)
        Uri.fromFile(file).toString()
    }

    suspend fun rememberedEmail(): String? = sessionStore.rememberedEmail()

    suspend fun setRememberedEmail(email: String?) = sessionStore.setRememberedEmail(email)

    private suspend fun signIn(user: User) {
        vaultLock.lock()
        sessionStore.setAccountId(user.id.toLong())
    }

    private suspend fun requireAccount(): Long =
        sessionStore.currentAccountId() ?: throw AppException("Please sign in first.")

    private suspend fun editProfile(transform: (User) -> User): User {
        val id = requireAccount()
        val current = accounts.profile(id) ?: throw AppException("Please sign in first.")
        return accounts.saveProfile(id, transform(current))
    }

    private fun avatarDir(accountId: Long) = File(context.filesDir, "avatars/$accountId")

    private companion object {
        const val MAX_AVATAR_BYTES = 10 * 1024 * 1024
        const val RECOVERY_WINDOW_MS = 10 * 60_000L
    }
}

data class RegisterProfile(
    val dob: String,
    val gender: String,
    val mobileNo: String,
    val address: String,
    val city: String,
    val state: String,
    val zipcode: String,
)
