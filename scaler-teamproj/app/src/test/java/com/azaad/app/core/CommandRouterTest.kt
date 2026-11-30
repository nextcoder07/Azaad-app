package com.azaad.app.core

import com.azaad.app.ai.AICommandInterpreter
import com.azaad.app.ai.InterpretationOutcome
import com.azaad.app.execution.ExecutionQueue
import com.azaad.app.execution.TaskOrchestrator
import com.azaad.app.formfill.FieldCategory
import com.azaad.app.formfill.FormFieldTarget
import com.azaad.app.formfill.FormFillController
import com.azaad.app.formfill.FormFillState
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class CommandRouterTest {
    private val stateController = StateController()
    private val parser = CommandParser()
    private val executionQueue = ExecutionQueue()
    private val conversationManager = ConversationManager(stateController, executionQueue)
    private val formFillController = mockk<FormFillController>(relaxed = true)
    private val taskOrchestrator = mockk<TaskOrchestrator>(relaxed = true)
    private val aiInterpreter = mockk<AICommandInterpreter>(relaxed = true)
    private val responsePolicy = mockk<ResponsePolicyEngine>(relaxed = true)
    private var lastSessionControl: SessionControlAction? = null

    private fun createRouter() = CommandRouter(
        stateController = stateController,
        commandParser = parser,
        conversationManager = conversationManager,
        formFillController = formFillController,
        taskOrchestrator = taskOrchestrator,
        executionQueue = executionQueue,
        aiCommandInterpreter = aiInterpreter,
        responsePolicy = responsePolicy,
        onSessionControl = { lastSessionControl = it },
    )

    @Test
    fun `session control overrides active form fill or confirmation`() = runTest {
        stateController.setSessionState(SessionState.ACTIVE)
        conversationManager.setPendingConfirmation(
            PendingConfirmation("c1", "Confirm?", "Send", "s1"),
        )
        val router = createRouter()
        router.routeTranscript("Stop listening")
        assertEquals(SessionControlAction.END_SESSION, lastSessionControl)
        coVerify(exactly = 0) { aiInterpreter.interpret(any(), any()) }
    }

    @Test
    fun `dictated name during form fill is never routed as command or AI`() = runTest {
        stateController.setSessionState(SessionState.ACTIVE)
        stateController.update {
            it.copy(
                activeFormFillState = FormFillState(
                    isActive = true,
                    awaitingDictation = true,
                    currentField = FormFieldTarget("c1", "s1", FieldCategory.FULL_NAME, "Full name"),
                ),
            )
        }
        val router = createRouter()
        router.routeTranscript("Open Chrome")
        verify(exactly = 1) { formFillController.onDictationReceived("Open Chrome") }
        coVerify(exactly = 0) { taskOrchestrator.startWorkflows(any(), any()) }
        coVerify(exactly = 0) { aiInterpreter.interpret(any(), any()) }
    }

    @Test
    fun `pending confirmation consumes yes and resumes orchestrator`() = runTest {
        stateController.setSessionState(SessionState.ACTIVE)
        conversationManager.setPendingConfirmation(
            PendingConfirmation("c1", "Send message?", "Send", "s1"),
        )
        val router = createRouter()
        router.routeTranscript("Yes")
        verify(exactly = 1) { taskOrchestrator.resumeAfterConfirmation(true) }
    }

    @Test
    fun `help question answers locally without calling AI`() = runTest {
        stateController.setSessionState(SessionState.ACTIVE)
        every { taskOrchestrator.isActivelyExecuting() } returns false
        val router = createRouter()
        router.routeTranscript("Why are passwords skipped?")
        coVerify(exactly = 0) { aiInterpreter.interpret(any(), any()) }
        verify(exactly = 1) { responsePolicy.speak(match { it.contains("passwords", ignoreCase = true) }) }
    }

    @Test
    fun `unfamiliar instruction invokes AI fallback once`() = runTest {
        stateController.setSessionState(SessionState.ACTIVE)
        every { taskOrchestrator.hasActiveOrPausedTask() } returns false
        coEvery { aiInterpreter.interpret(any(), any()) } returns
            InterpretationOutcome.NeedsClarification("Which tab?")
        val router = createRouter()
        router.routeTranscript("Open my browser and switch to GitHub, then open docs")
        coVerify(exactly = 1) { aiInterpreter.interpret(any(), any()) }
    }
}
