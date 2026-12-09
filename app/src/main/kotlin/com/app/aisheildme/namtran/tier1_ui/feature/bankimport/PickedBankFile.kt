package com.app.aisheildme.namtran.tier1_ui.feature.bankimport

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.app.aisheildme.namtran.tier4_vendor.csv.CsvBankFileReader
import com.app.aisheildme.namtran.tier4_vendor.csv.CsvLayoutStore
import com.app.aisheildme.namtran.tier4_vendor.ofx.BankFileException
import com.app.aisheildme.namtran.tier4_vendor.ofx.OfxFileReader
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/** A bank file the user picked, read on the phone: its name and bytes. */
internal fun readPickedFile(context: Context, uri: Uri): Pair<String, ByteArray> {
    var name = "the file"
    var size = -1L
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
        if (c.moveToFirst()) {
            c.getString(0)?.let { name = it }
            if (!c.isNull(1)) size = c.getLong(1)
        }
    }
    if (size > MAX_FILE_BYTES) throw BankFileException("\"$name\" is larger than ${MAX_FILE_BYTES / 1_000_000} MB. Download a shorter date range from your bank.")
    val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
        ?: throw BankFileException("\"$name\" couldn't be opened.")
    if (bytes.size > MAX_FILE_BYTES) throw BankFileException("\"$name\" is larger than ${MAX_FILE_BYTES / 1_000_000} MB.")
    return name to bytes
}

/** An OFX file (.ofx, .qfx, .qbo) has an <OFX> element near the top, after its headers. */
internal fun isOfx(bytes: ByteArray): Boolean =
    String(bytes, 0, minOf(bytes.size, 4096), Charsets.ISO_8859_1).contains("<OFX", ignoreCase = true)

/** A PDF is not a bank file; a credit report PDF goes to Banking > Credit reports. */
internal fun refusePdf(name: String, bytes: ByteArray) {
    if (String(bytes, 0, minOf(bytes.size, 1024), Charsets.ISO_8859_1).contains("%PDF-")) {
        throw BankFileException(
            "\"$name\" is a PDF, not a bank file. A credit report goes in Banking > Credit reports. " +
                "For transactions, download CSV, QFX or OFX from your bank's website.",
        )
    }
}

internal const val MAX_FILE_BYTES = 25_000_000L

/**
 * The transaction IDs a bank file gives when imported, worked out the same way the import does, so
 * an import can be undone by picking the same file again: an OFX file's own IDs (for the account
 * with [maskedNumber], or its only account), or for a CSV the IDs made from each row's contents with
 * the layout confirmed for that header when it was imported. Reads only; nothing leaves the phone.
 */
@Singleton
class BankFileIds @Inject constructor(
    @ApplicationContext private val context: Context,
    private val layouts: CsvLayoutStore,
) {
    suspend fun read(uri: Uri, maskedNumber: String): Pair<String, List<String>> {
        val (name, bytes) = readPickedFile(context, uri)
        return name to idsIn(name, bytes, maskedNumber)
    }

    suspend fun idsIn(name: String, bytes: ByteArray, maskedNumber: String): List<String> {
        refusePdf(name, bytes)
        if (isOfx(bytes)) {
            val draft = OfxFileReader().read(bytes, name)
            val account = draft.accounts.firstOrNull { it.maskedNumber == maskedNumber } ?: draft.accounts.singleOrNull()
                ?: throw BankFileException("\"$name\" has several accounts and none is ${maskedNumber}.")
            return account.transactions.map { it.externalId }
        }
        val reader = CsvBankFileReader()
        val file = reader.open(reader.rows(bytes, name), name, requireGuess = false)
        val layout = layouts.find(file.signature)?.takeIf { it.fits(file.columnCount) } ?: file.guessOrNull
            ?: throw BankFileException("This phone doesn't know the columns of \"$name\", so it can't tell which transactions came from it.")
        return file.read(layout).transactions.map { it.externalId }
    }
}
