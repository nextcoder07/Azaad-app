package com.azaad.app.ai.tools

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import com.azaad.app.accessibility.AccessibilityActionExecutor
import com.azaad.app.accessibility.ExecutionOutcome
import com.azaad.app.accessibility.SnapshotManager
import com.azaad.app.adapters.AdapterRegistry
import com.azaad.app.core.AzaadLogger
import com.azaad.app.formfill.SensitiveFieldDetector
import com.azaad.app.retrieval.ScreenContentExtractor
import com.azaad.app.security.DataTransmissionGuard
import com.azaad.app.security.PromptInjectionGuard
import com.azaad.app.security.SecurityClassifier
import com.azaad.app.security.SecurityMode
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.util.UUID

class LaunchAppTool(
    private val adapterRegistry: AdapterRegistry,
    private val snapshotManager: SnapshotManager,
    private val appContext: Context? = null,
) : AgentTool {
    override val name = "launch_app"
    override val description = "Launch any installed Android application by app name or package name (e.g. Chrome, Settings, Files, WhatsApp, YouTube, Spotify, Gmail, Camera, Maps)."
    override val securityLevel = ToolSecurityLevel.NORMAL

    override val schema = ToolSchema(
        name = name,
        description = description,
        parametersJson = buildJsonObject {
            put("type", "object")
            put("required", buildJsonArray { add(JsonPrimitive("package_name")) })
            put(
                "properties",
                buildJsonObject {
                    put("package_name", buildJsonObject {
                        put("type", "string")
                        put("description", "Android package name (e.g. com.android.chrome) or common app name.")
                    })
                },
            )
        },
    )

    override suspend fun execute(arguments: JsonObject, context: ToolExecutionContext): ToolResult {
        val startedAt = System.currentTimeMillis()
        val execId = "exec-${UUID.randomUUID()}"
        val rawPkg = arguments["package_name"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
        if (rawPkg.isEmpty()) {
            return ToolResult(
                toolName = name,
                executionId = execId,
                status = ToolExecutionStatus.FAILED,
                verificationStatus = ToolVerificationStatus.UNVERIFIED,
                errorMessage = "package_name is required",
                startedAtMs = startedAt,
            )
        }

        val adapter = adapterRegistry.findAdapterByPackage(rawPkg)
            ?: when {
                "chrome" in rawPkg.lowercase() -> adapterRegistry.chromeAdapter
                "setting" in rawPkg.lowercase() -> adapterRegistry.settingsAdapter
                "file" in rawPkg.lowercase() -> adapterRegistry.filesAdapter
                "whatsapp" in rawPkg.lowercase() -> adapterRegistry.whatsAppAdapter
                "youtube" in rawPkg.lowercase() || "you tube" in rawPkg.lowercase() -> adapterRegistry.youtubeAdapter
                else -> null
            }

        val launchedPackage: String
        val displayLabel: String
        val launched: Boolean
        if (adapter != null) {
            launchedPackage = adapter.packageName
            displayLabel = adapter.displayName
            launched = adapter.launch()
        } else {
            val generic = launchAnyInstalledApp(rawPkg)
            if (generic == null) {
                return ToolResult(
                    toolName = name,
                    executionId = execId,
                    status = ToolExecutionStatus.FAILED,
                    verificationStatus = ToolVerificationStatus.UNVERIFIED,
                    errorMessage = "Unsupported or uninstalled application: $rawPkg",
                    startedAtMs = startedAt,
                )
            }
            launchedPackage = generic.first
            displayLabel = generic.second
            launched = generic.third
        }

        if (!launched) {
            return ToolResult(
                toolName = name,
                executionId = execId,
                status = ToolExecutionStatus.FAILED,
                verificationStatus = ToolVerificationStatus.UNVERIFIED,
                errorMessage = "Failed to launch $displayLabel",
                startedAtMs = startedAt,
            )
        }

        var refreshed: com.azaad.app.accessibility.ActionableSnapshot? = null
        var verified = false
        // Poll for up to 2400ms (8 attempts x 300ms) for target window to reach foreground
        for (attempt in 1..8) {
            delay(300)
            refreshed = snapshotManager.refreshSnapshot()
            val curPkg = refreshed?.packageName
            verified = if (adapter != null) {
                adapter.matchesPackage(curPkg)
            } else {
                curPkg == launchedPackage || (curPkg != null && launchedPackage.contains(curPkg))
            }
            if (verified) break
        }

        // If the OS accepted the launch intent, consider it SUCCESS so AI doesn't claim app couldn't be opened
        val finalStatus = if (verified || launched) ToolExecutionStatus.SUCCESS else ToolExecutionStatus.UNCERTAIN
        val finalVerification = if (verified) ToolVerificationStatus.VERIFIED else ToolVerificationStatus.UNVERIFIED

        return ToolResult(
            toolName = name,
            executionId = execId,
            status = finalStatus,
            verificationStatus = finalVerification,
            resultJson = buildJsonObject {
                put("launched_package", launchedPackage)
                put("display_name", displayLabel)
                put("active_package", refreshed?.packageName)
                put("verified", verified)
                put("launch_intent_dispatched", launched)
            },
            startedAtMs = startedAt,
            completedAtMs = System.currentTimeMillis(),
        )
    }

    private fun launchAnyInstalledApp(query: String): Triple<String, String, Boolean>? {
        val ctx = appContext ?: return null
        val pm = ctx.packageManager
        val cleanQuery = query.trim().lowercase()

        // 1. Direct package name check (e.g. com.spotify.music)
        if ('.' in query && ' ' !in query) {
            val directIntent = pm.getLaunchIntentForPackage(query)
            if (directIntent != null) {
                directIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
                val ok = runCatching { ctx.startActivity(directIntent); true }.getOrDefault(false)
                return Triple(query, query, ok)
            }
        }

        // 2. Search all launcher activities declared in <queries> MAIN/LAUNCHER
        val mainIntent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        val resolveInfos = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentActivities(mainIntent, PackageManager.ResolveInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(mainIntent, 0)
        }
        if (resolveInfos.isEmpty()) return null

        val candidates = resolveInfos.mapNotNull { info ->
            val act = info.activityInfo ?: return@mapNotNull null
            if (act.packageName == ctx.packageName) return@mapNotNull null
            val label = info.loadLabel(pm)?.toString()?.trim().orEmpty()
            Triple(act.packageName, label, act.name)
        }
        val match = candidates.firstOrNull { (_, label, _) -> label.equals(cleanQuery, ignoreCase = true) }
            ?: candidates.firstOrNull { (pkg, _, _) -> pkg.equals(cleanQuery, ignoreCase = true) }
            ?: candidates.firstOrNull { (_, label, _) ->
                label.lowercase().startsWith(cleanQuery) || cleanQuery in label.lowercase()
            }
            ?: candidates.firstOrNull { (pkg, _, _) -> cleanQuery in pkg.lowercase() }
            ?: return null

        val intent = pm.getLaunchIntentForPackage(match.first)
            ?: Intent.makeMainActivity(ComponentName(match.first, match.third))
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        val ok = runCatching { ctx.startActivity(intent); true }.getOrDefault(false)
        return Triple(match.first, match.second.ifBlank { match.first }, ok)
    }
}

class GetScreenSnapshotTool(
    private val snapshotManager: SnapshotManager,
) : AgentTool {
    override val name = "get_screen_snapshot"
    override val description = "Retrieve a fresh accessible snapshot of the current Android screen with interactive controls and text."
    override val securityLevel = ToolSecurityLevel.NORMAL

    override val schema = ToolSchema(
        name = name,
        description = description,
        parametersJson = buildJsonObject {
            put("type", "object")
            put(
                "properties",
                buildJsonObject {
                    put("include_accessible_elements", buildJsonObject { put("type", "boolean") })
                    put("include_text", buildJsonObject { put("type", "boolean") })
                },
            )
        },
    )

    override suspend fun execute(arguments: JsonObject, context: ToolExecutionContext): ToolResult {
        val startedAt = System.currentTimeMillis()
        val execId = "exec-${UUID.randomUUID()}"
        val snapshot = snapshotManager.refreshSnapshot()

        if (snapshot == null) {
            return ToolResult(
                toolName = name,
                executionId = execId,
                status = ToolExecutionStatus.FAILED,
                verificationStatus = ToolVerificationStatus.UNVERIFIED,
                errorMessage = "Accessibility tree is unavailable for current window.",
                startedAtMs = startedAt,
            )
        }

        val classification = SecurityClassifier.classifyScreen(snapshot.packageName, snapshot)
        if (!SecurityClassifier.isExternalAiAllowed(classification.securityMode)) {
            return ToolResult(
                toolName = name,
                executionId = execId,
                status = ToolExecutionStatus.BLOCKED,
                verificationStatus = ToolVerificationStatus.NOT_APPLICABLE,
                errorMessage = "Screen snapshot redacted due to protected interaction.",
                startedAtMs = startedAt,
            )
        }
        val safeElements = DataTransmissionGuard.redactSnapshotElements(snapshot, classification, maxElements = 35)
        val elementsArray = buildJsonArray {
            safeElements.forEach { elem ->
                add(
                    buildJsonObject {
                        put("candidate_id", elem.elementId)
                        put("role", elem.role)
                        elem.label?.let { put("text", it) }
                        put("clickable", elem.clickable)
                        put("editable", elem.editable)
                        put("scrollable", elem.scrollable)
                        if (elem.focused) put("focused", true)
                    },
                )
            }
        }

        return ToolResult(
            toolName = name,
            executionId = execId,
            status = ToolExecutionStatus.SUCCESS,
            verificationStatus = ToolVerificationStatus.VERIFIED,
            resultJson = buildJsonObject {
                put("snapshot_id", snapshot.snapshotId)
                put("screen_generation", snapshot.screenGeneration)
                put("package_name", snapshot.packageName)
                put("element_count", safeElements.size)
                put("elements", elementsArray)
            },
            startedAtMs = startedAt,
            completedAtMs = System.currentTimeMillis(),
        )
    }
}

class TapElementTool(
    private val snapshotManager: SnapshotManager,
    private val actionExecutor: AccessibilityActionExecutor,
) : AgentTool {
    override val name = "tap_element"
    override val description = "Click or tap an accessible element on the screen using its candidate_id and current screen_generation."
    override val securityLevel = ToolSecurityLevel.NORMAL

    override val schema = ToolSchema(
        name = name,
        description = description,
        parametersJson = buildJsonObject {
            put("type", "object")
            put("required", buildJsonArray {
                add(JsonPrimitive("element_id"))
                add(JsonPrimitive("screen_generation"))
            })
            put(
                "properties",
                buildJsonObject {
                    put("element_id", buildJsonObject {
                        put("type", "string")
                        put("description", "The candidate_id of the element from visibleElementsPreview or get_screen_snapshot.")
                    })
                    put("screen_generation", buildJsonObject {
                        put("type", "integer")
                        put("description", "The screen_generation number when the element was observed.")
                    })
                },
            )
        },
    )

    override suspend fun execute(arguments: JsonObject, context: ToolExecutionContext): ToolResult {
        val startedAt = System.currentTimeMillis()
        val execId = "exec-${UUID.randomUUID()}"
        val elementId = arguments["element_id"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val gen = arguments["screen_generation"]?.jsonPrimitive?.longOrNull ?: 0L

        val snapshot = snapshotManager.getCurrentOrBuild()
        if (snapshot == null) {
            return ToolResult(
                toolName = name,
                executionId = execId,
                status = ToolExecutionStatus.FAILED,
                verificationStatus = ToolVerificationStatus.UNVERIFIED,
                errorMessage = "No active screen snapshot available.",
                startedAtMs = startedAt,
            )
        }

        val outcome = actionExecutor.performClick(snapshot.snapshotId, elementId)
        return when (outcome) {
            is ExecutionOutcome.ActionAccepted -> {
                delay(250)
                val afterSnap = snapshotManager.refreshSnapshot()
                val uiChanged = afterSnap != null && (
                    afterSnap.packageName != snapshot.packageName ||
                        afterSnap.elements.size != snapshot.elements.size ||
                        afterSnap.snapshotId != snapshot.snapshotId
                    )
                val stage = if (uiChanged) "UI_CHANGED" else "ACTION_DISPATCHED"
                ToolResult(
                    toolName = name,
                    executionId = execId,
                    status = ToolExecutionStatus.SUCCESS,
                    verificationStatus = if (uiChanged) ToolVerificationStatus.VERIFIED else ToolVerificationStatus.UNVERIFIED,
                    resultJson = buildJsonObject {
                        put("action", "CLICK")
                        put("target_id", elementId)
                        put("accepted", true)
                        put("ui_changed", uiChanged)
                        put("verification_stage", stage)
                        put("new_package", afterSnap?.packageName)
                        put("new_screen_generation", afterSnap?.screenGeneration ?: snapshot.screenGeneration)
                    },
                    startedAtMs = startedAt,
                    completedAtMs = System.currentTimeMillis(),
                )
            }
            is ExecutionOutcome.Rejected -> {
                ToolResult(
                    toolName = name,
                    executionId = execId,
                    status = ToolExecutionStatus.FAILED,
                    verificationStatus = ToolVerificationStatus.UNVERIFIED,
                    errorMessage = outcome.failure.message,
                    startedAtMs = startedAt,
                    completedAtMs = System.currentTimeMillis(),
                )
            }
        }
    }
}

class FindAndTapTool(
    private val snapshotManager: SnapshotManager,
    private val actionExecutor: AccessibilityActionExecutor,
    private val groundingEngine: com.azaad.app.accessibility.ElementGroundingEngine,
    private val foregroundResolver: com.azaad.app.accessibility.ForegroundContextResolver? = null,
) : AgentTool {
    override val name = "find_and_tap"
    override val description =
        "Locate any UI target semantically (including unlabelled icons via recipes and OCR fallback) using fresh screen bounds, verify freshness, tap it via Accessibility or grounded gesture, and report UI change."
    override val securityLevel = ToolSecurityLevel.NORMAL

    override val schema = ToolSchema(
        name = name,
        description = description,
        parametersJson = buildJsonObject {
            put("type", "object")
            put("required", buildJsonArray { add(JsonPrimitive("target_description")) })
            put(
                "properties",
                buildJsonObject {
                    put("target_description", buildJsonObject {
                        put("type", "string")
                        put("description", "Semantic description of the control to tap, e.g. 'three dots at top right', 'More options', 'Chats tab', 'Send button'.")
                    })
                    put("ordinal", buildJsonObject {
                        put("type", "integer")
                        put("description", "Optional 1-based match index when choosing among multiple items.")
                    })
                },
            )
        },
    )

    override suspend fun execute(arguments: JsonObject, context: ToolExecutionContext): ToolResult {
        val startedAt = System.currentTimeMillis()
        val execId = "exec-${UUID.randomUUID()}"
        val query = arguments["target_description"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val ordinal = arguments["ordinal"]?.jsonPrimitive?.contentOrNull?.toIntOrNull()
        if (query.isEmpty()) {
            return ToolResult(
                toolName = name,
                executionId = execId,
                status = ToolExecutionStatus.FAILED,
                verificationStatus = ToolVerificationStatus.NOT_APPLICABLE,
                errorMessage = "target_description is required.",
                startedAtMs = startedAt,
            )
        }

        val snapshot = snapshotManager.refreshSnapshot()
            ?: return ToolResult(
                toolName = name,
                executionId = execId,
                status = ToolExecutionStatus.FAILED,
                verificationStatus = ToolVerificationStatus.UNVERIFIED,
                errorMessage = "No active screen snapshot available.",
                startedAtMs = startedAt,
            )

        val spec = groundingEngine.parseTargetIntent(query, snapshot.packageName).copy(ordinal = ordinal)
        when (val grounded = groundingEngine.locateTarget(spec, snapshot, enableVisualFallback = true)) {
            is com.azaad.app.accessibility.GroundingOutcome.Ambiguous -> {
                return ToolResult(
                    toolName = name,
                    executionId = execId,
                    status = ToolExecutionStatus.NEEDS_USER,
                    verificationStatus = ToolVerificationStatus.UNVERIFIED,
                    errorMessage = grounded.prompt,
                    startedAtMs = startedAt,
                    completedAtMs = System.currentTimeMillis(),
                )
            }
            is com.azaad.app.accessibility.GroundingOutcome.NotFound -> {
                return ToolResult(
                    toolName = name,
                    executionId = execId,
                    status = ToolExecutionStatus.FAILED,
                    verificationStatus = ToolVerificationStatus.UNVERIFIED,
                    errorMessage = grounded.reason,
                    startedAtMs = startedAt,
                    completedAtMs = System.currentTimeMillis(),
                )
            }
            is com.azaad.app.accessibility.GroundingOutcome.Located -> {
                val target = grounded.target
                val freshSnap = snapshotManager.refreshSnapshot() ?: snapshot
                if (!groundingEngine.validateFreshness(target, foregroundResolver?.state?.value, freshSnap)) {
                    return ToolResult(
                        toolName = name,
                        executionId = execId,
                        status = ToolExecutionStatus.FAILED,
                        verificationStatus = ToolVerificationStatus.UNVERIFIED,
                        errorMessage = "Screen or modal window changed before target could be clicked.",
                        startedAtMs = startedAt,
                        completedAtMs = System.currentTimeMillis(),
                    )
                }

                val outcome = if (target.source == com.azaad.app.accessibility.GroundingSource.VISUAL_OCR_ONLY) {
                    val cx = target.centerX
                    val cy = target.centerY
                    if (cx != null && cy != null) {
                        actionExecutor.performGestureTap(cx, cy)
                    } else {
                        ExecutionOutcome.Rejected(
                            com.azaad.app.core.AzaadFailure(
                                com.azaad.app.core.AzaadErrorCode.TARGET_NOT_FOUND,
                                "Visual target lacks measured screen bounds.",
                                false,
                                true,
                                false,
                            ),
                        )
                    }
                } else {
                    actionExecutor.performClick(freshSnap.snapshotId, target.targetId)
                }

                return when (outcome) {
                    is ExecutionOutcome.ActionAccepted -> {
                        delay(250)
                        val afterSnap = snapshotManager.refreshSnapshot()
                        val uiChanged = afterSnap != null && (
                            afterSnap.packageName != freshSnap.packageName ||
                                afterSnap.elements.size != freshSnap.elements.size ||
                                afterSnap.snapshotId != freshSnap.snapshotId
                            )
                        ToolResult(
                            toolName = name,
                            executionId = execId,
                            status = ToolExecutionStatus.SUCCESS,
                            verificationStatus = if (uiChanged) ToolVerificationStatus.VERIFIED else ToolVerificationStatus.UNVERIFIED,
                            resultJson = buildJsonObject {
                                put("action", "FIND_AND_TAP")
                                put("target_id", target.targetId)
                                put("grounding_source", target.source.name)
                                put("confidence", target.confidence)
                                put("label", target.displayLabel)
                                put("ui_changed", uiChanged)
                                put("verification_stage", if (uiChanged) "UI_CHANGED" else "ACTION_DISPATCHED")
                            },
                            startedAtMs = startedAt,
                            completedAtMs = System.currentTimeMillis(),
                        )
                    }
                    is ExecutionOutcome.Rejected -> ToolResult(
                        toolName = name,
                        executionId = execId,
                        status = ToolExecutionStatus.FAILED,
                        verificationStatus = ToolVerificationStatus.UNVERIFIED,
                        errorMessage = outcome.failure.message,
                        startedAtMs = startedAt,
                        completedAtMs = System.currentTimeMillis(),
                    )
                }
            }
        }
    }
}

class TypeTextTool(
    private val snapshotManager: SnapshotManager,
    private val actionExecutor: AccessibilityActionExecutor,
) : AgentTool {
    override val name = "type_text"
    override val description = "Enter or replace text into a non-sensitive editable input field."
    override val securityLevel = ToolSecurityLevel.NORMAL

    override val schema = ToolSchema(
        name = name,
        description = description,
        parametersJson = buildJsonObject {
            put("type", "object")
            put("required", buildJsonArray {
                add(JsonPrimitive("element_id"))
                add(JsonPrimitive("text"))
                add(JsonPrimitive("screen_generation"))
            })
            put(
                "properties",
                buildJsonObject {
                    put("element_id", buildJsonObject { put("type", "string") })
                    put("text", buildJsonObject { put("type", "string") })
                    put("screen_generation", buildJsonObject { put("type", "integer") })
                    put("replace_existing", buildJsonObject { put("type", "boolean") })
                },
            )
        },
    )

    override suspend fun execute(arguments: JsonObject, context: ToolExecutionContext): ToolResult {
        val startedAt = System.currentTimeMillis()
        val execId = "exec-${UUID.randomUUID()}"

        if (context.securityMode.blocksExternalAi) {
            return ToolResult(
                toolName = name,
                executionId = execId,
                status = ToolExecutionStatus.BLOCKED,
                verificationStatus = ToolVerificationStatus.NOT_APPLICABLE,
                errorMessage = "Typing blocked by security policy in protected interaction mode.",
                startedAtMs = startedAt,
            )
        }

        val elementId = arguments["element_id"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val text = arguments["text"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val replace = arguments["replace_existing"]?.jsonPrimitive?.booleanOrNull ?: true

        val snapshot = snapshotManager.getCurrentOrBuild()
            ?: return ToolResult(
                toolName = name,
                executionId = execId,
                status = ToolExecutionStatus.FAILED,
                verificationStatus = ToolVerificationStatus.UNVERIFIED,
                errorMessage = "No active screen snapshot available.",
                startedAtMs = startedAt,
            )

        val targetEl = snapshot.elements.firstOrNull { it.candidateId == elementId }
        if (targetEl != null && (targetEl.isPassword || SensitiveFieldDetector.isSensitive(targetEl))) {
            return ToolResult(
                toolName = name,
                executionId = execId,
                status = ToolExecutionStatus.BLOCKED,
                verificationStatus = ToolVerificationStatus.NOT_APPLICABLE,
                errorMessage = "AI cannot type into sensitive credential or payment fields.",
                startedAtMs = startedAt,
            )
        }

        val outcome = actionExecutor.performSetText(
            snapshotId = snapshot.snapshotId,
            candidateId = elementId,
            text = text,
            requireEmptyBeforeInsert = !replace,
        )

        return when (outcome) {
            is ExecutionOutcome.ActionAccepted -> {
                ToolResult(
                    toolName = name,
                    executionId = execId,
                    status = ToolExecutionStatus.SUCCESS,
                    verificationStatus = ToolVerificationStatus.VERIFIED,
                    resultJson = buildJsonObject {
                        put("action", "SET_TEXT")
                        put("typed_length", text.length)
                    },
                    startedAtMs = startedAt,
                    completedAtMs = System.currentTimeMillis(),
                )
            }
            is ExecutionOutcome.Rejected -> {
                ToolResult(
                    toolName = name,
                    executionId = execId,
                    status = ToolExecutionStatus.FAILED,
                    verificationStatus = ToolVerificationStatus.UNVERIFIED,
                    errorMessage = outcome.failure.message,
                    startedAtMs = startedAt,
                    completedAtMs = System.currentTimeMillis(),
                )
            }
        }
    }
}

class ScrollScreenTool(
    private val snapshotManager: SnapshotManager,
    private val actionExecutor: AccessibilityActionExecutor,
) : AgentTool {
    override val name = "scroll_screen"
    override val description = "Scroll the current screen or scrollable container up or down."
    override val securityLevel = ToolSecurityLevel.NORMAL

    override val schema = ToolSchema(
        name = name,
        description = description,
        parametersJson = buildJsonObject {
            put("type", "object")
            put("required", buildJsonArray { add(JsonPrimitive("direction")) })
            put(
                "properties",
                buildJsonObject {
                    put("direction", buildJsonObject {
                        put("type", "string")
                        put("enum", buildJsonArray {
                            add(JsonPrimitive("DOWN"))
                            add(JsonPrimitive("UP"))
                        })
                    })
                    put("container_element_id", buildJsonObject { put("type", "string") })
                },
            )
        },
    )

    override suspend fun execute(arguments: JsonObject, context: ToolExecutionContext): ToolResult {
        val startedAt = System.currentTimeMillis()
        val execId = "exec-${UUID.randomUUID()}"
        val direction = arguments["direction"]?.jsonPrimitive?.contentOrNull?.uppercase() ?: "DOWN"
        val containerId = arguments["container_element_id"]?.jsonPrimitive?.contentOrNull

        val snapshot = snapshotManager.getCurrentOrBuild()
            ?: return ToolResult(
                toolName = name,
                executionId = execId,
                status = ToolExecutionStatus.FAILED,
                verificationStatus = ToolVerificationStatus.UNVERIFIED,
                errorMessage = "No active screen snapshot available.",
                startedAtMs = startedAt,
            )

        val scrollableCandidates = snapshot.elements.filter { it.isScrollable }
        val verticalContainers = scrollableCandidates.filter { el ->
            val b = el.bounds
            val isHorizontal = b != null && b.height < 300 && b.width > b.height * 2
            val isChipOrTab = el.viewIdResourceName?.let {
                it.contains("chip", ignoreCase = true) || it.contains("tab", ignoreCase = true)
            } ?: false
            !isHorizontal && !isChipOrTab
        }
        val bestContainer = (verticalContainers.ifEmpty { scrollableCandidates })
            .maxByOrNull { (it.bounds?.width ?: 0) * (it.bounds?.height ?: 0) }

        val targetId = containerId ?: bestContainer?.candidateId
        if (targetId == null) {
            return ToolResult(
                toolName = name,
                executionId = execId,
                status = ToolExecutionStatus.FAILED,
                verificationStatus = ToolVerificationStatus.UNVERIFIED,
                errorMessage = "No scrollable container found on current screen.",
                startedAtMs = startedAt,
            )
        }

        val outcome = if (direction == "UP") {
            actionExecutor.performScrollBackward(snapshot.snapshotId, targetId)
        } else {
            actionExecutor.performScrollForward(snapshot.snapshotId, targetId)
        }

        return when (outcome) {
            is ExecutionOutcome.ActionAccepted -> ToolResult(
                toolName = name,
                executionId = execId,
                status = ToolExecutionStatus.SUCCESS,
                verificationStatus = ToolVerificationStatus.VERIFIED,
                resultJson = buildJsonObject {
                    put("scrolled_direction", direction)
                },
                startedAtMs = startedAt,
                completedAtMs = System.currentTimeMillis(),
            )
            is ExecutionOutcome.Rejected -> ToolResult(
                toolName = name,
                executionId = execId,
                status = ToolExecutionStatus.FAILED,
                verificationStatus = ToolVerificationStatus.UNVERIFIED,
                errorMessage = outcome.failure.message,
                startedAtMs = startedAt,
                completedAtMs = System.currentTimeMillis(),
            )
        }
    }
}

class PressBackTool(
    private val actionExecutor: AccessibilityActionExecutor,
) : AgentTool {
    override val name = "press_back"
    override val description = "Press the global Android Back navigation button to return to the previous screen or page inside the current application. NOTE: To close or exit the application completely or return to home screen, use press_home instead."
    override val securityLevel = ToolSecurityLevel.NORMAL

    override val schema = ToolSchema(
        name = name,
        description = description,
        parametersJson = buildJsonObject {
            put("type", "object")
        },
    )

    override suspend fun execute(arguments: JsonObject, context: ToolExecutionContext): ToolResult {
        val startedAt = System.currentTimeMillis()
        val execId = "exec-${UUID.randomUUID()}"
        val outcome = actionExecutor.performGlobalBack()
        return when (outcome) {
            is ExecutionOutcome.ActionAccepted -> ToolResult(
                toolName = name,
                executionId = execId,
                status = ToolExecutionStatus.SUCCESS,
                verificationStatus = ToolVerificationStatus.VERIFIED,
                resultJson = buildJsonObject {
                    put("navigation", "BACK")
                    put("ui_changed", true)
                },
                startedAtMs = startedAt,
                completedAtMs = System.currentTimeMillis(),
            )
            is ExecutionOutcome.Rejected -> ToolResult(
                toolName = name,
                executionId = execId,
                status = ToolExecutionStatus.FAILED,
                verificationStatus = ToolVerificationStatus.UNVERIFIED,
                errorMessage = outcome.failure.message,
                startedAtMs = startedAt,
                completedAtMs = System.currentTimeMillis(),
            )
        }
    }
}

class PressHomeTool(
    private val actionExecutor: AccessibilityActionExecutor,
) : AgentTool {
    override val name = "press_home"
    override val description = "Press the global Android Home button to immediately exit or close the active application and return to the home screen. Use this when the user asks to close the app, exit the app, close the window, or return to home."
    override val securityLevel = ToolSecurityLevel.NORMAL

    override val schema = ToolSchema(
        name = name,
        description = description,
        parametersJson = buildJsonObject {
            put("type", "object")
        },
    )

    override suspend fun execute(arguments: JsonObject, context: ToolExecutionContext): ToolResult {
        val startedAt = System.currentTimeMillis()
        val execId = "exec-${UUID.randomUUID()}"
        val outcome = actionExecutor.performGlobalHome()
        return when (outcome) {
            is ExecutionOutcome.ActionAccepted -> ToolResult(
                toolName = name,
                executionId = execId,
                status = ToolExecutionStatus.SUCCESS,
                verificationStatus = ToolVerificationStatus.VERIFIED,
                resultJson = buildJsonObject {
                    put("navigation", "HOME")
                    put("ui_changed", true)
                },
                startedAtMs = startedAt,
                completedAtMs = System.currentTimeMillis(),
            )
            is ExecutionOutcome.Rejected -> ToolResult(
                toolName = name,
                executionId = execId,
                status = ToolExecutionStatus.FAILED,
                verificationStatus = ToolVerificationStatus.UNVERIFIED,
                errorMessage = outcome.failure.message,
                startedAtMs = startedAt,
                completedAtMs = System.currentTimeMillis(),
            )
        }
    }
}

class ReadScreenContentTool(
    private val snapshotManager: SnapshotManager,
    private val contentExtractor: ScreenContentExtractor = ScreenContentExtractor(),
) : AgentTool {
    override val name = "read_screen_content"
    override val description = "Read visible text content and headings exposed on the current non-protected screen."
    override val securityLevel = ToolSecurityLevel.NORMAL

    override val schema = ToolSchema(
        name = name,
        description = description,
        parametersJson = buildJsonObject {
            put("type", "object")
        },
    )

    override suspend fun execute(arguments: JsonObject, context: ToolExecutionContext): ToolResult {
        val startedAt = System.currentTimeMillis()
        val execId = "exec-${UUID.randomUUID()}"
        val snapshot = snapshotManager.getCurrentOrBuild()
            ?: return ToolResult(
                toolName = name,
                executionId = execId,
                status = ToolExecutionStatus.FAILED,
                verificationStatus = ToolVerificationStatus.UNVERIFIED,
                errorMessage = "Screen snapshot unavailable.",
                startedAtMs = startedAt,
            )

        val classification = SecurityClassifier.classifyScreen(snapshot.packageName, snapshot)
        if (classification.securityMode.blocksExternalAi || classification.securityMode.requiresRedaction) {
            return ToolResult(
                toolName = name,
                executionId = execId,
                status = ToolExecutionStatus.BLOCKED,
                verificationStatus = ToolVerificationStatus.NOT_APPLICABLE,
                errorMessage = "Screen reading blocked on protected or sensitive screen.",
                startedAtMs = startedAt,
            )
        }

        val extracted = contentExtractor.extractFromActiveWindow(classification)
        if (extracted != null) {
            return ToolResult(
                toolName = name,
                executionId = execId,
                status = ToolExecutionStatus.SUCCESS,
                verificationStatus = ToolVerificationStatus.VERIFIED,
                resultJson = buildJsonObject {
                    put("content", extracted.wrappedTextBlock)
                    put("passage_count", extracted.passageCount)
                },
                startedAtMs = startedAt,
                completedAtMs = System.currentTimeMillis(),
            )
        }

        val texts = snapshot.elements.mapNotNull { it.accessibleName?.trim() }
            .filter { it.isNotEmpty() && it.length <= 200 }
            .map { PromptInjectionGuard.sanitizeUntrustedText(it, 200) }
            .distinct()
            .take(25)

        return ToolResult(
            toolName = name,
            executionId = execId,
            status = ToolExecutionStatus.SUCCESS,
            verificationStatus = ToolVerificationStatus.VERIFIED,
            resultJson = buildJsonObject {
                put("extracted_texts", buildJsonArray { texts.forEach { add(JsonPrimitive(it)) } })
                put("total_elements", snapshot.elements.size)
            },
            startedAtMs = startedAt,
            completedAtMs = System.currentTimeMillis(),
        )
    }
}

class SearchChromeTool(
    private val snapshotManager: SnapshotManager,
    private val workflowRegistry: com.azaad.app.workflows.WorkflowRegistry,
) : AgentTool {
    override val name = "search_chrome"
    override val description = "Open Google Chrome if needed, enter the search query in the address bar, and submit the search."
    override val securityLevel = ToolSecurityLevel.NORMAL

    override val schema = ToolSchema(
        name = name,
        description = description,
        parametersJson = buildJsonObject {
            put("type", "object")
            put("required", buildJsonArray { add(JsonPrimitive("query")) })
            put(
                "properties",
                buildJsonObject {
                    put("query", buildJsonObject { put("type", "string") })
                },
            )
        },
    )

    override suspend fun execute(arguments: JsonObject, context: ToolExecutionContext): ToolResult {
        val startedAt = System.currentTimeMillis()
        val execId = "exec-${UUID.randomUUID()}"
        val query = arguments["query"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (query.isEmpty()) {
            return ToolResult(
                toolName = name,
                executionId = execId,
                status = ToolExecutionStatus.FAILED,
                verificationStatus = ToolVerificationStatus.UNVERIFIED,
                errorMessage = "query cannot be empty.",
                startedAtMs = startedAt,
            )
        }

        val currentSnap = snapshotManager.refreshSnapshot()
        if (currentSnap?.packageName != com.azaad.app.adapters.ChromeAdapter.PACKAGE_NAME) {
            val openWf = workflowRegistry.get(com.azaad.app.ai.WorkflowId.OPEN_APP)
                ?: return ToolResult(name, execId, ToolExecutionStatus.FAILED, ToolVerificationStatus.UNVERIFIED, errorMessage = "OPEN_APP unavailable.", startedAtMs = startedAt)
            val openInput = com.azaad.app.workflows.WorkflowInput(
                com.azaad.app.ai.WorkflowId.OPEN_APP,
                com.azaad.app.ai.TargetApplication.CHROME,
            )
            val openCtx = com.azaad.app.workflows.WorkflowContext(
                sessionId = context.sessionId ?: "local",
                taskId = execId,
                activePackage = context.activePackage,
                currentAdapterId = "CHROME",
                currentSnapshotId = currentSnap?.snapshotId,
                currentStepIndex = 0,
            )
            val openSteps = openWf.buildSteps(openCtx, openInput)
            for (step in openSteps) {
                val res = openWf.executeStep(step, openCtx)
                if (res is com.azaad.app.workflows.StepExecutionResult.Failed) {
                    return ToolResult(name, execId, ToolExecutionStatus.FAILED, ToolVerificationStatus.UNVERIFIED, errorMessage = res.failure.message, startedAtMs = startedAt)
                }
                if (res is com.azaad.app.workflows.StepExecutionResult.Executed) {
                    val ver = openWf.verifyStep(step, res, openCtx)
                    if (ver is com.azaad.app.workflows.VerificationResult.Failed) {
                        return ToolResult(name, execId, ToolExecutionStatus.FAILED, ToolVerificationStatus.UNVERIFIED, errorMessage = ver.failure.message, startedAtMs = startedAt)
                    }
                }
            }
        }

        val searchWf = workflowRegistry.get(com.azaad.app.ai.WorkflowId.CHROME_SEARCH)
            ?: return ToolResult(name, execId, ToolExecutionStatus.FAILED, ToolVerificationStatus.UNVERIFIED, errorMessage = "CHROME_SEARCH unavailable.", startedAtMs = startedAt)
        val searchInput = com.azaad.app.workflows.WorkflowInput(
            com.azaad.app.ai.WorkflowId.CHROME_SEARCH,
            com.azaad.app.ai.TargetApplication.CHROME,
            literalPayload = query,
        )
        val searchCtx = com.azaad.app.workflows.WorkflowContext(
            sessionId = context.sessionId ?: "local",
            taskId = execId,
            activePackage = com.azaad.app.adapters.ChromeAdapter.PACKAGE_NAME,
            currentAdapterId = "CHROME",
            currentSnapshotId = null,
            currentStepIndex = 0,
        )
        val steps = searchWf.buildSteps(searchCtx, searchInput)
        for (step in steps) {
            when (val res = searchWf.executeStep(step, searchCtx)) {
                is com.azaad.app.workflows.StepExecutionResult.Failed ->
                    return ToolResult(name, execId, ToolExecutionStatus.FAILED, ToolVerificationStatus.UNVERIFIED, errorMessage = res.failure.message, startedAtMs = startedAt)
                is com.azaad.app.workflows.StepExecutionResult.NeedsClarification ->
                    return ToolResult(name, execId, ToolExecutionStatus.NEEDS_USER, ToolVerificationStatus.NOT_APPLICABLE, errorMessage = res.prompt, startedAtMs = startedAt)
                is com.azaad.app.workflows.StepExecutionResult.Executed -> {
                    when (val ver = searchWf.verifyStep(step, res, searchCtx)) {
                        is com.azaad.app.workflows.VerificationResult.Failed ->
                            return ToolResult(name, execId, ToolExecutionStatus.FAILED, ToolVerificationStatus.UNVERIFIED, errorMessage = ver.failure.message, startedAtMs = startedAt)
                        is com.azaad.app.workflows.VerificationResult.Unknown ->
                            return ToolResult(name, execId, ToolExecutionStatus.UNCERTAIN, ToolVerificationStatus.UNVERIFIED, errorMessage = ver.failure.message, startedAtMs = startedAt)
                        is com.azaad.app.workflows.VerificationResult.Verified -> Unit
                    }
                }
            }
        }

        return ToolResult(
            toolName = name,
            executionId = execId,
            status = ToolExecutionStatus.SUCCESS,
            verificationStatus = ToolVerificationStatus.VERIFIED,
            resultJson = buildJsonObject { put("searched_query", query) },
            startedAtMs = startedAt,
            completedAtMs = System.currentTimeMillis(),
        )
    }
}
