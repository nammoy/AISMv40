package com.app.aisheildme.namtran.tier4_vendor.fhir

import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.AllergySeverity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.ConditionStatus
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.MedicationStatus
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.ReservationStatus
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.VaultTime
import com.app.aisheildme.namtran.tier2_vault.healthimport.HealthImportDraft
import com.app.aisheildme.namtran.tier2_vault.healthimport.ImportedAllergy
import com.app.aisheildme.namtran.tier2_vault.healthimport.ImportedAppointment
import com.app.aisheildme.namtran.tier2_vault.healthimport.ImportedCondition
import com.app.aisheildme.namtran.tier2_vault.healthimport.ImportedDoctor
import com.app.aisheildme.namtran.tier2_vault.healthimport.ImportedMedication
import com.app.aisheildme.namtran.tier2_vault.healthimport.SourceRecord
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId

/** The file could not be read as FHIR; [message] says why in plain words. */
class FhirFileException(message: String) : Exception(message)

/**
 * Reads health records exported as FHIR R4 JSON (what patient portals and Apple Health export):
 * a Bundle, a single resource, a JSON array of resources, or NDJSON (one resource per line).
 *
 * Runs entirely on the device and never follows links in the file. The file's text is treated as
 * data only. Only the fields listed below are read; anything else is ignored.
 *
 * Imported: Practitioner (+ PractitionerRole for specialty and clinic), Organization (names only),
 * Appointment, Encounter (past visits), MedicationRequest, MedicationStatement, AllergyIntolerance,
 * Condition. Patient is read only to show whose records these are. Everything else is counted in
 * [HealthImportDraft.skipped].
 */
class FhirFileReader(private val zone: ZoneId = ZoneId.systemDefault()) {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun read(text: String): HealthImportDraft {
        val resources = resourcesIn(text)
        if (resources.isEmpty()) throw FhirFileException("This file has no health records in a format this app can read (FHIR JSON).")
        return Converter(resources).draft()
    }

    /** All resources in the file, each with the reference it can be found by ("Type/id" and/or a Bundle fullUrl). */
    private fun resourcesIn(text: String): List<Pair<JsonObject, String?>> {
        val trimmed = text.trimStart('﻿', ' ', '\n', '\r', '\t')
        val single = runCatching { json.parseToJsonElement(trimmed) }.getOrNull()
        val elements: List<Pair<JsonElement, String?>> = when {
            single is JsonObject && single.str("resourceType") == "Bundle" ->
                (single["entry"] as? JsonArray).orEmpty().mapNotNull { e ->
                    val entry = e as? JsonObject ?: return@mapNotNull null
                    (entry["resource"] ?: return@mapNotNull null) to entry.str("fullUrl")
                }
            single is JsonObject -> listOf(single to null)
            single is JsonArray -> single.map { it to null }
            else -> trimmed.lineSequence().filter { it.isNotBlank() }.mapNotNull { line ->
                runCatching { json.parseToJsonElement(line) }.getOrNull()?.let { it to null }
            }.toList().ifEmpty {
                throw FhirFileException("This file isn't valid JSON. Choose the FHIR (.json) file you downloaded from your patient portal.")
            }
        }
        return elements.mapNotNull { (element, fullUrl) ->
            (element as? JsonObject)?.takeIf { it.str("resourceType") != null }?.let { it to fullUrl }
        }
    }

    private inner class Converter(private val resources: List<Pair<JsonObject, String?>>) {

        /** Reference text -> item key, for "Practitioner/1", "urn:uuid:..." and full URLs. */
        private val keyByRef = mutableMapOf<String, String>()
        private val byKey = mutableMapOf<String, JsonObject>()
        private val keyByResource = java.util.IdentityHashMap<JsonObject, String>()

        init {
            resources.forEachIndexed { index, (r, fullUrl) ->
                val type = r.str("resourceType")!!
                var key = "$type/${r.str("id") ?: "#$index"}"
                if (key in byKey) key = "$key#$index" // the same id twice in one file: keep both
                byKey[key] = r
                keyByResource[r] = key
                keyByRef.putIfAbsent(key, key)
                fullUrl?.let { keyByRef[it] = key }
            }
        }

        /** The item key a Reference points at: exact match, else its last "Type/id" part (absolute URLs). */
        private fun resolve(reference: JsonElement?): String? {
            val ref = (reference as? JsonObject)?.str("reference") ?: return null
            return keyByRef[ref] ?: keyByRef[ref.trimEnd('/').split('/').takeLast(2).joinToString("/")]
        }

        private fun keyOf(r: JsonObject): String = keyByResource.getValue(r)

        fun draft(): HealthImportDraft {
            val sources = mutableMapOf<String, SourceRecord>()
            fun keep(r: JsonObject): String {
                val key = keyOf(r)
                sources[key] = SourceRecord(r.str("resourceType")!!, r.str("id"), r.toString(), (r["meta"] as? JsonObject)?.str("lastUpdated"))
                return key
            }
            val skipped = mutableMapOf<String, Int>()
            var patient: String? = null

            val roles = resources.map { it.first }.filter { it.str("resourceType") == "PractitionerRole" }
            val doctors = mutableListOf<ImportedDoctor>()
            val appointments = mutableListOf<ImportedAppointment>()
            val medications = mutableListOf<ImportedMedication>()
            val allergies = mutableListOf<ImportedAllergy>()
            val conditions = mutableListOf<ImportedCondition>()

            for ((r, _) in resources) {
                if (r.str("status") == "entered-in-error") continue
                when (val type = r.str("resourceType")) {
                    "Patient" -> patient = patient ?: describePatient(r)
                    "Practitioner" -> practitioner(r, roles)?.let { doctors += it.copy(key = keep(r)) }
                    "Appointment" -> appointment(r)?.let { appointments += it.copy(key = keep(r)) }
                    "Encounter" -> encounter(r)?.let { appointments += it.copy(key = keep(r)) }
                    "MedicationRequest", "MedicationStatement" -> medication(r)?.let { medications += it.copy(key = keep(r)) }
                    "AllergyIntolerance" -> allergy(r)?.let { allergies += it.copy(key = keep(r)) }
                    "Condition" -> condition(r)?.let { conditions += it.copy(key = keep(r)) }
                    "Organization", "PractitionerRole", "Medication", "Location", "Bundle" -> Unit // used via references
                    else -> skipped[type!!] = (skipped[type] ?: 0) + 1
                }
            }
            return HealthImportDraft(
                patient = patient,
                format = "FHIR",
                doctors = doctors.sortedBy { it.lastName },
                appointments = appointments.sortedBy { it.startUtc },
                medications = medications.sortedBy { it.name.lowercase() },
                allergies = allergies.sortedBy { it.allergen.lowercase() },
                conditions = conditions.sortedBy { it.name.lowercase() },
                sources = sources,
                skipped = skipped.toSortedMap(),
            )
        }

        // ---- Resource readers ----

        private fun describePatient(r: JsonObject): String? {
            val name = humanName(r) ?: return null
            val full = listOf(name.first, name.second).filter { it.isNotBlank() }.joinToString(" ")
            return r.str("birthDate")?.let { "$full, born $it" } ?: full
        }

        private fun practitioner(r: JsonObject, roles: List<JsonObject>): ImportedDoctor? {
            val (first, last) = humanName(r) ?: return null
            if (last.isBlank()) return null
            val key = keyOf(r)
            val role = roles.firstOrNull { resolve(it["practitioner"]) == key }
            val telecom = (r["telecom"] as? JsonArray).orEmpty() + (role?.get("telecom") as? JsonArray).orEmpty()
            return ImportedDoctor(
                key = key,
                firstName = first,
                lastName = last,
                specialty = role?.let { concept((it["specialty"] as? JsonArray)?.firstOrNull()) ?: concept((it["code"] as? JsonArray)?.firstOrNull()) }
                    ?: concept(((r["qualification"] as? JsonArray)?.firstOrNull() as? JsonObject)?.get("code")),
                phone = telecomValue(telecom, "phone"),
                email = telecomValue(telecom, "email"),
                organization = role?.let { organizationName(it["organization"]) },
                npi = (r["identifier"] as? JsonArray)?.mapNotNull { it as? JsonObject }
                    ?.firstOrNull { it.str("system")?.contains("us-npi") == true }?.str("value"),
            )
        }

        private fun appointment(r: JsonObject): ImportedAppointment? {
            val start = utc(r.str("start")) ?: return null
            val participants = (r["participant"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.get("actor") }
            return ImportedAppointment(
                key = keyOf(r),
                startUtc = start,
                endUtc = utc(r.str("end")),
                status = when (r.str("status")) {
                    "booked" -> ReservationStatus.BOOKED
                    "arrived", "checked-in" -> ReservationStatus.CHECKED_IN
                    "fulfilled" -> ReservationStatus.COMPLETED
                    "cancelled" -> ReservationStatus.CANCELLED
                    "noshow" -> ReservationStatus.NO_SHOW
                    else -> ReservationStatus.REQUESTED
                },
                doctorKey = participants.mapNotNull { resolve(it) }.firstOrNull { it.startsWith("Practitioner/") },
                organization = participants.firstNotNullOfOrNull { ref -> resolve(ref)?.takeIf { it.startsWith("Organization/") }?.let { organizationName(ref) } },
                reason = r.str("description") ?: firstConcept(r["reasonCode"]) ?: firstConcept(r["serviceType"]) ?: concept(r["appointmentType"]),
            )
        }

        private fun encounter(r: JsonObject): ImportedAppointment? {
            val period = r["period"] as? JsonObject
            val start = utc(period?.str("start")) ?: return null
            val participants = (r["participant"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.get("individual") }
            return ImportedAppointment(
                key = keyOf(r),
                startUtc = start,
                endUtc = utc(period?.str("end")),
                status = when (r.str("status")) {
                    "planned" -> ReservationStatus.BOOKED
                    "arrived", "triaged", "in-progress" -> ReservationStatus.CHECKED_IN
                    "cancelled" -> ReservationStatus.CANCELLED
                    else -> ReservationStatus.COMPLETED
                },
                doctorKey = participants.mapNotNull { resolve(it) }.firstOrNull { it.startsWith("Practitioner/") },
                organization = organizationName(r["serviceProvider"]),
                reason = firstConcept(r["reasonCode"]) ?: firstConcept(r["type"]),
            )
        }

        private fun medication(r: JsonObject): ImportedMedication? {
            val name = concept(r["medicationCodeableConcept"])
                ?: resolve(r["medicationReference"])?.let { byKey[it] }?.let { concept(it["code"]) }
                ?: ((r["medicationReference"] as? JsonObject)?.str("display"))
                ?: return null
            val dosage = ((r["dosageInstruction"] ?: r["dosage"]) as? JsonArray)?.firstOrNull() as? JsonObject
            val dose = ((dosage?.get("doseAndRate") as? JsonArray)?.firstOrNull() as? JsonObject)
                ?.let { it["doseQuantity"] as? JsonObject }
                ?.let { q -> listOfNotNull(q.str("value"), q.str("unit")).joinToString(" ").ifBlank { null } }
            val timing = (dosage?.get("timing") as? JsonObject)?.let { concept(it["code"]) }
            val period = (r["effectivePeriod"] as? JsonObject)
                ?: ((r["dispenseRequest"] as? JsonObject)?.get("validityPeriod") as? JsonObject)
            return ImportedMedication(
                key = keyOf(r),
                name = name,
                dose = dose,
                frequency = timing ?: dosage?.str("text"),
                status = when (r.str("status")) {
                    "active", "intended" -> MedicationStatus.ACTIVE
                    "stopped", "cancelled", "not-taken" -> MedicationStatus.STOPPED
                    "completed" -> MedicationStatus.COMPLETED
                    "on-hold" -> MedicationStatus.PAUSED
                    else -> MedicationStatus.UNKNOWN
                },
                startDate = date(r.str("authoredOn") ?: period?.str("start") ?: r.str("effectiveDateTime")),
                endDate = date(period?.str("end")),
                prescriberKey = resolve(r["requester"])?.takeIf { it.startsWith("Practitioner/") },
            )
        }

        private fun allergy(r: JsonObject): ImportedAllergy? {
            val allergen = concept(r["code"]) ?: return null
            val reaction = (r["reaction"] as? JsonArray)?.firstOrNull() as? JsonObject
            return ImportedAllergy(
                key = keyOf(r),
                allergen = allergen,
                reaction = firstConcept(reaction?.get("manifestation")) ?: reaction?.str("description"),
                severity = when (reaction?.str("severity") ?: r.str("criticality")) {
                    "mild", "low" -> AllergySeverity.MILD
                    "moderate" -> AllergySeverity.MODERATE
                    "severe", "high" -> AllergySeverity.SEVERE
                    null -> null
                    else -> AllergySeverity.UNKNOWN
                },
                recordedDate = date(r.str("recordedDate") ?: r.str("onsetDateTime")),
            )
        }

        private fun condition(r: JsonObject): ImportedCondition? {
            val name = concept(r["code"]) ?: return null
            return ImportedCondition(
                key = keyOf(r),
                name = name,
                onsetDate = date(r.str("onsetDateTime") ?: r.str("recordedDate")),
                status = when (statusCode(r["clinicalStatus"])) {
                    "active", "recurrence", "relapse" -> ConditionStatus.ACTIVE
                    "inactive" -> ConditionStatus.INACTIVE
                    "remission", "resolved" -> ConditionStatus.RESOLVED
                    else -> ConditionStatus.UNKNOWN
                },
            )
        }

        // ---- Field helpers ----

        private fun organizationName(reference: JsonElement?): String? =
            resolve(reference)?.let { byKey[it] }?.str("name") ?: (reference as? JsonObject)?.str("display")

        /** (given names, family name) from the first usable HumanName. */
        private fun humanName(r: JsonObject): Pair<String, String>? {
            val names = (r["name"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
            val name = names.firstOrNull { it.str("use") == "official" } ?: names.firstOrNull() ?: return null
            val given = (name["given"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.joinToString(" ")
            val family = name.str("family")
            if (family != null) return given to family
            val text = name.str("text")?.trim() ?: return null
            return text.substringBeforeLast(' ', "") to text.substringAfterLast(' ')
        }

        private fun telecomValue(telecom: List<JsonElement>, system: String): String? =
            telecom.mapNotNull { it as? JsonObject }.firstOrNull { it.str("system") == system }?.str("value")

        private fun statusCode(concept: JsonElement?): String? =
            ((concept as? JsonObject)?.get("coding") as? JsonArray)?.firstNotNullOfOrNull { (it as? JsonObject)?.str("code") }

        private fun firstConcept(array: JsonElement?): String? = (array as? JsonArray)?.firstNotNullOfOrNull { concept(it) }
    }

    // ---- Shared helpers ----

    /** The readable name of a CodeableConcept: its text, else the first coding's display, else its code. */
    private fun concept(element: JsonElement?): String? {
        val c = element as? JsonObject ?: return null
        c.str("text")?.let { return it }
        val codings = (c["coding"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
        return codings.firstNotNullOfOrNull { it.str("display") } ?: codings.firstNotNullOfOrNull { it.str("code") }
    }

    /** A FHIR instant/dateTime as a vault UTC timestamp. A value without an offset is read in the user's zone. */
    private fun utc(value: String?): String? {
        val v = value?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val instant = runCatching { OffsetDateTime.parse(v).toInstant() }.getOrNull()
            ?: runCatching { LocalDateTime.parse(v).atZone(zone).toInstant() }.getOrNull()
            ?: runCatching { LocalDate.parse(v.take(10)).atStartOfDay(zone).toInstant() }.getOrNull()
            ?: return null
        return VaultTime.fromEpochMs(instant.toEpochMilli())
    }

    /** A FHIR date or dateTime as an ISO date ("yyyy-MM-dd"). */
    private fun date(value: String?): String? =
        value?.trim()?.take(10)?.let { d -> runCatching { LocalDate.parse(d).toString() }.getOrNull() }
}

private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
private fun JsonArray?.orEmpty(): List<JsonElement> = this ?: emptyList()
