package com.app.aisheildme.namtran.tier2_vault.healthimport

import com.app.aisheildme.namtran.tier2_vault.data.local.db.AppDatabase
import com.app.aisheildme.namtran.tier2_vault.data.local.db.newVaultDb
import com.app.aisheildme.namtran.tier2_vault.data.local.db.scalar
import com.app.aisheildme.namtran.tier2_vault.data.local.db.sql
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.AiDecision
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.AllergyEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.DoctorRelationshipType
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.IndividualUserEntity
import com.app.aisheildme.namtran.tier2_vault.gateway.RoomHealthVault
import com.app.aisheildme.namtran.tier3_negotiator.agents.healthcare.HealthTools
import com.app.aisheildme.namtran.tier3_negotiator.agents.healthcare.TestAgents
import com.app.aisheildme.namtran.tier3_negotiator.memory.TaskContext
import com.app.aisheildme.namtran.tier3_negotiator.orchestrator.StepResult
import com.app.aisheildme.namtran.tier3_negotiator.orchestrator.TaskScope
import com.app.aisheildme.namtran.tier3_negotiator.policy.PolicyDecision
import com.app.aisheildme.namtran.tier3_negotiator.router.IntentKey
import com.app.aisheildme.namtran.tier3_negotiator.router.Route
import com.app.aisheildme.namtran.tier3_negotiator.router.TestIntents.Healthcare
import com.app.aisheildme.namtran.tier4_vendor.fhir.FhirFileReader
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Clock
import java.time.Instant
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HealthRecordImporterTest {

    private val zone = ZoneId.of("America/New_York")
    private lateinit var db: AppDatabase
    private lateinit var importer: HealthRecordImporter
    private var userId = 0L
    private val draft by lazy { FhirFileReader(zone).read(javaClass.getResource("/fhir/demo-patient-bundle.json")!!.readText()) }

    @Before fun setUp() = runTest {
        db = newVaultDb()
        importer = HealthRecordImporter(db)
        userId = db.coreDao().insertUser(IndividualUserEntity(first_name = "Alex", last_name = "Rivera"))
    }

    @After fun tearDown() = db.close()

    private fun count(table: String) = db.sql.scalar("SELECT COUNT(*) FROM $table")

    @Test fun everything_kept_is_saved_with_its_original_record() = runTest {
        val result = importer.import(userId, draft, draft.itemKeys.toSet())

        assertEquals(HealthRecordImporter.Result(doctors = 3, appointments = 6, medications = 4, allergies = 2, conditions = 2), result)
        assertEquals("3 doctors, 6 appointments, 4 medications, 2 allergies, 2 conditions", result.toString())
        assertEquals(6L, count("reservation"))
        assertEquals(6L, count("doctor_visit"))
        assertEquals(17L, count("fhir_resource"))
        assertEquals(17L, count("fhir_resource_link"))

        val doctors = db.clinicalDao().userDoctors(userId).associateBy { it.last_name }
        assertEquals(DoctorRelationshipType.PRIMARY_CARE, doctors.getValue("Kim").relationship_type)
        assertEquals(DoctorRelationshipType.SPECIALIST, doctors.getValue("Haddad").relationship_type)
        assertEquals("Maplewood Health (demo)", doctors.getValue("Kim").organization_name)
    }

    @Test fun importing_the_same_file_again_adds_nothing() = runTest {
        importer.import(userId, draft, draft.itemKeys.toSet())
        val again = importer.import(userId, draft, draft.itemKeys.toSet())

        assertEquals(0, again.added)
        assertEquals(17, again.alreadyInVault)
        assertEquals("nothing new", again.toString())
        assertEquals(6L, count("reservation"))
        assertEquals(3L, count("user_doctor_relationship"))
    }

    @Test fun only_the_items_the_user_kept_are_saved() = runTest {
        val keep = setOf("AllergyIntolerance/al-sulfa", "MedicationRequest/mr-metformin")
        val result = importer.import(userId, draft, keep)

        assertEquals(HealthRecordImporter.Result(medications = 1, allergies = 1), result)
        assertEquals(0L, count("reservation"))
        assertEquals(0L, count("user_doctor_relationship"))
        // The prescriber wasn't kept, so the medication has no doctor rather than an unchosen one.
        assertEquals(null, db.clinicalDao().userMedications(userId).single().doctor_last_name)
    }

    @Test fun an_allergy_already_in_the_vault_is_not_duplicated() = runTest {
        db.clinicalDao().insertAllergy(AllergyEntity(user_id = userId, allergen = "shellfish", reaction = "anaphylaxis"))
        val result = importer.import(userId, draft, draft.allergies.map { it.key }.toSet())

        assertEquals(1, result.allergies)
        assertEquals(1, result.alreadyInVault)
        assertEquals("anaphylaxis", db.clinicalDao().allergies(userId).single { it.allergen.equals("shellfish", true) }.reaction)
    }

    @Test fun the_healthcare_agent_answers_from_imported_records() = runTest {
        importer.import(userId, draft, draft.itemKeys.toSet())
        val clock = Clock.fixed(Instant.parse("2026-12-01T17:00:00Z"), zone)
        val agent = TestAgents.healthcare(HealthTools.all(RoomHealthVault(db.clinicalDao()), clock))

        suspend fun ask(intent: IntentKey): String {
            val consent = PolicyDecision(AiDecision.APPROVE, "test", agent.needs(Route(intent.industry, intent.name, confidence = 1f)).categories, emptySet())
            val scope = TaskScope("t", userId, Route(intent.industry, intent.name, confidence = 1f), TaskContext(), consent)
            return (agent.start(scope) as StepResult.Answer).text
        }

        assertEquals(
            "Your next appointment is Tue, Dec 8 at 9:30 AM (in 7 days) with Dr. Omar Haddad (Endocrinology) " +
                "at Maplewood Health (demo): Diabetes follow-up. You have 2 more after that.",
            ask(Healthcare.NEXT_APPOINTMENT),
        )
        assertEquals(
            "You're taking 3 medications:\n" +
                "• Loratadine 10 mg, as needed for allergies\n" +
                "• Losartan 25 mg, once daily (Dr. Kim)\n" +
                "• Metformin 500 mg, twice daily with meals (Dr. Haddad)\n" +
                "(1 past medication not shown.)",
            ask(Healthcare.LIST_MEDICATIONS),
        )
        assertTrue(ask(Healthcare.LIST_ALLERGIES).contains("Sulfa drugs: severe, rash"))
        assertTrue(ask(Healthcare.LIST_DOCTORS).startsWith("You have 3 doctors:\n• Dr. Hannah Kim, primary care, Maplewood Health (demo)"))
    }
}
