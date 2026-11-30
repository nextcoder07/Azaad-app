package com.azaad.app.ai

import com.azaad.app.execution.ExecutionQueue
import com.azaad.app.workflows.Workflow
import com.azaad.app.workflows.WorkflowRegistry
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StructuredOutputAndQueueTest {
    private fun fakeWorkflow(id: WorkflowId, apps: Set<TargetApplication>): Workflow {
        val wf = mockk<Workflow>(relaxed = true)
        every { wf.id } returns id
        every { wf.supportedApplications } returns apps
        return wf
    }

    private val registry = WorkflowRegistry(
        listOf(
            fakeWorkflow(WorkflowId.OPEN_APP, TargetApplication.entries.toSet()),
            fakeWorkflow(WorkflowId.CHROME_SEARCH, setOf(TargetApplication.CHROME)),
            fakeWorkflow(WorkflowId.CHROME_SELECT_TAB, setOf(TargetApplication.CHROME)),
            fakeWorkflow(WorkflowId.CHROME_OPEN_LINK, setOf(TargetApplication.CHROME)),
        ),
    )

    private val validator = StructuredOutputValidator(registry)

    @Test
    fun `validator accepts valid workflow sequence with verbatim literal`() {
        val resp = AIInterpretationResponse(
            status = InterpretationStatus.PARSED,
            workflowRequests = listOf(
                WorkflowRequest(WorkflowId.OPEN_APP, TargetApplication.CHROME),
                WorkflowRequest(WorkflowId.CHROME_SEARCH, TargetApplication.CHROME, literalPayload = "React docs"),
            ),
        )
        val outcome = validator.validate(resp, "Open Chrome and search for React docs")
        assertTrue(outcome is StructuredOutputValidator.ValidationOutcome.Valid)
    }

    @Test
    fun `validator rejects more than 5 workflow requests`() {
        val six = List(6) { WorkflowRequest(WorkflowId.OPEN_APP, TargetApplication.CHROME) }
        val resp = AIInterpretationResponse(InterpretationStatus.PARSED, six)
        val outcome = validator.validate(resp, "Do six things")
        assertTrue(outcome is StructuredOutputValidator.ValidationOutcome.Invalid)
    }

    @Test
    fun `validator asks clarification when literal payload is altered by AI`() {
        val resp = AIInterpretationResponse(
            status = InterpretationStatus.PARSED,
            workflowRequests = listOf(
                WorkflowRequest(WorkflowId.CHROME_SEARCH, TargetApplication.CHROME, literalPayload = "rewritten query"),
            ),
        )
        val outcome = validator.validate(resp, "Search for React documentation")
        assertTrue(outcome is StructuredOutputValidator.ValidationOutcome.NeedsClarification)
    }

    @Test
    fun `validator rejects incompatible application for workflow`() {
        val resp = AIInterpretationResponse(
            status = InterpretationStatus.PARSED,
            workflowRequests = listOf(
                WorkflowRequest(WorkflowId.CHROME_SELECT_TAB, TargetApplication.WHATSAPP, targetName = "GitHub"),
            ),
        )
        val outcome = validator.validate(resp, "Open GitHub tab")
        assertTrue(outcome is StructuredOutputValidator.ValidationOutcome.Invalid)
    }

    @Test
    fun `execution queue allows one pending command without overwriting`() {
        val queue = ExecutionQueue()
        assertEquals(ExecutionQueue.EnqueueResult.ACCEPTED, queue.tryEnqueue("Open Chrome"))
        assertEquals(ExecutionQueue.EnqueueResult.OCCUPIED, queue.tryEnqueue("Scroll down"))
        assertEquals("Open Chrome", queue.poll())
        assertNull(queue.poll())
    }
}
