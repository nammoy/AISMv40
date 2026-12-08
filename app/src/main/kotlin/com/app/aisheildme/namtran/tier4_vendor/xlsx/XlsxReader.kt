package com.app.aisheildme.namtran.tier4_vendor.xlsx

import com.app.aisheildme.namtran.tier4_vendor.ofx.BankFileException
import org.w3c.dom.Element
import org.xml.sax.InputSource
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.StringReader
import java.math.BigDecimal
import java.time.LocalDate
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Reads the first worksheet of an Excel (.xlsx) file into rows of text, the same shape a CSV gives,
 * so QuickBooks Online reports and banks' Excel downloads go through the same readers. On the phone,
 * no library: an .xlsx is a zip of XML parts (workbook, shared strings, styles, sheets).
 *
 * Numbers come out as plain decimals ("-100.5"), cells formatted as dates as "2026-01-15", text as
 * is. Formulas are read by their saved value. Refuses a DOCTYPE in any part (XXE) and caps the size
 * of what is unzipped, so a crafted file can't fill the phone's memory.
 */
class XlsxReader {

    fun rows(bytes: ByteArray, fileName: String = "the file"): List<List<String>> {
        val parts = unzip(bytes, fileName)
        val workbook = parts["xl/workbook.xml"]?.let { xml(it, fileName) }
            ?: throw BankFileException("\"$fileName\" isn't an Excel workbook (.xlsx).")
        val sheetPath = firstSheetPath(workbook, parts["xl/_rels/workbook.xml.rels"]?.let { xml(it, fileName) })
        val sheet = (parts[sheetPath] ?: parts.entries.firstOrNull { it.key.startsWith("xl/worksheets/sheet") }?.value)
            ?.let { xml(it, fileName) }
            ?: throw BankFileException("\"$fileName\" has no worksheet.")
        val strings = parts["xl/sharedStrings.xml"]?.let { sharedStrings(xml(it, fileName)) }.orEmpty()
        val dateStyles = parts["xl/styles.xml"]?.let { dateStyles(xml(it, fileName)) }.orEmpty()
        return cells(sheet, strings, dateStyles)
    }

    // ---- Zip ----

    private fun unzip(bytes: ByteArray, fileName: String): Map<String, String> = try {
        unzipParts(bytes, fileName)
    } catch (e: java.io.IOException) {
        throw BankFileException("\"$fileName\" couldn't be opened as an Excel file.")
    }

    private fun unzipParts(bytes: ByteArray, fileName: String): Map<String, String> {
        val out = HashMap<String, String>()
        var total = 0L
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            var entries = 0
            while (true) {
                val e = zip.nextEntry ?: break
                if (++entries > MAX_ENTRIES) throw BankFileException("\"$fileName\" has too many parts to be a report.")
                val name = e.name.removePrefix("/")
                if (e.isDirectory || !name.endsWith(".xml") && !name.endsWith(".rels")) continue
                val buf = ByteArrayOutputStream()
                val chunk = ByteArray(16 * 1024)
                while (true) {
                    val n = zip.read(chunk)
                    if (n < 0) break
                    total += n
                    if (total > MAX_UNZIPPED) throw BankFileException("\"$fileName\" is too large once opened. Export a shorter date range.")
                    buf.write(chunk, 0, n)
                }
                out[name] = buf.toString(Charsets.UTF_8.name())
            }
        }
        if (out.isEmpty()) throw BankFileException("\"$fileName\" couldn't be opened as an Excel file.")
        return out
    }

    private fun xml(text: String, fileName: String): Element {
        if (Regex("<!DOCTYPE", RegexOption.IGNORE_CASE).containsMatchIn(text.take(4_000))) {
            throw BankFileException("\"$fileName\" contains a DOCTYPE, which Excel files don't use. It wasn't opened.")
        }
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            isExpandEntityReferences = false
            runCatching { isXIncludeAware = false }
            runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
        }
        return try {
            factory.newDocumentBuilder().parse(InputSource(StringReader(text))).documentElement
        } catch (e: org.xml.sax.SAXException) {
            throw BankFileException("\"$fileName\" is a damaged Excel file.")
        }
    }

    private fun Element.children(local: String): List<Element> {
        val out = ArrayList<Element>()
        val nodes = childNodes
        for (i in 0 until nodes.length) {
            val n = nodes.item(i)
            if (n is Element && (n.localName ?: n.nodeName.substringAfter(':')) == local) out += n
        }
        return out
    }

    private fun Element.descendants(local: String): List<Element> {
        val list = getElementsByTagNameNS("*", local)
        return (0 until list.length).map { list.item(it) as Element }
    }

    // ---- Workbook parts ----

    private fun firstSheetPath(workbook: Element, rels: Element?): String {
        val first = workbook.descendants("sheet").firstOrNull() ?: return DEFAULT_SHEET
        val rid = first.getAttributeNS(REL_NS, "id").ifEmpty { first.getAttribute("r:id") }
        val target = rels?.descendants("Relationship")?.firstOrNull { it.getAttribute("Id") == rid }?.getAttribute("Target")
            ?: return DEFAULT_SHEET
        return if (target.startsWith("/")) target.removePrefix("/") else "xl/" + target.removePrefix("./")
    }

    /** Shared strings in order: an <si> holds one <t>, or several rich-text runs (<r><t>), joined. */
    private fun sharedStrings(root: Element): List<String> =
        root.children("si").map { si -> si.descendants("t").joinToString("") { it.textContent } }

    /** Indexes into cellXfs whose number format shows a date. */
    private fun dateStyles(root: Element): Set<Int> {
        val custom = root.descendants("numFmt").associate { it.getAttribute("numFmtId").toIntOrNull() to it.getAttribute("formatCode") }
        val xfs = root.descendants("cellXfs").firstOrNull()?.children("xf").orEmpty()
        return xfs.indices.filter { i ->
            val id = xfs[i].getAttribute("numFmtId").toIntOrNull() ?: return@filter false
            id in BUILT_IN_DATES || custom[id]?.let(::isDateFormat) == true
        }.toSet()
    }

    /** A custom format is a date when, outside quoted text and [colour] codes, it uses d, m or y. */
    private fun isDateFormat(code: String): Boolean {
        val bare = code.replace(Regex("\"[^\"]*\"|\\[[^]]*]|\\\\."), "").lowercase()
        return bare.any { it == 'd' || it == 'y' } || (bare.contains('m') && !bare.contains('h') && !bare.contains('s'))
    }

    private fun cells(sheet: Element, strings: List<String>, dateStyles: Set<Int>): List<List<String>> {
        val out = ArrayList<List<String>>()
        for (row in sheet.descendants("row")) {
            val values = sortedMapOf<Int, String>()
            var nextCol = 0
            for (c in row.children("c")) {
                val col = column(c.getAttribute("r")) ?: nextCol
                nextCol = col + 1
                if (col >= MAX_COLUMNS) continue
                val type = c.getAttribute("t")
                val raw = c.children("v").firstOrNull()?.textContent
                val text = when (type) {
                    "s" -> raw?.trim()?.toIntOrNull()?.let { strings.getOrNull(it) }
                    "inlineStr" -> c.descendants("t").joinToString("") { it.textContent }
                    "str", "e" -> raw
                    "b" -> if (raw == "1") "TRUE" else "FALSE"
                    else -> raw?.let { v ->
                        val style = c.getAttribute("s").toIntOrNull()
                        if (style != null && style in dateStyles) serialDate(v) ?: number(v) else number(v)
                    }
                }.orEmpty()
                values[col] = text
            }
            if (values.isEmpty() || values.values.all { it.isBlank() }) continue
            val width = values.lastKey() + 1
            out += (0 until width).map { values[it].orEmpty() }
            if (out.size > MAX_ROWS) throw BankFileException("This file is too large to be one report.")
        }
        return out
    }

    private fun column(ref: String): Int? {
        val letters = ref.takeWhile { it.isLetter() }.uppercase()
        if (letters.isEmpty()) return null
        return letters.fold(0) { acc, ch -> acc * 26 + (ch - 'A' + 1) } - 1
    }

    private fun number(v: String): String = runCatching { BigDecimal(v.trim()).stripTrailingZeros().toPlainString() }.getOrDefault(v)

    /** Excel day numbers count from 1899-12-30 (with its 1900 leap-year quirk built in). */
    private fun serialDate(v: String): String? {
        val days = v.trim().toDoubleOrNull() ?: return null
        if (days < 1 || days > 2_958_465) return null
        return LocalDate.of(1899, 12, 30).plusDays(days.toLong()).toString()
    }

    companion object {
        private const val REL_NS = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
        private const val DEFAULT_SHEET = "xl/worksheets/sheet1.xml"
        private const val MAX_ENTRIES = 2_000
        private const val MAX_UNZIPPED = 150L * 1024 * 1024
        private const val MAX_ROWS = 200_000
        private const val MAX_COLUMNS = 200
        private val BUILT_IN_DATES = (14..22).toSet() + (27..36) + (45..47) + (50..58)

        /** An .xlsx (any zip) starts with "PK". */
        fun isXlsx(bytes: ByteArray): Boolean = bytes.size >= 2 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte()
    }
}
