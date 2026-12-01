package com.app.aisheildme.namtran.tier4_vendor.ccda

import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.AllergySeverity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.ConditionStatus
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.MedicationStatus
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.ReservationStatus
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.VitalType
import com.app.aisheildme.namtran.tier2_vault.healthimport.HealthImportDraft
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.time.ZoneId

class CcdaFileReaderTest {

    private val reader = CcdaFileReader(ZoneId.of("America/New_York"))
    private val demo: HealthImportDraft by lazy {
        reader.read(javaClass.getResource("/ccda/demo-health-summary.xml")!!.readText())
    }

    @Test fun reads_the_patient_and_keeps_the_whole_document() {
        assertEquals("Jordan Lee, born 1990-07-15", demo.patient)
        assertEquals("C-CDA", demo.format)
        val doc = demo.document!!
        assertEquals("ClinicalDocument", doc.resourceType)
        assertEquals("2.16.840.1.113883.19.5.99999.1/DEMO-CCD-JORDAN-LEE-001", doc.id)
        assertTrue(doc.content.contains("<ClinicalDocument"))
    }

    @Test fun care_team_doctors_with_specialty_clinic_and_contact() {
        assertEquals(listOf("Brooks", "Santos"), demo.doctors.map { it.lastName })
        val santos = demo.doctors.single { it.lastName == "Santos" }
        assertEquals("Maria", santos.firstName)
        assertEquals("Family Medicine", santos.specialty)
        assertEquals("(555) 030-4001", santos.phone)
        assertEquals("msantos@riverbend-clinic.test", santos.email)
        assertEquals("Riverbend Clinic (demo)", santos.organization)
        assertEquals("9990000101", santos.npi)
        assertEquals("Hillside Heart Institute (demo)", demo.doctors.single { it.lastName == "Brooks" }.organization)
    }

    @Test fun allergies_including_text_found_through_narrative_references() {
        assertEquals(listOf("Bee stings", "Codeine"), demo.allergies.map { it.allergen })
        val codeine = demo.allergies.single { it.allergen == "Codeine" }
        assertEquals("Nausea and vomiting", codeine.reaction)
        assertEquals(AllergySeverity.SEVERE, codeine.severity)
        assertEquals("2018-05-03", codeine.recordedDate)
        val bees = demo.allergies.single { it.allergen == "Bee stings" }
        assertEquals("Swelling", bees.reaction)
        assertEquals(AllergySeverity.MODERATE, bees.severity)
    }

    @Test fun medications_with_dose_timing_status_prescriber_and_code() {
        assertEquals(listOf("Albuterol inhaler", "Amoxicillin", "Lisinopril"), demo.medications.map { it.name })
        val lisinopril = demo.medications.single { it.name == "Lisinopril" }
        assertEquals("10 mg", lisinopril.dose)
        assertEquals("once daily", lisinopril.frequency)
        assertEquals(MedicationStatus.ACTIVE, lisinopril.status)
        assertEquals("2022-03-10", lisinopril.startDate)
        assertEquals("CDA/Practitioner/9990000101", lisinopril.prescriberKey)
        assertEquals("314076", lisinopril.drugCode)

        val albuterol = demo.medications.single { it.name == "Albuterol inhaler" }
        assertNull("A dose without a unit is left to the instructions", albuterol.dose)
        assertEquals("2 puffs every 4 hours as needed for wheezing", albuterol.frequency)

        val amoxicillin = demo.medications.single { it.name == "Amoxicillin" }
        assertEquals(MedicationStatus.COMPLETED, amoxicillin.status)
        assertEquals("three times daily", amoxicillin.frequency)
        assertEquals("2026-03-11", amoxicillin.endDate)
    }

    @Test fun problems_with_status_and_no_known_problem_entries_left_out() {
        assertEquals(listOf("Acute bronchitis", "Essential hypertension", "Mild intermittent asthma"), demo.conditions.map { it.name })
        assertEquals(ConditionStatus.RESOLVED, demo.conditions[0].status)
        assertEquals(ConditionStatus.ACTIVE, demo.conditions[1].status)
        assertEquals("2022-03-01", demo.conditions[1].onsetDate)
    }

    @Test fun past_visits_and_planned_appointments() {
        assertEquals(4, demo.appointments.size)
        val byKey = demo.appointments.associateBy { it.key.substringAfterLast('/') }

        val wellness = byKey.getValue("enc-wellness")
        assertEquals("2026-10-12 14:30:00", wellness.startUtc)
        assertEquals(ReservationStatus.COMPLETED, wellness.status)
        assertEquals("Annual wellness visit", wellness.reason)
        assertEquals("Riverbend Clinic (demo)", wellness.organization)
        assertEquals("CDA/Practitioner/9990000101", wellness.doctorKey)

        val consult = byKey.getValue("enc-cardiology")
        assertEquals("Chest pain evaluation", consult.reason)
        assertEquals("2026-11-03 19:45:00", consult.endUtc)
        assertEquals("Hillside Heart Institute (demo)", consult.organization)

        val followUp = byKey.getValue("apt-cardio-followup")
        assertEquals("2026-12-15 14:00:00", followUp.startUtc)
        assertEquals(ReservationStatus.BOOKED, followUp.status)
        assertEquals("Cardiology follow-up", followUp.reason)

        val physical = byKey.getValue("int-physical")
        assertEquals(ReservationStatus.REQUESTED, physical.status)
        assertEquals("2027-01-12 05:00:00", physical.startUtc)
    }

    @Test fun vital_signs_with_blood_pressure_as_one_reading() {
        assertEquals(4, demo.vitals.size)
        val bp = demo.vitals.single { it.type == VitalType.BLOOD_PRESSURE }
        assertEquals("128/82", bp.valueText)
        assertEquals("2026-10-12 14:35:00", bp.measuredUtc)
        assertEquals(78.4, demo.vitals.single { it.type == VitalType.WEIGHT }.valueNumeric!!, 0.001)
        assertEquals("kg", demo.vitals.single { it.type == VitalType.WEIGHT }.unit)
        assertEquals(72.0, demo.vitals.single { it.type == VitalType.HEART_RATE }.valueNumeric!!, 0.001)
    }

    @Test fun other_sections_are_counted_not_imported() {
        assertEquals(mapOf("Immunizations" to 1, "Results" to 2), demo.skipped)
    }

    @Test fun every_item_keeps_its_own_original_entry() {
        assertEquals(18, demo.itemKeys.size)
        demo.itemKeys.forEach { key ->
            val source = demo.sources.getValue(key)
            assertTrue(source.resourceType.startsWith("CDA:"))
            assertTrue(source.content.startsWith("<"))
        }
        // Reading the same file again gives the same keys, which is what makes re-importing safe.
        assertEquals(demo.itemKeys, reader.read(javaClass.getResource("/ccda/demo-health-summary.xml")!!.readText()).itemKeys)
    }

    @Test fun xml_that_is_not_a_health_summary_or_declares_a_doctype_is_refused() {
        val samples = listOf(
            "<html><body>hello</body></html>",
            "not xml at all <",
            """<?xml version="1.0"?><!DOCTYPE x [<!ENTITY e SYSTEM "file:///etc/passwd">]><ClinicalDocument xmlns="urn:hl7-org:v3">&e;</ClinicalDocument>""",
        )
        samples.forEach { xml ->
            try {
                reader.read(xml)
                fail("Expected CcdaFileException for: $xml")
            } catch (e: CcdaFileException) {
                assertTrue(e.message!!.isNotBlank())
            }
        }
    }
}
