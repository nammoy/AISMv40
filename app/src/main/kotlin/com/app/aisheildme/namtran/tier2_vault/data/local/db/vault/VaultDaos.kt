package com.app.aisheildme.namtran.tier2_vault.data.local.db.vault

import androidx.room.Dao
import com.app.aisheildme.namtran.tier2_vault.bankimport.BankTransactionRules
import com.app.aisheildme.namtran.tier2_vault.credit.CreditScoreModels
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

// =========================================================
// CORE
// =========================================================

@Dao
interface CoreDao {
    @Insert suspend fun insertUser(user: IndividualUserEntity): Long
    @Update suspend fun updateUser(user: IndividualUserEntity)
    @Query("SELECT * FROM individual_user WHERE user_id = :userId")
    suspend fun userById(userId: Long): IndividualUserEntity?
    @Query("SELECT * FROM individual_user WHERE external_user_uuid = :externalId")
    suspend fun userByExternalId(externalId: String): IndividualUserEntity?
    @Query("DELETE FROM individual_user WHERE user_id = :userId")
    suspend fun deleteUser(userId: Long)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertContact(contact: UserContactMethodEntity): Long
    @Query("SELECT * FROM user_contact_method WHERE user_id = :userId ORDER BY is_primary DESC")
    suspend fun contacts(userId: Long): List<UserContactMethodEntity>

    @Insert suspend fun insertAddress(address: UserAddressEntity): Long
    @Query("SELECT * FROM user_address WHERE user_id = :userId ORDER BY is_primary DESC")
    suspend fun addresses(userId: Long): List<UserAddressEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertOrganization(org: OrganizationEntity): Long
    @Query(
        "SELECT * FROM organization WHERE organization_name = :name AND organization_type = :type",
    )
    suspend fun organization(name: String, type: OrganizationType): OrganizationEntity?

    /** Natural-key upsert: organization is unique on (name, type). */
    @Transaction
    suspend fun organizationId(name: String, type: OrganizationType): Long =
        organization(name, type)?.organization_id
            ?: insertOrganization(OrganizationEntity(organization_name = name, organization_type = type))

    @Insert suspend fun insertVendorConnection(connection: VendorConnectionEntity): Long
    @Insert suspend fun insertConsentRule(rule: ConsentRuleEntity): Long
    @Query("SELECT * FROM consent_rule WHERE user_id = :userId AND domain_name = :domain")
    suspend fun consentRules(userId: Long, domain: VaultDomain): List<ConsentRuleEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertDomainLink(link: UserDomainRecordLinkEntity): Long
    @Query("SELECT * FROM user_domain_record_link WHERE user_id = :userId AND domain_name = :domain")
    suspend fun domainLinks(userId: Long, domain: VaultDomain): List<UserDomainRecordLinkEntity>

    @Insert suspend fun insertAiRequest(log: AiRequestLogEntity): Long
    @Query("SELECT * FROM ai_request_log WHERE user_id = :userId ORDER BY created_at DESC")
    suspend fun aiRequests(userId: Long): List<AiRequestLogEntity>
}

// =========================================================
// RESERVATION / DOCTOR / PERSONAL HEALTH / FHIR
// =========================================================

@Dao
interface ClinicalDao {
    @Insert suspend fun insertReservation(r: ReservationEntity): Long
    @Insert suspend fun insertParticipant(p: ReservationParticipantEntity): Long
    @Query("SELECT * FROM reservation WHERE user_id = :userId ORDER BY start_time DESC")
    suspend fun reservations(userId: Long): List<ReservationEntity>

    @Insert suspend fun insertDoctor(d: DoctorEntity): Long
    @Insert suspend fun insertDoctorRelationship(r: UserDoctorRelationshipEntity): Long
    @Insert suspend fun insertVisit(v: DoctorVisitEntity): Long
    @Query("SELECT * FROM doctor_visit WHERE user_id = :userId ORDER BY visit_date DESC")
    suspend fun visits(userId: Long): List<DoctorVisitEntity>

    @Insert suspend fun insertCondition(c: HealthConditionEntity): Long
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertMedication(m: MedicationEntity): Long
    @Insert suspend fun insertUserMedication(m: UserMedicationEntity): Long
    @Insert suspend fun insertAllergy(a: AllergyEntity): Long
    @Insert suspend fun insertVital(v: VitalSignEntity): Long
    @Query(
        "SELECT * FROM vital_sign WHERE user_id = :userId AND vital_type = :type ORDER BY measured_at DESC",
    )
    suspend fun vitals(userId: Long, type: VitalType): List<VitalSignEntity>

    @Query("SELECT fhir_resource_type_id FROM fhir_resource_type WHERE resource_type = :type")
    suspend fun fhirTypeId(type: String): Long?
    @Insert suspend fun insertFhirResource(r: FhirResourceEntity): Long
    @Insert suspend fun insertFhirLink(l: FhirResourceLinkEntity): Long

    // ---- Reads for the Tier 3 Healthcare agent (through HealthVault) ----

    /** Medical reservations starting in [fromUtc, toUtc), with the doctor from the linked visit if any. */
    @Query(
        """
        SELECT r.reservation_id, r.start_time, r.end_time, r.reservation_status, r.notes,
               d.doctor_id, d.first_name AS doctor_first_name, d.last_name AS doctor_last_name,
               d.specialty AS doctor_specialty, o.organization_name
        FROM reservation r
        LEFT JOIN doctor_visit v ON v.reservation_id = r.reservation_id
        LEFT JOIN doctor d ON d.doctor_id = v.doctor_id
        LEFT JOIN organization o ON o.organization_id = COALESCE(r.organization_id, d.organization_id)
        WHERE r.user_id = :userId AND r.reservation_type = 'MEDICAL'
          AND r.start_time >= :fromUtc AND r.start_time < :toUtc
        ORDER BY r.start_time ASC
        """,
    )
    suspend fun medicalAppointments(userId: Long, fromUtc: String, toUtc: String): List<AppointmentRow>

    @Query(
        """
        SELECT um.user_medication_id, m.medication_name, m.generic_name, um.dose, um.frequency,
               um.start_date, um.end_date, um.status,
               d.first_name AS doctor_first_name, d.last_name AS doctor_last_name
        FROM user_medication um
        JOIN medication m ON m.medication_id = um.medication_id
        LEFT JOIN doctor d ON d.doctor_id = um.prescribing_doctor_id
        WHERE um.user_id = :userId
        ORDER BY m.medication_name COLLATE NOCASE
        """,
    )
    suspend fun userMedications(userId: Long): List<MedicationRow>

    @Query("SELECT * FROM allergy WHERE user_id = :userId ORDER BY allergen COLLATE NOCASE")
    suspend fun allergies(userId: Long): List<AllergyEntity>

    @Query(
        """
        SELECT d.doctor_id, d.first_name, d.last_name, d.specialty, d.phone, d.email,
               rel.relationship_type, rel.is_primary, rel.active_to, o.organization_name
        FROM user_doctor_relationship rel
        JOIN doctor d ON d.doctor_id = rel.doctor_id
        LEFT JOIN organization o ON o.organization_id = d.organization_id
        WHERE rel.user_id = :userId
        ORDER BY rel.is_primary DESC, d.last_name COLLATE NOCASE
        """,
    )
    suspend fun userDoctors(userId: Long): List<DoctorRow>

    // ---- Health record import (HealthRecordImporter) ----

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertFhirType(t: FhirResourceTypeEntity): Long

    @Query(
        "SELECT fhir_resource_id FROM fhir_resource " +
            "WHERE user_id = :userId AND fhir_resource_type_id = :typeId AND fhir_id = :fhirId LIMIT 1",
    )
    suspend fun importedResourceId(userId: Long, typeId: Long, fhirId: String): Long?

    @Query("SELECT local_record_id FROM fhir_resource_link WHERE fhir_resource_id = :resourceId AND local_table_name = :table LIMIT 1")
    suspend fun linkedRecordId(resourceId: Long, table: String): Long?

    @Query(
        """
        SELECT d.doctor_id FROM doctor d
        JOIN user_doctor_relationship r ON r.doctor_id = d.doctor_id
        WHERE r.user_id = :userId AND d.first_name = :first COLLATE NOCASE AND d.last_name = :last COLLATE NOCASE
        LIMIT 1
        """,
    )
    suspend fun userDoctorByName(userId: Long, first: String, last: String): Long?

    @Query("SELECT COUNT(*) FROM user_doctor_relationship WHERE user_id = :userId AND doctor_id = :doctorId")
    suspend fun relationshipCount(userId: Long, doctorId: Long): Int

    @Query(
        "SELECT COUNT(*) FROM health_condition WHERE user_id = :userId AND condition_name = :name COLLATE NOCASE " +
            "AND diagnosis_date IS :date",
    )
    suspend fun conditionCount(userId: Long, name: String, date: String?): Int

    @Query("SELECT * FROM health_condition WHERE user_id = :userId ORDER BY condition_name COLLATE NOCASE")
    suspend fun conditions(userId: Long): List<HealthConditionEntity>

    // ---- Sample data (debug Agent Lab only). Sample rows are marked: doctor.npi_number 'SAMPLE…',
    // reservation.confirmation_number 'SAMPLE-…'. ----

    @Query("SELECT COUNT(*) FROM reservation WHERE user_id = :userId AND confirmation_number LIKE 'SAMPLE-%'")
    suspend fun sampleReservationCount(userId: Long): Int

    @Query("SELECT * FROM doctor WHERE npi_number = :npi")
    suspend fun doctorByNpi(npi: String): DoctorEntity?

    @Query("SELECT medication_id FROM medication WHERE medication_name = :name AND generic_name IS :generic")
    suspend fun medicationId(name: String, generic: String?): Long?

    @Query("DELETE FROM doctor_visit WHERE user_id = :userId AND doctor_id IN (SELECT doctor_id FROM doctor WHERE npi_number LIKE 'SAMPLE%')")
    suspend fun deleteSampleVisits(userId: Long)

    @Query("DELETE FROM user_medication WHERE user_id = :userId AND prescribing_doctor_id IN (SELECT doctor_id FROM doctor WHERE npi_number LIKE 'SAMPLE%')")
    suspend fun deleteSampleMedications(userId: Long)

    @Query("DELETE FROM user_doctor_relationship WHERE user_id = :userId AND doctor_id IN (SELECT doctor_id FROM doctor WHERE npi_number LIKE 'SAMPLE%')")
    suspend fun deleteSampleRelationships(userId: Long)

    @Query("DELETE FROM reservation WHERE user_id = :userId AND confirmation_number LIKE 'SAMPLE-%'")
    suspend fun deleteSampleReservations(userId: Long)

    @Query("DELETE FROM allergy WHERE user_id = :userId AND reaction LIKE '%(sample)'")
    suspend fun deleteSampleAllergies(userId: Long)
}

/** One row of [ClinicalDao.medicalAppointments]. */
data class AppointmentRow(
    val reservation_id: Long,
    val start_time: String,
    val end_time: String?,
    val reservation_status: ReservationStatus,
    val notes: String?,
    val doctor_id: Long?,
    val doctor_first_name: String?,
    val doctor_last_name: String?,
    val doctor_specialty: String?,
    val organization_name: String?,
)

/** One row of [ClinicalDao.userMedications]. */
data class MedicationRow(
    val user_medication_id: Long,
    val medication_name: String,
    val generic_name: String?,
    val dose: String?,
    val frequency: String?,
    val start_date: String?,
    val end_date: String?,
    val status: MedicationStatus,
    val doctor_first_name: String?,
    val doctor_last_name: String?,
)

/** One row of [ClinicalDao.userDoctors]. */
data class DoctorRow(
    val doctor_id: Long,
    val first_name: String,
    val last_name: String,
    val specialty: String?,
    val phone: String?,
    val email: String?,
    val relationship_type: DoctorRelationshipType,
    val is_primary: Boolean,
    val active_to: String?,
    val organization_name: String?,
)

// =========================================================
// PURCHASE / RETAIL / BANKING
// =========================================================

/** A purchase line with the number of units already returned (for the Retail detail view). */
data class PurchaseLineWithReturns(
    val purchase_line_id: Long,
    val item_description: String,
    val quantity: Double,
    val unit_price: Double,
    val line_total: Double,
    val quantity_returned: Double,
)

@Dao
interface CommerceDao {
    @Insert suspend fun insertPurchase(p: PurchaseOrderEntity): Long
    @Insert suspend fun insertProduct(p: ProductCatalogEntity): Long
    @Insert suspend fun insertLine(l: PurchaseLineItemEntity): Long
    @Query("SELECT * FROM purchase_order WHERE user_id = :userId ORDER BY purchase_date DESC")
    suspend fun purchases(userId: Long): List<PurchaseOrderEntity>
    @Query(
        """SELECT li.purchase_line_id, li.item_description, li.quantity, li.unit_price, li.line_total,
                  COALESCE(SUM(r.quantity_returned), 0) AS quantity_returned
           FROM purchase_line_item li
           LEFT JOIN retail_return r ON r.purchase_line_id = li.purchase_line_id
           WHERE li.purchase_id = :purchaseId
           GROUP BY li.purchase_line_id
           ORDER BY li.purchase_line_id""",
    )
    suspend fun linesWithReturns(purchaseId: Long): List<PurchaseLineWithReturns>

    @Insert suspend fun insertRetailProfile(p: RetailProfileEntity): Long
    @Insert suspend fun insertRetailPreference(p: RetailPreferenceEntity): Long
    @Insert suspend fun insertReturn(r: RetailReturnEntity): Long

    @Insert suspend fun insertBankAccount(a: BankAccountEntity): Long
    @Insert suspend fun insertBankTransaction(t: BankingTransactionEntity): Long
    @Query(
        """SELECT * FROM banking_transaction
           WHERE bank_account_id = :accountId AND transaction_date BETWEEN :from AND :to
           ORDER BY transaction_date DESC""",
    )
    suspend fun transactions(accountId: Long, from: String, to: String): List<BankingTransactionEntity>
    @Query("SELECT COALESCE(SUM(amount), 0) FROM banking_transaction WHERE bank_account_id = :accountId")
    suspend fun balance(accountId: Long): Double

    /** The user's bank accounts with their bank and balance (sum of signed amounts); no account numbers. */
    @Query(
        """SELECT a.bank_account_id, a.account_type, a.account_name, o.organization_name AS institution,
                  a.currency_code, a.closed_date, COALESCE(SUM(t.amount), 0) AS balance,
                  MAX(t.transaction_date) AS last_activity, a.account_use, a.business_name, a.statement_closing_day
           FROM bank_account a
           JOIN organization o ON o.organization_id = a.organization_id
           LEFT JOIN banking_transaction t ON t.bank_account_id = a.bank_account_id
           WHERE a.user_id = :userId
           GROUP BY a.bank_account_id
           ORDER BY a.bank_account_id""",
    )
    suspend fun bankAccounts(userId: Long): List<BankAccountRow>

    /** The user's transactions on [from, to) (plain dates), newest first, with the account name. */
    @Query(
        """SELECT t.banking_transaction_id, t.bank_account_id, a.account_name, a.account_type,
                  t.transaction_date, t.transaction_type, t.description, t.amount, t.merchant_name, t.posted_date, t.bank_category, t.bank_type,
                  COALESCE(t.purpose, a.account_use) AS purpose, a.business_name, t.counts_as_spending
           FROM banking_transaction t
           JOIN bank_account a ON a.bank_account_id = t.bank_account_id
           WHERE a.user_id = :userId AND t.transaction_date >= :from AND t.transaction_date < :to
           ORDER BY t.transaction_date DESC, t.banking_transaction_id DESC""",
    )
    suspend fun bankTransactions(userId: Long, from: String, to: String): List<BankTransactionRow>

    /** One of the user's accounts: its latest [limit] transactions, newest first (the Banking screen). */
    @Query(
        """SELECT t.banking_transaction_id, t.bank_account_id, a.account_name, a.account_type,
                  t.transaction_date, t.transaction_type, t.description, t.amount, t.merchant_name, t.posted_date, t.bank_category, t.bank_type,
                  COALESCE(t.purpose, a.account_use) AS purpose, a.business_name, t.counts_as_spending
           FROM banking_transaction t
           JOIN bank_account a ON a.bank_account_id = t.bank_account_id
           WHERE a.user_id = :userId AND t.bank_account_id = :accountId
           ORDER BY t.transaction_date DESC, t.banking_transaction_id DESC
           LIMIT :limit""",
    )
    suspend fun accountTransactions(userId: Long, accountId: Long, limit: Int): List<BankTransactionRow>

    // ---- Sample banking data (dev only): bank_account.masked_account_number 'SAMPLE-…'. ----

    @Query("SELECT COUNT(*) FROM bank_account WHERE user_id = :userId AND masked_account_number LIKE 'SAMPLE-%'")
    suspend fun sampleBankAccountCount(userId: Long): Int

    /** Their transactions go with them (ON DELETE CASCADE). */
    @Query("DELETE FROM bank_account WHERE user_id = :userId AND masked_account_number LIKE 'SAMPLE-%'")
    suspend fun deleteSampleBankAccounts(userId: Long)

    // ---- Bank file import (BankFileImporter) ----

    @Query(
        """SELECT bank_account_id FROM bank_account
           WHERE user_id = :userId AND organization_id = :organizationId AND masked_account_number = :maskedNumber""",
    )
    suspend fun bankAccountId(userId: Long, organizationId: Long, maskedNumber: String): Long?

    @Query("SELECT external_transaction_id FROM banking_transaction WHERE bank_account_id = :accountId AND external_transaction_id IS NOT NULL")
    suspend fun externalTransactionIds(accountId: Long): List<String>

    @Query("DELETE FROM banking_transaction WHERE bank_account_id = :accountId AND external_transaction_id = :externalId")
    suspend fun deleteTransactionByExternalId(accountId: Long, externalId: String)

    /** Sum of the account's transactions dated up to [asOf], leaving out the one with [excludeId]. */
    @Query(
        """SELECT COALESCE(SUM(amount), 0) FROM banking_transaction
           WHERE bank_account_id = :accountId AND transaction_date <= :asOf
             AND (external_transaction_id IS NULL OR external_transaction_id != :excludeId)""",
    )
    suspend fun transactionSumUpTo(accountId: Long, asOf: String, excludeId: String): Double

    @Query(
        """SELECT MIN(transaction_date) FROM banking_transaction
           WHERE bank_account_id = :accountId AND (external_transaction_id IS NULL OR external_transaction_id != :excludeId)""",
    )
    suspend fun firstTransactionDate(accountId: Long, excludeId: String): String?

    @Query(
        """SELECT MAX(transaction_date) FROM banking_transaction
           WHERE bank_account_id = :accountId AND (external_transaction_id IS NULL OR external_transaction_id != :excludeId)""",
    )
    suspend fun lastTransactionDate(accountId: Long, excludeId: String): String?

    /** Marks one of the user's accounts as personal or business (with the business's name, or null). */
    @Query("UPDATE bank_account SET account_use = :use, business_name = :businessName WHERE bank_account_id = :accountId")
    suspend fun setAccountUse(accountId: Long, use: BankAccountUse, businessName: String?): Int

    /** A card's statement closing day (1-31, or null to clear), only on the user's own account. */
    @Query("UPDATE bank_account SET statement_closing_day = :day WHERE bank_account_id = :accountId AND user_id = :userId")
    suspend fun setStatementClosingDay(userId: Long, accountId: Long, day: Int?): Int

    /** [setAccountUse] from a screen: only when the account is [userId]'s. */
    @Query("UPDATE bank_account SET account_use = :use, business_name = :businessName WHERE bank_account_id = :accountId AND user_id = :userId")
    suspend fun setAccountUse(userId: Long, accountId: Long, use: BankAccountUse, businessName: String?): Int

    /**
     * Marks some of the user's transactions personal or business, overriding their account's label and
     * any the file gave (only the user's own are changed). The payee grouping is done in Kotlin
     * ([BankTransactionRules.payeeOf]), since SQL can't drop reference numbers.
     */
    @Query(
        """UPDATE banking_transaction SET purpose = :purpose
           WHERE bank_account_id IN (SELECT bank_account_id FROM bank_account WHERE user_id = :userId)
             AND banking_transaction_id IN (:transactionIds)""",
    )
    suspend fun setTransactionPurpose(userId: Long, transactionIds: List<Long>, purpose: BankAccountUse): Int

    /** The user's say on whether some of their transactions are spending. */
    @Query(
        """UPDATE banking_transaction SET counts_as_spending = :counts
           WHERE bank_account_id IN (SELECT bank_account_id FROM bank_account WHERE user_id = :userId)
             AND banking_transaction_id IN (:transactionIds)""",
    )
    suspend fun setTransactionSpending(userId: Long, transactionIds: List<Long>, counts: Boolean?): Int


    /** Every one of the user's transactions with what its payee is made from. */
    @Query(
        """SELECT banking_transaction_id, merchant_name, description FROM banking_transaction
           WHERE bank_account_id IN (SELECT bank_account_id FROM bank_account WHERE user_id = :userId)""",
    )
    suspend fun payeeSources(userId: Long): List<PayeeSource>

    /** Remembers the user's choice for a payee, for transactions imported later. */
    @Upsert
    suspend fun savePayeeRule(rule: PayeeRuleEntity)

    @Query("SELECT * FROM payee_rule WHERE user_id = :userId")
    suspend fun payeeRules(userId: Long): List<PayeeRuleEntity>

    @Query("DELETE FROM payee_rule WHERE user_id = :userId AND payee = :payee")
    suspend fun deletePayeeRule(userId: Long, payee: String): Int

    // ---- Delete an account (BankFileImporter.deleteAccount) ----

    @Query("SELECT COUNT(*) FROM banking_transaction WHERE bank_account_id = :accountId")
    suspend fun transactionCount(accountId: Long): Int

    /** Premiums paid from the account's transactions keep their record, without the link. */
    @Query(
        """UPDATE insurance_premium SET bank_transaction_id = NULL
           WHERE bank_transaction_id IN (SELECT banking_transaction_id FROM banking_transaction WHERE bank_account_id = :accountId)""",
    )
    suspend fun unlinkPremiums(accountId: Long): Int

    /** Its transactions go with it (ON DELETE CASCADE). */
    @Query("DELETE FROM bank_account WHERE bank_account_id = :accountId AND user_id = :userId")
    suspend fun deleteBankAccount(userId: Long, accountId: Long): Int

    // ---- Undo a file import (BankFileImporter.removeFileTransactions) ----

    /** The account's "****1234", or null when it isn't one of the user's accounts. */
    @Query("SELECT masked_account_number FROM bank_account WHERE user_id = :userId AND bank_account_id = :accountId")
    suspend fun maskedNumberOf(userId: Long, accountId: Long): String?

    /** Sum of the account's rows from these IDs that no other imported file also has (what an undo removes). */
    @Query(
        """SELECT COALESCE(SUM(amount), 0) FROM banking_transaction
           WHERE bank_account_id = :accountId AND external_transaction_id IN (:ids) AND other_file_id IS NULL""",
    )
    suspend fun sumUnsharedByExternalIds(accountId: Long, ids: List<String>): Double

    /** How many of the account's rows from these IDs another imported file also has ([shared]) or not. */
    @Query(
        """SELECT COUNT(*) FROM banking_transaction
           WHERE bank_account_id = :accountId AND external_transaction_id IN (:ids) AND (other_file_id IS NOT NULL) = :shared""",
    )
    suspend fun countByExternalIds(accountId: Long, ids: List<String>, shared: Boolean): Int

    @Query("DELETE FROM banking_transaction WHERE bank_account_id = :accountId AND external_transaction_id IN (:ids) AND other_file_id IS NULL")
    suspend fun deleteUnsharedByExternalIds(accountId: Long, ids: List<String>): Int

    /** Rows another file also has stay, now as that file's: they take its ID. */
    @Query(
        """UPDATE banking_transaction SET external_transaction_id = other_file_id, other_file_id = NULL
           WHERE bank_account_id = :accountId AND external_transaction_id IN (:ids) AND other_file_id IS NOT NULL""",
    )
    suspend fun handOverShared(accountId: Long, ids: List<String>): Int

    /** The undone file no longer shares these rows. */
    @Query("UPDATE banking_transaction SET other_file_id = NULL WHERE bank_account_id = :accountId AND other_file_id IN (:ids)")
    suspend fun forgetOtherFileIds(accountId: Long, ids: List<String>): Int

    /** The IDs other files give rows already kept (see [BankingTransactionEntity.other_file_id]). */
    @Query("SELECT other_file_id FROM banking_transaction WHERE bank_account_id = :accountId AND other_file_id IS NOT NULL")
    suspend fun otherFileIds(accountId: Long): List<String>

    /** A file's row was the same as this vault row, which keeps its own ID: remember the file's too. */
    @Query(
        """UPDATE banking_transaction SET other_file_id = :otherId
           WHERE banking_transaction_id = :transactionId AND bank_account_id = :accountId AND external_transaction_id != :otherId""",
    )
    suspend fun setOtherFileId(transactionId: Long, accountId: Long, otherId: String): Int

    /** Adds [delta] to the account's balance-adjustment row; 0 when it has none. */
    @Query(
        """UPDATE banking_transaction SET amount = ROUND(amount + :delta, 2)
           WHERE bank_account_id = :accountId AND external_transaction_id = :adjustmentId""",
    )
    suspend fun shiftAdjustment(accountId: Long, adjustmentId: String, delta: Double): Int

    /** The user's accounts with this "****1234", at any bank (the possible-duplicate check). */
    @Query("SELECT bank_account_id FROM bank_account WHERE user_id = :userId AND masked_account_number = :maskedNumber")
    suspend fun bankAccountIdsByNumber(userId: Long, maskedNumber: String): List<Long>

    /** Transactions of [accountIds] dated [fromDate]..[toDate], leaving out the one with [excludeId]. */
    @Query(
        """SELECT * FROM banking_transaction
           WHERE bank_account_id IN (:accountIds) AND transaction_date BETWEEN :fromDate AND :toDate
             AND (external_transaction_id IS NULL OR external_transaction_id != :excludeId)""",
    )
    suspend fun transactionsBetween(accountIds: List<Long>, fromDate: String, toDate: String, excludeId: String): List<BankingTransactionEntity>

    /**
     * A transaction already in the vault, met again in a file that says more about it: fills only what
     * it lacks (its posted date, which also moves its date to the purchase date; the bank's category and
     * type word). Returns 1 when something was added, 0 when it had everything already.
     */
    @Query(
        """UPDATE banking_transaction
           SET transaction_date = CASE WHEN posted_date IS NULL AND :postedDate IS NOT NULL THEN :date ELSE transaction_date END,
               posted_date = COALESCE(posted_date, :postedDate),
               bank_category = COALESCE(bank_category, :category),
               bank_type = COALESCE(bank_type, :bankType),
               purpose = COALESCE(purpose, :purpose)
           WHERE bank_account_id = :accountId AND external_transaction_id = :externalId
             AND ((posted_date IS NULL AND :postedDate IS NOT NULL)
               OR (bank_category IS NULL AND :category IS NOT NULL)
               OR (bank_type IS NULL AND :bankType IS NOT NULL)
               OR (purpose IS NULL AND :purpose IS NOT NULL))""",
    )
    suspend fun fillTransactionDetails(
        accountId: Long, externalId: String, date: String, postedDate: String?, category: String?, bankType: String?,
        purpose: BankAccountUse? = null,
    ): Int

    /**
     * A row whose made-up ID ([madeUpPattern], e.g. 'csv:%') was made from this very file row takes the
     * file's description and payee: the ID is a hash of them, so they can only differ when the row was
     * saved wrongly (e.g. with the amount column read as the description). A bank's own ID is never matched.
     */
    @Query(
        """UPDATE banking_transaction SET description = :description, merchant_name = :merchant
           WHERE bank_account_id = :accountId AND external_transaction_id = :externalId
             AND external_transaction_id LIKE :madeUpPattern
             AND (description != :description OR merchant_name IS NOT :merchant)""",
    )
    suspend fun refreshMadeUpDescription(accountId: Long, externalId: String, description: String, merchant: String?, madeUpPattern: String): Int

    /** [fillTransactionDetails] for a vault row found by the possible-duplicate check (by its own ID, in [accountId] only). */
    @Query(
        """UPDATE banking_transaction
           SET transaction_date = CASE WHEN posted_date IS NULL AND :postedDate IS NOT NULL THEN :date ELSE transaction_date END,
               posted_date = COALESCE(posted_date, :postedDate),
               bank_category = COALESCE(bank_category, :category),
               bank_type = COALESCE(bank_type, :bankType),
               purpose = COALESCE(purpose, :purpose)
           WHERE banking_transaction_id = :transactionId AND bank_account_id = :accountId
             AND ((posted_date IS NULL AND :postedDate IS NOT NULL)
               OR (bank_category IS NULL AND :category IS NOT NULL)
               OR (bank_type IS NULL AND :bankType IS NOT NULL)
               OR (purpose IS NULL AND :purpose IS NOT NULL))""",
    )
    suspend fun fillTransactionDetailsById(
        transactionId: Long, accountId: Long, date: String, postedDate: String?, category: String?, bankType: String?,
        purpose: BankAccountUse? = null,
    ): Int

    /** Gives a vault row the file's made-up ID, only when its own ID was made up the same way ([madeUpPattern], e.g. 'csv:%'), never a bank's ID. */
    @Query(
        """UPDATE banking_transaction SET external_transaction_id = :newId, other_file_id = external_transaction_id
           WHERE banking_transaction_id = :transactionId AND bank_account_id = :accountId
             AND external_transaction_id LIKE :madeUpPattern""",
    )
    suspend fun adoptMadeUpId(transactionId: Long, accountId: Long, newId: String, madeUpPattern: String): Int

    /** The user's open accounts a file can be added to (a CSV doesn't name its account); not the sample ones. */
    @Query(
        """SELECT a.bank_account_id, a.account_type, a.account_name, o.organization_name AS institution,
                  a.masked_account_number, a.currency_code
           FROM bank_account a
           JOIN organization o ON o.organization_id = a.organization_id
           WHERE a.user_id = :userId AND a.closed_date IS NULL AND a.masked_account_number NOT LIKE 'SAMPLE-%'
           ORDER BY o.organization_name, a.account_name""",
    )
    suspend fun importTargets(userId: Long): List<ImportTargetRow>
}

/** An account a bank file can be added to, for the import screen (which shows "****1234"). */
data class ImportTargetRow(
    val bank_account_id: Long,
    val account_type: BankAccountType,
    val account_name: String?,
    val institution: String,
    val masked_account_number: String,
    val currency_code: String,
)

/** One bank account for answers: no account number. [balance] is the sum of its signed amounts. */
data class BankAccountRow(
    val bank_account_id: Long,
    val account_type: BankAccountType,
    val account_name: String?,
    val institution: String,
    val currency_code: String,
    val closed_date: String?,
    val balance: Double,
    val last_activity: String?,
    val account_use: BankAccountUse = BankAccountUse.PERSONAL,
    val business_name: String? = null,
    /** A card's statement closing day (1-31), when the user gave it. */
    val statement_closing_day: Int? = null,
)

/** A transaction's id with what its payee is made from ([BankTransactionRules.payeeOf]). */
data class PayeeSource(val banking_transaction_id: Long, val merchant_name: String?, val description: String) {
    val payee: String get() = BankTransactionRules.payeeOf(merchant_name, description)
}

/** One transaction for answers. [amount] is signed: money out is negative. */
data class BankTransactionRow(
    val banking_transaction_id: Long,
    val bank_account_id: Long,
    val account_name: String?,
    val account_type: BankAccountType,
    val transaction_date: String,
    val transaction_type: BankTransactionType,
    val description: String,
    val amount: Double,
    val merchant_name: String?,
    val posted_date: String? = null,
    val bank_category: String? = null,
    val bank_type: String? = null,
    /** Business or personal: the transaction's own purpose, else its account's. */
    val purpose: BankAccountUse = BankAccountUse.PERSONAL,
    /** The account's business name, for a business account. */
    val business_name: String? = null,
    /** The user's say on whether it is spending; null: the vault's rules decide. */
    val counts_as_spending: Boolean? = null,
) {
    /** Who was paid (merchant name, else description, without long reference numbers). The Banking agent groups charges by it. */
    val payee: String get() = BankTransactionRules.payeeOf(merchant_name, description)
}

// =========================================================
// CREDIT KARMA
// =========================================================

@Dao
interface FinanceDao {
    @Insert suspend fun insertCreditProfile(p: CreditKarmaProfileEntity): Long
    @Query("SELECT credit_bureau_id FROM credit_bureau WHERE bureau_name = :name")
    suspend fun bureauId(name: CreditBureauName): Long?
    @Query("SELECT * FROM credit_score_model ORDER BY credit_score_model_id")
    suspend fun scoreModels(): List<CreditScoreModelEntity>
    @Query("SELECT credit_account_type_id FROM credit_account_type WHERE account_type_name = :name")
    suspend fun accountTypeId(name: CreditAccountTypeName): Long?
    @Query("SELECT * FROM credit_factor ORDER BY credit_factor_id")
    suspend fun factors(): List<CreditFactorEntity>
    @Insert suspend fun insertScore(s: CreditScoreHistoryEntity): Long
    @Insert suspend fun insertSnapshot(s: CreditReportSnapshotEntity): Long
    @Insert suspend fun insertReportAccount(a: CreditReportAccountEntity): Long
    @Insert suspend fun insertInquiry(i: CreditInquiryEntity): Long
    @Insert suspend fun insertFactorResult(r: CreditScoreFactorResultEntity): Long
    @Insert suspend fun insertRecommendation(r: CreditRecommendationEntity): Long
    @Query(
        """SELECT * FROM credit_score_history WHERE credit_karma_profile_id = :profileId
           ORDER BY score_date DESC LIMIT 1""",
    )
    suspend fun latestScore(profileId: Long): CreditScoreHistoryEntity?

    // ---- Scores the user types in (CreditScores, 2.1e): kept under their own "self" profile. ----

    @Query("SELECT credit_karma_profile_id FROM credit_karma_profile WHERE user_id = :userId AND external_member_id = :memberId LIMIT 1")
    suspend fun profileId(userId: Long, memberId: String): Long?

    @Query(
        """SELECT credit_score_model_id FROM credit_score_model
           WHERE model_name = :name AND ((:version IS NULL AND model_version IS NULL) OR model_version = :version) LIMIT 1""",
    )
    suspend fun scoreModelId(name: String, version: String?): Long?

    @Insert suspend fun insertScoreModel(m: CreditScoreModelEntity): Long

    @Query(
        """SELECT credit_score_history_id FROM credit_score_history
           WHERE credit_karma_profile_id = :profileId AND credit_bureau_id = :bureauId
             AND credit_score_model_id = :modelId AND score_date = :date""",
    )
    suspend fun scoreIdOn(profileId: Long, bureauId: Long, modelId: Long, date: String): Long?

    @Query("UPDATE credit_score_history SET score_value = :value, source_reference = :source WHERE credit_score_history_id = :id")
    suspend fun updateScore(id: Long, value: Long, source: String?): Int

    /** All of the user's scores, newest first, with bureau and model. */
    @Query(
        """SELECT h.credit_score_history_id, h.score_value, h.score_date, h.source_reference,
                  b.bureau_name, m.model_name, m.model_version, m.score_min, m.score_max
           FROM credit_score_history h
           JOIN credit_karma_profile p ON p.credit_karma_profile_id = h.credit_karma_profile_id
           JOIN credit_bureau b ON b.credit_bureau_id = h.credit_bureau_id
           JOIN credit_score_model m ON m.credit_score_model_id = h.credit_score_model_id
           WHERE p.user_id = :userId
           ORDER BY h.score_date DESC, h.credit_score_history_id DESC""",
    )
    suspend fun creditScores(userId: Long): List<CreditScoreRow>

    @Query(
        """DELETE FROM credit_score_history WHERE credit_score_history_id = :id
           AND credit_karma_profile_id IN (SELECT credit_karma_profile_id FROM credit_karma_profile WHERE user_id = :userId)""",
    )
    suspend fun deleteScore(userId: Long, id: Long): Int

    // ---- Credit report files (CreditReports, 2.1e) ----

    @Query(
        """SELECT credit_report_snapshot_id FROM credit_report_snapshot
           WHERE credit_karma_profile_id = :profileId AND credit_bureau_id = :bureauId AND report_date = :date""",
    )
    suspend fun snapshotIdOn(profileId: Long, bureauId: Long, date: String): Long?

    @Query("DELETE FROM credit_report_snapshot WHERE credit_report_snapshot_id = :id")
    suspend fun deleteSnapshotById(id: Long): Int

    /** The user's imported reports, newest first, with how many accounts and inquiries each holds. */
    @Query(
        """SELECT s.credit_report_snapshot_id, s.report_date, s.report_reference_id, b.bureau_name,
                  (SELECT COUNT(*) FROM credit_report_account a WHERE a.credit_report_snapshot_id = s.credit_report_snapshot_id) AS accounts,
                  (SELECT COUNT(*) FROM credit_report_account a WHERE a.credit_report_snapshot_id = s.credit_report_snapshot_id AND a.account_status IN ('OPEN', 'DELINQUENT')) AS open_accounts,
                  (SELECT COUNT(*) FROM credit_inquiry i WHERE i.credit_report_snapshot_id = s.credit_report_snapshot_id) AS inquiries
           FROM credit_report_snapshot s
           JOIN credit_karma_profile p ON p.credit_karma_profile_id = s.credit_karma_profile_id
           JOIN credit_bureau b ON b.credit_bureau_id = s.credit_bureau_id
           WHERE p.user_id = :userId
           ORDER BY s.report_date DESC, s.credit_report_snapshot_id DESC""",
    )
    suspend fun creditReports(userId: Long): List<CreditReportRow>

    /** One of the user's reports: its accounts, open first, largest balance first. */
    @Query(
        """SELECT a.* FROM credit_report_account a
           JOIN credit_report_snapshot s ON s.credit_report_snapshot_id = a.credit_report_snapshot_id
           JOIN credit_karma_profile p ON p.credit_karma_profile_id = s.credit_karma_profile_id
           WHERE p.user_id = :userId AND s.credit_report_snapshot_id = :snapshotId
           ORDER BY CASE WHEN a.account_status IN ('OPEN', 'DELINQUENT') THEN 0 ELSE 1 END, COALESCE(a.balance_amount, 0) DESC, a.creditor_name""",
    )
    suspend fun reportAccounts(userId: Long, snapshotId: Long): List<CreditReportAccountEntity>

    @Query(
        """SELECT i.* FROM credit_inquiry i
           JOIN credit_report_snapshot s ON s.credit_report_snapshot_id = i.credit_report_snapshot_id
           JOIN credit_karma_profile p ON p.credit_karma_profile_id = s.credit_karma_profile_id
           WHERE p.user_id = :userId AND s.credit_report_snapshot_id = :snapshotId
           ORDER BY i.inquiry_date DESC""",
    )
    suspend fun reportInquiries(userId: Long, snapshotId: Long): List<CreditInquiryEntity>

    @Query(
        """DELETE FROM credit_report_snapshot WHERE credit_report_snapshot_id = :snapshotId
           AND credit_karma_profile_id IN (SELECT credit_karma_profile_id FROM credit_karma_profile WHERE user_id = :userId)""",
    )
    suspend fun deleteReport(userId: Long, snapshotId: Long): Int
}

/** One imported credit report for the Credit reports screen. */
data class CreditReportRow(
    val credit_report_snapshot_id: Long,
    val report_date: String,
    /** The file it came from. */
    val report_reference_id: String?,
    val bureau_name: CreditBureauName,
    val accounts: Int,
    val open_accounts: Int,
    val inquiries: Int,
)

/** One credit score for screens and answers. */
data class CreditScoreRow(
    val credit_score_history_id: Long,
    val score_value: Long,
    val score_date: String,
    /** Where the user saw it ("Credit Karma", "Chase Credit Journey"), when they said. */
    val source_reference: String?,
    val bureau_name: CreditBureauName,
    val model_name: String,
    val model_version: String?,
    val score_min: Long?,
    val score_max: Long?,
) {
    /** "VantageScore 3.0", "FICO 8", "FICO". */
    val modelLabel: String get() = CreditScoreModels.label(model_name, model_version)
}

// =========================================================
// INSURANCE
// =========================================================

/** One row per policy for the Insurance list screen (policy + plan + provider + type). */
data class InsurancePolicySummary(
    val insurance_policy_id: Long,
    val policy_number: String,
    val group_number: String?,
    val policy_status: PolicyStatus,
    val coverage_start_date: String,
    val coverage_end_date: String?,
    val plan_name: String,
    val network_type: NetworkType?,
    val provider_name: String,
    val provider_phone: String?,
    val policy_type_name: String,
    val claim_count: Int,
)

/** A policy coverage row joined with its category name. */
data class InsuranceCoverageRow(
    val insurance_policy_coverage_id: Long,
    val category_name: String,
    val coverage_name: String,
    val coverage_limit_amount: Double?,
    val deductible_amount: Double?,
    val copay_amount: Double?,
    val coinsurance_percent: Double?,
    val out_of_pocket_max_amount: Double?,
    val currency_code: String,
)

@Dao
interface InsuranceDao {

    // ---- reference data
    @Query("SELECT * FROM insurance_policy_type ORDER BY insurance_policy_type_id")
    suspend fun policyTypes(): List<InsurancePolicyTypeEntity>
    @Query("SELECT * FROM insurance_coverage_category ORDER BY insurance_coverage_category_id")
    suspend fun coverageCategories(): List<InsuranceCoverageCategoryEntity>
    @Query("SELECT insurance_policy_type_id FROM insurance_policy_type WHERE policy_type_name = :name")
    suspend fun policyTypeId(name: String): Long?

    // ---- provider / plan (natural-key lookups so re-entering the same carrier does not duplicate)
    @Insert suspend fun insertProvider(p: InsuranceProviderEntity): Long
    @Query(
        """SELECT insurance_provider_id FROM insurance_provider
           WHERE provider_name = :name AND provider_type = :type
             AND ((naic_number IS NULL AND :naic IS NULL) OR naic_number = :naic)""",
    )
    suspend fun providerId(name: String, type: InsuranceProviderType, naic: String?): Long?

    @Insert suspend fun insertPlan(p: InsurancePlanEntity): Long
    @Query(
        """SELECT insurance_plan_id FROM insurance_plan
           WHERE insurance_provider_id = :providerId AND plan_name = :planName
             AND ((plan_code IS NULL AND :planCode IS NULL) OR plan_code = :planCode)""",
    )
    suspend fun planId(providerId: Long, planName: String, planCode: String?): Long?

    // ---- policy
    @Insert suspend fun insertPolicy(p: InsurancePolicyEntity): Long
    @Update suspend fun updatePolicy(p: InsurancePolicyEntity)
    @Query("DELETE FROM insurance_policy WHERE insurance_policy_id = :policyId")
    suspend fun deletePolicy(policyId: Long)
    @Query("SELECT * FROM insurance_policy WHERE insurance_policy_id = :policyId")
    suspend fun policy(policyId: Long): InsurancePolicyEntity?

    @Query(
        """SELECT p.insurance_policy_id, p.policy_number, p.group_number, p.policy_status,
                  p.coverage_start_date, p.coverage_end_date,
                  pl.plan_name, pl.network_type,
                  pr.provider_name, pr.phone AS provider_phone,
                  t.policy_type_name,
                  (SELECT COUNT(*) FROM insurance_claim c
                    WHERE c.insurance_policy_id = p.insurance_policy_id) AS claim_count
           FROM insurance_policy p
           JOIN insurance_plan pl ON pl.insurance_plan_id = p.insurance_plan_id
           JOIN insurance_provider pr ON pr.insurance_provider_id = pl.insurance_provider_id
           JOIN insurance_policy_type t ON t.insurance_policy_type_id = pl.insurance_policy_type_id
           WHERE p.user_id = :userId
           ORDER BY CASE p.policy_status WHEN 'ACTIVE' THEN 0 ELSE 1 END, p.coverage_start_date DESC""",
    )
    fun observePolicies(userId: Long): Flow<List<InsurancePolicySummary>>

    @Query(
        """SELECT p.insurance_policy_id, p.policy_number, p.group_number, p.policy_status,
                  p.coverage_start_date, p.coverage_end_date,
                  pl.plan_name, pl.network_type,
                  pr.provider_name, pr.phone AS provider_phone,
                  t.policy_type_name,
                  (SELECT COUNT(*) FROM insurance_claim c
                    WHERE c.insurance_policy_id = p.insurance_policy_id) AS claim_count
           FROM insurance_policy p
           JOIN insurance_plan pl ON pl.insurance_plan_id = p.insurance_plan_id
           JOIN insurance_provider pr ON pr.insurance_provider_id = pl.insurance_provider_id
           JOIN insurance_policy_type t ON t.insurance_policy_type_id = pl.insurance_policy_type_id
           WHERE p.insurance_policy_id = :policyId""",
    )
    fun observePolicySummary(policyId: Long): Flow<InsurancePolicySummary?>

    // ---- members
    @Insert suspend fun insertMember(m: InsuranceMemberEntity): Long
    @Query("SELECT * FROM insurance_member WHERE insurance_policy_id = :policyId ORDER BY insurance_member_id")
    fun observeMembers(policyId: Long): Flow<List<InsuranceMemberEntity>>

    // ---- coverage
    @Insert suspend fun insertCoverage(c: InsurancePolicyCoverageEntity): Long
    @Query(
        """SELECT pc.insurance_policy_coverage_id, cc.category_name, pc.coverage_name,
                  pc.coverage_limit_amount, pc.deductible_amount, pc.copay_amount,
                  pc.coinsurance_percent, pc.out_of_pocket_max_amount, pc.currency_code
           FROM insurance_policy_coverage pc
           JOIN insurance_coverage_category cc
             ON cc.insurance_coverage_category_id = pc.insurance_coverage_category_id
           WHERE pc.insurance_policy_id = :policyId
           ORDER BY cc.insurance_coverage_category_id, pc.coverage_name""",
    )
    fun observeCoverage(policyId: Long): Flow<List<InsuranceCoverageRow>>
    @Query("DELETE FROM insurance_policy_coverage WHERE insurance_policy_coverage_id = :id")
    suspend fun deleteCoverage(id: Long)

    // ---- premiums
    @Insert suspend fun insertPremium(p: InsurancePremiumEntity): Long
    @Update suspend fun updatePremium(p: InsurancePremiumEntity)
    @Query(
        "SELECT * FROM insurance_premium WHERE insurance_policy_id = :policyId ORDER BY billing_period_start DESC",
    )
    fun observePremiums(policyId: Long): Flow<List<InsurancePremiumEntity>>
    @Query("DELETE FROM insurance_premium WHERE insurance_premium_id = :id")
    suspend fun deletePremium(id: Long)

    // ---- claims
    @Insert suspend fun insertClaim(c: InsuranceClaimEntity): Long
    @Update suspend fun updateClaim(c: InsuranceClaimEntity)
    @Query("SELECT * FROM insurance_claim WHERE insurance_policy_id = :policyId ORDER BY service_date DESC")
    fun observeClaims(policyId: Long): Flow<List<InsuranceClaimEntity>>
    @Query("DELETE FROM insurance_claim WHERE insurance_claim_id = :id")
    suspend fun deleteClaim(id: Long)
    @Insert suspend fun insertClaimLine(l: InsuranceClaimLineEntity): Long
    @Query("SELECT * FROM insurance_claim_line WHERE insurance_claim_id = :claimId ORDER BY line_number")
    suspend fun claimLines(claimId: Long): List<InsuranceClaimLineEntity>

    // ---- documents
    @Insert suspend fun insertDocument(d: InsuranceDocumentEntity): Long
    @Delete suspend fun deleteDocument(d: InsuranceDocumentEntity)
    @Query("SELECT * FROM insurance_document WHERE insurance_policy_id = :policyId ORDER BY imported_at DESC")
    fun observeDocuments(policyId: Long): Flow<List<InsuranceDocumentEntity>>

    /** Provider + plan are resolved by natural key, then the policy is inserted, atomically. */
    @Transaction
    suspend fun createPolicy(
        userId: Long,
        provider: InsuranceProviderEntity,
        planName: String,
        planCode: String?,
        policyTypeId: Long,
        networkType: NetworkType?,
        policy: (planId: Long) -> InsurancePolicyEntity,
    ): Long {
        val providerId = providerId(provider.provider_name, provider.provider_type, provider.naic_number)
            ?: insertProvider(provider)
        val planId = planId(providerId, planName, planCode)
            ?: insertPlan(
                InsurancePlanEntity(
                    insurance_provider_id = providerId,
                    insurance_policy_type_id = policyTypeId,
                    plan_name = planName,
                    plan_code = planCode,
                    network_type = networkType,
                ),
            )
        val policyId = insertPolicy(policy(planId).copy(user_id = userId, insurance_plan_id = planId))
        insertMember(
            InsuranceMemberEntity(
                insurance_policy_id = policyId,
                user_id = userId,
                relationship_to_primary = MemberRelationship.SELF,
            ),
        )
        return policyId
    }
}
