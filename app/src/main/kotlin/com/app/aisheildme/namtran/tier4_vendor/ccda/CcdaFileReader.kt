package com.app.aisheildme.namtran.tier4_vendor.ccda

import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.AllergySeverity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.ConditionStatus
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.MedicationStatus
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.ReservationStatus
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.VaultTime
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.VitalType
import com.app.aisheildme.namtran.tier2_vault.healthimport.HealthImportDraft
import com.app.aisheildme.namtran.tier2_vault.healthimport.ImportedAllergy
import com.app.aisheildme.namtran.tier2_vault.healthimport.ImportedAppointment
import com.app.aisheildme.namtran.tier2_vault.healthimport.ImportedCondition
import com.app.aisheildme.namtran.tier2_vault.healthimport.ImportedDoctor
import com.app.aisheildme.namtran.tier2_vault.healthimport.ImportedMedication
import com.app.aisheildme.namtran.tier2_vault.healthimport.ImportedVital
import com.app.aisheildme.namtran.tier2_vault.healthimport.SourceRecord
import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.InputSource
import java.io.StringReader
import java.io.StringWriter
import java.security.MessageDigest
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.transform.OutputKeys
import javax.xml.transform.TransformerFactory
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult

/** The file could not be read as a C-CDA document; [message] says why in plain words. */
class CcdaFileException(message: String) : Exception(message)

/**
 * Reads a C-CDA (HL7 CDA R2) health summary, the XML file many patient portals (MyChart and others)
 * give as "Download my health summary". Runs on the device only; DTDs and external entities are
 * refused, nothing in the file is fetched, and its text is treated as data only.
 *
 * Sections are found by their LOINC section code:
 *  - Allergies 48765-2, Medications 10160-0, Problems 11450-4, Encounters 46240-8,
 *    Vital signs 8716-3, Plan of treatment 18776-5 (future appointments)
 *  - the care team comes from the header (documentationOf/serviceEvent/performer)
 * Other sections are counted in [HealthImportDraft.skipped]. Entries marked negationInd="true"
 * ("no known allergies") are left out.
 */
class CcdaFileReader(private val zone: ZoneId = ZoneId.systemDefault()) {

    fun read(xml: String): HealthImportDraft {
        val doc = parse(xml)
        val root = doc.documentElement
        if (root?.localName != "ClinicalDocument") {
            throw CcdaFileException("This XML file isn't a health summary (C-CDA). Choose the summary file from your patient portal.")
        }
        return Converter(doc, xml).draft()
    }

    private fun parse(xml: String): Document {
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            isExpandEntityReferences = false
            runCatching { isXIncludeAware = false }
            // Refuse DTDs and external entities (XXE). Not every parser supports every feature.
            runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
        }
        if (Regex("<!DOCTYPE", RegexOption.IGNORE_CASE).containsMatchIn(xml.take(4_000))) {
            throw CcdaFileException("This XML file declares a DOCTYPE, which health summaries don't use. It wasn't opened.")
        }
        return try {
            factory.newDocumentBuilder().parse(InputSource(StringReader(xml)))
        } catch (e: Exception) {
            throw CcdaFileException("This file isn't valid XML. Choose the health summary (.xml) file from your patient portal.")
        }
    }

    private inner class Converter(private val doc: Document, private val originalXml: String) {

        /** Narrative text by ID, for <originalText><reference value="#id"/> lookups. */
        private val narrative: Map<String, String> = buildMap {
            all(doc.documentElement).forEach { el ->
                el.getAttribute("ID").takeIf { it.isNotBlank() }?.let { put(it, el.textContent.clean()) }
            }
        }

        private val sources = mutableMapOf<String, SourceRecord>()
        private val doctors = linkedMapOf<String, ImportedDoctor>()

        fun draft(): HealthImportDraft {
            val root = doc.documentElement
            careTeam(root)

            val appointments = mutableListOf<ImportedAppointment>()
            val medications = mutableListOf<ImportedMedication>()
            val allergies = mutableListOf<ImportedAllergy>()
            val conditions = mutableListOf<ImportedCondition>()
            val vitals = mutableListOf<ImportedVital>()
            val skipped = sortedMapOf<String, Int>()

            for (section in all(root).filter { it.localName == "section" && it.parentNode?.localName == "component" }) {
                val loinc = child(section, "code")?.getAttribute("code")
                val entries = children(section, "entry")
                when (loinc) {
                    "48765-2" -> entries.forEach { allergy(it)?.let(allergies::add) }
                    "10160-0" -> entries.forEach { medication(it)?.let(medications::add) }
                    "11450-4" -> entries.forEach { problem(it)?.let(conditions::add) }
                    "46240-8" -> entries.forEach { encounter(it, planned = false)?.let(appointments::add) }
                    "18776-5" -> entries.forEach { encounter(it, planned = true)?.let(appointments::add) }
                    "8716-3" -> entries.forEach { vitals += vitalSigns(it) }
                    else -> if (entries.isNotEmpty()) {
                        val name = child(section, "title")?.textContent?.clean()?.ifEmpty { null } ?: "Section $loinc"
                        skipped[name] = (skipped[name] ?: 0) + entries.size
                    }
                }
            }

            val docId = child(root, "id")?.let(::idOf) ?: sha(originalXml)
            return HealthImportDraft(
                patient = patient(root),
                format = "C-CDA",
                doctors = doctors.values.sortedBy { it.lastName },
                appointments = appointments.distinctBy { it.key }.sortedBy { it.startUtc },
                medications = medications.distinctBy { it.key }.sortedBy { it.name.lowercase() },
                allergies = allergies.distinctBy { it.key }.sortedBy { it.allergen.lowercase() },
                conditions = conditions.distinctBy { it.key }.sortedBy { it.name.lowercase() },
                vitals = vitals.distinctBy { it.key }.sortedWith(compareBy({ it.measuredUtc }, { it.label })),
                sources = sources,
                document = SourceRecord("ClinicalDocument", docId, originalXml, utc(child(root, "effectiveTime")?.getAttribute("value"))),
                skipped = skipped,
            )
        }

        // ---- Header ----

        private fun patient(root: Element): String? {
            val patient = path(root, "recordTarget", "patientRole", "patient") ?: return null
            val (given, family) = personName(child(patient, "name")) ?: return null
            val full = listOf(given, family).filter { it.isNotBlank() }.joinToString(" ")
            val born = date(child(patient, "birthTime")?.getAttribute("value"))
            return born?.let { "$full, born $it" } ?: full
        }

        private fun careTeam(root: Element) {
            val serviceEvents = children(root, "documentationOf").mapNotNull { child(it, "serviceEvent") }
            serviceEvents.flatMap { children(it, "performer") }.forEach { performer ->
                child(performer, "assignedEntity")?.let { doctorFrom(it, performer) }
            }
        }

        /** Adds (or finds) the doctor described by an assignedEntity and returns their key. */
        private fun doctorFrom(entity: Element, source: Element): String? {
            val (first, last) = personName(path(entity, "assignedPerson", "name")) ?: return null
            if (last.isBlank()) return null
            val npi = children(entity, "id").firstOrNull { it.getAttribute("root") == NPI_ROOT }?.getAttribute("extension")?.ifBlank { null }
            val key = "CDA/Practitioner/" + (npi ?: "${first.lowercase()}-${last.lowercase()}")
            if (key !in doctors) {
                val telecoms = children(entity, "telecom").map { it.getAttribute("value") }
                val specialty = (child(entity, "code") ?: child(source, "functionCode"))?.let(::conceptText)
                doctors[key] = ImportedDoctor(
                    key = key,
                    firstName = first,
                    lastName = last,
                    specialty = specialty,
                    phone = telecoms.firstOrNull { it.startsWith("tel:") }?.removePrefix("tel:")?.trim(),
                    email = telecoms.firstOrNull { it.startsWith("mailto:") }?.removePrefix("mailto:")?.trim(),
                    organization = path(entity, "representedOrganization", "name")?.textContent?.clean()?.ifEmpty { null },
                    npi = npi,
                )
                sources[key] = SourceRecord("CDA:Practitioner", npi ?: key, xmlOf(entity))
            }
            return key
        }

        // ---- Entries ----

        private fun allergy(entry: Element): ImportedAllergy? {
            val obs = all(entry).firstOrNull { it.localName == "observation" && it.hasTemplate(ALLERGY_OBSERVATION) }
                ?: all(entry).firstOrNull { it.localName == "observation" } ?: return null
            if (obs.getAttribute("negationInd") == "true") return null
            val allergen = path(obs, "participant", "participantRole", "playingEntity")?.let { pe ->
                child(pe, "code")?.let(::conceptText) ?: child(pe, "name")?.textContent?.clean()?.ifEmpty { null }
            } ?: child(obs, "value")?.let(::conceptText) ?: return null

            val related = children(obs, "entryRelationship").mapNotNull { child(it, "observation") }
            val reaction = related.firstOrNull { it.hasTemplate(REACTION_OBSERVATION) }?.let { child(it, "value")?.let(::conceptText) }
            val severityText = (related + related.flatMap { r -> children(r, "entryRelationship").mapNotNull { child(it, "observation") } })
                .firstOrNull { it.hasTemplate(SEVERITY_OBSERVATION) }?.let { child(it, "value")?.let(::conceptText) }
            val key = keyFor("Allergy", obs)
            return ImportedAllergy(
                key = key,
                allergen = allergen,
                reaction = reaction,
                severity = severityText?.lowercase()?.let {
                    when {
                        "severe" in it -> AllergySeverity.SEVERE
                        "moderate" in it -> AllergySeverity.MODERATE
                        "mild" in it -> AllergySeverity.MILD
                        else -> AllergySeverity.UNKNOWN
                    }
                },
                recordedDate = date(low(child(obs, "effectiveTime"))),
            )
        }

        private fun medication(entry: Element): ImportedMedication? {
            val sa = all(entry).firstOrNull { it.localName == "substanceAdministration" } ?: return null
            if (sa.getAttribute("negationInd") == "true") return null
            val material = path(sa, "consumable", "manufacturedProduct", "manufacturedMaterial") ?: return null
            val code = child(material, "code")
            val name = code?.let(::conceptText) ?: child(material, "name")?.textContent?.clean()?.ifEmpty { null } ?: return null

            val times = children(sa, "effectiveTime")
            val period = times.firstOrNull { it.xsiType() == "IVL_TS" || child(it, "low") != null }
            val frequency = times.firstOrNull { it.xsiType() == "PIVL_TS" }?.let(::frequencyOf)
                ?: child(sa, "text")?.let { textOf(it) }
            // A dose without a unit ("2" puffs, "1" tablet) only makes sense with the instructions, which say it.
            val dose = child(sa, "doseQuantity")?.let { q ->
                val value = q.getAttribute("value").ifBlank { null }
                val unit = q.getAttribute("unit").ifBlank { null }?.takeIf { it != "1" }
                if (value != null && unit != null) "$value $unit" else null
            }
            val end = date(high(period))
            val statusCode = child(sa, "statusCode")?.getAttribute("code")
            val prescriber = path(sa, "author", "assignedAuthor")?.let { doctorFrom(it, it) }
            return ImportedMedication(
                key = keyFor("Medication", sa),
                name = name,
                dose = dose,
                frequency = frequency,
                status = when {
                    statusCode == "active" && (end == null || !LocalDate.parse(end).isBefore(LocalDate.now(zone))) -> MedicationStatus.ACTIVE
                    statusCode == "active" -> MedicationStatus.COMPLETED
                    statusCode == "completed" -> MedicationStatus.COMPLETED
                    statusCode == "aborted" || statusCode == "cancelled" -> MedicationStatus.STOPPED
                    statusCode == "suspended" || statusCode == "held" -> MedicationStatus.PAUSED
                    else -> MedicationStatus.UNKNOWN
                },
                startDate = date(low(period)),
                endDate = end,
                prescriberKey = prescriber,
                drugCode = code?.getAttribute("code")?.ifBlank { null },
            )
        }

        private fun problem(entry: Element): ImportedCondition? {
            val act = all(entry).firstOrNull { it.localName == "act" }
            val obs = all(entry).firstOrNull { it.localName == "observation" && it.hasTemplate(PROBLEM_OBSERVATION) }
                ?: all(entry).firstOrNull { it.localName == "observation" } ?: return null
            if (obs.getAttribute("negationInd") == "true") return null
            val name = child(obs, "value")?.let(::conceptText) ?: return null
            val problemStatus = children(obs, "entryRelationship").mapNotNull { child(it, "observation") }
                .firstOrNull { it.hasTemplate(PROBLEM_STATUS) }?.let { child(it, "value")?.let(::conceptText) }?.lowercase()
            val concern = act?.let { child(it, "statusCode")?.getAttribute("code") }
            return ImportedCondition(
                key = keyFor("Problem", obs),
                name = name,
                onsetDate = date(low(child(obs, "effectiveTime"))),
                status = when {
                    problemStatus != null && ("resolved" in problemStatus || "inactive" in problemStatus) -> ConditionStatus.RESOLVED
                    problemStatus != null && "active" in problemStatus -> ConditionStatus.ACTIVE
                    concern == "completed" -> ConditionStatus.RESOLVED
                    concern == "active" || concern == "suspended" -> ConditionStatus.ACTIVE
                    high(child(obs, "effectiveTime")) != null -> ConditionStatus.RESOLVED
                    else -> ConditionStatus.ACTIVE
                },
            )
        }

        private fun encounter(entry: Element, planned: Boolean): ImportedAppointment? {
            val enc = all(entry).firstOrNull { it.localName == "encounter" } ?: return null
            val time = child(enc, "effectiveTime")
            val start = utc(time?.getAttribute("value")?.ifBlank { null } ?: low(time)) ?: return null
            val doctorKey = children(enc, "performer").firstNotNullOfOrNull { p -> child(p, "assignedEntity")?.let { doctorFrom(it, p) } }
            val place = children(enc, "participant").firstNotNullOfOrNull { p ->
                path(p, "participantRole", "playingEntity", "name")?.textContent?.clean()?.ifEmpty { null }
            }
            val indication = children(enc, "entryRelationship").mapNotNull { child(it, "observation") }
                .firstNotNullOfOrNull { child(it, "value")?.let(::conceptText) }
            val mood = enc.getAttribute("moodCode")
            return ImportedAppointment(
                key = keyFor(if (planned) "PlannedEncounter" else "Encounter", enc),
                startUtc = start,
                endUtc = utc(high(time)),
                status = when {
                    !planned -> ReservationStatus.COMPLETED
                    mood == "APT" -> ReservationStatus.BOOKED
                    else -> ReservationStatus.REQUESTED
                },
                doctorKey = doctorKey,
                organization = place ?: doctorKey?.let { doctors[it]?.organization },
                reason = indication ?: child(enc, "code")?.let(::conceptText) ?: child(enc, "text")?.let { textOf(it) },
            )
        }

        private fun vitalSigns(entry: Element): List<ImportedVital> {
            val organizer = all(entry).firstOrNull { it.localName == "organizer" } ?: return emptyList()
            val organizerTime = child(organizer, "effectiveTime")?.let { it.getAttribute("value").ifBlank { null } ?: low(it) }
            val readings = children(organizer, "component").mapNotNull { child(it, "observation") }.mapNotNull { obs ->
                val code = child(obs, "code")?.getAttribute("code") ?: return@mapNotNull null
                val value = child(obs, "value") ?: return@mapNotNull null
                val number = value.getAttribute("value").toDoubleOrNull() ?: return@mapNotNull null
                val time = child(obs, "effectiveTime")?.getAttribute("value")?.ifBlank { null } ?: organizerTime
                Reading(code, child(obs, "code")?.let(::conceptText) ?: code, number, value.getAttribute("unit").ifBlank { null }, utc(time), obs)
            }.filter { it.utc != null }

            val result = mutableListOf<ImportedVital>()
            // Blood pressure: systolic and diastolic taken together become one reading.
            val systolic = readings.filter { it.code == "8480-6" }
            systolic.forEach { sys ->
                val dia = readings.firstOrNull { it.code == "8462-4" && it.utc == sys.utc } ?: return@forEach
                val key = "CDA/Vital/bp/" + sha(child(sys.element, "id")?.let(::idOf) ?: xmlOf(sys.element))
                sources[key] = SourceRecord("CDA:VitalSign", key.substringAfterLast('/'), xmlOf(organizer))
                result += ImportedVital(key, sys.utc!!, VitalType.BLOOD_PRESSURE, valueText = "${sys.value.fmt()}/${dia.value.fmt()}", unit = sys.unit ?: "mm[Hg]", label = "Blood pressure")
            }
            readings.filter { it.code != "8480-6" && it.code != "8462-4" }.forEach { r ->
                val key = keyFor("Vital", r.element)
                result += ImportedVital(key, r.utc!!, VITAL_TYPES[r.code] ?: VitalType.OTHER, valueNumeric = r.value, unit = r.unit, label = r.label)
            }
            return result
        }

        private inner class Reading(val code: String, val label: String, val value: Double, val unit: String?, val utc: String?, val element: Element)

        // ---- Helpers ----

        /** The item key for an entry: its CDA id (root/extension), or a hash of its XML when it has none. */
        private fun keyFor(kind: String, el: Element): String {
            val id = child(el, "id")?.let(::idOf) ?: sha(xmlOf(el))
            val key = "CDA/$kind/$id"
            sources[key] = SourceRecord("CDA:$kind", id, xmlOf(el))
            return key
        }

        private fun idOf(id: Element): String? {
            if (id.getAttribute("nullFlavor").isNotBlank()) return null
            val root = id.getAttribute("root").ifBlank { return null }
            return id.getAttribute("extension").ifBlank { null }?.let { "$root/$it" } ?: root
        }

        /** A code's readable name: displayName, else originalText (inline or by reference), else a translation's. */
        private fun conceptText(code: Element): String? {
            code.getAttribute("displayName").ifBlank { null }?.let { return it.clean() }
            child(code, "originalText")?.let { textOf(it) }?.let { return it }
            return children(code, "translation").firstNotNullOfOrNull { it.getAttribute("displayName").ifBlank { null } }?.clean()
        }

        /** Text of a narrative-bearing element: its <reference value="#id"/> target, else its own text. */
        private fun textOf(el: Element): String? {
            child(el, "reference")?.getAttribute("value")?.removePrefix("#")?.let { narrative[it] }?.ifEmpty { null }?.let { return it }
            return el.textContent.clean().ifEmpty { null }
        }

        private fun frequencyOf(pivl: Element): String? {
            val period = child(pivl, "period") ?: return null
            val value = period.getAttribute("value").toDoubleOrNull() ?: return null
            val unit = period.getAttribute("unit")
            val hours = when (unit) { "h" -> value; "d" -> value * 24; "wk" -> value * 168; else -> return null }
            return when (hours) {
                24.0 -> "once daily"
                12.0 -> "twice daily"
                8.0 -> "three times daily"
                6.0 -> "four times daily"
                168.0 -> "once a week"
                else -> if (hours < 24) "every ${hours.fmt()} hours" else "every ${(hours / 24).fmt()} days"
            }
        }

        private fun personName(name: Element?): Pair<String, String>? {
            name ?: return null
            val given = children(name, "given").joinToString(" ") { it.textContent.clean() }.trim()
            val family = child(name, "family")?.textContent?.clean().orEmpty()
            if (given.isEmpty() && family.isEmpty()) {
                val text = name.textContent.clean().ifEmpty { return null }
                return text.substringBeforeLast(' ', "") to text.substringAfterLast(' ')
            }
            return given to family
        }

        private fun low(time: Element?): String? = time?.let { child(it, "low")?.getAttribute("value")?.ifBlank { null } }
        private fun high(time: Element?): String? = time?.let { child(it, "high")?.getAttribute("value")?.ifBlank { null } }

        private fun Element.hasTemplate(root: String) = children(this, "templateId").any { it.getAttribute("root") == root }
        private fun Element.xsiType() = getAttributeNS(XSI, "type").substringAfter(':')
    }

    // ---- Time ----

    /** An HL7 timestamp ("20261208093000-0500", "202612080930", "20261208") as a vault UTC timestamp. */
    private fun utc(ts: String?): String? {
        val t = ts?.trim()?.takeIf { it.length >= 8 } ?: return null
        val match = Regex("""^(\d{8})(\d{2})?(\d{2})?(\d{2})?(?:\.\d+)?([+-]\d{4})?$""").find(t) ?: return null
        val (d, hh, mm, ss, offset) = match.destructured
        val local = runCatching {
            LocalDateTime.of(LocalDate.parse(d, DateTimeFormatter.BASIC_ISO_DATE), java.time.LocalTime.of(hh.toIntOrNull() ?: 0, mm.toIntOrNull() ?: 0, ss.toIntOrNull() ?: 0))
        }.getOrNull() ?: return null
        val instant = if (offset.isNotEmpty()) {
            OffsetDateTime.of(local, ZoneOffset.of(offset.substring(0, 3) + ":" + offset.substring(3))).toInstant()
        } else {
            local.atZone(zone).toInstant()
        }
        return VaultTime.fromEpochMs(instant.toEpochMilli())
    }

    /** An HL7 timestamp as an ISO date ("yyyy-MM-dd"). */
    private fun date(ts: String?): String? =
        ts?.trim()?.take(8)?.let { runCatching { LocalDate.parse(it, DateTimeFormatter.BASIC_ISO_DATE).toString() }.getOrNull() }

    private companion object {
        const val XSI = "http://www.w3.org/2001/XMLSchema-instance"
        const val NPI_ROOT = "2.16.840.1.113883.4.6"
        const val ALLERGY_OBSERVATION = "2.16.840.1.113883.10.20.22.4.7"
        const val REACTION_OBSERVATION = "2.16.840.1.113883.10.20.22.4.9"
        const val SEVERITY_OBSERVATION = "2.16.840.1.113883.10.20.22.4.8"
        const val PROBLEM_OBSERVATION = "2.16.840.1.113883.10.20.22.4.4"
        const val PROBLEM_STATUS = "2.16.840.1.113883.10.20.22.4.6"

        /** LOINC vital sign codes. */
        val VITAL_TYPES = mapOf(
            "8867-4" to VitalType.HEART_RATE,
            "29463-7" to VitalType.WEIGHT,
            "3141-9" to VitalType.WEIGHT,
            "8302-2" to VitalType.HEIGHT,
            "8306-3" to VitalType.HEIGHT,
            "8310-5" to VitalType.TEMPERATURE,
            "59408-5" to VitalType.OXYGEN_SATURATION,
            "2708-6" to VitalType.OXYGEN_SATURATION,
            "2339-0" to VitalType.GLUCOSE,
            "2345-7" to VitalType.GLUCOSE,
        )
    }
}

// ---- DOM helpers ----

private fun children(el: Element, name: String): List<Element> {
    val out = mutableListOf<Element>()
    val nodes = el.childNodes
    for (i in 0 until nodes.length) {
        val n = nodes.item(i)
        if (n.nodeType == Node.ELEMENT_NODE && (n.localName ?: n.nodeName) == name) out += n as Element
    }
    return out
}

private fun child(el: Element, name: String): Element? = children(el, name).firstOrNull()

private fun path(el: Element, vararg names: String): Element? =
    names.fold(el as Element?) { acc, name -> acc?.let { child(it, name) } }

/** [el] and every element below it, in document order. */
private fun all(el: Element): Sequence<Element> = sequence {
    yield(el)
    val nodes = el.childNodes
    for (i in 0 until nodes.length) {
        val n = nodes.item(i)
        if (n.nodeType == Node.ELEMENT_NODE) yieldAll(all(n as Element))
    }
}

private fun xmlOf(el: Element): String = runCatching {
    val writer = StringWriter()
    TransformerFactory.newInstance().newTransformer().apply {
        setOutputProperty(OutputKeys.OMIT_XML_DECLARATION, "yes")
    }.transform(DOMSource(el), StreamResult(writer))
    writer.toString()
}.getOrDefault(el.textContent)

private fun sha(text: String): String =
    MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).take(12).joinToString("") { "%02x".format(it) }

private fun String.clean(): String = replace(Regex("\\s+"), " ").trim()

private fun Double.fmt(): String = if (this % 1.0 == 0.0) toLong().toString() else toString()
