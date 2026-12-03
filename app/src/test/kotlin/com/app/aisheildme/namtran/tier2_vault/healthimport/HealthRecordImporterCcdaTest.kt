package com.app.aisheildme.namtran.tier2_vault.healthimport

import com.app.aisheildme.namtran.tier2_vault.data.local.db.AppDatabase
import com.app.aisheildme.namtran.tier2_vault.data.local.db.newVaultDb
import com.app.aisheildme.namtran.tier2_vault.data.local.db.scalar
import com.app.aisheildme.namtran.tier2_vault.data.local.db.sql
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.AiDecision
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.IndividualUserEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.VitalType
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
import com.app.aisheildme.namtran.tier4_vendor.HealthRecordFiles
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

/** The C-CDA demo summary saved into a real (in-memory) vault, with no schema change. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HealthRecordImporterCcdaTest {

    private val zone = ZoneId.of("America/New_York")
    private lateinit var db: AppDatabase
    private lateinit var importer: HealthRecordImporter
    private var userId = 0L
    private val draft by lazy { HealthRecordFiles(zone).read(javaClass.getResource("/ccda/demo-health-summary.xml")!!.readBytes()) }

    @Before fun setUp() = runTest {
        db = newVaultDb()
        importer = HealthRecordImporter(db)
        userId = db.coreDao().insertUser(IndividualUserEntity(first_name = "Jordan", last_name = "Lee"))
    }

    @After fun tearDown() = db.close()

    private fun count(sql: String) = db.sql.scalar(sql)

    @Test fun everything_is_saved_into_the_existing_tables() = runTest {
        val result = importer.import(userId, draft, draft.itemKeys.toSet())

        assertEquals(
            HealthRecordImporter.Result(doctors = 2, appointments = 4, medications = 3, allergies = 2, conditions = 3, vitals = 4),
            result,
        )
        assertEquals("2 doctors, 4 appointments, 3 medications, 2 allergies, 3 conditions, 4 vital signs", result.toString())
        assertEquals(4L, count("SELECT COUNT(*) FROM vital_sign"))
        assertEquals("128/82", db.clinicalDao().vitals(userId, VitalType.BLOOD_PRESSURE).single().value_text)
        assertEquals("314076", count("SELECT COUNT(*) FROM medication WHERE drug_code = '314076'").let { if (it == 1L) "314076" else "missing" })

        // One provenance row per item (18) plus the whole document once.
        assertEquals(19L, count("SELECT COUNT(*) FROM fhir_resource"))
        assertEquals(18L, count("SELECT COUNT(*) FROM fhir_resource_link"))
        assertEquals(1L, count("SELECT COUNT(*) FROM fhir_resource r JOIN fhir_resource_type t USING (fhir_resource_type_id) WHERE t.resource_type = 'ClinicalDocument'"))
    }

    @Test fun importing_the_same_summary_again_adds_nothing() = runTest {
        importer.import(userId, draft, draft.itemKeys.toSet())
        val again = importer.import(userId, HealthRecordFiles(zone).read(javaClass.getResource("/ccda/demo-health-summary.xml")!!.readBytes()), draft.itemKeys.toSet())

        assertEquals(0, again.added)
        assertEquals(18, again.alreadyInVault)
        assertEquals(19L, count("SELECT COUNT(*) FROM fhir_resource"))
        assertEquals(4L, count("SELECT COUNT(*) FROM reservation"))
    }

    @Test fun the_healthcare_agent_answers_from_the_imported_summary() = runTest {
        importer.import(userId, draft, draft.itemKeys.toSet())
        val agent = TestAgents.healthcare(HealthTools.all(RoomHealthVault(db.clinicalDao()), Clock.fixed(Instant.parse("2026-12-01T17:00:00Z"), zone)))

        suspend fun ask(intent: IntentKey): String {
            val route = Route(intent.industry, intent.name, confidence = 1f)
            val consent = PolicyDecision(AiDecision.APPROVE, "test", agent.needs(route).categories, emptySet())
            return (agent.start(TaskScope("t", userId, route, TaskContext(), consent)) as StepResult.Answer).text
        }

        assertEquals(
            "Your next appointment is Tue, Dec 15 at 9:00 AM (in 14 days) with Dr. Ethan Brooks (Cardiovascular Disease) " +
                "at Hillside Heart Institute (demo): Cardiology follow-up. You have 1 more after that.",
            ask(Healthcare.NEXT_APPOINTMENT),
        )
        assertEquals(
            "You're taking 2 medications:\n" +
                "• Albuterol inhaler, 2 puffs every 4 hours as needed for wheezing\n" +
                "• Lisinopril 10 mg, once daily (Dr. Santos)\n" +
                "(1 past medication not shown.)",
            ask(Healthcare.LIST_MEDICATIONS),
        )
        assertTrue(ask(Healthcare.LIST_ALLERGIES).contains("Codeine: severe, Nausea and vomiting"))
        assertTrue(ask(Healthcare.LIST_DOCTORS).startsWith("You have 2 doctors:\n• Dr. Maria Santos, primary care, Riverbend Clinic (demo)"))
    }
}
