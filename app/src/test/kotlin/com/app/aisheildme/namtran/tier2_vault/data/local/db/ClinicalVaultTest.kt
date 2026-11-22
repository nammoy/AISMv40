package com.app.aisheildme.namtran.tier2_vault.data.local.db

import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.AllergyEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.AllergySeverity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.DoctorEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.DoctorVisitEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.FhirLinkType
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.FhirResourceEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.FhirResourceLinkEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.IndividualUserEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.MedicationEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.ReservationEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.ReservationType
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.UserMedicationEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.VitalSignEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.VitalType
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Reservation / Doctor / Personal health / FHIR: integrity + queries. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ClinicalVaultTest {

    private lateinit var db: AppDatabase
    private val dao get() = db.clinicalDao()
    private var userId = 0L

    @Before fun setUp() = runTest {
        db = newVaultDb()
        userId = db.coreDao().insertUser(IndividualUserEntity(first_name = "Ada", last_name = "L"))
    }

    @After fun tearDown() = db.close()

    @Test
    fun fhirResourceTypesAreSeeded() = runTest {
        assertEquals(14L, db.sql.scalar("SELECT COUNT(*) FROM fhir_resource_type"))
        assertNotNull(dao.fhirTypeId("ExplanationOfBenefit"))
    }

    @Test
    fun visitRequiresExistingDoctor() = runTest {
        assertConstraintFails("FOREIGN KEY") {
            dao.insertVisit(DoctorVisitEntity(user_id = userId, doctor_id = 999, visit_date = "2026-01-01"))
        }
    }

    @Test
    fun doctorReferencedByVisitCannotBeDeleted() = runTest {
        val doctorId = dao.insertDoctor(DoctorEntity(first_name = "Greg", last_name = "House"))
        dao.insertVisit(DoctorVisitEntity(user_id = userId, doctor_id = doctorId, visit_date = "2026-01-01"))
        // doctor_visit.doctor_id is NO ACTION (not CASCADE) in the schema.
        assertConstraintFails("FOREIGN KEY") { db.sql.execSQL("DELETE FROM doctor WHERE doctor_id = $doctorId") }
    }

    @Test
    fun deletingUserCascadesHealthData() = runTest {
        val doctorId = dao.insertDoctor(DoctorEntity(first_name = "Greg", last_name = "House"))
        val resId = dao.insertReservation(ReservationEntity(user_id = userId, reservation_type = ReservationType.MEDICAL, start_time = "2026-01-01 09:00:00"))
        dao.insertVisit(DoctorVisitEntity(user_id = userId, doctor_id = doctorId, reservation_id = resId, visit_date = "2026-01-01"))
        val medId = dao.insertMedication(MedicationEntity(medication_name = "Ibuprofen", generic_name = "ibuprofen"))
        dao.insertUserMedication(UserMedicationEntity(user_id = userId, medication_id = medId, prescribing_doctor_id = doctorId))
        dao.insertAllergy(AllergyEntity(user_id = userId, allergen = "Peanuts", severity = AllergySeverity.SEVERE))
        dao.insertVital(VitalSignEntity(user_id = userId, measured_at = "2026-01-01 09:05:00", vital_type = VitalType.HEART_RATE, value_numeric = 72.0))

        db.coreDao().deleteUser(userId)

        for (table in listOf("reservation", "doctor_visit", "user_medication", "allergy", "vital_sign")) {
            assertEquals("$table should cascade", 0L, db.sql.scalar("SELECT COUNT(*) FROM $table"))
        }
        // Shared reference data survives.
        assertEquals(1L, db.sql.scalar("SELECT COUNT(*) FROM doctor"))
        assertEquals(1L, db.sql.scalar("SELECT COUNT(*) FROM medication"))
    }

    @Test
    fun allergyIsUniquePerUser() = runTest {
        dao.insertAllergy(AllergyEntity(user_id = userId, allergen = "Peanuts"))
        assertConstraintFails("UNIQUE") { dao.insertAllergy(AllergyEntity(user_id = userId, allergen = "Peanuts")) }
    }

    @Test
    fun checkTriggersOnClinicalTables() = runTest {
        assertConstraintFails("vital_sign.vital_type") {
            db.sql.execSQL("INSERT INTO vital_sign(user_id, measured_at, vital_type) VALUES ($userId, 'x', 'MOOD')")
        }
        assertConstraintFails("allergy.severity") {
            db.sql.execSQL("INSERT INTO allergy(user_id, allergen, severity) VALUES ($userId, 'Dust', 'EXTREME')")
        }
        // NULL is allowed for a nullable CHECK column, exactly like SQL CHECK semantics.
        db.sql.execSQL("INSERT INTO allergy(user_id, allergen, severity) VALUES ($userId, 'Dust', NULL)")
        assertConstraintFails("reservation.reservation_status") {
            db.sql.execSQL("INSERT INTO reservation(user_id, reservation_type, start_time, reservation_status) VALUES ($userId, 'MEDICAL', 't', 'LOST')")
        }
    }

    @Test
    fun vitalsQueryFiltersByTypeNewestFirst() = runTest {
        dao.insertVital(VitalSignEntity(user_id = userId, measured_at = "2026-01-01 08:00:00", vital_type = VitalType.WEIGHT, value_numeric = 70.0))
        dao.insertVital(VitalSignEntity(user_id = userId, measured_at = "2026-02-01 08:00:00", vital_type = VitalType.WEIGHT, value_numeric = 69.0))
        dao.insertVital(VitalSignEntity(user_id = userId, measured_at = "2026-03-01 08:00:00", vital_type = VitalType.HEART_RATE, value_numeric = 60.0))
        val weights = dao.vitals(userId, VitalType.WEIGHT)
        assertEquals(listOf(69.0, 70.0), weights.map { it.value_numeric })
    }

    @Test
    fun fhirLinkCascadesWithResource() = runTest {
        val typeId = dao.fhirTypeId("Condition")!!
        val resId = dao.insertFhirResource(FhirResourceEntity(user_id = userId, fhir_resource_type_id = typeId, resource_json = "{}"))
        dao.insertFhirLink(FhirResourceLinkEntity(fhir_resource_id = resId, local_table_name = "health_condition", local_record_id = 1, link_type = FhirLinkType.SOURCE_OF))
        db.sql.execSQL("DELETE FROM fhir_resource WHERE fhir_resource_id = $resId")
        assertEquals(0L, db.sql.scalar("SELECT COUNT(*) FROM fhir_resource_link"))
    }
}
