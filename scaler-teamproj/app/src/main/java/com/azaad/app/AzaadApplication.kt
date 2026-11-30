package com.azaad.app

import android.app.Application
import android.content.Context
import com.azaad.app.accessibility.AccessibilityActionExecutor
import com.azaad.app.accessibility.ActionableSnapshotBuilder
import com.azaad.app.accessibility.NodeExtractor
import com.azaad.app.accessibility.ScreenObserver
import com.azaad.app.accessibility.SnapshotManager
import com.azaad.app.accessibility.TargetResolver
import com.azaad.app.adapters.AdapterRegistry
import com.azaad.app.adapters.ChromeAdapter
import com.azaad.app.adapters.FilesAdapter
import com.azaad.app.adapters.SettingsAdapter
import com.azaad.app.adapters.WhatsAppAdapter
import com.azaad.app.ai.DirectOpenAiCommandInterpreter
import com.azaad.app.ai.StructuredOutputValidator
import com.azaad.app.ai.WorkflowId
import com.azaad.app.core.CommandParser
import com.azaad.app.core.CommandRouter
import com.azaad.app.core.ConversationManager
import com.azaad.app.core.ResponsePolicyEngine
import com.azaad.app.core.SessionManager
import com.azaad.app.core.StateController
import com.azaad.app.data.auth.AuthRepository
import com.azaad.app.data.auth.KeystoreLocalApiKeyStorage
import com.azaad.app.data.auth.LocalApiKeyStorage
import com.azaad.app.data.auth.LocalAuthRepository
import com.azaad.app.data.preferences.LocalPreferencesRepository
import com.azaad.app.data.preferences.PreferencesRepository
import com.azaad.app.data.remote.ActivityRepository
import com.azaad.app.data.remote.LocalActivityRepository
import com.azaad.app.data.remote.OpenAiDirectApi
import com.azaad.app.execution.ActionPolicyEngine
import com.azaad.app.execution.ActionValidator
import com.azaad.app.execution.ExecutionQueue
import com.azaad.app.execution.PostconditionVerifier
import com.azaad.app.execution.TaskOrchestrator
import com.azaad.app.execution.TaskPlanBuilder
import com.azaad.app.formfill.FormFillController
import com.azaad.app.runtime.AzaadRuntime
import com.azaad.app.runtime.InteractionCoordinator
import com.azaad.app.runtime.ScreenIntelligenceEngine
import com.azaad.app.runtime.UnderstandingPlanningEngine
import com.azaad.app.runtime.UniversalInteractionEngine
import com.azaad.app.runtime.VoiceProcessingEngine
import com.azaad.app.security.SessionDataCleaner
import com.azaad.app.voice.AudioCaptureEngine
import com.azaad.app.voice.AudioUploadQueue
import com.azaad.app.voice.OpenAiSttProvider
import com.azaad.app.voice.SpeechSegmenter
import com.azaad.app.voice.TextToSpeechManager
import com.azaad.app.voice.VoiceActivityDetector
import com.azaad.app.workflows.ChromeBackWorkflow
import com.azaad.app.workflows.ChromeFindLinkWorkflow
import com.azaad.app.workflows.ChromeOpenLinkWorkflow
import com.azaad.app.workflows.ChromeOpenUrlWorkflow
import com.azaad.app.workflows.ChromeScrollWorkflow
import com.azaad.app.workflows.ChromeSearchWorkflow
import com.azaad.app.workflows.ChromeSelectTabWorkflow
import com.azaad.app.workflows.ChromeShowTabsWorkflow
import com.azaad.app.workflows.FilesRowWorkflow
import com.azaad.app.workflows.FormFillWorkflow
import com.azaad.app.workflows.OpenAppWorkflow
import com.azaad.app.workflows.SettingsNavigateWorkflow
import com.azaad.app.workflows.SettingsToggleWorkflow
import com.azaad.app.workflows.WhatsAppComposeWorkflow
import com.azaad.app.workflows.WhatsAppFindContactWorkflow
import com.azaad.app.workflows.WhatsAppOpenContactWorkflow
import com.azaad.app.workflows.WhatsAppSendWorkflow
import com.azaad.app.workflows.WorkflowRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class AppContainer(context: Context) {
    private val appContext = context.applicationContext
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val stateController = StateController()

    val localApiKeyStorage: LocalApiKeyStorage = KeystoreLocalApiKeyStorage(appContext)
    val openAiDirectApi = OpenAiDirectApi()

    val authRepository: AuthRepository = LocalAuthRepository(localApiKeyStorage)
    val preferencesRepository: PreferencesRepository = LocalPreferencesRepository(appContext)
    val activityRepository: ActivityRepository = LocalActivityRepository(appContext)

    val targetResolver = TargetResolver()
    val chromeAdapter = ChromeAdapter(appContext, targetResolver)
    val settingsAdapter = SettingsAdapter(appContext, targetResolver)
    val filesAdapter = FilesAdapter(appContext, targetResolver)
    val whatsAppAdapter = WhatsAppAdapter(appContext, targetResolver)
    val youtubeAdapter = com.azaad.app.adapters.YouTubeAdapter(appContext, targetResolver)
    val adapterRegistry = AdapterRegistry(
        chromeAdapter = chromeAdapter,
        settingsAdapter = settingsAdapter,
        filesAdapter = filesAdapter,
        whatsAppAdapter = whatsAppAdapter,
        youtubeAdapter = youtubeAdapter,
    )

    val nodeExtractor = NodeExtractor()
    val snapshotBuilder = ActionableSnapshotBuilder(nodeExtractor)
    val snapshotManager = SnapshotManager(snapshotBuilder, nodeExtractor)
    val screenObserver = ScreenObserver(stateController, snapshotManager, adapterRegistry)
    val actionExecutor = AccessibilityActionExecutor(snapshotManager)

    val ttsManager = TextToSpeechManager(appContext, stateController)
    val responsePolicy = ResponsePolicyEngine(ttsManager)

    val actionValidator = ActionValidator()
    val actionPolicyEngine = ActionPolicyEngine()
    val postconditionVerifier = PostconditionVerifier(screenObserver, snapshotManager)
    val executionQueue = ExecutionQueue()
    val conversationManager = ConversationManager(stateController, executionQueue)

    val formFillController = FormFillController(
        stateController = stateController,
        snapshotManager = snapshotManager,
        actionExecutor = actionExecutor,
        responsePolicy = responsePolicy,
        activityRepository = activityRepository,
    )

    private val chromeSearchWorkflow = ChromeSearchWorkflow(
        chromeAdapter,
        snapshotManager,
        actionValidator,
        actionExecutor,
        postconditionVerifier,
        youtubeAdapter,
    )
    private val chromeShowTabsWorkflow = ChromeShowTabsWorkflow(
        chromeAdapter,
        snapshotManager,
        actionExecutor,
        postconditionVerifier,
    )

    val workflowRegistry = WorkflowRegistry(
        listOf(
            OpenAppWorkflow(adapterRegistry, snapshotManager, postconditionVerifier),
            chromeSearchWorkflow,
            ChromeOpenUrlWorkflow(chromeSearchWorkflow),
            chromeShowTabsWorkflow,
            ChromeSelectTabWorkflow(
                chromeAdapter,
                snapshotManager,
                actionExecutor,
                postconditionVerifier,
                chromeShowTabsWorkflow,
            ),
            ChromeFindLinkWorkflow(chromeAdapter, snapshotManager),
            ChromeOpenLinkWorkflow(
                chromeAdapter,
                snapshotManager,
                actionValidator,
                actionExecutor,
                postconditionVerifier,
            ),
            ChromeScrollWorkflow(adapterRegistry, snapshotManager, actionExecutor, postconditionVerifier),
            ChromeBackWorkflow(snapshotManager, actionExecutor, postconditionVerifier),
            FormFillWorkflow(formFillController),
            SettingsNavigateWorkflow(
                settingsAdapter,
                snapshotManager,
                actionValidator,
                actionExecutor,
                postconditionVerifier,
            ),
            SettingsToggleWorkflow(
                settingsAdapter,
                snapshotManager,
                actionValidator,
                actionExecutor,
                postconditionVerifier,
            ),
            FilesRowWorkflow(
                WorkflowId.FILES_NAVIGATE,
                filesAdapter,
                snapshotManager,
                actionValidator,
                actionExecutor,
                postconditionVerifier,
            ),
            FilesRowWorkflow(
                WorkflowId.FILES_OPEN,
                filesAdapter,
                snapshotManager,
                actionValidator,
                actionExecutor,
                postconditionVerifier,
            ),
            WhatsAppFindContactWorkflow(whatsAppAdapter, snapshotManager, actionExecutor, postconditionVerifier),
            WhatsAppOpenContactWorkflow(
                whatsAppAdapter,
                snapshotManager,
                actionValidator,
                actionExecutor,
                postconditionVerifier,
            ),
            WhatsAppComposeWorkflow(whatsAppAdapter, snapshotManager, actionExecutor),
            WhatsAppSendWorkflow(
                whatsAppAdapter,
                snapshotManager,
                actionValidator,
                actionExecutor,
                postconditionVerifier,
            ),
        ),
    )

    val structuredOutputValidator = StructuredOutputValidator(workflowRegistry)
    val aiCommandInterpreter = DirectOpenAiCommandInterpreter(
        localApiKeyStorage = localApiKeyStorage,
        openAiDirectApi = openAiDirectApi,
        validator = structuredOutputValidator,
    )

    val taskPlanBuilder = TaskPlanBuilder(workflowRegistry, adapterRegistry)
    val taskOrchestrator = TaskOrchestrator(
        stateController = stateController,
        workflowRegistry = workflowRegistry,
        adapterRegistry = adapterRegistry,
        preferencesRepository = preferencesRepository,
        planBuilder = taskPlanBuilder,
        actionPolicyEngine = actionPolicyEngine,
        conversationManager = conversationManager,
        responsePolicy = responsePolicy,
        executionQueue = executionQueue,
        activityRepository = activityRepository,
    )

    val focusAndScrollController = com.azaad.app.accessibility.FocusAndScrollController(
        snapshotManager = snapshotManager,
        targetResolver = targetResolver,
        actionExecutor = actionExecutor,
        nodeExtractor = nodeExtractor,
        responsePolicy = responsePolicy,
    )

    val protectedCommandParser = com.azaad.app.core.ProtectedCommandParser()
    val contextEngine = com.azaad.app.context.ContextEngine()
    val screenContentExtractor = com.azaad.app.retrieval.ScreenContentExtractor()
    val promptAssembler = com.azaad.app.ai.PromptAssembler(appContext)
    val onDeviceSttProvider = com.azaad.app.voice.OnDeviceSttProvider(appContext)

    @Volatile
    var allowRemoteSttOnProtected: Boolean = true

    val commandParser = CommandParser()

    lateinit var sessionManager: SessionManager
        private set

    lateinit var commandRouter: CommandRouter
        private set

    val sttProvider = OpenAiSttProvider(localApiKeyStorage, openAiDirectApi)
    val audioUploadQueue: AudioUploadQueue = AudioUploadQueue(
        stateController = stateController,
        speechRecognitionProvider = sttProvider,
        onTranscriptReady = { transcript ->
            voiceProcessingEngine.onSttTranscriptProduced(transcript)
            appScope.launch { sessionManager.onTranscriptFromQueue(transcript) }
        },
        onSttFailure = { failure ->
            stateController.setLastFailure(failure)
            if (failure.code == com.azaad.app.core.AzaadErrorCode.OPENAI_CONFIGURATION_MISSING) {
                responsePolicy.speak(failure.message)
            } else {
                responsePolicy.speakSttFailed()
            }
        },
        onQueueFullRejected = {
            if (!ttsManager.isCurrentlySpeaking()) {
                responsePolicy.speakQueueFull()
            }
        },
        preSttRouteCheck = {
            val snap = snapshotManager.getCurrentOrBuild()
            val sec = com.azaad.app.security.SecurityClassifier.classifyScreen(
                packageName = snap?.packageName ?: stateController.state.value.activePackage,
                snapshot = snap,
            )
            com.azaad.app.security.DataTransmissionGuard.resolveSttRoute(
                securityContext = sec,
                onDeviceSttAvailable = onDeviceSttProvider.isAvailable(),
                allowRemoteSttOnProtected = allowRemoteSttOnProtected,
            )
        },
        onProtectedAudioBlocked = {
            responsePolicy.speak("Protected screen. Remote speech recognition blocked.")
        },
    )

    val vad: VoiceActivityDetector = VoiceActivityDetector()
    val speechSegmenter: SpeechSegmenter = SpeechSegmenter(
        stateController = stateController,
        vad = vad,
        onSegmentReady = { wavBytes, _ ->
            audioUploadQueue.enqueue(wavBytes)
        },
    )

    val voiceProcessingEngine: VoiceProcessingEngine = VoiceProcessingEngine(
        stateController = stateController,
        speechSegmenter = speechSegmenter,
        onFinalTranscriptReady = { _ ->
            // Transcripts emitted to voiceProcessingEngine.transcripts SharedFlow
        },
        onWakePhraseDetected = {
            sessionManager.wakeFromStandby()
        },
    )

    val audioCaptureEngine: AudioCaptureEngine = AudioCaptureEngine(
        context = context,
        onPcmFrame16k = { samples, length -> voiceProcessingEngine.onPcmAudioFrame(samples, length) },
        onCaptureInterrupted = { reason ->
            appScope.launch { sessionManager.handleMicrophoneInterruption(reason) }
        },
    )

    init {
        // Allow user to speak while AI is talking when headset mic is connected (barge-in).
        // Headset mic won't pick up earphone speaker output, so no echo loop risk.
        ttsManager.isHeadsetMicActive = { audioCaptureEngine.activeInputDevice != "built-in mic" }
        speechSegmenter.onBargeIn = {
            if (ttsManager.isCurrentlySpeaking()) {
                ttsManager.stopSpeaking()
            }
        }
    }

    val sessionDataCleaner = SessionDataCleaner(
        stateController = stateController,
        conversationManager = conversationManager,
        snapshotManager = snapshotManager,
        audioUploadQueue = audioUploadQueue,
    )

    // Four Logical Engines (Level 1 Architecture)
    val screenIntelligenceEngine = ScreenIntelligenceEngine(
        snapshotManager = snapshotManager,
        adapterRegistry = adapterRegistry,
    )

    val understandingPlanningEngine = UnderstandingPlanningEngine(
        commandParser = commandParser,
        aiCommandInterpreter = aiCommandInterpreter,
    )

    val universalInteractionEngine = UniversalInteractionEngine(
        actionExecutor = actionExecutor,
        postconditionVerifier = postconditionVerifier,
        snapshotManager = snapshotManager,
        adapterRegistry = adapterRegistry,
        taskOrchestrator = taskOrchestrator,
    )

    val personalizationEngine = com.azaad.app.personalization.PersonalizationEngine(preferencesRepository)

    val applicationKnowledgeRepository = com.azaad.app.knowledge.ApplicationKnowledgeRepository(appContext)
    val visualGroundingEngine = com.azaad.app.accessibility.VisualGroundingEngine()
    val elementGroundingEngine = com.azaad.app.accessibility.ElementGroundingEngine(
        knowledgeRepo = applicationKnowledgeRepository,
        visualGrounding = visualGroundingEngine,
    )

    val agentToolRegistry = com.azaad.app.ai.tools.AgentToolRegistry(
        listOf(
            com.azaad.app.ai.tools.LaunchAppTool(adapterRegistry, snapshotManager, appContext),
            com.azaad.app.ai.tools.SearchChromeTool(snapshotManager, workflowRegistry),
            com.azaad.app.ai.tools.GetScreenSnapshotTool(snapshotManager),
            com.azaad.app.ai.tools.FindAndTapTool(
                snapshotManager = snapshotManager,
                actionExecutor = actionExecutor,
                groundingEngine = elementGroundingEngine,
                foregroundResolver = screenObserver.foregroundResolver,
            ),
            com.azaad.app.ai.tools.TapElementTool(snapshotManager, actionExecutor),
            com.azaad.app.ai.tools.TypeTextTool(snapshotManager, actionExecutor),
            com.azaad.app.ai.tools.ScrollScreenTool(snapshotManager, actionExecutor),
            com.azaad.app.ai.tools.PressBackTool(actionExecutor),
            com.azaad.app.ai.tools.PressHomeTool(actionExecutor),
            com.azaad.app.ai.tools.ReadScreenContentTool(snapshotManager, screenContentExtractor),
        ),
    )

    val agentToolDispatcher = com.azaad.app.ai.tools.AgentToolDispatcher(agentToolRegistry)

    val openAiProvider: com.azaad.app.ai.provider.AIProvider = com.azaad.app.ai.provider.OpenAIProvider(localApiKeyStorage)

    val agentOrchestrator = com.azaad.app.ai.agent.AgentOrchestrator(
        aiProvider = openAiProvider,
        toolRegistry = agentToolRegistry,
        toolDispatcher = agentToolDispatcher,
        screenIntelligence = screenIntelligenceEngine,
        snapshotManager = snapshotManager,
        contextEngine = contextEngine,
        promptAssembler = promptAssembler,
        focusAndScrollController = focusAndScrollController,
    )

    lateinit var interactionCoordinator: InteractionCoordinator
        private set

    lateinit var runtime: AzaadRuntime
        private set

    init {
        screenObserver.onPackageChanged = { pkg ->
            focusAndScrollController.clearForPackageChange(pkg)
        }

        commandRouter = CommandRouter(
            stateController = stateController,
            commandParser = commandParser,
            conversationManager = conversationManager,
            formFillController = formFillController,
            taskOrchestrator = taskOrchestrator,
            executionQueue = executionQueue,
            aiCommandInterpreter = aiCommandInterpreter,
            responsePolicy = responsePolicy,
            onSessionControl = { action -> sessionManager.handleSessionControl(action) },
            activityRepository = activityRepository,
            enforceScreenSecurityGate = true,
            protectedCommandParser = protectedCommandParser,
            focusAndScrollController = focusAndScrollController,
            snapshotManager = snapshotManager,
            contextEngine = contextEngine,
            screenIntelligence = screenIntelligenceEngine,
            agentOrchestrator = agentOrchestrator,
        )

        sessionManager = SessionManager(
            context = appContext,
            stateController = stateController,
            authRepository = authRepository,
            localApiKeyStorage = localApiKeyStorage,
            preferencesRepository = preferencesRepository,
            activityRepository = activityRepository,
            openAiDirectApi = openAiDirectApi,
            audioCaptureEngine = audioCaptureEngine,
            speechSegmenter = speechSegmenter,
            audioUploadQueue = audioUploadQueue,
            ttsManager = ttsManager,
            responsePolicy = responsePolicy,
            taskOrchestrator = taskOrchestrator,
            sessionDataCleaner = sessionDataCleaner,
            commandRouter = commandRouter,
            focusAndScrollController = focusAndScrollController,
            contextEngine = contextEngine,
            agentOrchestrator = agentOrchestrator,
        )

        interactionCoordinator = InteractionCoordinator(
            stateController = stateController,
            screenIntelligence = screenIntelligenceEngine,
            understandingPlanning = understandingPlanningEngine,
            universalInteraction = universalInteractionEngine,
            taskOrchestrator = taskOrchestrator,
            responsePolicy = responsePolicy,
            onSessionControlRequested = { action -> sessionManager.handleSessionControl(action) },
        )

        runtime = AzaadRuntime(
            context = appContext,
            stateController = stateController,
            screenIntelligence = screenIntelligenceEngine,
            voiceProcessing = voiceProcessingEngine,
            understandingPlanning = understandingPlanningEngine,
            universalInteraction = universalInteractionEngine,
            interactionCoordinator = interactionCoordinator,
            preferencesRepository = preferencesRepository,
            authRepository = authRepository,
            activityRepository = activityRepository,
            localApiKeyStorage = localApiKeyStorage,
            ttsManager = ttsManager,
            responsePolicy = responsePolicy,
            sessionManager = sessionManager,
            agentOrchestrator = agentOrchestrator,
            toolRegistry = agentToolRegistry,
            personalization = personalizationEngine,
        )
    }

    fun refreshSystemReadiness() {
        sessionManager.refreshLocalReadiness()
    }
}

class AzaadApplication : Application() {
    lateinit var container: AppContainer
        private set

    val runtime: AzaadRuntime
        get() = container.runtime

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        container.ttsManager.initialize()
        container.refreshSystemReadiness()

        appScope.launch {
            container.authRepository.restoreSession()
            container.activityRepository.refreshRecentEvents()
            container.refreshSystemReadiness()
        }

        appScope.launch {
            container.preferencesRepository.preferencesFlow.collect { prefs ->
                container.speechSegmenter.updateSilenceThresholdMs(prefs.silenceThresholdMs)
                container.responsePolicy.spokenFeedbackEnabled = prefs.spokenFeedback
                container.ttsManager.configure(prefs.ttsSpeed, prefs.ttsVoiceName)
                container.allowRemoteSttOnProtected = prefs.allowRemoteSttOnProtected
            }
        }
    }

    override fun onTerminate() {
        container.ttsManager.shutdown()
        super.onTerminate()
    }
}
