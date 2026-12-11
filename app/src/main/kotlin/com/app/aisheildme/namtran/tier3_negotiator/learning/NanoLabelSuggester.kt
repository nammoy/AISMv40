package com.app.aisheildme.namtran.tier3_negotiator.learning

import com.app.aisheildme.namtran.tier3_negotiator.llm.JsonGuard
import com.app.aisheildme.namtran.tier3_negotiator.llm.LlmResult
import com.app.aisheildme.namtran.tier3_negotiator.llm.LlmRuntime
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import javax.inject.Inject

/**
 * [LabelSuggester] on Gemini Nano (ML Kit GenAI Prompt API, on the phone). Nano is shown the label
 * names and numbered one-line descriptions and answers with a label name per number. Its reply is
 * untrusted: only names (or numbers) from the list are kept; anything else is dropped, so an item
 * simply stays unclassified. Nano never sees amounts' arithmetic or account numbers and never adds
 * anything up. When Nano isn't ready, nothing is suggested.
 */
class NanoLabelSuggester(
    private val llm: LlmRuntime,
    private val timeoutMs: Long,
) : LabelSuggester {
    @Inject constructor(llm: LlmRuntime) : this(llm, TIMEOUT_MS)

    override suspend fun suggest(task: String, options: List<LabelOption>, items: List<Pair<Long, String>>): Map<Long, String> {
        if (items.isEmpty() || options.isEmpty()) return emptyMap()
        val r = llm.complete(prompt(task, options, items), TEMPERATURE, MAX_OUTPUT_TOKENS, timeoutMs)
        val text = (r as? LlmResult.Text)?.text ?: return emptyMap()
        return parse(text, options, items)
    }

    companion object {
        /** Per call; the first call of a session loads the model. */
        const val TIMEOUT_MS = 15_000L
        const val TEMPERATURE = 0f
        const val MAX_OUTPUT_TOKENS = 256

        fun prompt(task: String, options: List<LabelOption>, items: List<Pair<Long, String>>): String = buildString {
            appendLine(task)
            appendLine()
            appendLine("Categories:")
            options.forEach { o -> appendLine("- ${o.name}" + if (o.hint.isNotBlank()) ": ${o.hint}" else "") }
            appendLine()
            appendLine("Transactions:")
            items.forEachIndexed { i, (_, line) -> appendLine("${i + 1}. $line") }
            appendLine()
            append("Answer with JSON only, one category name from the list for each number, like {\"1\": \"${options.first().name}\"}.")
        }

        /** Number -> label key, for numbers in range and names (or option numbers) on the list. */
        fun parse(text: String, options: List<LabelOption>, items: List<Pair<Long, String>>): Map<Long, String> {
            val obj = JsonGuard.extractObject(text) ?: return emptyMap()
            val byName = options.associateBy { it.name.trim().lowercase() }
            return buildMap {
                obj.forEach { (k, v) ->
                    val index = k.trim().removePrefix("#").toIntOrNull()?.minus(1) ?: return@forEach
                    val item = items.getOrNull(index) ?: return@forEach
                    val answer = (v as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase() ?: return@forEach
                    val option = byName[answer] ?: byName[answer.substringBefore(" (").trim()]
                    if (option != null) put(item.first, option.key)
                }
            }
        }
    }
}
