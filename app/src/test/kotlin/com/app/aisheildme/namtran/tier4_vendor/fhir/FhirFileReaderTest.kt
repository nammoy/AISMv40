package com.app.aisheildme.namtran.tier4_vendor.fhir

import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.AllergySeverity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.ConditionStatus
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.MedicationStatus
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.ReservationStatus
import com.app.aisheildme.namtran.tier2_vault.healthimport.HealthImportDraft
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.time.ZoneId

class FhirFileReaderTest {

    private val reader = FhirFileReader(ZoneId.of("America/New_York"))
    private val demo: HealthImportDraft by lazy {
        reader.read(javaClass.getResource("/fhir/demo-patient-bundle.json")!!.readText())
    }

    @Test fun shows_whose_records_they_are() {
        assertEquals("Alex Rivera, born 1985-04-12", demo.patient)
        assertEquals("FHIR", demo.format)
    }

    @Test fun doctors_get_specialty_clinic_and_contact_from_their_role() {
        val byLast = demo.doctors.associateBy { it.lastName }
        assertEquals(listOf("Haddad", "Kim", "Liu"), demo.doctors.map { it.lastName })

        val kim = byLast.getValue("Kim")
        assertEquals("Hannah", kim.firstName)
        assertEquals("Internal Medicine", kim.specialty)
        assertEquals("Maplewood Health (demo)", kim.organization)
        assertEquals("(555) 020-3001", kim.phone)
        assertEquals("hkim@maplewood-health.test", kim.email)
        assertEquals("9990000001", kim.npi)

        // Name given only as text; role linked by an absolute URL.
        val haddad = byLast.getValue("Haddad")
        assertEquals("Omar", haddad.firstName)
        assertEquals("Endocrinology", haddad.specialty)

        // Clinic given only as a display name; phone only on the role.
        val liu = byLast.getValue("Liu")
        assertEquals("Clearview Eye Care (demo)", liu.organization)
        assertEquals("(555) 020-3003", liu.phone)
    }

    @Test fun appointments_and_past_visits_with_times_in_utc() {
        assertEquals(6, demo.appointments.size)
        val byKey = demo.appointments.associateBy { it.key }

        val followUp = byKey.getValue("Appointment/ap-diabetes-followup")
        assertEquals("2026-12-08 14:30:00", followUp.startUtc)
        assertEquals("2026-12-08 15:00:00", followUp.endUtc)
        assertEquals(ReservationStatus.BOOKED, followUp.status)
        assertEquals("Practitioner/pr-haddad", followUp.doctorKey)
        assertEquals("Maplewood Health (demo)", followUp.organization)
        assertEquals("Diabetes follow-up", followUp.reason)

        assertEquals(ReservationStatus.REQUESTED, byKey.getValue("Appointment/ap-flu-shot").status)
        assertEquals("Flu shot", byKey.getValue("Appointment/ap-flu-shot").reason)
        assertEquals("Annual eye exam", byKey.getValue("Appointment/ap-eye-exam").reason)
        assertEquals(ReservationStatus.CANCELLED, byKey.getValue("Appointment/ap-cancelled").status)

        val physical = byKey.getValue("Encounter/enc-physical")
        assertEquals("2026-10-21 14:00:00", physical.startUtc)
        assertEquals(ReservationStatus.COMPLETED, physical.status)
        assertEquals("Annual physical", physical.reason)
        assertEquals("Practitioner/pr-kim", physical.doctorKey)

        assertEquals(demo.appointments.map { it.startUtc }.sorted(), demo.appointments.map { it.startUtc })
    }

    @Test fun medications_from_requests_statements_and_medication_resources() {
        assertEquals(listOf("Loratadine", "Losartan", "Metformin", "Prednisone"), demo.medications.map { it.name })
        val byName = demo.medications.associateBy { it.name }

        val metformin = byName.getValue("Metformin")
        assertEquals("500 mg", metformin.dose)
        assertEquals("twice daily with meals", metformin.frequency)
        assertEquals(MedicationStatus.ACTIVE, metformin.status)
        assertEquals("2024-03-12", metformin.startDate)
        assertEquals("Practitioner/pr-haddad", metformin.prescriberKey)

        assertEquals("25 mg", byName.getValue("Losartan").dose)
        assertEquals("once daily", byName.getValue("Losartan").frequency)

        val prednisone = byName.getValue("Prednisone")
        assertEquals(MedicationStatus.COMPLETED, prednisone.status)
        assertEquals("2026-02-20", prednisone.endDate)

        assertEquals("as needed for allergies", byName.getValue("Loratadine").frequency)
        assertNull(byName.getValue("Loratadine").prescriberKey)
    }

    @Test fun allergies_and_conditions() {
        assertEquals(listOf("Shellfish", "Sulfa drugs"), demo.allergies.map { it.allergen })
        val sulfa = demo.allergies.single { it.allergen == "Sulfa drugs" }
        assertEquals(AllergySeverity.SEVERE, sulfa.severity)
        assertEquals("rash", sulfa.reaction)
        assertEquals("2019-08-14", sulfa.recordedDate)
        assertEquals("hives", demo.allergies.single { it.allergen == "Shellfish" }.reaction)

        // The entered-in-error condition is left out.
        assertEquals(listOf("Essential hypertension", "Type 2 diabetes mellitus"), demo.conditions.map { it.name })
        assertEquals(ConditionStatus.ACTIVE, demo.conditions.first().status)
        assertEquals("2024-03-10", demo.conditions.last().onsetDate)
    }

    @Test fun other_record_types_are_counted_not_imported() {
        assertEquals(mapOf("Immunization" to 1, "Observation" to 1), demo.skipped)
    }

    @Test fun every_item_keeps_its_original_record() {
        assertEquals(17, demo.itemKeys.size)
        demo.itemKeys.forEach { key ->
            val source = demo.sources.getValue(key)
            assertEquals(key.substringBefore('/'), source.resourceType)
            assertTrue(source.content.contains("\"resourceType\""))
        }
    }

    @Test fun ndjson_and_single_resources_are_read_too() {
        val ndjson = """
            {"resourceType":"AllergyIntolerance","id":"a1","code":{"text":"Latex"}}
            {"resourceType":"Condition","id":"c1","code":{"text":"Asthma"},"clinicalStatus":{"coding":[{"code":"resolved"}]}}
        """.trimIndent()
        val draft = reader.read(ndjson)
        assertEquals(listOf("Latex"), draft.allergies.map { it.allergen })
        assertEquals(ConditionStatus.RESOLVED, draft.conditions.single().status)

        val single = reader.read("""{"resourceType":"MedicationStatement","status":"active","medicationCodeableConcept":{"text":"Ibuprofen"}}""")
        assertEquals("Ibuprofen", single.medications.single().name)
    }

    @Test fun files_that_are_not_fhir_get_a_plain_explanation() {
        listOf("<ClinicalDocument xmlns=\"urn:hl7-org:v3\"/>", "", "{\"hello\": 1}").forEach { text ->
            try {
                reader.read(text)
                fail("Expected FhirFileException for: $text")
            } catch (e: FhirFileException) {
                assertTrue(e.message!!.isNotBlank())
            }
        }
    }
}
