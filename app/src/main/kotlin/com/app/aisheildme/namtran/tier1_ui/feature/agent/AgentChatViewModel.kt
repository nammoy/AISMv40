package com.app.aisheildme.namtran.tier1_ui.feature.agent

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.app.aisheildme.namtran.tier3_negotiator.NegotiatorFacade
import com.app.aisheildme.namtran.tier3_negotiator.TaskUpdate
import com.app.aisheildme.namtran.tier3_negotiator.UserAnswer
import com.app.aisheildme.namtran.tier3_negotiator.UserInput
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * The agent chat (Tier 1). Talks to Tier 3 only through [NegotiatorFacade]: each question starts a
 * task, and the task's updates become messages. If a task asks the user something, the next thing
 * the user types is sent to that task as the answer.
 */
@HiltViewModel
class AgentChatViewModel @Inject constructor(
    private val negotiator: NegotiatorFacade,
) : ViewModel() {

    sealed interface Message {
        val id: Long

        data class FromUser(override val id: Long, val text: String) : Message

        /** [provenance] says where the answer came from, e.g. "Processed on-device · source: your vault (2 records)". */
        data class FromAgent(override val id: Long, val text: String, val provenance: String?) : Message

        data class Problem(override val id: Long, val text: String) : Message
    }

    data class UiState(
        val input: String = "",
        val messages: List<Message> = emptyList(),
        /** Non-null while a task is working; the text to show ("Working on it…"). */
        val working: String? = null,
        /** The task waiting for the user's reply, if any. */
        val waitingTaskId: String? = null,
    ) {
        val canSend: Boolean get() = input.isNotBlank() && working == null
    }

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    private var nextId = 0L

    fun onInputChange(text: String) = _state.update { it.copy(input = text) }

    fun ask(text: String) {
        _state.update { it.copy(input = text) }
        send()
    }

    fun send() {
        val current = _state.value
        val text = current.input.trim()
        if (text.isEmpty() || current.working != null) return
        add(Message.FromUser(nextId++, text))
        _state.update { it.copy(input = "", working = WORKING) }

        val waiting = current.waitingTaskId
        viewModelScope.launch {
            try {
                if (waiting != null) {
                    // The original task's flow is still being collected; its next updates arrive there.
                    _state.update { it.copy(waitingTaskId = null) }
                    negotiator.respond(waiting, UserAnswer.Text(text))
                } else {
                    negotiator.submit(UserInput(text)).collect(::onUpdate)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                add(Message.Problem(nextId++, "Something went wrong. Please try again."))
                _state.update { it.copy(working = null) }
            }
        }
    }

    private fun onUpdate(update: TaskUpdate) {
        when (update) {
            is TaskUpdate.Progress -> _state.update { it.copy(working = update.message) }
            is TaskUpdate.NeedsAnswer -> {
                add(Message.FromAgent(nextId++, update.question, provenance = null))
                _state.update { it.copy(working = null, waitingTaskId = update.taskId) }
            }
            is TaskUpdate.NeedsApproval -> {
                // No agent asks for approval in Phase 1; the approval sheet arrives in Phase 2.
                add(Message.Problem(nextId++, "This needs your approval to share data, which isn't available yet."))
                _state.update { it.copy(working = null) }
            }
            is TaskUpdate.Completed -> {
                add(Message.FromAgent(nextId++, update.answer, update.provenance))
                _state.update { it.copy(working = null, waitingTaskId = null) }
            }
            is TaskUpdate.Failed -> {
                add(Message.Problem(nextId++, update.reason))
                _state.update { it.copy(working = null, waitingTaskId = null) }
            }
            is TaskUpdate.Cancelled -> _state.update { it.copy(working = null, waitingTaskId = null) }
        }
    }

    private fun add(message: Message) = _state.update { it.copy(messages = it.messages + message) }

    companion object {
        const val WORKING = "Working on it…"

        val SUGGESTIONS = listOf(
            "When is my next appointment?",
            "What medications am I on?",
            "Am I allergic to anything?",
            "Who are my doctors?",
            "Show my appointments this week",
        )
    }
}
