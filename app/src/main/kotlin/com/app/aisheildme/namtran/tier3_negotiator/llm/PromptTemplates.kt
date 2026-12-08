package com.app.aisheildme.namtran.tier3_negotiator.llm

import com.app.aisheildme.namtran.tier3_negotiator.config.CatalogExample
import com.app.aisheildme.namtran.tier3_negotiator.config.CatalogPrompt
import com.app.aisheildme.namtran.tier3_negotiator.router.IntentSchema
import com.app.aisheildme.namtran.tier3_negotiator.router.Route
import com.app.aisheildme.namtran.tier3_negotiator.router.Slot
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Builds the Gemini Nano routing prompts from the agent catalog (Phase 2, step 2.0b): the prompt
 * text is the `router.classify` / `router.retry` rows, the intent list and worked examples come
 * from the catalog, and the slot help from [Slot]. Prompts are short (Nano has a small context
 * window) and ask for one fixed JSON shape, which [JsonGuard] checks. The user's text is wrapped
 * in <message> tags and described as data to classify, never as instructions; no vault data goes
 * into a routing prompt.
 */
object PromptTemplates {

    /** Longest user message passed to the model; routing needs only the gist. */
    const val MAX_MESSAGE_CHARS = 400

    /** Longest part of a rejected reply quoted back in the retry prompt. */
    const val MAX_PREVIOUS_CHARS = 300

    const val CLASSIFY = "router.classify"
    const val RETRY = "router.retry"

    /** The placeholders each routing prompt must use, exactly (checked by the catalog validator). */
    val PLACEHOLDERS: Map<String, Set<String>> = mapOf(
        CLASSIFY to setOf("intent_lines", "slot_help", "examples", "user_text"),
        RETRY to setOf("routing_prompt", "error", "previous_reply"),
    )

    /** The active `router.classify` prompt, or null when the catalog has none. */
    fun classifyPrompt(schema: IntentSchema): CatalogPrompt? = schema.catalog.prompt(CLASSIFY)

    /** The active `router.retry` prompt, or null when the catalog has none. */
    fun retryPrompt(schema: IntentSchema): CatalogPrompt? = schema.catalog.prompt(RETRY)

    /**
     * The routing prompt for [message].
     * @throws IllegalStateException if the catalog has no routing prompt
     * @throws IllegalArgumentException if its placeholders don't match
     */
    fun routing(message: String, schema: IntentSchema): String {
        val prompt = checkNotNull(classifyPrompt(schema)) { "The agent config has no $CLASSIFY prompt" }
        return prompt.render(
            mapOf(
                "intent_lines" to intentLines(schema),
                "slot_help" to Slot.entries.filter { it.forModel }.joinToString("\n") { it.help },
                "examples" to examples(schema).joinToString("\n") { "\"${it.text}\" -> ${exampleJson(it, schema)}" },
                "user_text" to clean(message),
            ),
        )
    }

    /** A second attempt after [previousOutput] failed [JsonGuard] with [error]. Throws like [routing]. */
    fun routingRetry(message: String, previousOutput: String, error: String, schema: IntentSchema): String {
        val prompt = checkNotNull(retryPrompt(schema)) { "The agent config has no $RETRY prompt" }
        return prompt.render(
            mapOf(
                "routing_prompt" to routing(message, schema),
                "error" to error,
                "previous_reply" to previousOutput.take(MAX_PREVIOUS_CHARS),
            ),
        )
    }

    /** One line per intent: `NAME: meaning [slots: a, b]`. */
    private fun intentLines(schema: IntentSchema): String =
        schema.all.joinToString("\n") { spec ->
            val shown = spec.slots.filter { it.forModel }
            val slots = if (shown.isEmpty()) "" else " [slots: ${shown.joinToString { it.key }}]"
            "${spec.name}: ${spec.description}$slots"
        }

    /** Worked examples, in seed order, leaving out any whose intent the schema doesn't list (e.g. a switched-off agent). */
    private fun examples(schema: IntentSchema): List<CatalogExample> {
        val listed = schema.all.map { "${it.industry.name}.${it.name}" }.toSet()
        return schema.catalog.fewShot.filter { it.intentCode == null || it.intentCode in listed }
    }

    /** The answer a worked example shows, e.g. `{"intent":"TRACK_ORDER","slots":{},"confidence":0.85}`. */
    internal fun exampleJson(example: CatalogExample, schema: IntentSchema): String {
        val name = example.intentCode?.let { schema.catalog.intent(it)?.name } ?: Route.UNKNOWN_INTENT
        val slots = JsonObject(example.slots.mapValues { JsonPrimitive(it.value) })
        val confidence = example.confidence ?: 0f
        val number = if (confidence == confidence.toInt().toFloat()) confidence.toInt().toString() else confidence.toString()
        return """{"intent":"$name","slots":$slots,"confidence":$number}"""
    }

    /** Trims the message and removes anything that could close or reopen the message tags. */
    internal fun clean(message: String): String =
        message.replace(TAG, " ").trim().take(MAX_MESSAGE_CHARS)

    private val TAG = Regex("""</?\s*message\s*>""", RegexOption.IGNORE_CASE)
}
