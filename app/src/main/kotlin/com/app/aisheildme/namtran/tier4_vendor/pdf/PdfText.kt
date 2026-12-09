package com.app.aisheildme.namtran.tier4_vendor.pdf

import android.content.Context
import com.app.aisheildme.namtran.tier4_vendor.creditreport.CreditReportException
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.text.PDFTextStripper

/** The text of a PDF, read on the phone (PdfBox-Android); lines in reading order. */
object PdfText {

    const val MAX_PAGES = 200

    fun extract(context: Context, bytes: ByteArray): String {
        if (!PDFBoxResourceLoader.isReady()) PDFBoxResourceLoader.init(context.applicationContext)
        val doc = try {
            PDDocument.load(bytes)
        } catch (e: InvalidPasswordException) {
            throw CreditReportException("The PDF is password-protected. Save it again without a password and try once more.")
        } catch (e: Exception) {
            throw CreditReportException("The file couldn't be opened as a PDF.")
        }
        return doc.use {
            if (it.numberOfPages > MAX_PAGES) throw CreditReportException("The PDF has ${it.numberOfPages} pages; a credit report has fewer than $MAX_PAGES.")
            PDFTextStripper().apply { sortByPosition = true }.getText(it)
        }
    }
}
