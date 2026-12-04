package com.app.aisheildme.namtran.tier4_vendor.ofx

import com.app.aisheildme.namtran.tier2_vault.bankimport.BankImportDraft
import com.app.aisheildme.namtran.tier2_vault.bankimport.ImportedBankAccount
import com.app.aisheildme.namtran.tier2_vault.bankimport.ImportedBankTransaction
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankAccountType
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.BankTransactionType
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest

/** A bank file that can't be imported; [message] says why in plain words. */
class BankFileException(message: String) : Exception(message)

/**
 * Reads an OFX bank file, whatever the bank and whatever the name on its download page:
 * .ofx (Money / OFX), .qfx (Quicken, "Web Connect") and .qbo (QuickBooks) are all OFX.
 *
 * One tolerant parser covers both syntaxes: OFX 1.x is SGML, where a value's closing tag is usually
 * left out (`<TRNAMT>-5.00`), and OFX 2.x is XML. Read:
 *  - bank statements (STMTRS): checking, savings, money market, CD, line of credit;
 *  - credit card statements (CCSTMTRS);
 *  - investment statements (INVSTMTRS): the account, its cash transactions (INVBANKTRAN) and its
 *    value (cash plus the market value of holdings). Trades and holdings are counted in
 *    [BankImportDraft.skipped]; the vault has no tables for them yet.
 * Only the last 4 characters of an account number are kept. Everything happens on the device.
 */
class OfxFileReader {

    fun read(bytes: ByteArray, fileName: String = "the file"): BankImportDraft {
        val text = decode(bytes)
        val start = text.indexOf("<OFX", ignoreCase = true)
        if (start < 0) {
            throw BankFileException(
                "\"$fileName\" isn't an OFX bank file. On your bank's website, download account activity as " +
                    "Quicken (.qfx), Money / OFX (.ofx) or QuickBooks (.qbo).",
            )
        }
        val xml = text.substring(0, start).contains("<?xml", ignoreCase = true) ||
            text.substring(0, start).contains("<?OFX", ignoreCase = true)
        val root = OfxParser(text, start).parse()

        val skipped = sortedMapOf<String, Int>()
        val accounts = linkedMapOf<String, Builder>()
        fun builder(type: BankAccountType, number: String, currency: String?): Builder =
            accounts.getOrPut("$type|$number") { Builder(type, number) }.also { b -> currency?.let { b.currency = it } }

        root.descendants("STMTRS").forEach { st ->
            val from = st.child("BANKACCTFROM") ?: return@forEach
            val number = from.text("ACCTID") ?: return@forEach
            builder(bankType(from.text("ACCTTYPE")), number, st.text("CURDEF")).add(st, st.child("BANKTRANLIST"), st.child("LEDGERBAL"))
        }
        root.descendants("CCSTMTRS").forEach { st ->
            val number = st.child("CCACCTFROM")?.text("ACCTID") ?: return@forEach
            builder(BankAccountType.CREDIT_CARD, number, st.text("CURDEF")).add(st, st.child("BANKTRANLIST"), st.child("LEDGERBAL"))
        }
        root.descendants("INVSTMTRS").forEach { st ->
            val number = st.child("INVACCTFROM")?.text("ACCTID") ?: return@forEach
            val b = builder(BankAccountType.INVESTMENT, number, st.text("CURDEF"))
            val list = st.child("INVTRANLIST")
            b.period(list)
            list?.children?.forEach { t ->
                when (t.name) {
                    "INVBANKTRAN" -> t.child("STMTTRN")?.let(b::transaction)
                    "DTSTART", "DTEND" -> Unit
                    else -> skipped.merge("investment trades", 1, Int::plus)
                }
            }
            val positions = st.child("INVPOSLIST")?.children.orEmpty()
            if (positions.isNotEmpty()) skipped.merge("investment holdings", positions.size, Int::plus)
            val cash = st.child("INVBAL")?.text("AVAILCASH")?.let(::amount)
            val holdings = positions.mapNotNull { it.descendants("MKTVAL").firstOrNull()?.value?.let(::amount) }
            if (cash != null || holdings.isNotEmpty()) {
                b.balance = (cash ?: 0.0) + holdings.sum()
                b.balanceAsOf = date(st.text("DTASOF")) ?: b.endDate
            }
        }

        val draft = BankImportDraft(
            institution = institution(root, fileName),
            format = if (xml) "OFX 2.x (XML)" else "OFX 1.x (SGML)",
            accounts = accounts.values.mapIndexed { i, b -> b.build("a$i") },
            skipped = skipped,
        )
        if (draft.isEmpty) {
            val status = root.descendants("STATUS").firstOrNull()
            val problem = status?.text("MESSAGE") ?: status?.text("CODE")?.takeIf { it != "0" }?.let { "error code $it" }
            throw BankFileException(
                "No bank, credit card or investment account was found in \"$fileName\"." +
                    (problem?.let { " The file says: $it." } ?: ""),
            )
        }
        return draft
    }

    private inner class Builder(val type: BankAccountType, val number: String) {
        var currency = "USD"
        val transactions = linkedMapOf<String, ImportedBankTransaction>()
        var balance: Double? = null
        var balanceAsOf: String? = null
        var startDate: String? = null
        var endDate: String? = null
        private val madeIds = mutableMapOf<String, Int>()

        fun add(statement: OfxNode, list: OfxNode?, ledger: OfxNode?) {
            period(list)
            list?.all("STMTTRN")?.forEach(::transaction)
            ledger?.text("BALAMT")?.let(::amount)?.let { bal ->
                val asOf = date(ledger.text("DTASOF")) ?: endDate
                // Several statements for one account: the newest balance wins.
                if (balanceAsOf == null || (asOf != null && asOf >= balanceAsOf!!)) {
                    balance = bal
                    balanceAsOf = asOf
                }
            }
            statement.text("CURDEF")?.let { currency = it }
        }

        fun period(list: OfxNode?) {
            date(list?.text("DTSTART"))?.let { s -> if (startDate == null || s < startDate!!) startDate = s }
            date(list?.text("DTEND"))?.let { e -> if (endDate == null || e > endDate!!) endDate = e }
        }

        fun transaction(t: OfxNode) {
            val amount = t.text("TRNAMT")?.let(::amount) ?: return
            val date = date(t.text("DTPOSTED")) ?: date(t.text("DTUSER")) ?: return
            val name = (t.text("NAME") ?: t.child("PAYEE")?.text("NAME"))?.let(::clean)
            val memo = t.text("MEMO")?.let(::clean)?.takeIf { it.isNotEmpty() && !it.equals(name, ignoreCase = true) }
            val trnType = t.text("TRNTYPE")?.uppercase()
            val description = listOfNotNull(name, memo).joinToString(" · ").ifEmpty { trnType?.lowercase() ?: "Transaction" }
            val id = t.text("FITID")?.takeIf { it.isNotBlank() } ?: run {
                // No bank ID: one made from the contents, numbered so two identical charges on one day both stay.
                val base = "gen:" + sha("$date|$amount|$name|$memo|${t.text("CHECKNUM")}")
                val n = madeIds.merge(base, 1, Int::plus)!!
                if (n == 1) base else "$base#$n"
            }
            transactions[id] = ImportedBankTransaction(
                externalId = id, date = date, type = transactionType(trnType, description, amount),
                description = description, amount = amount, merchant = name,
            )
        }

        fun build(key: String) = ImportedBankAccount(
            key = key, type = type, last4 = number.filter { it.isLetterOrDigit() }.takeLast(4).ifEmpty { "????" },
            currency = currency, transactions = transactions.values.sortedWith(compareByDescending<ImportedBankTransaction> { it.date }),
            balance = balance, balanceAsOf = balanceAsOf, startDate = startDate, endDate = endDate,
        )
    }

    // ---- Field rules ----

    private fun bankType(acctType: String?): BankAccountType = when (acctType?.uppercase()) {
        "CHECKING" -> BankAccountType.CHECKING
        "SAVINGS", "MONEYMRKT", "CD" -> BankAccountType.SAVINGS
        "CREDITLINE" -> BankAccountType.LOAN
        else -> BankAccountType.OTHER
    }

    /**
     * OFX's TRNTYPE mapped onto the vault's types. Banks often send a card payment or a transfer
     * between one's own accounts as a plain DEBIT/CREDIT, so the description decides those: they
     * are not spending, and the Banking agent leaves them out of spending answers.
     */
    private fun transactionType(trnType: String?, description: String, amount: Double): BankTransactionType {
        val d = description.lowercase()
        if (TRANSFER_WORDS.any { it in d }) return BankTransactionType.TRANSFER
        if (CARD_PAYMENT_WORDS.any { it in d }) return BankTransactionType.PAYMENT
        return when (trnType) {
            "INT", "DIV" -> BankTransactionType.INTEREST
            "FEE", "SRVCHG" -> BankTransactionType.FEE
            "XFER" -> BankTransactionType.TRANSFER
            "PAYMENT" -> if (amount > 0) BankTransactionType.PAYMENT else BankTransactionType.DEBIT
            "CREDIT", "DEP", "DIRECTDEP" -> BankTransactionType.CREDIT
            "DEBIT", "POS", "ATM", "CHECK", "CASH", "DIRECTDEBIT", "REPEATPMT" -> BankTransactionType.DEBIT
            else -> if (amount < 0) BankTransactionType.DEBIT else BankTransactionType.CREDIT
        }
    }

    /** "20261130120000.000[-5:EST]" or "20261130" -> "2026-11-30"; the date as the bank wrote it. */
    private fun date(value: String?): String? {
        val digits = value?.trim()?.takeWhile { it.isDigit() } ?: return null
        if (digits.length < 8) return null
        val (y, m, d) = Triple(digits.substring(0, 4), digits.substring(4, 6), digits.substring(6, 8))
        if (m.toInt() !in 1..12 || d.toInt() !in 1..31) return null
        return "$y-$m-$d"
    }

    /** "-1,234.56", "+15.49", "15,49" (a few banks use a decimal comma). */
    private fun amount(value: String): Double? {
        var v = value.trim().replace(" ", "").removePrefix("+")
        if (v.contains(',') && !v.contains('.')) v = v.replace(',', '.') else v = v.replace(",", "")
        return v.toDoubleOrNull()
    }

    private fun clean(s: String) = s.replace(Regex("\\s+"), " ").trim()

    /** The bank's name: the file's FI/ORG when it reads like a name, else the start of the file name ("Chase1234_Activity.QFX"). */
    private fun institution(root: OfxNode, fileName: String): String? {
        val org = root.descendants("FI").firstOrNull()?.text("ORG")?.let(::clean)
        if (org != null && org.count { it.isLetter() } >= 3) return org
        val fromFile = fileName.substringAfterLast('/').takeWhile { it.isLetter() }
        return fromFile.takeIf { it.length >= 3 && it.lowercase() !in GENERIC_FILE_WORDS }?.replaceFirstChar { it.uppercase() }
    }

    private fun decode(bytes: ByteArray): String {
        val strict = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
        val text = try {
            strict.decode(ByteBuffer.wrap(bytes)).toString()
        } catch (e: CharacterCodingException) {
            String(bytes, Charset.forName("windows-1252")) // OFX 1.x files usually say CHARSET:1252
        }
        return text.removePrefix("﻿")
    }

    private fun sha(s: String): String =
        MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).take(12).joinToString("") { "%02x".format(it) }

    private companion object {
        val TRANSFER_WORDS = listOf("transfer to", "transfer from", "online transfer", "xfer to", "xfer from")
        val CARD_PAYMENT_WORDS = listOf(
            "payment to chase card", "credit card payment", "card payment", "crcardpmt", "epayment",
            "payment thank you", "payment - thank you", "payment, thank you", "payment received",
        )
        val GENERIC_FILE_WORDS = setOf("export", "download", "activity", "statement", "transactions", "account", "ofx", "qfx", "qbo")
    }
}

/** One OFX element: a value (`<TRNAMT>-5.00`) or a group of elements (`<STMTTRN>…</STMTTRN>`). */
internal class OfxNode(val name: String, var value: String? = null) {
    val children = mutableListOf<OfxNode>()
    fun child(name: String): OfxNode? = children.firstOrNull { it.name == name }
    fun all(name: String): List<OfxNode> = children.filter { it.name == name }
    fun text(name: String): String? = child(name)?.value?.takeIf { it.isNotEmpty() }
    fun descendants(name: String): Sequence<OfxNode> = sequence {
        for (c in children) {
            if (c.name == name) yield(c)
            yieldAll(c.descendants(name))
        }
    }
}

/**
 * Builds the element tree from SGML or XML OFX. A tag followed by text is a value; its closing tag
 * may be there (XML) or not (SGML). A tag followed by another tag opens a group, closed by its end
 * tag; an end tag with no open group of that name is ignored, so slightly broken files still read.
 */
internal class OfxParser(private val text: String, private val from: Int) {

    fun parse(): OfxNode {
        val root = OfxNode("#root")
        val stack = ArrayDeque<OfxNode>().apply { addLast(root) }
        var lastValue: OfxNode? = null
        var i = from
        var elements = 0
        while (i < text.length) {
            val lt = text.indexOf('<', i)
            if (lt < 0) break
            when {
                text.startsWith("<!--", lt) -> { i = end(text.indexOf("-->", lt), 3); continue }
                text.startsWith("<?", lt) || text.startsWith("<!", lt) -> { i = end(text.indexOf('>', lt), 1); continue }
            }
            val gt = text.indexOf('>', lt)
            if (gt < 0) break
            val tag = text.substring(lt + 1, gt).trim()
            i = gt + 1
            if (tag.isEmpty()) continue
            if (++elements > MAX_ELEMENTS) throw BankFileException("This file is too large to be one bank download.")

            if (tag.startsWith("/")) {
                val name = tag.substring(1).trim().uppercase()
                if (lastValue?.name == name) { lastValue = null; continue } // XML close of a value
                lastValue = null
                if (stack.drop(1).any { it.name == name }) {
                    while (stack.size > 1) if (stack.removeLast().name == name) break
                }
                continue
            }
            val selfClosing = tag.endsWith("/")
            val name = tag.removeSuffix("/").trim().substringBefore(' ').uppercase()
            val node = OfxNode(name)
            stack.last().children += node
            if (selfClosing) { lastValue = null; continue }

            val next = text.indexOf('<', i).let { if (it < 0) text.length else it }
            val raw = text.substring(i, next)
            if (raw.isNotBlank()) {
                node.value = unescape(raw.trim())
                lastValue = node
                i = next
            } else {
                lastValue = null
                stack.addLast(node)
            }
        }
        return root
    }

    private fun end(index: Int, length: Int) = if (index < 0) text.length else index + length

    private fun unescape(s: String): String = if ('&' !in s) s else s
        .replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'")
        .replace("&nbsp;", " ").replace("&amp;", "&")

    private companion object {
        const val MAX_ELEMENTS = 2_000_000
    }
}
