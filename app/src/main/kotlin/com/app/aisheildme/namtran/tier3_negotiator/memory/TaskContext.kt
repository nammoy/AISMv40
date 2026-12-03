package com.app.aisheildme.namtran.tier3_negotiator.memory

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/** Who said a line in a task's conversation. */
enum class Speaker { USER, ASSISTANT }

@Serializable
data class Turn(val speaker: Speaker, val text: String)

/** What a tool step produced last, for the answer's text and provenance line. */
@Serializable
data class ToolNote(val text: String, val records: Int, val noun: String)

/**
 * Where a running workflow is (step 2.0d). Saved with the task, so a workflow waiting for the user
 * (an ASK_USER or APPROVAL step) can carry on after the app was closed. Step outputs live here, not
 * in [TaskContext.results], so they are dropped with this when the workflow ends.
 */
@Serializable
data class WorkflowProgress(
    val workflowCode: String,
    /** The step to run next; null = the workflow has no more steps. */
    val nextStep: Int?,
    /** The ASK_USER or APPROVAL step whose reply the task is waiting for. */
    val waitingOn: Int? = null,
    /** Step outputs by output_key (tool text, the user's replies, model output). */
    val outputs: Map<String, String> = emptyMap(),
    /** Record counts of tool outputs by output_key, for conditions such as count(x) > 0. */
    val counts: Map<String, Int> = emptyMap(),
    /** Tool calls made so far in this task, by tool code (max_calls_per_task). */
    val calls: Map<String, Int> = emptyMap(),
    val lastTool: ToolNote? = null,
)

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
    /** The workflow in progress, if the task is part-way through one. */
    val workflow: WorkflowProgress? = null,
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
