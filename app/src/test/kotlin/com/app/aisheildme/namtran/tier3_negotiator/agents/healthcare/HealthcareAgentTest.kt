package com.app.aisheildme.namtran.tier3_negotiator.agents.healthcare

import com.app.aisheildme.namtran.tier2_vault.data.local.db.AppDatabase
import com.app.aisheildme.namtran.tier2_vault.data.local.db.newVaultDb
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.AiDecision
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.AiRequestDomain
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.AllergyEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.AllergySeverity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.IndividualUserEntity
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.VaultDomain
import com.app.aisheildme.namtran.tier2_vault.dev.HealthSampleData
import com.app.aisheildme.namtran.tier2_vault.gateway.DataCategory
import com.app.aisheildme.namtran.tier2_vault.gateway.RoomBankingVault
import com.app.aisheildme.namtran.tier2_vault.gateway.RoomHealthVault
import com.app.aisheildme.namtran.tier2_vault.gateway.RoomTaskVault
import com.app.aisheildme.namtran.tier2_vault.gateway.RoomVaultGateway
import com.app.aisheildme.namtran.tier3_negotiator.TaskUpdate
import com.app.aisheildme.namtran.tier3_negotiator.UserInput
import com.app.aisheildme.namtran.tier3_negotiator.memory.TaskContext
import com.app.aisheildme.namtran.tier3_negotiator.orchestrator.CurrentUser
import com.app.aisheildme.namtran.tier3_negotiator.agents.GenericAgent
import com.app.aisheildme.namtran.tier3_negotiator.agents.banking.BankingTools
import com.app.aisheildme.namtran.tier3_negotiator.config.AgentCatalogValidator
import com.app.aisheildme.namtran.tier3_negotiator.config.RealSeed
import com.app.aisheildme.namtran.tier3_negotiator.orchestrator.CatalogHandlerRegistry
import com.app.aisheildme.namtran.tier3_negotiator.orchestrator.Orchestrator
import com.app.aisheildme.namtran.tier3_negotiator.orchestrator.StepResult
import com.app.aisheildme.namtran.tier3_negotiator.orchestrator.TaskEngine
import com.app.aisheildme.namtran.tier3_negotiator.orchestrator.TaskScope
import com.app.aisheildme.namtran.tier3_negotiator.orchestrator.TaskStore
import com.app.aisheildme.namtran.tier3_negotiator.orchestrator.UnsupportedRequestHandler
import com.app.aisheildme.namtran.tier3_negotiator.policy.PolicyDecision
import com.app.aisheildme.namtran.tier3_negotiator.policy.PolicyEngine
import com.app.aisheildme.namtran.tier3_negotiator.policy.PolicyGate
import com.app.aisheildme.namtran.tier3_negotiator.router.IntentRouter
import com.app.aisheildme.namtran.tier3_negotiator.router.IntentKey
import com.app.aisheildme.namtran.tier3_negotiator.router.TestIntents.Healthcare
import com.app.aisheildme.namtran.tier3_negotiator.router.Route
import com.app.aisheildme.namtran.tier3_negotiator.router.TestSchema
import com.app.aisheildme.namtran.tier3_negotiator.router.classify
import com.app.aisheildme.namtran.tier3_negotiator.TaskState
import com.app.aisheildme.namtran.tier3_negotiator.UserAnswer
import com.app.aisheildme.namtran.tier3_negotiator.config.CatalogPrompt
import com.app.aisheildme.namtran.tier3_negotiator.config.CatalogStep
import com.app.aisheildme.namtran.tier3_negotiator.config.db.PromptPurpose
import com.app.aisheildme.namtran.tier3_negotiator.config.db.StepType
import com.app.aisheildme.namtran.tier2_vault.gateway.RoomConversationVault
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Clock
import java.time.Instant
import java.time.ZoneId

/**
 * The Healthcare agent (since 2.0c: the seed file's workflows run by [GenericAgent] on the compiled
 * [HealthTools]) against a real (in-memory) vault filled by [HealthSampleData].
 * "Now" is Tuesday 1 Dec 2026, 12:00 in New York, so the sample appointments fall on
 * Thu 3 Dec (dentist), Sun 6 Dec (cancelled), Thu 10 Dec (cardiology), Thu 24 Dec (requested)
 * and Tue 10 Nov (past).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HealthcareAgentTest {

    private val clock = Clock.fixed(Instant.parse("2026-12-01T17:00:00Z"), ZoneId.of("America/New_York"))
    private lateinit var db: AppDatabase
    private lateinit var agent: GenericAgent
    private lateinit var tools: Map<String, com.app.aisheildme.namtran.tier3_negotiator.tools.AgentTool>
    private var userId = 0L

    @Before fun setUp() = runTest {
        db = newVaultDb()
        userId = db.coreDao().insertUser(IndividualUserEntity(first_name = "Ada", last_name = "Lovelace"))
        tools = HealthTools.all(RoomHealthVault(db.clinicalDao()), clock)
        agent = TestAgents.healthcare(tools)
    }

    @After fun tearDown() = db.close()

    private suspend fun withSamples() = HealthSampleData(db, clock).add(userId)

    private fun allowAll(intent: IntentKey) = PolicyDecision(
        decision = AiDecision.APPROVE, reason = "test",
        allowed = agent.needs(route(intent)).categories, withheld = emptySet(),
    )

    private fun route(intent: IntentKey, slots: Map<String, String> = emptyMap()) =
        Route(intent.industry, intent.name, slots, confidence = 1f)

    private suspend fun ask(intent: IntentKey, slots: Map<String, String> = emptyMap(), consent: PolicyDecision? = allowAll(intent)): StepResult.Answer {
        val scope = TaskScope("t1", userId, route(intent, slots), TaskContext(), consent)
        return agent.start(scope) as StepResult.Answer
    }

    // ---- Answers ----

    @Test fun next_appointment_names_the_dentist_visit_in_two_days() = runTest {
        withSamples()
        val answer = ask(Healthcare.NEXT_APPOINTMENT)
        assertEquals(
            "Your next appointment is Thu, Dec 3 at 3:30 PM (in 2 days) with Dr. Lena Nguyen (Dentistry) " +
                "at Bright Smile Dental (sample): Dental cleaning. You have 2 more after that.",
            answer.text,
        )
        assertEquals("Processed on-device · source: your vault (1 appointment record)", answer.provenance)
        assertEquals(VaultDomain.DOCTOR, answer.domain)
    }

    @Test fun next_appointment_with_a_named_doctor() = runTest {
        withSamples()
        val text = ask(Healthcare.NEXT_APPOINTMENT, mapOf("doctor_name" to "Okafor")).text
        assertTrue(text, text.startsWith("Your next appointment with Dr. Okafor is Thu, Dec 10 at 10:00 AM (in 9 days)"))
        assertTrue(text.contains("Cardiology follow-up"))
    }

    @Test fun a_requested_appointment_says_it_is_not_confirmed() = runTest {
        withSamples()
        val text = ask(Healthcare.NEXT_APPOINTMENT, mapOf("doctor_name" to "patel")).text
        assertTrue(text, text.contains("Thu, Dec 24 at 9:15 AM"))
        assertTrue(text.endsWith("It's requested but not confirmed yet."))
    }

    @Test fun cancelled_and_past_visits_are_never_the_next_appointment() = runTest {
        withSamples()
        assertEquals(
            "I found no upcoming appointment with Dr. Reyes in your vault.",
            ask(Healthcare.NEXT_APPOINTMENT, mapOf("doctor_name" to "Reyes")).text,
        )
    }

    @Test fun appointments_next_week() = runTest {
        withSamples()
        val text = ask(Healthcare.LIST_APPOINTMENTS, mapOf("time_range" to "next_week")).text
        assertEquals(
            "You have 1 appointment next week:\n• Thu, Dec 10 at 10:00 AM (in 9 days) with Dr. Marcus Okafor (Cardiology), " +
                "Cardiology follow-up (booked)",
            text,
        )
    }

    @Test fun appointments_this_week_include_the_cancelled_one_marked_as_such() = runTest {
        withSamples()
        val text = ask(Healthcare.LIST_APPOINTMENTS, mapOf("time_range" to "this_week")).text
        assertTrue(text, text.startsWith("You have 2 appointments this week:"))
        assertTrue(text.contains("Skin check (cancelled)"))
    }

    @Test fun appointments_last_month_find_the_past_visit() = runTest {
        withSamples()
        val text = ask(Healthcare.LIST_APPOINTMENTS, mapOf("time_range" to "last_month")).text
        assertTrue(text, text.startsWith("You have 1 appointment last month:"))
        assertTrue(text.contains("Blood pressure check (completed)"))
    }

    @Test fun medications_list_only_current_ones() = runTest {
        withSamples()
        val answer = ask(Healthcare.LIST_MEDICATIONS)
        assertEquals(
            "You're taking 3 medications:\n" +
                "• Atorvastatin 20 mg, once daily at night (Dr. Okafor)\n" +
                "• Lisinopril 10 mg, once daily (Dr. Patel)\n" +
                "• Vitamin D3 1000 IU, once daily (Dr. Patel)\n" +
                "(1 past medication not shown.)",
            answer.text,
        )
        assertEquals(VaultDomain.PERSONAL_HEALTH, answer.domain)
    }

    @Test fun allergies_with_severity_and_reaction() = runTest {
        withSamples()
        assertEquals(
            "You have 3 allergies on file:\n• Latex: mild, rash (sample)\n• Peanuts: moderate, swelling (sample)\n" +
                "• Penicillin: severe, hives (sample)",
            ask(Healthcare.LIST_ALLERGIES).text,
        )
    }

    @Test fun doctors_primary_first_with_contact_details() = runTest {
        withSamples()
        val text = ask(Healthcare.LIST_DOCTORS).text
        assertTrue(text, text.startsWith("You have 4 doctors:\n• Dr. Priya Patel, primary care, Riverside Family Clinic (sample), (555) 010-2001"))
        assertEquals(
            "Dr. Marcus Okafor, cardiology, Lakeview Heart Center (sample), (555) 010-2002, okafor@sample-heart.test.",
            ask(Healthcare.LIST_DOCTORS, mapOf("doctor_name" to "Okafor")).text,
        )
    }

    @Test fun an_empty_vault_says_so_for_every_intent() = runTest {
        assertEquals("You have no upcoming appointments in your vault.", ask(Healthcare.NEXT_APPOINTMENT).text)
        assertEquals("You have no appointments coming up in your vault.", ask(Healthcare.LIST_APPOINTMENTS).text)
        assertEquals("Your vault has no current medications.", ask(Healthcare.LIST_MEDICATIONS).text)
        assertEquals("Your vault has no allergies on file.", ask(Healthcare.LIST_ALLERGIES).text)
        assertEquals("Your vault has no doctors on file.", ask(Healthcare.LIST_DOCTORS).text)
        assertEquals(
            "Processed on-device · source: your vault (no matching records)",
            ask(Healthcare.LIST_ALLERGIES).provenance,
        )
    }

    @Test fun booking_is_explained_and_reads_nothing() = runTest {
        withSamples()
        assertTrue(agent.needs(route(Healthcare.BOOK_APPOINTMENT)).isEmpty)
        val answer = ask(Healthcare.BOOK_APPOINTMENT, consent = null)
        assertTrue(answer.text.startsWith("I can't book appointments yet."))
        assertNull(answer.domain)
        assertTrue(answer.categories.isEmpty())
    }

    // ---- Consent ----

    @Test fun without_provider_consent_appointments_leave_out_the_doctor() = runTest {
        withSamples()
        val onlyReservations = PolicyDecision(
            AiDecision.MINIMIZE, "test",
            allowed = setOf(DataCategory.RESERVATION_DETAILS), withheld = setOf(DataCategory.HEALTH_PROVIDERS),
        )
        val answer = ask(Healthcare.NEXT_APPOINTMENT, consent = onlyReservations)
        assertFalse(answer.text, answer.text.contains("Dr."))
        assertTrue(answer.text.startsWith("Your next appointment is Thu, Dec 3 at 3:30 PM"))
        assertEquals(setOf(DataCategory.RESERVATION_DETAILS), answer.categories)
    }

    @Test fun a_category_the_policy_did_not_allow_is_never_read() = runTest {
        withSamples()
        val noAllergies = PolicyDecision(AiDecision.APPROVE, "test", allowed = setOf(DataCategory.HEALTH_MEDICATIONS), withheld = emptySet())
        try {
            ask(Healthcare.LIST_ALLERGIES, consent = noAllergies)
            fail("Expected NotPermittedException")
        } catch (e: NotPermittedException) {
            assertEquals(DataCategory.HEALTH_ALLERGIES, e.category)
        }
        try {
            ask(Healthcare.LIST_DOCTORS, consent = null)
            fail("Expected NotPermittedException")
        } catch (e: NotPermittedException) {
            assertEquals(DataCategory.HEALTH_PROVIDERS, e.category)
        }
    }

    // ---- End to end through the orchestrator ----

    @Test fun orchestrator_answers_from_the_vault_with_exactly_one_audit_row() = runTest {
        withSamples()
        val store = TaskStore(RoomTaskVault(db.negotiatorTaskDao()))
        val rules = TestSchema.ruleRouter()
        val orchestrator = Orchestrator(
            engine = TaskEngine(store),
            store = store,
            router = IntentRouter { rules.classify(it) },
            handlers = CatalogHandlerRegistry({ RealSeed.catalog }, tools, emptyMap(), UnsupportedRequestHandler()),
            gate = PolicyGate(RoomVaultGateway(db.coreDao()), PolicyEngine()),
            currentUser = CurrentUser { userId },
        )

        val done = orchestrator.submit(UserInput("When is my next appointment?")).toList().last() as TaskUpdate.Completed
        assertTrue(done.answer, done.answer.startsWith("Your next appointment is Thu, Dec 3 at 3:30 PM"))
        assertTrue(done.provenance.startsWith("Processed on-device"))

        val audit = db.coreDao().aiRequests(userId).single()
        assertEquals(AiRequestDomain.DOCTOR, audit.request_domain)
        assertEquals("health.providers,reservation.details", audit.requested_data)
        assertEquals(AiDecision.APPROVE, audit.ai_decision)

        // A question no agent handles still gets the unsupported reply and its own audit row.
        val other = orchestrator.submit(UserInput("Where is my order?")).toList().last() as TaskUpdate.Completed
        assertEquals(UnsupportedRequestHandler.REPLY, other.answer)
        assertEquals(2, db.coreDao().aiRequests(userId).size)
    }

    /**
     * Exit criterion of step 2.0d: a multi-step workflow that asks the user a question carries on
     * after the process died. Orchestrator #2 shares only the database with orchestrator #1.
     */
    @Test fun a_waiting_workflow_resumes_after_process_death() = runTest {
        withSamples()
        val which = CatalogPrompt("test.which_doctor", 1, "HEALTHCARE", PromptPurpose.ANSWER, "Which doctor? Give me a last name.", 0f, 32, null, true)
        val steps = listOf(
            CatalogStep("test.doctor_pick", 1, StepType.ASK_USER, null, which.code, emptyMap(), "doctor", null, "FAIL", null),
            CatalogStep("test.doctor_pick", 2, StepType.TOOL, HealthTools.DOCTORS, null, mapOf("doctor_name" to "out.doctor"), "found", null, "FAIL", null),
        )
        val catalog = RealSeed.catalog.copy(
            agents = RealSeed.catalog.agents.map { a ->
                if (a.code != "HEALTHCARE") a
                else a.copy(intents = a.intents.map { if (it.name == Healthcare.LIST_DOCTORS.name) it.copy(workflowCode = "test.doctor_pick") else it })
            },
            prompts = RealSeed.catalog.prompts + which,
            workflows = RealSeed.catalog.workflows + ("test.doctor_pick" to steps),
        )
        fun orchestrator() = TaskStore(RoomTaskVault(db.negotiatorTaskDao())).let { store ->
            Orchestrator(
                engine = TaskEngine(store),
                store = store,
                router = IntentRouter { route(Healthcare.LIST_DOCTORS) },
                handlers = CatalogHandlerRegistry({ catalog }, tools, emptyMap(), UnsupportedRequestHandler()),
                gate = PolicyGate(RoomVaultGateway(db.coreDao()), PolicyEngine()),
                currentUser = CurrentUser { userId },
                conversations = RoomConversationVault(db.conversationDao(), clock),
            )
        }

        // Process #1 asks, then dies (its flow is dropped).
        val question = orchestrator().submit(UserInput("Show me one of my doctors")).take(2).toList().last() as TaskUpdate.NeedsAnswer
        assertEquals("Which doctor? Give me a last name.", question.question)
        val waiting = TaskStore(RoomTaskVault(db.negotiatorTaskDao())).get(question.taskId)!!
        assertEquals(TaskState.WAITING_FOR_USER, waiting.state)
        assertEquals(2, waiting.context.workflow!!.nextStep)

        // Process #2 recovers (a waiting task is not failed), restores the chat and finishes the workflow.
        val second = orchestrator()
        val history = second.history()
        assertEquals(question.taskId, history.waitingTaskId)
        assertEquals("Which doctor? Give me a last name.", history.waitingQuestion)
        assertEquals(listOf(true to "Show me one of my doctors", false to "Which doctor? Give me a last name."), history.turns.map { it.fromUser to it.text })

        val followed = async(start = CoroutineStart.UNDISPATCHED) { second.follow(question.taskId).toList() }
        second.respond(question.taskId, UserAnswer.Text("Okafor"))
        assertTrue(followed.await().last() is TaskUpdate.Completed)
        val done = TaskStore(RoomTaskVault(db.negotiatorTaskDao())).get(question.taskId)!!
        assertEquals(TaskState.COMPLETED, done.state)
        assertEquals("Dr. Marcus Okafor, cardiology, Lakeview Heart Center (sample), (555) 010-2002, okafor@sample-heart.test.", done.resultText)
        assertNull("Step outputs are not kept with the finished task", done.context.workflow)
        // Consent is checked again before the resumed steps read the vault: one audit row per run.
        val audit = db.coreDao().aiRequests(userId)
        assertEquals(2, audit.size)

        // Vault v8: the whole chat is in the history, the answer with its source line.
        val turns = db.conversationDao().recentTurns(userId, 10)
        assertEquals(4, turns.size)
        assertEquals("Okafor", turns[2].text)
        assertEquals("Processed on-device · source: your vault (1 doctor record)", turns[3].provenance)
        assertEquals("HEALTHCARE.LIST_DOCTORS", turns[3].intent_code)
        assertNull(second.history().waitingTaskId)

        // The execution log: what ran, under which audit row, never the data.
        val logged = db.conversationDao().executionsForTask(question.taskId)
        assertEquals(listOf("1 ASK_USER ASKED", "2 TOOL OK"), logged.map { "${it.step_no} ${it.step_type} ${it.status}" })
        assertEquals(1, logged[1].record_count)
        assertEquals("RULES", logged[0].router_source)
        assertNull("Router source isn't known after a restart", logged[1].router_source)
        assertEquals(audit.map { it.ai_request_id }.sorted(), logged.map { it.ai_request_id!! }.sorted())
        assertTrue(logged.none { it.toString().contains("Okafor") })

        assertEquals(4, second.clearHistory())
        assertTrue(second.history().turns.isEmpty())
    }

    // ---- Sample data ----

    @Test fun sample_data_is_added_once_and_removed_without_touching_real_records() = runTest {
        val samples = HealthSampleData(db, clock)
        db.clinicalDao().insertAllergy(AllergyEntity(user_id = userId, allergen = "Penicillin", reaction = "anaphylaxis", severity = AllergySeverity.SEVERE))

        assertEquals("4 doctors, 5 appointments, 4 medications, 3 allergies", samples.add(userId).toString())
        assertTrue(samples.hasSampleData(userId))
        assertNull("Adding twice does nothing", samples.add(userId))

        // The user's real penicillin allergy is kept; the sample one was skipped.
        assertEquals("anaphylaxis", db.clinicalDao().allergies(userId).single { it.allergen == "Penicillin" }.reaction)

        samples.remove(userId)
        assertFalse(samples.hasSampleData(userId))
        assertEquals(listOf("Penicillin"), db.clinicalDao().allergies(userId).map { it.allergen })
        assertTrue(db.clinicalDao().userMedications(userId).isEmpty())
        assertTrue(db.clinicalDao().userDoctors(userId).isEmpty())
        assertTrue(db.clinicalDao().reservations(userId).isEmpty())
    }

    // ---- The compiled tools and the seed files agree ----

    @Test fun every_healthcare_intent_has_a_workflow() {
        val seeded = TestSchema.real.all.filter { it.industry == Healthcare.NEXT_APPOINTMENT.industry }.map { it.key }.toSet()
        assertEquals(seeded, Healthcare.run { setOf(NEXT_APPOINTMENT, LIST_APPOINTMENTS, BOOK_APPOINTMENT, LIST_MEDICATIONS, LIST_ALLERGIES, LIST_DOCTORS) })
        for (key in seeded) {
            val intent = RealSeed.catalog.intent("HEALTHCARE.${key.name}")!!
            assertTrue(key.name, intent.workflowCode in RealSeed.catalog.workflows)
        }
    }

    /** Every agent's tools, as Hilt binds them in the app. */
    @Test fun the_seed_files_match_the_compiled_tools() {
        val all = tools.keys + BankingTools.all(RoomBankingVault(db.commerceDao()), clock).keys
        val issues = AgentCatalogValidator(toolImplKeys = all).validate(RealSeed.catalog)
        assertTrue("Unexpected issues:\n${issues.joinToString("\n")}", issues.isEmpty())
    }
}