package com.azaad.app.runtime

import com.azaad.app.ai.AICommandInterpreter
import com.azaad.app.ai.InterpretationOutcome
import com.azaad.app.core.CommandParser
import com.azaad.app.core.HelpCatalogue
import com.azaad.app.core.IntentMode
import com.azaad.app.core.ParseResult
import com.azaad.app.workflows.WorkflowInput
import java.util.UUID

/**
 * Understanding and Planning Engine (Logical Engine 3):
 * Interprets user instructions using screen, task, and application knowledge.
 *
 * Implements two distinct paths:
 * 1. Fast local path: deterministic commands (e.g. "Open Chrome", "Back", "Pause", "Resume", "Scroll down")
 *    resolved locally without sending requests to external AI.
 * 2. Contextual path: single structured AI request for complex or unfamiliar instructions,
 *    producing an IntentPlan with explicit screen assumptions.
 *
 * Multi-Instruction Understanding:
 * Uses InstructionSegmenter to understand compound utterances with multiple sequential operations.
 *
 * Guardrails:
 * - Distinguishes action requests from questions, info retrieval, clarification, and confirmation.
 * - Must not directly manipulate Android controls.
 */
class UnderstandingPlanningEngine(
    private val commandParser: CommandParser,
    private val aiCommandInterpreter: AICommandInterpreter,
    private val instructionSegmenter: InstructionSegmenter = InstructionSegmenter(),
) {
    suspend fun planInstruction(
        finalTranscript: FinalTranscript,
        screenContext: CurrentScreenContext,
    ): IntentPlan {
        val transcriptText = finalTranscript.text
        val activePackage = screenContext.packageName
        val planId = "plan-${UUID.randomUUID()}"
        val assumptions = ScreenAssumptions(
            screenGeneration = screenContext.generation,
            expectedPackage = activePackage,
        )

        // 1. Fast local path: Deterministic evaluation
        val parseResult = commandParser.parse(
            originalTranscript = transcriptText,
            activePackage = activePackage,
        )

        return when (parseResult) {
            is ParseResult.SessionControl -> {
                IntentPlan(
                    planId = planId,
                    transcript = transcriptText,
                    planType = PlanType.LOCAL_ACTION,
                    deterministicCommand = parseResult.action.name,
                    targetAssumptions = assumptions,
                )
            }
            is ParseResult.LocalWorkflow -> {
                IntentPlan(
                    planId = planId,
                    transcript = transcriptText,
                    planType = PlanType.LOCAL_ACTION,
                    deterministicCommand = parseResult.goalEnglish,
                    workflowInputs = parseResult.workflows,
                    targetAssumptions = assumptions,
                )
            }
            is ParseResult.DirectFocusAction -> {
                IntentPlan(
                    planId = planId,
                    transcript = transcriptText,
                    planType = PlanType.LOCAL_ACTION,
                    deterministicCommand = "focus_action",
                    targetAssumptions = assumptions,
                )
            }
            is ParseResult.QuestionOrHelp -> {
                val answer = if (parseResult.mode == IntentMode.HELP_REQUEST) {
                    HelpCatalogue.findAnswer(parseResult.normalizedQuery)
                        ?: HelpCatalogue.topics.firstOrNull()?.answer
                        ?: "Azaad is a voice-operated accessibility assistant."
                } else {
                    HelpCatalogue.findAnswer(parseResult.normalizedQuery)
                        ?: "I can operate accessible controls on your screen."
                }
                IntentPlan(
                    planId = planId,
                    transcript = transcriptText,
                    planType = PlanType.INFORMATION_QUERY,
                    informationAnswer = answer,
                    targetAssumptions = assumptions,
                )
            }
            is ParseResult.UnsupportedContentRequest -> {
                IntentPlan(
                    planId = planId,
                    transcript = transcriptText,
                    planType = PlanType.UNSUPPORTED,
                    explanation = parseResult.reason,
                    targetAssumptions = assumptions,
                )
            }
            is ParseResult.NeedsClarification -> {
                IntentPlan(
                    planId = planId,
                    transcript = transcriptText,
                    planType = PlanType.CLARIFICATION_NEEDED,
                    explanation = parseResult.prompt,
                    targetAssumptions = assumptions,
                )
            }
            is ParseResult.NeedsInterpretation -> {
                // Check if segmentable into multiple local deterministic commands first
                val segments = instructionSegmenter.segment(transcriptText)
                if (segments.size > 1) {
                    val combinedWorkflows = mutableListOf<WorkflowInput>()
                    var allDeterministic = true
                    for (seg in segments) {
                        val subParse = commandParser.parse(seg, activePackage)
                        if (subParse is ParseResult.LocalWorkflow) {
                            combinedWorkflows.addAll(subParse.workflows)
                        } else {
                            allDeterministic = false
                            break
                        }
                    }
                    if (allDeterministic && combinedWorkflows.isNotEmpty()) {
                        IntentPlan(
                            planId = planId,
                            transcript = transcriptText,
                            planType = PlanType.LOCAL_ACTION,
                            deterministicCommand = transcriptText,
                            workflowInputs = combinedWorkflows,
                            targetAssumptions = assumptions,
                        )
                    } else {
                        interpretViaAi(planId, transcriptText, activePackage, assumptions)
                    }
                } else {
                    interpretViaAi(planId, transcriptText, activePackage, assumptions)
                }
            }
        }
    }

    private suspend fun interpretViaAi(
        planId: String,
        transcriptText: String,
        activePackage: String?,
        assumptions: ScreenAssumptions,
    ): IntentPlan = when (val outcome = aiCommandInterpreter.interpret(transcriptText, activePackage)) {
        is InterpretationOutcome.Success -> {
            val inputs = outcome.response.workflowRequests.map { req ->
                WorkflowInput(
                    workflowId = req.workflowId,
                    application = req.application,
                    targetName = req.targetName,
                    literalPayload = req.literalPayload,
                    direction = req.direction,
                    ordinal = req.ordinal,
                )
            }
            IntentPlan(
                planId = planId,
                transcript = transcriptText,
                planType = PlanType.CONTEXTUAL_ACTION,
                workflowInputs = inputs,
                targetAssumptions = assumptions,
                explanation = outcome.response.clarification ?: "Contextual interpretation succeeded.",
            )
        }
        is InterpretationOutcome.NeedsClarification -> {
            IntentPlan(
                planId = planId,
                transcript = transcriptText,
                planType = PlanType.CLARIFICATION_NEEDED,
                explanation = outcome.prompt,
                targetAssumptions = assumptions,
            )
        }
        is InterpretationOutcome.Failure -> {
            IntentPlan(
                planId = planId,
                transcript = transcriptText,
                planType = PlanType.UNSUPPORTED,
                explanation = outcome.failure.message,
                targetAssumptions = assumptions,
            )
        }
    }
}
