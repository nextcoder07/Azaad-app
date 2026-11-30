package com.azaad.app.runtime

import com.azaad.app.accessibility.AccessibilityActionExecutor
import com.azaad.app.accessibility.ActionableElement
import com.azaad.app.accessibility.ActionableSnapshot
import com.azaad.app.accessibility.ExecutionOutcome
import com.azaad.app.accessibility.NodeFingerprint
import com.azaad.app.accessibility.NodeLocator
import com.azaad.app.accessibility.SnapshotManager
import com.azaad.app.adapters.AdapterRegistry
import com.azaad.app.adapters.ChromeAdapter
import com.azaad.app.ai.AICommandInterpreter
import com.azaad.app.ai.InterpretationOutcome
import com.azaad.app.core.AzaadErrorCode
import com.azaad.app.core.CommandParser
import com.azaad.app.core.MicState
import com.azaad.app.core.PendingConfirmation
import com.azaad.app.core.ResponsePolicyEngine
import com.azaad.app.core.SessionControlAction
import com.azaad.app.core.SessionState
import com.azaad.app.core.StateController
import com.azaad.app.core.TaskState
import com.azaad.app.execution.PostconditionVerifier
import com.azaad.app.execution.TaskOrchestrator
import com.azaad.app.voice.AudioCaptureEngine
import com.azaad.app.voice.AudioUploadQueue
import com.azaad.app.voice.SpeechSegmenter
import com.azaad.app.voice.TextToSpeechManager
import com.azaad.app.voice.VoiceActivityDetector
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Validates Azaad Level 1, Level 2, and Level 3 architectural acceptance criteria:
 * - Four cooperating logical engines
 * - Authoritative state coordination
 * - Fast deterministic path avoids AI
 * - Voice standby wake recognition
 * - Multi-instruction segmentation & sequential ordering
 * - Stale snapshot rejection before execution
 * - 3-tier app launch fallback
 * - Safe recovery on interruption (never blindly replay)
 */
class AzaadArchitectureLevelTest {

    private lateinit var stateController: StateController
    private lateinit var snapshotManager: SnapshotManager
    private lateinit var adapterRegistry: AdapterRegistry
    private lateinit var chromeAdapter: ChromeAdapter
    private lateinit var actionExecutor: AccessibilityActionExecutor
    private lateinit var postconditionVerifier: PostconditionVerifier
    private lateinit var taskOrchestrator: TaskOrchestrator
    private lateinit var commandParser: CommandParser
    private lateinit var aiCommandInterpreter: AICommandInterpreter
    private lateinit var responsePolicy: ResponsePolicyEngine
    private lateinit var ttsManager: TextToSpeechManager

    private lateinit var screenIntelligence: ScreenIntelligenceEngine
    private lateinit var understandingPlanning: UnderstandingPlanningEngine
    private lateinit var universalInteraction: UniversalInteractionEngine
    private lateinit var interactionCoordinator: InteractionCoordinator
    private lateinit var instructionSegmenter: InstructionSegmenter

    @Before
    fun setUp() {
        stateController = StateController()
        snapshotManager = mockk(relaxed = true)
        adapterRegistry = mockk(relaxed = true)
        chromeAdapter = mockk(relaxed = true)
        actionExecutor = mockk(relaxed = true)
        postconditionVerifier = mockk(relaxed = true)
        taskOrchestrator = mockk(relaxed = true)
        commandParser = CommandParser()
        aiCommandInterpreter = mockk(relaxed = true)
        ttsManager = mockk(relaxed = true)
        responsePolicy = ResponsePolicyEngine(ttsManager)

        instructionSegmenter = InstructionSegmenter()
        screenIntelligence = ScreenIntelligenceEngine(snapshotManager, adapterRegistry)
        understandingPlanning = UnderstandingPlanningEngine(commandParser, aiCommandInterpreter, instructionSegmenter)
        universalInteraction = UniversalInteractionEngine(
            actionExecutor,
            postconditionVerifier,
            snapshotManager,
            adapterRegistry,
            taskOrchestrator,
        )

        interactionCoordinator = InteractionCoordinator(
            stateController = stateController,
            screenIntelligence = screenIntelligence,
            understandingPlanning = understandingPlanning,
            universalInteraction = universalInteraction,
            taskOrchestrator = taskOrchestrator,
            responsePolicy = responsePolicy,
            onSessionControlRequested = { _ -> },
        )
    }

    @Test
    fun `Level 1 - SessionState includes all required voice session states`() {
        val states = SessionState.values().map { it.name }
        assertTrue(states.contains("INACTIVE"))
        assertTrue(states.contains("STARTING"))
        assertTrue(states.contains("ACTIVE"))
        assertTrue(states.contains("PAUSED"))
        assertTrue(states.contains("VOICE_STANDBY"))
        assertTrue(states.contains("INTERRUPTED"))
        assertTrue(states.contains("ENDED"))
    }

    @Test
    fun `Level 1 - Screen intelligence maintains context and increments generation event-driven`() {
        val snapshot1 = ActionableSnapshot(
            snapshotId = "s1",
            packageName = "com.android.chrome",
            timestampMs = 1000L,
            elements = listOf(
                ActionableElement(
                    candidateId = "c1",
                    role = "button",
                    accessibleName = "Search or type URL",
                    hint = null,
                    packageName = "com.android.chrome",
                    isClickable = true,
                    isLongClickable = false,
                    isEditable = true,
                    isEnabled = true,
                    isVisible = true,
                    isCheckable = false,
                    isChecked = null,
                    isScrollable = false,
                    isPassword = false,
                    supportedActions = setOf("ACTION_CLICK"),
                    locator = NodeLocator(
                        listOf(0),
                        NodeFingerprint(
                            className = "android.widget.EditText",
                            viewIdResourceName = null,
                            role = "edit",
                            accessibleName = "Search",
                            isEditable = true,
                            isClickable = true,
                            isScrollable = false,
                        ),
                    ),
                ),
            ),
        )

        val context1 = screenIntelligence.onScreenObserved("com.android.chrome", snapshot1)
        assertEquals(1L, context1.generation)
        assertEquals("com.android.chrome", context1.packageName)
        assertNotNull(context1.focusedField)
        assertEquals("Search or type URL", context1.focusedField?.accessibleName)

        val context2 = screenIntelligence.onScreenObserved("com.android.chrome", snapshot1)
        assertEquals(2L, context2.generation)
    }

    @Test
    fun `Level 1 and 2 - Deterministic commands use fast local path without calling AI`() = runBlocking {
        stateController.setSessionState(SessionState.ACTIVE)
        val transcript = FinalTranscript("Open Chrome")
        val screenContext = screenIntelligence.getCurrentContext()

        val plan = understandingPlanning.planInstruction(transcript, screenContext)
        assertEquals(PlanType.LOCAL_ACTION, plan.planType)
        assertTrue(plan.workflowInputs.isNotEmpty())

        // Verify AI interpreter was never called
        coVerify(exactly = 0) { aiCommandInterpreter.interpret(any(), any()) }
    }

    @Test
    fun `Level 2 - Multi-instruction segmentation extracts sequential operations`() {
        val input = "Open Chrome, search for CNC machine shops in Toledo, and open the second result"
        val segments = instructionSegmenter.segment(input)

        assertEquals(3, segments.size)
        assertEquals("Open Chrome", segments[0])
        assertEquals("search for CNC machine shops in Toledo", segments[1])
        assertEquals("open the second result", segments[2])
    }

    @Test
    fun `Level 2 - Negation is preserved and does not trigger action`() {
        val input = "Don't open Chrome"
        val segments = instructionSegmenter.segment(input)
        assertEquals(1, segments.size)
        assertEquals("Don't open Chrome", segments[0])

        val parsed = commandParser.parse(input, null)
        assertFalse(parsed is com.azaad.app.core.ParseResult.LocalWorkflow)
    }

    @Test
    fun `Level 1 and 2 - Voice standby command is recognized and handled locally`() {
        val action = commandParser.parseSessionControl("enter standby")
        assertEquals(SessionControlAction.ENTER_STANDBY, action)

        val wakeAction = commandParser.parseSessionControl("wake up")
        assertEquals(SessionControlAction.WAKE_FROM_STANDBY, wakeAction)
    }

    @Test
    fun `Level 1 - Universal interaction validates screen assumptions and rejects stale snapshot`() = runBlocking {
        val plan = IntentPlan(
            planId = "p1",
            transcript = "Click link",
            planType = PlanType.CONTEXTUAL_ACTION,
            targetAssumptions = ScreenAssumptions(
                screenGeneration = 1L,
                expectedPackage = "com.android.chrome",
            ),
        )

        // Screen changed to different package (Settings)
        val newScreen = CurrentScreenContext(
            generation = 2L,
            packageName = "com.android.settings",
        )

        var result: ActionResult? = null
        universalInteraction.executeIntentPlan(plan, newScreen) {
            result = it
        }

        assertNotNull(result)
        assertFalse(result!!.success)
        assertEquals(AzaadErrorCode.STALE_SNAPSHOT, result!!.failure?.code)
    }

    @Test
    fun `Level 1 - App switching performs 3-tier fallback when direct launch fails`() = runBlocking {
        every { chromeAdapter.launch() } returns false
        every { actionExecutor.performGlobalHome() } returns ExecutionOutcome.ActionAccepted
        every { snapshotManager.refreshSnapshot() } returns ActionableSnapshot(
            snapshotId = "launcher-s1",
            packageName = "com.android.launcher",
            timestampMs = 2000L,
            elements = listOf(
                ActionableElement(
                    candidateId = "c-chrome",
                    role = "button",
                    accessibleName = "Chrome",
                    hint = null,
                    packageName = "com.android.launcher",
                    isClickable = true,
                    isLongClickable = false,
                    isEditable = false,
                    isEnabled = true,
                    isVisible = true,
                    isCheckable = false,
                    isChecked = null,
                    isScrollable = false,
                    isPassword = false,
                    supportedActions = setOf("ACTION_CLICK"),
                    locator = NodeLocator(
                        listOf(1),
                        NodeFingerprint(
                            className = "android.widget.TextView",
                            viewIdResourceName = null,
                            role = "button",
                            accessibleName = "Chrome",
                            isEditable = false,
                            isClickable = true,
                            isScrollable = false,
                        ),
                    ),
                ),
            ),
        )
        every { actionExecutor.performClick(any(), any()) } returns ExecutionOutcome.ActionAccepted
        every { chromeAdapter.matchesPackage(any()) } returns true
        every { chromeAdapter.displayName } returns "Chrome"

        val outcome = universalInteraction.switchApplication(chromeAdapter, awaitVerificationMs = 10L)
        assertTrue(outcome is AppSwitchResult.Success)
        assertEquals("LAUNCHER_MEDIATED", (outcome as AppSwitchResult.Success).method)
    }

    @Test
    fun `Level 1 and 3 - Process interruption stops task cleanly without blindly replaying`() {
        stateController.setSessionState(SessionState.ACTIVE)
        stateController.setTaskState(TaskState.EXECUTING)

        interactionCoordinator.handleInterruption("Microphone audio lost")

        assertEquals(SessionState.INTERRUPTED, stateController.state.value.sessionState)
        assertEquals(MicState.INTERRUPTED, stateController.state.value.micState)
        assertEquals(AzaadErrorCode.TASK_INTERRUPTED, stateController.state.value.lastFailure?.code)
        // Task must not blindly resume consequential action
        assertFalse(stateController.state.value.lastFailure?.canResumePendingTask == true)
    }
}
