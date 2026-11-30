package com.app.aisheildme.namtran.tier3_negotiator.llm

import com.app.aisheildme.namtran.tier2_vault.data.ai.OnDeviceAi
import com.app.aisheildme.namtran.tier2_vault.data.ai.OnDeviceAiStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton

/** What one model call produced. */
sealed interface LlmResult {
    data class Text(val text: String, val millis: Long) : LlmResult

    /** The model is not on the device or not downloaded yet; nothing was run. */
    data class Unavailable(val status: OnDeviceAiStatus) : LlmResult

    data class TimedOut(val millis: Long) : LlmResult

    data class Error(val message: String) : LlmResult
}

/**
 * Tier 3's view of the on-device model. Every call is bounded by a timeout and never starts a model
 * download, so a user's question never waits on one. Tests use a fake.
 */
interface LlmRuntime {
    suspend fun status(): OnDeviceAiStatus

    suspend fun complete(
        prompt: String,
        temperature: Float,
        maxOutputTokens: Int,
        timeoutMs: Long,
    ): LlmResult
}

/** [LlmRuntime] on Gemini Nano, through the app's existing [OnDeviceAi]. */
@Singleton
class NanoRuntime @Inject constructor(
    private val ai: OnDeviceAi,
) : LlmRuntime {

    override suspend fun status(): OnDeviceAiStatus = ai.status()

    override suspend fun complete(
        prompt: String,
        temperature: Float,
        maxOutputTokens: Int,
        timeoutMs: Long,
    ): LlmResult {
        val status = ai.status()
        if (status != OnDeviceAiStatus.Ready) return LlmResult.Unavailable(status)

        val started = System.nanoTime()
        fun elapsed() = (System.nanoTime() - started) / 1_000_000
        return try {
            val text = withTimeoutOrNull(timeoutMs) {
                withContext(Dispatchers.Default) {
                    ai.generate(prompt, temperature, maxOutputTokens, downloadIfNeeded = false)
                }
            }
            if (text == null) LlmResult.TimedOut(elapsed()) else LlmResult.Text(text, elapsed())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            LlmResult.Error(e.message ?: e.javaClass.simpleName)
        }
    }
}
