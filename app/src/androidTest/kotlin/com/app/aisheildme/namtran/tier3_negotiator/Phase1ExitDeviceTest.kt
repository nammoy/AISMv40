package com.app.aisheildme.namtran.tier3_negotiator

import android.net.TrafficStats
import android.os.Process
import android.util.Log
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.app.aisheildme.namtran.MainActivity
import com.app.aisheildme.namtran.tier2_vault.data.ai.OnDeviceAi
import com.app.aisheildme.namtran.tier2_vault.data.ai.OnDeviceAiStatus
import com.app.aisheildme.namtran.tier2_vault.data.local.db.AppDatabase
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.IndividualUserEntity
import com.app.aisheildme.namtran.tier2_vault.dev.BankingSampleData
import com.app.aisheildme.namtran.tier2_vault.dev.HealthSampleData
import com.app.aisheildme.namtran.tier2_vault.gateway.RoomBankingVault
import com.app.aisheildme.namtran.tier2_vault.gateway.RoomHealthVault
import com.app.aisheildme.namtran.tier2_vault.gateway.RoomTaskVault
import com.app.aisheildme.namtran.tier2_vault.gateway.RoomVaultGateway
import com.app.aisheildme.namtran.tier3_negotiator.agents.banking.BankingTools
import com.app.aisheildme.namtran.tier3_negotiator.agents.healthcare.HealthTools
import com.app.aisheildme.namtran.tier3_negotiator.llm.NanoRuntime
import com.app.aisheildme.namtran.tier3_negotiator.orchestrator.CurrentUser
import com.app.aisheildme.namtran.tier3_negotiator.orchestrator.CatalogHandlerRegistry
import com.app.aisheildme.namtran.tier3_negotiator.orchestrator.Orchestrator
import com.app.aisheildme.namtran.tier3_negotiator.orchestrator.TaskEngine
import com.app.aisheildme.namtran.tier3_negotiator.orchestrator.TaskStore
import com.app.aisheildme.namtran.tier3_negotiator.orchestrator.UnsupportedRequestHandler
import com.app.aisheildme.namtran.tier3_negotiator.policy.PolicyEngine
import com.app.aisheildme.namtran.tier3_negotiator.policy.PolicyGate
import com.app.aisheildme.namtran.tier3_negotiator.router.DeviceSchema
import com.app.aisheildme.namtran.tier3_negotiator.router.NanoRouter
import com.app.aisheildme.namtran.tier3_negotiator.router.RouterHardPhrases
import com.app.aisheildme.namtran.tier3_negotiator.router.RouterPhraseSet
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Clock

/**
 * Phase 1 exit check, on the phone, with the real router (rules + Gemini Nano), the real
 * orchestrator, policy gate and Healthcare agent. It uses its own in-memory vault filled with
 * sample data, so the user's real vault is never touched.
 *
 * Exit criteria (docs/AISMv3_ARCHITECTURE.md, Phase 1):
 *  1. Routing accuracy >= 90% on the fixed phrase set (RouterDeviceAccuracyTest measures it in detail;
 *     here every phrase must also end in an answer).
 *  2. Every answer has an audit row: exactly one new ai_request_log row per question.
 *  3. Nothing leaves the device: the app sends 0 bytes over the network while answering.
 *
 * Results go to logcat:  adb logcat -s Phase1Exit
 */
@RunWith(AndroidJUnit4::class)
class Phase1ExitDeviceTest {

    /** Gemini Nano only answers apps that are on screen. */
    @get:Rule
    val activity = ActivityScenarioRule(MainActivity::class.java)

    private lateinit var db: AppDatabase
    private var userId = 0L

    @Before fun setUp() {
        runBlocking {
            db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), AppDatabase::class.java)
                .addCallback(AppDatabase.CreateCallback)
                .build()
            userId = db.coreDao().insertUser(IndividualUserEntity(first_name = "Exit", last_name = "Check"))
            HealthSampleData(db, Clock.systemDefaultZone()).add(userId)
            BankingSampleData(db, Clock.systemDefaultZone()).add(userId)
        }
    }

    @After fun tearDown() = db.close()

    @Test
    fun phase1ExitCriteria() = runBlocking {
        val ai = OnDeviceAi()
        val nanoStatus = ai.status()
        Log.i(TAG, "Gemini Nano status=$nanoStatus ${ai.diagnostics()}")

        val store = TaskStore(RoomTaskVault(db.negotiatorTaskDao()))
        val clock = Clock.systemDefaultZone()
        val orchestrator = Orchestrator(
            engine = TaskEngine(store),
            store = store,
            router = DeviceSchema.hybridRouter(NanoRouter(NanoRuntime(ai))),
            // The app's registry: the seed files' workflows on the compiled health (2.0c) and banking (2.1) tools.
            handlers = CatalogHandlerRegistry(
                { DeviceSchema.catalog },
                HealthTools.all(RoomHealthVault(db.clinicalDao()), clock) + BankingTools.all(RoomBankingVault(db.commerceDao()), clock),
                emptyMap(),
                UnsupportedRequestHandler(),
            ),
            gate = PolicyGate(RoomVaultGateway(db.coreDao()), PolicyEngine()),
            currentUser = CurrentUser { userId },
        )

        val questions = (RouterPhraseSet.phrases + RouterHardPhrases.phrases).map { it.text }
        // Let the app's own start-up (screens that still call the old server, see R.10) finish first,
        // so the network check below only covers the time the agent is answering.
        kotlinx.coroutines.delay(SETTLE_MS)
        val uid = Process.myUid()
        val txBefore = TrafficStats.getUidTxBytes(uid)
        val rxBefore = TrafficStats.getUidRxBytes(uid)

        var answered = 0
        var healthAnswers = 0
        val problems = mutableListOf<String>()
        for (question in questions) {
            val auditBefore = db.coreDao().aiRequests(userId).size
            val last = orchestrator.submit(UserInput(question)).toList().last()
            val auditAfter = db.coreDao().aiRequests(userId).size

            when (last) {
                is TaskUpdate.Completed -> {
                    answered++
                    if (last.provenance.contains("your vault")) healthAnswers++
                }
                else -> problems += "\"$question\" ended with $last"
            }
            if (auditAfter - auditBefore != 1) problems += "\"$question\" wrote ${auditAfter - auditBefore} audit rows"
            Log.i(TAG, "${if (last is TaskUpdate.Completed) "OK  " else "FAIL"} audit+${auditAfter - auditBefore} \"$question\" -> ${(last as? TaskUpdate.Completed)?.answer?.lineSequence()?.first()?.take(90) ?: last}")
        }

        val txBytes = TrafficStats.getUidTxBytes(uid) - txBefore
        val rxBytes = TrafficStats.getUidRxBytes(uid) - rxBefore
        Log.i(TAG, "questions=${questions.size} answered=$answered fromVault=$healthAnswers auditRows=${db.coreDao().aiRequests(userId).size}")
        Log.i(TAG, "network during the run: sent=$txBytes bytes received=$rxBytes bytes (TrafficStats for uid $uid)")
        problems.forEach { Log.w(TAG, "PROBLEM $it") }

        assertTrue("Problems:\n" + problems.joinToString("\n"), problems.isEmpty())
        assertEquals("Every question gets exactly one audit row", questions.size, db.coreDao().aiRequests(userId).size)
        assertTrue("Healthcare questions should be answered from the vault", healthAnswers > 0)
        if (txBytes >= 0) assertEquals("The app sent data over the network while answering", 0L, txBytes)
    }

    private companion object {
        const val TAG = "Phase1Exit"
        const val SETTLE_MS = 5_000L
    }
}
