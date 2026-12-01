package com.app.aisheildme.namtran.tier4_vendor

import com.app.aisheildme.namtran.tier2_vault.healthimport.HealthImportDraft
import com.app.aisheildme.namtran.tier4_vendor.ccda.CcdaFileException
import com.app.aisheildme.namtran.tier4_vendor.ccda.CcdaFileReader
import com.app.aisheildme.namtran.tier4_vendor.fhir.FhirFileException
import com.app.aisheildme.namtran.tier4_vendor.fhir.FhirFileReader
import java.io.ByteArrayInputStream
import java.time.ZoneId
import java.util.zip.ZipInputStream

/** A file of health records that can't be imported; [message] says why in plain words. */
class HealthFileException(message: String) : Exception(message)

/**
 * Opens whatever health-record file the user picked and returns one draft to review:
 *  - FHIR JSON (.json, .ndjson) -> [FhirFileReader]
 *  - C-CDA XML (.xml) -> [CcdaFileReader]
 *  - a ZIP (as patient portals often give) -> every C-CDA or FHIR file inside, merged into one draft
 *    (MyChart downloads often hold one summary per visit; repeated entries are merged by their IDs).
 * Everything happens on the device. ZIPs are read with size limits so a crafted file can't fill memory.
 */
class HealthRecordFiles(private val zone: ZoneId = ZoneId.systemDefault()) {

    fun read(bytes: ByteArray, fileName: String = "the file"): HealthImportDraft {
        if (bytes.size >= 4 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte()) return readZip(bytes, fileName)
        return readText(bytes.toString(Charsets.UTF_8), fileName)
    }

    private fun readText(text: String, fileName: String): HealthImportDraft {
        val start = text.trimStart('﻿', ' ', '\n', '\r', '\t').take(1)
        return try {
            if (start == "<") CcdaFileReader(zone).read(text) else FhirFileReader(zone).read(text)
        } catch (e: CcdaFileException) {
            throw HealthFileException(e.message ?: "\"$fileName\" couldn't be read.")
        } catch (e: FhirFileException) {
            throw HealthFileException(e.message ?: "\"$fileName\" couldn't be read.")
        }
    }

    private fun readZip(bytes: ByteArray, fileName: String): HealthImportDraft {
        val drafts = mutableListOf<HealthImportDraft>()
        var total = 0L
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            var entries = 0
            while (true) {
                val entry = zip.nextEntry ?: break
                if (++entries > MAX_ENTRIES) throw HealthFileException("\"$fileName\" has too many files inside to be a health record download.")
                val name = entry.name.substringAfterLast('/')
                val wanted = !entry.isDirectory && !entry.name.contains("__MACOSX") && !name.startsWith(".") &&
                    (name.endsWith(".xml", true) || name.endsWith(".json", true) || name.endsWith(".ndjson", true))
                if (!wanted) continue
                val content = readLimited(zip, MAX_BYTES - total)
                total += content.size
                val text = content.toString(Charsets.UTF_8)
                // Skip XML that isn't a summary (stylesheets, manifests) and files that aren't health records.
                if (name.endsWith(".xml", true) && !text.contains("ClinicalDocument")) continue
                runCatching { readText(text, name) }.getOrNull()?.takeIf { !it.isEmpty }?.let(drafts::add)
            }
        }
        if (drafts.isEmpty()) {
            throw HealthFileException("No health summary (C-CDA .xml) or FHIR (.json) file was found inside \"$fileName\".")
        }
        return merge(drafts)
    }

    private fun readLimited(zip: ZipInputStream, budget: Long): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        while (true) {
            val n = zip.read(buffer)
            if (n < 0) break
            out.write(buffer, 0, n)
            if (out.size() > budget) throw HealthFileException("The files inside this ZIP are larger than ${MAX_BYTES / 1_000_000} MB in total.")
        }
        return out.toByteArray()
    }

    /** One draft from several: items with the same key (the same entry in several summaries) appear once. */
    private fun merge(drafts: List<HealthImportDraft>): HealthImportDraft {
        if (drafts.size == 1) return drafts.single()
        val skipped = sortedMapOf<String, Int>()
        drafts.forEach { d -> d.skipped.forEach { (k, v) -> skipped[k] = (skipped[k] ?: 0) + v } }
        return HealthImportDraft(
            patient = drafts.firstNotNullOfOrNull { it.patient },
            format = drafts.map { it.format }.distinct().joinToString(" + ") + " (${drafts.size} documents)",
            doctors = drafts.flatMap { it.doctors }.distinctBy { it.key }.sortedBy { it.lastName },
            appointments = drafts.flatMap { it.appointments }.distinctBy { it.key }.sortedBy { it.startUtc },
            medications = drafts.flatMap { it.medications }.distinctBy { it.key }.sortedBy { it.name.lowercase() },
            allergies = drafts.flatMap { it.allergies }.distinctBy { it.key }.sortedBy { it.allergen.lowercase() },
            conditions = drafts.flatMap { it.conditions }.distinctBy { it.key }.sortedBy { it.name.lowercase() },
            vitals = drafts.flatMap { it.vitals }.distinctBy { it.key }.sortedBy { it.measuredUtc },
            sources = drafts.fold(emptyMap()) { acc, d -> acc + d.sources },
            document = drafts.firstNotNullOfOrNull { it.document },
            skipped = skipped,
        )
    }

    companion object {
        const val MAX_BYTES = 25_000_000L
        private const val MAX_ENTRIES = 500
    }
}
