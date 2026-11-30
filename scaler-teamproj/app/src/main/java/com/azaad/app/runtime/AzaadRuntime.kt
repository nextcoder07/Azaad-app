package com.azaad.app.runtime

import android.content.Context
import com.azaad.app.core.AzaadRuntimeState
import com.azaad.app.core.ResponsePolicyEngine
import com.azaad.app.core.SessionManager
import com.azaad.app.core.StateController
import com.azaad.app.data.auth.AuthRepository
import com.azaad.app.data.auth.LocalApiKeyStorage
import com.azaad.app.data.preferences.PreferencesRepository
import com.azaad.app.data.remote.ActivityRepository
import com.azaad.app.voice.TextToSpeechManager
import kotlinx.coroutines.flow.StateFlow

/**
 * Shared AzaadRuntime:
 * The single authoritative application-state and coordination layer accessed by
 * all three Android components:
 * 1. MainActivity (UI)
 * 2. VoiceSessionService (Microphone lifecycle)
 * 3. AzaadAccessibilityService (Window observation & actions)
 *
 * Encapsulates the four cooperating logical engines and the central InteractionCoordinator.
 */
class AzaadRuntime(
    val context: Context,
    val stateController: StateController,
    val screenIntelligence: ScreenIntelligenceEngine,
    val voiceProcessing: VoiceProcessingEngine,
    val understandingPlanning: UnderstandingPlanningEngine,
    val universalInteraction: UniversalInteractionEngine,
    val interactionCoordinator: InteractionCoordinator,
    val preferencesRepository: PreferencesRepository,
    val authRepository: AuthRepository,
    val activityRepository: ActivityRepository,
    val localApiKeyStorage: LocalApiKeyStorage,
    val ttsManager: TextToSpeechManager,
    val responsePolicy: ResponsePolicyEngine,
    val sessionManager: SessionManager,
    val agentOrchestrator: com.azaad.app.ai.agent.AgentOrchestrator? = null,
    val toolRegistry: com.azaad.app.ai.tools.AgentToolRegistry? = null,
    val personalization: com.azaad.app.personalization.PersonalizationEngine? = null,
) {
    val state: StateFlow<AzaadRuntimeState> = stateController.state
    val currentScreenContext: StateFlow<CurrentScreenContext> = screenIntelligence.currentScreenContext

    fun refreshReadiness() {
        sessionManager.refreshLocalReadiness()
    }
}
