package com.app.aisheildme.namtran.tier1_ui.feature.agent

import com.app.aisheildme.namtran.tier1_ui.feature.agent.AgentChatViewModel.Message
import com.app.aisheildme.namtran.tier3_negotiator.NegotiatorFacade
import com.app.aisheildme.namtran.tier3_negotiator.TaskSummary
import com.app.aisheildme.namtran.tier3_negotiator.TaskUpdate
import com.app.aisheildme.namtran.tier3_negotiator.UserAnswer
import com.app.aisheildme.namtran.tier3_negotiator.UserInput
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.consumeAsFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AgentChatViewModelTest {

    @Before fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())
    @After fun tearDown() = Dispatchers.resetMain()

    /** Replies to each question with a fixed answer. */
    private class AnsweringFacade(private val reply: (String) -> List<TaskUpdate>) : NegotiatorFacade {
        val asked = mutableListOf<String>()
        override fun submit(input: UserInput): Flow<TaskUpdate> = flow {
            asked += input.text
            reply(input.text).forEach { emit(it) }
        }
        override suspend fun respond(taskId: String, answer: UserAnswer) = Unit
        override fun tasks(): Flow<List<TaskSummary>> = emptyFlow()
    }

    @Test fun a_question_becomes_a_user_message_and_an_answer_with_its_source() = runTest {
        val facade = AnsweringFacade {
            listOf(
                TaskUpdate.Progress("t1", "Working on it…"),
                TaskUpdate.Completed("t1", "Your next appointment is Thursday.", "Processed on-device · source: your vault (1 appointment record)"),
            )
        }
        val vm = AgentChatViewModel(facade)

        vm.onInputChange("  When is my next appointment?  ")
        vm.send()

        val messages = vm.state.value.messages
        assertEquals(listOf("When is my next appointment?"), facade.asked)
        assertEquals("When is my next appointment?", (messages[0] as Message.FromUser).text)
        val answer = messages[1] as Message.FromAgent
        assertEquals("Your next appointment is Thursday.", answer.text)
        assertEquals("Processed on-device · source: your vault (1 appointment record)", answer.provenance)
        assertNull(vm.state.value.working)
        assertEquals("", vm.state.value.input)
    }

    @Test fun a_failure_is_shown_as_a_problem() = runTest {
        val vm = AgentChatViewModel(AnsweringFacade { listOf(TaskUpdate.Failed("t1", "Please sign in first.")) })
        vm.ask("What medications am I on?")
        assertEquals("Please sign in first.", (vm.state.value.messages.last() as Message.Problem).text)
        assertNull(vm.state.value.working)
    }

    @Test fun blank_input_is_ignored() = runTest {
        val facade = AnsweringFacade { emptyList() }
        val vm = AgentChatViewModel(facade)
        vm.onInputChange("   ")
        vm.send()
        assertTrue(facade.asked.isEmpty())
        assertTrue(vm.state.value.messages.isEmpty())
    }

    @Test fun when_a_task_asks_a_question_the_next_message_is_its_answer() = runTest {
        // The task asks "Which doctor?", waits, and finishes once it gets an answer.
        val updates = Channel<TaskUpdate>(Channel.UNLIMITED)
        val answers = mutableListOf<Pair<String, UserAnswer>>()
        val facade = object : NegotiatorFacade {
            override fun submit(input: UserInput): Flow<TaskUpdate> =
                updates.consumeAsFlow().transformWhile { emit(it); it !is TaskUpdate.Completed }
            override suspend fun respond(taskId: String, answer: UserAnswer) {
                answers += taskId to answer
                updates.send(TaskUpdate.Completed(taskId, "Your next visit with Dr. Patel is on Tuesday.", "Processed on-device"))
            }
            override fun tasks(): Flow<List<TaskSummary>> = emptyFlow()
        }
        val vm = AgentChatViewModel(facade)

        vm.ask("Book my next visit")
        updates.send(TaskUpdate.NeedsAnswer("t9", "Which doctor?"))
        assertEquals("t9", vm.state.value.waitingTaskId)
        assertEquals("Which doctor?", (vm.state.value.messages.last() as Message.FromAgent).text)

        vm.ask("Dr. Patel")
        assertEquals(listOf("t9" to UserAnswer.Text("Dr. Patel")), answers)
        assertEquals("Your next visit with Dr. Patel is on Tuesday.", (vm.state.value.messages.last() as Message.FromAgent).text)
        assertNull(vm.state.value.waitingTaskId)
        assertNull(vm.state.value.working)
    }
}
