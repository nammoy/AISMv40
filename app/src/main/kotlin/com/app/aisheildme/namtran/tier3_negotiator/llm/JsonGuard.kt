package com.app.aisheildme.namtran.tier3_negotiator.llm

import com.app.aisheildme.namtran.tier3_negotiator.router.Industry
import com.app.aisheildme.namtran.tier3_negotiator.router.IntentSchema
import com.app.aisheildme.namtran.tier3_negotiator.router.Route
import com.app.aisheildme.namtran.tier3_negotiator.router.Slot
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.floatOrNull

/**
 * Turns model output into a [Route] the given [IntentSchema] (built from the agent catalog) allows,
 * or says why it can't. The model's text is
 * untrusted: only the fixed fields are read, every value is checked, and anything else is ignored.
 *
 * Rejected (the caller may retry once): no JSON object, an intent the schema doesn't list, a
 * confidence outside 0..1. The industry always comes from the schema, never from the model.
 * Cleaned silently: slots the intent doesn't declare, a time_range outside the allowed values, a
 * doctor_name that isn't a plain surname. A missing confidence counts as [DEFAULT_CONFIDENCE].
 */
object JsonGuard {

    const val DEFAULT_CONFIDENCE = 0.6f

    sealed interface Result {
        data class Ok(val route: Route) : Result
        data class Invalid(val error: String) : Result
    }

    private val json = Json { isLenient = true; ignoreUnknownKeys = true }

    private val TIME_RANGES = setOf(
        "today", "tomorrow", "yesterday", "this_week", "next_week", "last_week",
        "this_month", "next_month", "last_month",
    )
    /** A specific day or month (router.CalendarDates). */
    private val CALENDAR = Regex("""date:(\d{4}-)?\d{2}-\d{2}|month:(\d{4}-)?\d{2}""")
    private val PURPOSES = setOf("business", "personal", "all")
    private val SURNAME = Regex("""[A-Za-z][A-Za-z'\-]{0,39}""")

    /**
     * "book appointment", "HEALTHCARE BOOK_APPOINTMENT" and "healthcare_book_appointment" all become
     * BOOK_APPOINTMENT: upper case, spaces and hyphens to underscores, and a leading industry name dropped
     * (small models often copy the industry into the intent).
     */
    internal fun normalizeIntent(raw: String, agents: Collection<Industry> = Industry.entries): String {
        var name = raw.trim().uppercase().replace(Regex("[\\s\\-]+"), "_")
        agents.firstOrNull { name.startsWith(it.name + "_") }?.let { name = name.removePrefix(it.name + "_") }
        return name
    }

    fun parseRoute(output: String, schema: IntentSchema): Result {
        val obj = extractObject(output) ?: return Result.Invalid("no JSON object found")

        val rawIntent = obj.string("intent") ?: return Result.Invalid("missing \"intent\"")
        val intent = normalizeIntent(rawIntent, schema.agents)
        if (intent == Route.UNKNOWN_INTENT) return Result.Ok(Route.UNKNOWN)

        // Intent names are unique across industries, so the intent decides the industry; any
        // "industry" field the model adds is ignored rather than trusted.
        val spec = schema.named(intent) ?: return Result.Invalid("\"$rawIntent\" is not one of the listed intents")
        val industry = spec.industry

        val confidence = when (val raw = obj["confidence"]) {
            null, JsonNull -> DEFAULT_CONFIDENCE
            is JsonPrimitive -> raw.floatOrNull ?: return Result.Invalid("confidence is not a number")
            else -> return Result.Invalid("confidence is not a number")
        }
        if (confidence !in 0f..1f) return Result.Invalid("confidence $confidence is outside 0..1")

        val slots = buildMap {
            val given = obj["slots"] as? JsonObject ?: JsonObject(emptyMap())
            for (slot in spec.slots) {
                val value = given.string(slot.key)?.trim().orEmpty()
                if (value.isNotEmpty() && isValidSlot(slot, value)) put(slot.key, normalizeSlot(slot, value))
            }
        }

        val route = Route(industry = industry, intent = intent, slots = slots, confidence = confidence)
        return if (schema.isValid(route)) Result.Ok(route) else Result.Invalid("route does not fit the schema")
    }

    /** The first balanced `{...}` in [text], parsed; tolerates code fences and prose around it. */
    internal fun extractObject(text: String): JsonObject? {
        var start = text.indexOf('{')
        while (start >= 0) {
            val end = matchingBrace(text, start)
            if (end > start) {
                val parsed = runCatching { json.parseToJsonElement(text.substring(start, end + 1)) }.getOrNull()
                if (parsed is JsonObject) return parsed
            }
            start = text.indexOf('{', start + 1)
        }
        return null
    }

    private fun matchingBrace(text: String, start: Int): Int {
        var depth = 0
        var inString = false
        var escaped = false
        for (i in start until text.length) {
            val c = text[i]
            when {
                escaped -> escaped = false
                c == '\\' && inString -> escaped = true
                c == '"' -> inString = !inString
                inString -> Unit
                c == '{' -> depth++
                c == '}' -> if (--depth == 0) return i
            }
        }
        return -1
    }

    private fun JsonObject.string(key: String): String? {
        val element: JsonElement = this[key] ?: return null
        if (element == JsonNull) return null
        val text = (element as? JsonPrimitive)?.contentOrNull ?: return null
        return text.takeUnless { it.equals("null", ignoreCase = true) || it.isBlank() }
    }

    private fun isValidSlot(slot: Slot, value: String): Boolean = when (slot) {
        Slot.TIME_RANGE -> value.lowercase().replace(' ', '_').let { it in TIME_RANGES || CALENDAR.matches(it) }
        Slot.DOCTOR_NAME -> SURNAME.matches(value.removePrefix("Dr. ").removePrefix("Dr ").trim())
        Slot.PURPOSE -> value.trim().lowercase() in PURPOSES
    }

    private fun normalizeSlot(slot: Slot, value: String): String = when (slot) {
        Slot.TIME_RANGE -> value.lowercase().replace(' ', '_')
        Slot.DOCTOR_NAME -> value.removePrefix("Dr. ").removePrefix("Dr ").trim()
            .replaceFirstChar { it.uppercaseChar() }
        Slot.PURPOSE -> value.trim().lowercase()
    }
}
