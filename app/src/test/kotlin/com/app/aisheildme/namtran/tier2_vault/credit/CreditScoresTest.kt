package com.app.aisheildme.namtran.tier2_vault.credit

import com.app.aisheildme.namtran.tier2_vault.data.local.db.AppDatabase
import com.app.aisheildme.namtran.tier2_vault.data.local.db.newVaultDb
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.CreditBureauName
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.IndividualUserEntity
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate

/** Credit scores the user types in (2.1e): saved under their own profile, one per bureau, model and day. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CreditScoresTest {

    private lateinit var db: AppDatabase
    private lateinit var credit: CreditScores
    private var userId = 0L
    private val today = LocalDate.parse("2026-12-08")
    private val vantage3 = CreditScoreModels.choices.first()
    private val fico8 = CreditScoreModels.Model("FICO", "8")

    @Before fun setUp() = runTest {
        db = newVaultDb()
        credit = CreditScores(db)
        userId = db.coreDao().insertUser(IndividualUserEntity(first_name = "Ada", last_name = "Lovelace"))
    }

    @After fun tearDown() = db.close()

    private suspend fun add(value: Long, date: String, bureau: CreditBureauName = CreditBureauName.TRANSUNION, model: CreditScoreModels.Model = vantage3, source: String? = null, user: Long = userId) =
        credit.add(user, value, bureau, model, date, source, today)

    @Test fun scores_are_listed_newest_first_with_bureau_model_and_source() = runTest {
        assertFalse(add(712, "2026-10-01"))
        assertFalse(add(731, "2026-11-01", source = " Credit Karma "))
        assertFalse(add(745, "2026-11-15", CreditBureauName.EXPERIAN, fico8))

        val rows = credit.scores(userId)
        assertEquals(listOf(745L, 731L, 712L), rows.map { it.score_value })
        assertEquals("FICO 8", rows[0].modelLabel)
        assertEquals(CreditBureauName.EXPERIAN, rows[0].bureau_name)
        assertEquals("VantageScore 3.0", rows[1].modelLabel)
        assertEquals("Credit Karma", rows[1].source_reference)
    }

    @Test fun the_same_bureau_model_and_day_replaces_the_score_and_one_profile_holds_them() = runTest {
        add(700, "2026-11-01")
        assertTrue(add(705, "2026-11-01"))
        assertFalse("Another model the same day is its own score", add(690, "2026-11-01", model = fico8))
        assertEquals(listOf(705L, 690L).sorted(), credit.scores(userId).map { it.score_value }.sorted())
        assertEquals(1, count("SELECT COUNT(*) FROM credit_karma_profile WHERE user_id = $userId"))
        val ficoModels = count("SELECT COUNT(*) FROM credit_score_model WHERE model_name = 'FICO' AND model_version = '8'")
        add(701, "2026-11-02", model = fico8)
        assertEquals("A model is added once", ficoModels, count("SELECT COUNT(*) FROM credit_score_model WHERE model_name = 'FICO' AND model_version = '8'"))
    }

    @Test fun a_score_outside_300_to_850_a_bad_date_or_a_future_date_is_refused() = runTest {
        listOf(
            Triple(299L, "2026-11-01", "between 300 and 850"),
            Triple(851L, "2026-11-01", "between 300 and 850"),
            Triple(700L, "11/01/2026", "valid date"),
            Triple(700L, "2026-12-09", "future"),
        ).forEach { (value, date, why) ->
            try {
                add(value, date)
                fail("$value on $date should be refused")
            } catch (e: IllegalArgumentException) {
                assertTrue(e.message!!, e.message!!.contains(why))
            }
        }
        assertTrue(credit.scores(userId).isEmpty())
    }

    @Test fun each_user_sees_and_deletes_only_their_own_scores() = runTest {
        val other = db.coreDao().insertUser(IndividualUserEntity(first_name = "Grace", last_name = "Hopper"))
        add(720, "2026-11-01")
        add(650, "2026-11-01", user = other)
        val mine = credit.scores(userId).single()
        val theirs = credit.scores(other).single()

        assertFalse("Not theirs to delete", credit.delete(userId, theirs.credit_score_history_id))
        assertTrue(credit.delete(userId, mine.credit_score_history_id))
        assertTrue(credit.scores(userId).isEmpty())
        assertEquals(650L, credit.scores(other).single().score_value)
    }

    private fun count(sql: String): Int = db.openHelper.readableDatabase.query(sql).use { c -> c.moveToFirst(); c.getInt(0) }
}
