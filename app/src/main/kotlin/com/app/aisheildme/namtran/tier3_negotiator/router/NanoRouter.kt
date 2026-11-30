package com.app.aisheildme.namtran.tier3_negotiator.router

import com.app.aisheildme.namtran.tier3_negotiator.llm.JsonGuard
import com.app.aisheildme.namtran.tier3_negotiator.llm.LlmResult
import com.app.aisheildme.namtran.tier3_negotiator.llm.LlmRuntime
import com.app.aisheildme.namtran.tier3_negotiator.llm.PromptTemplates
import javax.inject.Inject

/**
 * Second-stage router on Gemini Nano, used by [HybridRouter] only when the rules are unsure.
 * One model call at low temperature; if [JsonGuard] rejects the reply, one retry that includes the
 * error; then it gives up. It never throws: a failure comes back as [Outcome.route] = null with a
 * [Outcome.note] saying why.
 */
class NanoRouter(
    private val llm: LlmRuntime,
    private val timeoutMs: Long,
) {
    @Inject constructor(llm: LlmRuntime) : this(llm, TIMEOUT_MS)

    data class Outcome(val route: Route?, val note: String, val millis: Long, val attempts: Int)

    suspend fun route(text: String): Outcome {
        var totalMillis = 0L
        var prompt = PromptTemplates.routing(text)
        var lastError = ""

        for (attempt in 1..MAX_ATTEMPTS) {
            when (val result = llm.complete(prompt, TEMPERATURE, MAX_OUTPUT_TOKENS, timeoutMs)) {
                is LlmResult.Unavailable ->
                    return Outcome(null, "Gemini Nano not ready (${result.status})", totalMillis, attempt - 1)
                is LlmResult.TimedOut ->
                    return Outcome(null, "Gemini Nano timed out after ${result.millis} ms", totalMillis + result.millis, attempt)
                is LlmResult.Error ->
                    return Outcome(null, "Gemini Nano error: ${result.message}", totalMillis, attempt)
                is LlmResult.Text -> {
                    totalMillis += result.millis
                    when (val parsed = JsonGuard.parseRoute(result.text)) {
                        is JsonGuard.Result.Ok -> return Outcome(parsed.route, "Gemini Nano", totalMillis, attempt)
                        is JsonGuard.Result.Invalid -> {
                            lastError = parsed.error
                            prompt = PromptTemplates.routingRetry(text, result.text, parsed.error)
                        }
                    }
                }
            }
        }
        return Outcome(null, "Gemini Nano reply rejected twice: $lastError", totalMillis, MAX_ATTEMPTS)
    }

    companion object {
        const val TEMPERATURE = 0.1f
        const val MAX_OUTPUT_TOKENS = 96
        const val MAX_ATTEMPTS = 2

        /** Per call. Generous for a first call, which loads the model. */
        const val TIMEOUT_MS = 8_000L
    }
}
