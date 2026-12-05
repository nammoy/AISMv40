package com.app.aisheildme.namtran.tier3_negotiator.fileimport

import android.util.Log
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.app.aisheildme.namtran.MainActivity
import com.app.aisheildme.namtran.tier2_vault.data.ai.OnDeviceAi
import com.app.aisheildme.namtran.tier2_vault.data.ai.OnDeviceAiStatus
import com.app.aisheildme.namtran.tier3_negotiator.llm.LlmResult
import com.app.aisheildme.namtran.tier3_negotiator.llm.LlmRuntime
import com.app.aisheildme.namtran.tier3_negotiator.llm.NanoRuntime
import com.app.aisheildme.namtran.tier4_vendor.csv.CsvBankFileReader
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The CSV layout advisor on the real Gemini Nano, with every prompt and reply logged:
 *
 *   adb logcat -s CsvLayoutAdvisor
 *
 * Skipped when Nano isn't ready. The app stays on screen (Nano refuses background calls).
 */
@RunWith(AndroidJUnit4::class)
class CsvLayoutAdvisorDeviceTest {

    @get:Rule
    val activity = ActivityScenarioRule(MainActivity::class.java)

    private val ai = OnDeviceAi()

    private class Logging(private val inner: LlmRuntime) : LlmRuntime by inner {
        override suspend fun complete(prompt: String, temperature: Float, maxOutputTokens: Int, timeoutMs: Long): LlmResult {
            Log.i(TAG, "PROMPT:\n$prompt")
            val r = inner.complete(prompt, temperature, maxOutputTokens, timeoutMs)
            Log.i(TAG, "REPLY: " + if (r is LlmResult.Text) "(${r.millis} ms)\n${r.text}" else r.toString())
            return r
        }
    }

    @Test
    fun unusualHeadersOnDevice() = runBlocking {
        val status = ai.status()
        assumeTrue("Gemini Nano is not ready ($status)", status == OnDeviceAiStatus.Ready)
        val f = CsvBankFileReader().open(UNUSUAL.toByteArray(), "demo-unusual-headers.csv", requireGuess = false)
        val s = CsvLayoutAdvisor(Logging(NanoRuntime(ai))).suggest(f)
        Log.i(TAG, "RESULT: ${s.source} ${s.note} ${s.millis} ms layout=${s.layout}")
        assertEquals(CsvLayoutAdvisor.Source.AI, s.source)
        assertEquals(6, f.check(s.layout!!).read)
    }

    private companion object {
        const val TAG = "CsvLayoutAdvisor"
        val UNUSUAL = """
            Booked On,Counterparty,Purpose,Outflow,Inflow,Saldo
            12/03/2026,GREEN BASKET MARKT,Groceries,42.10,,1958.75
            12/02/2026,CITY WATER UTILITY,Utilities,58.00,,2000.85
            12/01/2026,ACME CORP PAYROLL,Salary,,1500.00,2058.85
            11/30/2026,SUNRISE COFFEE,Eating out,6.25,,558.85
            11/29/2026,METRO TRANSIT,Travel,25.00,,565.10
            11/28/2026,BOOKNOOK,Shopping,18.40,,590.10
        """.trimIndent() + "\n"
    }
}
