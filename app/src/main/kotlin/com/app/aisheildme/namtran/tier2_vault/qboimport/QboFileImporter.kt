package com.app.aisheildme.namtran.tier2_vault.qboimport

import androidx.room.withTransaction
import com.app.aisheildme.namtran.tier2_vault.data.local.db.AppDatabase
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.OrganizationType
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.QboAccountEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.QboCompanyEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.QboCustomerEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.QboTransactionEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.QboTransactionLineEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.QboVendorEntity
import java.time.Instant
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Saves a QuickBooks Online report export ([QboImportDraft]) into the vault's qbo_* tables, in one
 * transaction. Kept apart from bank transactions on purpose: QuickBooks pulls the same bank feed, so
 * Banking answers (spending, charges) never count these twice.
 *
 * The company is found by name (an export has no QuickBooks company ID; realm_id is
 * "file:<user>:<name>"). Accounts, vendors and customers are found by name and added when new; an
 * account a transaction named first gets its type when the Account List is imported. A transaction
 * already saved (same made-up ID) is not added again, so exports can repeat and overlap.
 */
@Singleton
class QboFileImporter @Inject constructor(
    private val db: AppDatabase,
) {
    data class Preview(
        val newTransactions: Int,
        val alreadyInVault: Int,
        val newAccounts: Int,
        val newVendors: Int,
        val newCustomers: Int,
        /** True when the vault already has this company. */
        val companyKnown: Boolean,
    )

    data class Result(
        val companyAdded: Boolean = false,
        val transactions: Int = 0,
        val alreadyInVault: Int = 0,
        val accountsAdded: Int = 0,
        val accountsUpdated: Int = 0,
        val vendorsAdded: Int = 0,
        val customersAdded: Int = 0,
    )

    /** The QuickBooks companies already in the user's vault, to offer on the review screen. */
    suspend fun companies(userId: Long): List<QboCompanyEntity> = db.financeDao().qboCompanies(userId)

    /** What saving [draft] under [companyName] would add. Saves nothing. */
    suspend fun preview(userId: Long, companyName: String, draft: QboImportDraft): Preview {
        val finance = db.financeDao()
        val company = finance.qboCompanyByRealm(realmId(userId, companyName))
        val accounts = company?.let { finance.qboAccounts(it.qbo_company_id) }.orEmpty().mapTo(HashSet()) { it.qbo_external_id }
        val vendors = company?.let { finance.qboVendors(it.qbo_company_id) }.orEmpty().mapTo(HashSet()) { it.qbo_external_id }
        val customers = company?.let { finance.qboCustomers(it.qbo_company_id) }.orEmpty().mapTo(HashSet()) { it.qbo_external_id }
        val known = company?.let { finance.qboTransactionIds(it.qbo_company_id) }.orEmpty().toHashSet()
        val (vendorNames, customerNames) = parties(draft)
        val newTxns = draft.transactions.count { it.externalId !in known }
        return Preview(
            newTransactions = newTxns,
            alreadyInVault = draft.transactions.size - newTxns,
            newAccounts = accountNames(draft).count { nameId(it) !in accounts },
            newVendors = vendorNames.keys.count { it !in vendors },
            newCustomers = customerNames.keys.count { it !in customers },
            companyKnown = company != null,
        )
    }

    suspend fun import(userId: Long, draft: QboImportDraft, companyName: String): Result = db.withTransaction {
        val finance = db.financeDao()
        val name = companyName.trim().ifEmpty { draft.companyName ?: "My company" }
        val realm = realmId(userId, name)
        var result = Result()
        val company = finance.qboCompanyByRealm(realm)
        val companyId = company?.qbo_company_id ?: run {
            result = result.copy(companyAdded = true)
            val orgId = db.coreDao().organizationId(name, OrganizationType.QBO_COMPANY)
            finance.insertQboCompany(
                QboCompanyEntity(user_id = userId, organization_id = orgId, realm_id = realm, company_name = name, connected_at = Instant.now().toString()),
            )
        }

        // Accounts: the list's own rows first (with types), then any a transaction names.
        val accounts = finance.qboAccounts(companyId).associateByTo(HashMap()) { it.qbo_external_id }
        val listed = draft.accounts.associateBy { nameId(it.name) }
        for (accountName in accountNames(draft)) {
            val id = nameId(accountName)
            val row = listed[id]
            val existing = accounts[id]
            if (existing == null) {
                val entity = QboAccountEntity(
                    qbo_company_id = companyId, qbo_external_id = id, account_name = accountName,
                    account_type = row?.type ?: UNKNOWN_TYPE, account_subtype = row?.detailType, active = row?.active ?: true,
                )
                accounts[id] = entity.copy(qbo_account_id = finance.insertQboAccount(entity))
                result = result.copy(accountsAdded = result.accountsAdded + 1)
            } else if (row?.type != null && (existing.account_type != row.type || existing.account_subtype != row.detailType)) {
                val updated = existing.copy(account_type = row.type, account_subtype = row.detailType ?: existing.account_subtype)
                finance.updateQboAccount(updated)
                accounts[id] = updated
                result = result.copy(accountsUpdated = result.accountsUpdated + 1)
            }
        }

        // Vendors and customers: the lists' rows, then the names transactions point at.
        val (vendorNames, customerNames) = parties(draft)
        val vendors = finance.qboVendors(companyId).associateByTo(HashMap()) { it.qbo_external_id }
        for ((id, p) in vendorNames) {
            val existing = vendors[id]
            if (existing == null) {
                val e = QboVendorEntity(qbo_company_id = companyId, qbo_external_id = id, display_name = p.name, email = p.email, phone = p.phone, active = p.active)
                vendors[id] = e.copy(qbo_vendor_id = finance.insertQboVendor(e))
                result = result.copy(vendorsAdded = result.vendorsAdded + 1)
            } else if ((p.email != null && existing.email == null) || (p.phone != null && existing.phone == null)) {
                finance.updateQboVendor(existing.copy(email = existing.email ?: p.email, phone = existing.phone ?: p.phone))
            }
        }
        val customers = finance.qboCustomers(companyId).associateByTo(HashMap()) { it.qbo_external_id }
        for ((id, p) in customerNames) {
            val existing = customers[id]
            if (existing == null) {
                val e = QboCustomerEntity(qbo_company_id = companyId, qbo_external_id = id, display_name = p.name, email = p.email, phone = p.phone, active = p.active)
                customers[id] = e.copy(qbo_customer_id = finance.insertQboCustomer(e))
                result = result.copy(customersAdded = result.customersAdded + 1)
            } else if ((p.email != null && existing.email == null) || (p.phone != null && existing.phone == null)) {
                finance.updateQboCustomer(existing.copy(email = existing.email ?: p.email, phone = existing.phone ?: p.phone))
            }
        }

        val known = finance.qboTransactionIds(companyId).toHashSet()
        for (t in draft.transactions) {
            if (t.externalId in known) { result = result.copy(alreadyInVault = result.alreadyInVault + 1); continue }
            val party = t.name?.let(::nameId)
            val txnId = finance.insertQboTransaction(
                QboTransactionEntity(
                    qbo_company_id = companyId, qbo_external_id = t.externalId, transaction_type = t.type,
                    transaction_date = t.date, total_amount = t.total,
                    qbo_vendor_id = if (t.partyKind == QboPartyKind.VENDOR) party?.let { vendors[it]?.qbo_vendor_id } else null,
                    qbo_customer_id = if (t.partyKind == QboPartyKind.CUSTOMER) party?.let { customers[it]?.qbo_customer_id } else null,
                ),
            )
            t.lines.forEachIndexed { i, line ->
                finance.insertQboLine(
                    QboTransactionLineEntity(
                        qbo_transaction_id = txnId,
                        qbo_account_id = line.account?.let { accounts[nameId(it)]?.qbo_account_id },
                        line_number = (i + 1).toLong(),
                        description = lineDescription(t, line),
                        amount = line.amount,
                    ),
                )
            }
            known += t.externalId
            result = result.copy(transactions = result.transactions + 1)
        }
        result
    }

    /** The vault has no column for QuickBooks' type word, number and name on a transaction: the first line's description keeps them. */
    private fun lineDescription(t: QboDraftTransaction, line: QboDraftLine): String =
        listOfNotNull(t.typeText, t.number?.let { "#$it" }, t.name, line.description ?: t.memo).joinToString(" · ")

    private fun accountNames(draft: QboImportDraft): List<String> =
        (draft.accounts.map { it.name } + draft.transactions.flatMap { t -> t.lines.mapNotNull { it.account } })
            .distinctBy { nameId(it) }

    /** Vendors and customers by id: the lists' rows, then names that transactions point at. */
    private fun parties(draft: QboImportDraft): Pair<Map<String, QboDraftParty>, Map<String, QboDraftParty>> {
        val vendors = LinkedHashMap<String, QboDraftParty>()
        val customers = LinkedHashMap<String, QboDraftParty>()
        draft.vendors.forEach { vendors.putIfAbsent(nameId(it.name), it) }
        draft.customers.forEach { customers.putIfAbsent(nameId(it.name), it) }
        for (t in draft.transactions) {
            val n = t.name ?: continue
            when (t.partyKind) {
                QboPartyKind.VENDOR -> vendors.putIfAbsent(nameId(n), QboDraftParty(n))
                QboPartyKind.CUSTOMER -> customers.putIfAbsent(nameId(n), QboDraftParty(n))
                null -> Unit
            }
        }
        return vendors to customers
    }

    companion object {
        const val UNKNOWN_TYPE = "Unknown"

        /** A name as a key: case and spacing don't matter. */
        fun nameId(name: String): String = "name:" + name.trim().lowercase(Locale.US).replace(Regex("\\s+"), " ")

        fun realmId(userId: Long, companyName: String): String = "file:$userId:" + nameId(companyName).removePrefix("name:")
    }
}
