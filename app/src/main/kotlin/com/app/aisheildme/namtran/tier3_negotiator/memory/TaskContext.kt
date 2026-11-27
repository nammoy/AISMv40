package com.app.aisheildme.namtran.tier3_negotiator.memory

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/** Who said a line in a task's conversation. */
enum class Speaker { USER, ASSISTANT }

@Serializable
data class Turn(val speaker: Speaker, val text: String)

/**
 * The working memory of one task: the slots the router or the user filled in, intermediate results
 * of earlier steps, and the conversation so far. It is stored as JSON in `negotiator_task` and is
 * thrown away with the task; long-term facts belong in the vault, not here.
 */
@Serializable
data class TaskContext(
    val slots: Map<String, String> = emptyMap(),
    val results: Map<String, String> = emptyMap(),
    val turns: List<Turn> = emptyList(),
) {
    fun withSlots(more: Map<String, String>) = copy(slots = slots + more)
    fun withResult(key: String, value: String) = copy(results = results + (key to value))
    fun withTurn(speaker: Speaker, text: String) = copy(turns = (turns + Turn(speaker, text)).takeLast(MAX_TURNS))

    fun toJson(): String = json.encodeToString(serializer(), this)

    companion object {
        /** Gemini Nano has a small context window; older turns are dropped. */
        const val MAX_TURNS = 20

        private val json = Json { ignoreUnknownKeys = true }

        /** Unreadable or empty JSON gives an empty context rather than failing the task. */
        fun fromJson(text: String?): TaskContext =
            if (text.isNullOrBlank()) TaskContext()
            else try {
                json.decodeFromString(serializer(), text)
            } catch (e: SerializationException) {
                TaskContext()
            } catch (e: IllegalArgumentException) {
                TaskContext()
            }
    }
}
