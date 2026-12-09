package com.app.aisheildme.namtran.tier2_vault.credit

import androidx.room.withTransaction
import com.app.aisheildme.namtran.tier2_vault.data.local.db.AppDatabase
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.CreditBureauName
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.CreditKarmaProfileEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.CreditScoreHistoryEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.CreditScoreModelEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.CreditScoreRow
import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton

/** The score models a user can pick when typing a score in. All of them run 300–850. */
object CreditScoreModels {
    data class Model(val name: String, val version: String?) {
        val label: String get() = label(name, version)
    }

    /** VantageScore 3.0 is what Credit Karma and most bank apps show; FICO 8 is the one most lenders use. */
    val choices = listOf(
        Model("VANTAGESCORE", "3.0"),
        Model("VANTAGESCORE", "4.0"),
        Model("FICO", "8"),
        Model("FICO", "9"),
        Model("FICO", "10"),
        Model("FICO", null),
    )

    const val MIN = 300L
    const val MAX = 850L

    fun label(name: String, version: String?): String {
        val n = when (name) {
            "VANTAGESCORE" -> "VantageScore"
            else -> name
        }
        return if (version.isNullOrBlank()) n else "$n $version"
    }
}

/**
 * Credit scores the user types in (step 2.1e): Credit Karma, bank apps and card statements show a
 * score but can't export it, so the user enters the number, bureau, model and date. They are kept
 * in credit_score_history under the user's own "self" profile (credit_karma_profile with
 * external_member_id [SELF]); a score for the same bureau, model and day replaces the earlier one.
 */
@Singleton
class CreditScores @Inject constructor(private val db: AppDatabase) {

    suspend fun scores(userId: Long): List<CreditScoreRow> = db.financeDao().creditScores(userId)

    /**
     * Saves a score; true when it replaced one for the same bureau, model and day.
     * @throws IllegalArgumentException when the score or date isn't valid.
     */
    suspend fun add(
        userId: Long,
        value: Long,
        bureau: CreditBureauName,
        model: CreditScoreModels.Model,
        date: String,
        source: String? = null,
        today: LocalDate = LocalDate.now(),
    ): Boolean {
        require(value in CreditScoreModels.MIN..CreditScoreModels.MAX) {
            "A ${model.label} score is between ${CreditScoreModels.MIN} and ${CreditScoreModels.MAX}."
        }
        val day = runCatching { LocalDate.parse(date) }.getOrNull()
            ?: throw IllegalArgumentException("The date isn't a valid date.")
        require(!day.isAfter(today)) { "The date can't be in the future." }
        val note = source?.trim()?.take(60)?.ifEmpty { null }

        return db.withTransaction {
            val finance = db.financeDao()
            val profileId = finance.profileId(userId, SELF)
                ?: finance.insertCreditProfile(CreditKarmaProfileEntity(user_id = userId, external_member_id = SELF))
            val bureauId = finance.bureauId(bureau) ?: error("Bureau $bureau is missing from the vault.")
            val modelId = finance.scoreModelId(model.name, model.version)
                ?: finance.insertScoreModel(
                    CreditScoreModelEntity(
                        model_name = model.name, model_version = model.version,
                        score_min = CreditScoreModels.MIN, score_max = CreditScoreModels.MAX,
                    ),
                )
            val existing = finance.scoreIdOn(profileId, bureauId, modelId, day.toString())
            if (existing != null) {
                finance.updateScore(existing, value, note)
                true
            } else {
                finance.insertScore(
                    CreditScoreHistoryEntity(
                        credit_karma_profile_id = profileId, credit_bureau_id = bureauId,
                        credit_score_model_id = modelId, score_value = value,
                        score_date = day.toString(), source_reference = note,
                    ),
                )
                false
            }
        }
    }

    /** Deletes one of the user's scores; false when it isn't theirs or is already gone. */
    suspend fun delete(userId: Long, scoreId: Long): Boolean = db.financeDao().deleteScore(userId, scoreId) > 0

    companion object {
        /** credit_karma_profile.external_member_id of the profile holding typed-in scores. */
        const val SELF = "self"
    }
}
