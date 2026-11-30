package com.azaad.app.ai

import com.azaad.app.core.CommandParser
import com.azaad.app.core.CommandRouter
import com.azaad.app.core.ConversationManager
import com.azaad.app.core.ParseResult
import com.azaad.app.core.ResponsePolicyEngine
import com.azaad.app.core.SessionControlAction
import com.azaad.app.core.SessionState
import com.azaad.app.core.StateController
import com.azaad.app.execution.ExecutionQueue
import com.azaad.app.execution.TaskOrchestrator
import com.azaad.app.formfill.FormFillController
import com.azaad.app.runtime.InstructionSegmenter
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Validates the Azaad Voice Input Scenarios and AI Behaviour Framework:
 * - 4-layer AI prompting architecture (System, Context, Instruction, Execution Contract)
 * - 13 core AI behavioral principles
 * - Silent execution by default
 * - Multi-instruction segmentation without unnecessary AI calls
 * - Negation handling
 * - Consequential action safety
 */
class AzaadAiPromptFrameworkTest {

    private lateinit var stateController: StateController
    private lateinit var commandParser: CommandParser
    private lateinit var conversationManager: ConversationManager
    private lateinit var formFillController: FormFillController
    private lateinit var taskOrchestrator: TaskOrchestrator
    private lateinit var executionQueue: ExecutionQueue
    private lateinit var aiInterpreter: AICommandInterpreter
    private lateinit var responsePolicy: ResponsePolicyEngine
    private lateinit var instructionSegmenter: InstructionSegmenter
    private lateinit var commandRouter: CommandRouter
    private var lastSessionControl: SessionControlAction? = null

    @Before
    fun setUp() {
        stateController = StateController()
        commandParser = CommandParser()
        executionQueue = ExecutionQueue()
        conversationManager = ConversationManager(stateController, executionQueue)
        formFillController = mockk(relaxed = true)
        taskOrchestrator = mockk(relaxed = true)
        aiInterpreter = mockk(relaxed = true)
        responsePolicy = mockk(relaxed = true)
        instructionSegmenter = InstructionSegmenter()

        commandRouter = CommandRouter(
            stateController = stateController,
            commandParser = commandParser,
            conversationManager = conversationManager,
            formFillController = formFillController,
            taskOrchestrator = taskOrchestrator,
            executionQueue = executionQueue,
            aiCommandInterpreter = aiInterpreter,
            responsePolicy = responsePolicy,
            onSessionControl = { lastSessionControl = it },
            instructionSegmenter = instructionSegmenter,
        )
    }

    @Test
    fun `Layer 1 - System Prompt includes all 13 core behavioral sections`() {
        val prompt = AzaadAiPromptFramework.SYSTEM_PROMPT

        assertTrue(prompt.contains("## 1. Identity and responsibility"))
        assertTrue(prompt.contains("## 2. Primary behavioural principles"))
        assertTrue(prompt.contains("## 3. Voice interaction behaviour"))
        assertTrue(prompt.contains("## 4. Context interpretation"))
        assertTrue(prompt.contains("## 5. Natural-language understanding"))
        assertTrue(prompt.contains("## 6. Multi-instruction understanding"))
        assertTrue(prompt.contains("## 7. Contextual continuation"))
        assertTrue(prompt.contains("## 8. Target resolution"))
        assertTrue(prompt.contains("## 9. AI reasoning boundaries"))
        assertTrue(prompt.contains("## 10. Clarification policy"))
        assertTrue(prompt.contains("## 11. Safety and authorization"))
        assertTrue(prompt.contains("## 12. Speaking and response policy"))
        assertTrue(prompt.contains("## 13. Output discipline"))

        // Must enforce silent execution by default
        assertTrue(prompt.contains("Default to silent execution."))
        // Must reject conversational narration
        assertTrue(prompt.contains("You are not a general-purpose conversational chatbot."))
    }

    @Test
    fun `Layer 2 - Dynamic context snapshot serializes correctly`() {
        val contextJson = AzaadAiPromptFramework.buildContextPayload(
            transcript = "Search operating systems",
            activePackage = "com.android.chrome",
            screenGeneration = 42L,
            previousQuery = "software engineering",
            lastOperation = "LAUNCH_APPLICATION",
            taskObjective = "Research",
        )

        assertEquals("Search operating systems", contextJson["transcript"]?.toString()?.replace("\"", ""))
        assertEquals("com.android.chrome", contextJson["activePackage"]?.toString()?.replace("\"", ""))
        assertEquals("42", contextJson["screenGeneration"]?.toString())
        assertEquals("software engineering", contextJson["previousQuery"]?.toString()?.replace("\"", ""))
    }

    @Test
    fun `Scenario Group G - Compound multi-instruction executes sequentially without calling AI`() = runTest {
        stateController.setSessionState(SessionState.ACTIVE)
        every { taskOrchestrator.hasActiveOrPausedTask() } returns false

        // Spoken multi-instruction with "then"
        val input = "Open Chrome, then search for CNC machine shops in Toledo"
        commandRouter.routeTranscript(input)

        // Verifies AI was never called because both are deterministic local workflows!
        coVerify(exactly = 0) { aiInterpreter.interpret(any(), any()) }
        coVerify(exactly = 1) {
            taskOrchestrator.startWorkflows(
                goalEnglish = input,
                inputs = match { workflows ->
                    workflows.size == 2 &&
                        workflows[0].application == TargetApplication.CHROME &&
                        workflows[0].workflowId == WorkflowId.OPEN_APP &&
                        workflows[1].workflowId == WorkflowId.CHROME_SEARCH &&
                        workflows[1].literalPayload == "CNC machine shops in Toledo"
                },
            )
        }
    }

    @Test
    fun `Scenario Group H - Correction preserves active session without relaunching Chrome`() = runTest {
        stateController.setSessionState(SessionState.ACTIVE)
        stateController.update { it.copy(activePackage = "com.android.chrome") }
        every { taskOrchestrator.hasActiveOrPausedTask() } returns false

        // Correction to search
        val correction = "search software architecture"
        commandRouter.routeTranscript(correction)

        coVerify(exactly = 0) { aiInterpreter.interpret(any(), any()) }
        coVerify(exactly = 1) {
            taskOrchestrator.startWorkflows(
                goalEnglish = "Search Chrome for software architecture",
                inputs = match { workflows ->
                    workflows.size == 1 &&
                        workflows[0].workflowId == WorkflowId.CHROME_SEARCH &&
                        workflows[0].literalPayload == "software architecture"
                },
            )
        }
    }

    @Test
    fun `Scenario Group N - Negation does not trigger unintended action`() = runTest {
        stateController.setSessionState(SessionState.ACTIVE)
        every { taskOrchestrator.hasActiveOrPausedTask() } returns false

        val negated = "Don't open Chrome"
        val parsed = commandParser.parse(negated, null)

        assertFalse(parsed is ParseResult.LocalWorkflow)
    }

    @Test
    fun `Scenario Group P - Continuous voice session remains active after execution`() = runTest {
        stateController.setSessionState(SessionState.ACTIVE)
        every { taskOrchestrator.hasActiveOrPausedTask() } returns false

        commandRouter.routeTranscript("Open Chrome")

        // Voice session must remain ACTIVE (continuous listening, no automatic shutdown)
        assertEquals(SessionState.ACTIVE, stateController.state.value.sessionState)
    }
}
