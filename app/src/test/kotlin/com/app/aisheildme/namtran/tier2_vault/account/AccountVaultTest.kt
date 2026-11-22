package com.app.aisheildme.namtran.tier2_vault.account

import com.app.aisheildme.namtran.core.common.AppException
import com.app.aisheildme.namtran.tier2_vault.data.local.db.AppDatabase
import com.app.aisheildme.namtran.tier2_vault.data.local.db.newVaultDb
import com.app.aisheildme.namtran.tier2_vault.data.local.db.scalar
import com.app.aisheildme.namtran.tier2_vault.data.local.db.sql
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.ContactType
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.IndividualUserEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.UserContactMethodEntity
import com.app.aisheildme.namtran.tier2_vault.di.NetworkModule
import com.app.aisheildme.namtran.tier2_vault.domain.model.InsuranceInfo
import com.app.aisheildme.namtran.tier2_vault.domain.model.User
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AccountVaultTest {

    private lateinit var db: AppDatabase
    private lateinit var vault: AccountVault
    private var now = 1_000_000L

    @Before
    fun setUp() {
        db = newVaultDb()
        // Low iteration counts keep the test fast; production uses SecretHasher's constants.
        vault = AccountVault(db, NetworkModule.provideJson(), { now }, passwordIterations = 1_000, pinIterations = 1_000)
    }

    @After
    fun tearDown() = db.close()

    private fun create(email: String = "Nam@Example.com ", password: String = "secret1!") = runBlocking {
        vault.create(email, password, User(firstname = " Nam ", lastname = "Tran", mobileNo = "5551234"))
    }

    @Test
    fun `create signs up with normalized email and stores only hashes`() {
        val user = create()
        assertEquals("nam@example.com", user.email)
        assertEquals("Nam", user.firstname)
        assertTrue(user.isEmailVerified)
        assertFalse(user.isPinSet)

        val stored = db.sql.query("SELECT profile_json, password_hash FROM local_account").use { c ->
            c.moveToFirst(); c.getString(0) to c.getBlob(1)
        }
        assertFalse("password must not be stored", stored.first.contains("secret1!"))
        assertEquals(32, stored.second.size)
    }

    @Test
    fun `create also writes the 3NF identity rows`() {
        create()
        assertEquals(1L, db.sql.scalar("SELECT COUNT(*) FROM individual_user WHERE first_name = 'Nam'"))
        assertEquals(1L, db.sql.scalar("SELECT COUNT(*) FROM user_contact_method WHERE contact_type = 'EMAIL' AND contact_value = 'nam@example.com'"))
        assertEquals(1L, db.sql.scalar("SELECT COUNT(*) FROM user_contact_method WHERE contact_type = 'MOBILE'"))
    }

    @Test
    fun `duplicate email is rejected`() {
        create()
        expectError("already exists") { create(email = "nam@example.com") }
    }

    @Test
    fun `authenticate accepts the right password in any email case`() = runBlocking {
        val created = create()
        val user = vault.authenticate("NAM@example.com", "secret1!")
        assertEquals(created.id, user.id)
    }

    @Test
    fun `wrong password fails and unknown email explains accounts are per phone`() {
        create()
        expectError("incorrect") { runBlocking { vault.authenticate("nam@example.com", "nope") } }
        expectError("Sign up") { runBlocking { vault.authenticate("other@example.com", "secret1!") } }
    }

    @Test
    fun `five failures lock the account until the lockout passes`() = runBlocking {
        create()
        repeat(5) { expectError("incorrect") { runBlocking { vault.authenticate("nam@example.com", "bad") } } }
        // Even the right password is refused while locked out.
        expectError("Too many attempts") { runBlocking { vault.authenticate("nam@example.com", "secret1!") } }

        now += AccountVault.BASE_LOCKOUT_MS + 1
        vault.authenticate("nam@example.com", "secret1!")
        // Success resets the counter.
        assertEquals(0L, db.sql.scalar("SELECT failed_attempts FROM local_account"))
    }

    @Test
    fun `pin can be set, verified and changed`() = runBlocking {
        val id = create().id.toLong()
        assertFalse(vault.hasPin("nam@example.com"))
        vault.setPin(id, "1234")
        assertTrue(vault.profile(id)!!.isPinSet)
        vault.verifyPin(id, "1234")
        expectError("Incorrect PIN") { runBlocking { vault.verifyPin(id, "9999") } }

        vault.changePin(id, "1234", "4321")
        vault.verifyPin(id, "4321")
        expectError("Incorrect PIN") { runBlocking { vault.changePin(id, "1234", "0000") } }
    }

    @Test
    fun `password recovery with the pin`() = runBlocking {
        val id = create().id.toLong()
        vault.setPin(id, "1234")
        vault.verifyPinForEmail("nam@example.com", "1234")
        vault.resetPassword("nam@example.com", "newpass1!")
        vault.authenticate("nam@example.com", "newpass1!")
        expectError("incorrect") { runBlocking { vault.authenticate("nam@example.com", "secret1!") } }
    }

    @Test
    fun `change password checks the current one`() = runBlocking {
        val id = create().id.toLong()
        expectError("current password") { runBlocking { vault.changePassword(id, "wrong", "x2345678") } }
        vault.changePassword(id, "secret1!", "x2345678")
        vault.authenticate("nam@example.com", "x2345678")
        Unit
    }

    @Test
    fun `saveProfile keeps identity and security flags owned by the vault`() = runBlocking {
        val created = create()
        val id = created.id.toLong()
        vault.setPin(id, "1234")
        val saved = vault.saveProfile(
            id,
            created.copy(
                id = 999,
                email = "evil@example.com",
                isPinSet = false,
                apiToken = "x",
                lastname = "Nguyen",
                insurance = InsuranceInfo(provider = "Aetna"),
            ),
        )
        assertEquals(created.id, saved.id)
        assertEquals("nam@example.com", saved.email)
        assertTrue(saved.isPinSet)
        assertEquals("", saved.apiToken)
        assertEquals("Nguyen", vault.profile(id)!!.lastname)
        assertEquals("Aetna", vault.profile(id)!!.insurance?.provider)
        assertEquals(1L, db.sql.scalar("SELECT COUNT(*) FROM individual_user WHERE last_name = 'Nguyen'"))
    }

    @Test
    fun `new account adopts the vault user the old server build left for the same email`() = runBlocking {
        val oldUserId = db.coreDao().insertUser(IndividualUserEntity(external_user_uuid = "42", first_name = "Nam", last_name = "Tran"))
        db.coreDao().insertContact(UserContactMethodEntity(user_id = oldUserId, contact_type = ContactType.EMAIL, contact_value = "Nam@Example.com"))

        val id = create().id.toLong()
        assertEquals(oldUserId, vault.vaultUserId(id))
        assertEquals(1L, db.sql.scalar("SELECT COUNT(*) FROM individual_user"))
    }

    @Test
    fun `delete removes the account and its vault user`() = runBlocking {
        val id = create().id.toLong()
        vault.delete(id)
        assertNull(vault.profile(id))
        assertEquals(0L, db.sql.scalar("SELECT COUNT(*) FROM individual_user"))
        assertEquals(0L, db.sql.scalar("SELECT COUNT(*) FROM user_contact_method"))
        // The email can be used again.
        assertEquals("nam@example.com", create().email)
    }

    private fun expectError(fragment: String, block: () -> Unit) {
        try {
            block()
            fail("Expected an error containing '$fragment'")
        } catch (e: AppException) {
            assertTrue("'${e.message}' should contain '$fragment'", e.message.contains(fragment))
        }
    }
}
