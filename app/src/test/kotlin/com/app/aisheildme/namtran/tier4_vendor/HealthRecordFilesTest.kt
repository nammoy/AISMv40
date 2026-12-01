package com.app.aisheildme.namtran.tier4_vendor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.time.ZoneId
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class HealthRecordFilesTest {

    private val files = HealthRecordFiles(ZoneId.of("America/New_York"))
    private val ccda = javaClass.getResource("/ccda/demo-health-summary.xml")!!.readBytes()
    private val fhir = javaClass.getResource("/fhir/demo-patient-bundle.json")!!.readBytes()

    private fun zip(vararg entries: Pair<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z -> entries.forEach { (name, bytes) -> z.putNextEntry(ZipEntry(name)); z.write(bytes); z.closeEntry() } }
        return out.toByteArray()
    }

    @Test fun xml_goes_to_the_ccda_reader_and_json_to_the_fhir_reader() {
        assertEquals("C-CDA", files.read(ccda).format)
        assertEquals("FHIR", files.read(fhir).format)
    }

    @Test fun a_portal_zip_is_opened_and_its_summary_read_ignoring_stylesheets_and_html() {
        val download = zip(
            "IHE_XDM/Jordan/DOC0001.XML" to ccda,
            "IHE_XDM/Jordan/CDA.xsl" to "<xsl:stylesheet/>".toByteArray(),
            "IHE_XDM/METADATA.XML" to "<SubmitObjectsRequest/>".toByteArray(),
            "INDEX.HTM" to "<html/>".toByteArray(),
            "__MACOSX/._DOC0001.XML" to ByteArray(10),
        )
        val draft = files.read(download, "summary.zip")
        assertEquals("Jordan Lee, born 1990-07-15", draft.patient)
        assertEquals(18, draft.itemKeys.size)
    }

    @Test fun several_summaries_in_one_zip_are_merged_without_duplicates() {
        val draft = files.read(zip("DOC0001.xml" to ccda, "DOC0002.xml" to ccda, "records.json" to fhir), "summary.zip")
        assertTrue(draft.format, draft.format.endsWith("(3 documents)"))
        // 18 C-CDA items (the second copy adds nothing) + 17 FHIR items.
        assertEquals(35, draft.itemKeys.size)
        assertEquals(draft.itemKeys.size, draft.itemKeys.toSet().size)
    }

    @Test fun a_zip_without_health_records_is_explained() {
        try {
            files.read(zip("photo.jpg" to ByteArray(100), "notes.xml" to "<notes/>".toByteArray()), "photos.zip")
            fail("Expected HealthFileException")
        } catch (e: HealthFileException) {
            assertTrue(e.message!!.contains("photos.zip"))
        }
    }

    @Test fun unreadable_text_is_explained() {
        try {
            files.read("hello".toByteArray(), "notes.txt")
            fail("Expected HealthFileException")
        } catch (e: HealthFileException) {
            assertTrue(e.message!!.isNotBlank())
        }
    }
}
