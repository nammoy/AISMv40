package com.app.aisheildme.namtran.tier2_vault.credit

import androidx.room.withTransaction
import com.app.aisheildme.namtran.tier2_vault.data.local.db.AppDatabase
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.CreditInquiryEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.CreditKarmaProfileEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.CreditReportAccountEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.CreditReportRow
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.CreditReportSnapshotEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.CreditScoreHistoryEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.CreditScoreModelEntity
import com.app.aisheildme.namtran.tier4_vendor.creditreport.CreditReportDraft
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Saves a credit report file the user imported (step 2.1e) under their own "self" profile: one
 * credit_report_snapshot per bureau and report date, with its accounts and inquiries, and the
 * scores the report prints into credit_score_history (so typed and imported scores share one
 * history). Importing a report for the same bureau and date again replaces it whole.
 */
@Singleton
class CreditReports @Inject constructor(private val db: AppDatabase) {

    data class Saved(val accounts: Int, val inquiries: Int, val scores: Int, val replaced: Boolean)

    suspend fun save(userId: Long, draft: CreditReportDraft): Saved = db.withTransaction {
        val finance = db.financeDao()
        val profileId = finance.profileId(userId, CreditScores.SELF)
            ?: finance.insertCreditProfile(CreditKarmaProfileEntity(user_id = userId, external_member_id = CreditScores.SELF))
        val bureauId = finance.bureauId(draft.bureau) ?: error("Bureau ${draft.bureau} is missing from the vault.")

        val old = finance.snapshotIdOn(profileId, bureauId, draft.reportDate)
        old?.let { finance.deleteSnapshotById(it) } // its accounts and inquiries go with it
        val snapshotId = finance.insertSnapshot(
            CreditReportSnapshotEntity(
                credit_karma_profile_id = profileId, credit_bureau_id = bureauId,
                report_date = draft.reportDate, report_reference_id = draft.fileName.take(120),
            ),
        )
        draft.accounts.forEach { a ->
            val typeId = finance.accountTypeId(a.type) ?: error("Account type ${a.type} is missing from the vault.")
            finance.insertReportAccount(
                CreditReportAccountEntity(
                    credit_report_snapshot_id = snapshotId, credit_account_type_id = typeId,
                    creditor_name = a.creditor, masked_account_number = a.maskedNumber, account_status = a.status,
                    opened_date = a.opened, closed_date = a.closed, credit_limit_amount = a.creditLimit,
                    balance_amount = a.balance, monthly_payment_amount = a.monthlyPayment, last_reported_date = a.lastReported,
                ),
            )
        }
        draft.inquiries.forEach { i ->
            finance.insertInquiry(
                CreditInquiryEntity(
                    credit_report_snapshot_id = snapshotId, inquiry_date = i.date,
                    inquiry_type = i.type, requester_name = i.requester,
                ),
            )
        }
        val source = "${draft.bureau.name.lowercase().replaceFirstChar { it.uppercase() }} report"
        draft.scores.forEach { s ->
            val modelId = finance.scoreModelId(s.modelName, s.modelVersion)
                ?: finance.insertScoreModel(CreditScoreModelEntity(model_name = s.modelName, model_version = s.modelVersion, score_min = s.min, score_max = s.max))
            val existing = finance.scoreIdOn(profileId, bureauId, modelId, s.date)
            if (existing != null) finance.updateScore(existing, s.value, source)
            else finance.insertScore(
                CreditScoreHistoryEntity(
                    credit_karma_profile_id = profileId, credit_bureau_id = bureauId, credit_score_model_id = modelId,
                    score_value = s.value, score_date = s.date, source_reference = source,
                ),
            )
        }
        Saved(draft.accounts.size, draft.inquiries.size, draft.scores.size, replaced = old != null)
    }

    suspend fun reports(userId: Long): List<CreditReportRow> = db.financeDao().creditReports(userId)

    suspend fun accounts(userId: Long, snapshotId: Long): List<CreditReportAccountEntity> = db.financeDao().reportAccounts(userId, snapshotId)

    suspend fun inquiries(userId: Long, snapshotId: Long): List<CreditInquiryEntity> = db.financeDao().reportInquiries(userId, snapshotId)

    /** Deletes one of the user's reports with its accounts and inquiries (its scores stay in the score history). */
    suspend fun delete(userId: Long, snapshotId: Long): Boolean = db.financeDao().deleteReport(userId, snapshotId) > 0
}
