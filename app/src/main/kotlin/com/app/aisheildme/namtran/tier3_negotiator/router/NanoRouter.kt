package com.app.aisheildme.namtran.tier3_negotiator.router

import com.app.aisheildme.namtran.tier3_negotiator.llm.JsonGuard
import com.app.aisheildme.namtran.tier3_negotiator.llm.LlmResult
import com.app.aisheildme.namtran.tier3_negotiator.llm.LlmRuntime
import com.app.aisheildme.namtran.tier3_negotiator.llm.PromptTemplates
import javax.inject.Inject

/**
 * Second-stage router on Gemini Nano, used by [HybridRouter] only when the rules are unsure.
 * One model call; if [JsonGuard] rejects the reply, one retry that includes the error; then it
 * gives up. The prompts, temperature and output limit come from the agent catalog's routing
 * prompts. It never throws: a failure (including a missing or broken routing prompt) comes back as
 * [Outcome.route] = null with an [Outcome.note] saying why.
 */
class NanoRouter(
    private val llm: LlmRuntime,
    private val timeoutMs: Long,
) {
    @Inject constructor(llm: LlmRuntime) : this(llm, TIMEOUT_MS)

    data class Outcome(val route: Route?, val note: String, val millis: Long, val attempts: Int)

    suspend fun route(text: String, schema: IntentSchema): Outcome {
        val classify = PromptTemplates.classifyPrompt(schema)
            ?: return Outcome(null, "No routing prompt in the agent config", 0, 0)
        val retry = PromptTemplates.retryPrompt(schema) ?: classify

        var totalMillis = 0L
        var settings = classify
        var prompt = buildPrompt { PromptTemplates.routing(text, schema) }
            ?: return Outcome(null, "Routing prompt is broken in the agent config", 0, 0)
        var lastError = ""

        for (attempt in 1..MAX_ATTEMPTS) {
            when (val result = llm.complete(prompt, settings.temperature, settings.maxOutputTokens, timeoutMs)) {
                is LlmResult.Unavailable ->
                    return Outcome(null, "Gemini Nano not ready (${result.status})", totalMillis, attempt - 1)
                is LlmResult.TimedOut ->
                    return Outcome(null, "Gemini Nano timed out after ${result.millis} ms", totalMillis + result.millis, attempt)
                is LlmResult.Error ->
                    return Outcome(null, "Gemini Nano error: ${result.message}", totalMillis, attempt)
                is LlmResult.Text -> {
                    totalMillis += result.millis
                    when (val parsed = JsonGuard.parseRoute(result.text, schema)) {
                        is JsonGuard.Result.Ok -> return Outcome(parsed.route, "Gemini Nano", totalMillis, attempt)
                        is JsonGuard.Result.Invalid -> {
                            lastError = parsed.error
                            settings = retry
                            prompt = buildPrompt { PromptTemplates.routingRetry(text, result.text, parsed.error, schema) }
                                ?: return Outcome(null, "Retry prompt is broken in the agent config", totalMillis, attempt)
                        }
                    }
                }
            }
        }
        return Outcome(null, "Gemini Nano reply rejected twice: $lastError", totalMillis, MAX_ATTEMPTS)
    }

    /** A prompt from the catalog, or null if its template is missing or doesn't fit (the validator reports why). */
    private inline fun buildPrompt(build: () -> String): String? =
        try {
            build()
        } catch (e: IllegalStateException) {
            null
        } catch (e: IllegalArgumentException) {
            null
        }

    companion object {
        const val MAX_ATTEMPTS = 2

        /** Per call. Generous for a first call, which loads the model. */
        const val TIMEOUT_MS = 8_000L
    }
}
