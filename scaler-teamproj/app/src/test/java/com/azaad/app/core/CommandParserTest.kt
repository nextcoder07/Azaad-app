package com.azaad.app.core

import com.azaad.app.adapters.ChromeAdapter
import com.azaad.app.adapters.FilesAdapter
import com.azaad.app.adapters.WhatsAppAdapter
import com.azaad.app.ai.ScrollDirection
import com.azaad.app.ai.TargetApplication
import com.azaad.app.ai.WorkflowId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CommandParserTest {
    private val parser = CommandParser()

    @Test
    fun `matches search for before generic open and preserves exact query`() {
        val result = parser.parse("Search for React documentation.", ChromeAdapter.PACKAGE_NAME)
        assertTrue(result is ParseResult.LocalWorkflow)
        val wf = (result as ParseResult.LocalWorkflow).workflows.single()
        assertEquals(WorkflowId.CHROME_SEARCH, wf.workflowId)
        assertEquals("React documentation", wf.literalPayload)
    }

    @Test
    fun `matches direct search and typing in Chrome search bar without AI`() {
        val searchDirect = parser.parse("Search software engineering", ChromeAdapter.PACKAGE_NAME)
        assertTrue(searchDirect is ParseResult.LocalWorkflow)
        val searchWf = (searchDirect as ParseResult.LocalWorkflow).workflows.single()
        assertEquals(WorkflowId.CHROME_SEARCH, searchWf.workflowId)
        assertEquals("software engineering", searchWf.literalPayload)

        val bareType = parser.parse("Type operating system", ChromeAdapter.PACKAGE_NAME)
        assertTrue(bareType is ParseResult.LocalWorkflow)
        val typeWf = (bareType as ParseResult.LocalWorkflow).workflows.single()
        assertEquals(WorkflowId.CHROME_SEARCH, typeWf.workflowId)
        assertEquals("operating system", typeWf.literalPayload)

        val barType = parser.parse("Type Android Accessibility in search bar", "com.azaad.app")
        assertTrue(barType is ParseResult.LocalWorkflow)
        val workflows = (barType as ParseResult.LocalWorkflow).workflows
        assertEquals(WorkflowId.OPEN_APP, workflows.first().workflowId)
        assertEquals(WorkflowId.CHROME_SEARCH, workflows.last().workflowId)
        assertEquals("Android Accessibility", workflows.last().literalPayload)
    }

    @Test
    fun `matches open chrome app variations without falling back to link click`() {
        for (phrase in listOf("Open Chrome app.", "Open the Chrome app", "Start Google Chrome", "Switch to Chrome")) {
            val result = parser.parse(phrase, "com.azaad.app")
            assertTrue("Expected LocalWorkflow for $phrase", result is ParseResult.LocalWorkflow)
            val wf = (result as ParseResult.LocalWorkflow).workflows.single()
            assertEquals(WorkflowId.OPEN_APP, wf.workflowId)
            assertEquals(TargetApplication.CHROME, wf.application)
        }
    }

    @Test
    fun `matches open chrome alias without AI`() {
        val result = parser.parse("Launch browser.", null)
        assertTrue(result is ParseResult.LocalWorkflow)
        val wf = (result as ParseResult.LocalWorkflow).workflows.single()
        assertEquals(WorkflowId.OPEN_APP, wf.workflowId)
        assertEquals(TargetApplication.CHROME, wf.application)
    }

    @Test
    fun `rejects javascript URL scheme`() {
        val result = parser.parse("Go to javascript:alert(1)", ChromeAdapter.PACKAGE_NAME)
        assertTrue(result is ParseResult.NeedsClarification)
    }

    @Test
    fun `parses ordinal tab selection`() {
        val result = parser.parse("Open the second tab", ChromeAdapter.PACKAGE_NAME)
        assertTrue(result is ParseResult.LocalWorkflow)
        val wf = (result as ParseResult.LocalWorkflow).workflows.single()
        assertEquals(WorkflowId.CHROME_SELECT_TAB, wf.workflowId)
        assertEquals(2, wf.ordinal)
    }

    @Test
    fun `parses scroll down and go back`() {
        val scroll = parser.parse("Scroll down", ChromeAdapter.PACKAGE_NAME)
        assertTrue(scroll is ParseResult.DirectFocusAction)
        assertEquals(ProtectedCommandType.SCROLL_STEP, (scroll as ParseResult.DirectFocusAction).command.type)
        assertEquals(ScrollDirection.DOWN, scroll.command.direction)

        val back = parser.parse("Return to previous page", ChromeAdapter.PACKAGE_NAME) as ParseResult.LocalWorkflow
        assertEquals(WorkflowId.CHROME_BACK, back.workflows.single().workflowId)
    }

    @Test
    fun `bare yes without pending confirmation does not trigger an action`() {
        val result = parser.parse("Yes", ChromeAdapter.PACKAGE_NAME)
        assertTrue(result is ParseResult.NeedsClarification)
    }

    @Test
    fun `routes unsupported article reading locally`() {
        val result = parser.parse("What does this article say?", ChromeAdapter.PACKAGE_NAME)
        assertTrue(result is ParseResult.UnsupportedContentRequest)
    }

    @Test
    fun `defers multi-step compound command to AI fallback`() {
        val result = parser.parse(
            "Open Chrome, switch to the GitHub tab and open Documentation.",
            null,
        )
        assertTrue(result is ParseResult.NeedsInterpretation)
    }

    @Test
    fun `parses settings toggle and files open`() {
        val toggle = parser.parse("Turn Wi-Fi off", "com.android.settings") as ParseResult.LocalWorkflow
        assertEquals(WorkflowId.SETTINGS_TOGGLE, toggle.workflows.single().workflowId)
        assertEquals(false, toggle.workflows.single().desiredToggleState)

        val fileOpen = parser.parse("Open the file named report.pdf", FilesAdapter.PACKAGE_NAME) as ParseResult.LocalWorkflow
        assertEquals(WorkflowId.FILES_OPEN, fileOpen.workflows.single().workflowId)
        assertEquals("report.pdf", fileOpen.workflows.single().literalPayload ?: fileOpen.workflows.single().targetName)
    }

    @Test
    fun `parses whatsapp send command`() {
        val send = parser.parse("Send the message", WhatsAppAdapter.PACKAGE_NAME) as ParseResult.LocalWorkflow
        assertEquals(WorkflowId.WHATSAPP_SEND, send.workflows.single().workflowId)

        val sendIt = parser.parse("Send it.", WhatsAppAdapter.PACKAGE_NAME) as ParseResult.LocalWorkflow
        assertEquals(WorkflowId.WHATSAPP_SEND, sendIt.workflows.single().workflowId)
    }

    @Test
    fun `bare type in whatsapp types directly instead of searching chrome`() {
        val res = parser.parse("Type Hello World.", WhatsAppAdapter.PACKAGE_NAME)
        assertTrue(res is ParseResult.DirectFocusAction)
        val cmd = (res as ParseResult.DirectFocusAction).command
        assertEquals(ProtectedCommandType.TYPE_TEXT, cmd.type)
        assertEquals("Hello World", cmd.exactPayload)
    }

    @Test
    fun `click and select strip leading on or at preposition`() {
        val clickOn = parser.parse("Click on Learn Translate.", ChromeAdapter.PACKAGE_NAME)
        assertTrue(clickOn is ParseResult.DirectFocusAction)
        val clickCmd = (clickOn as ParseResult.DirectFocusAction).command
        assertEquals(ProtectedCommandType.CLICK_TARGET, clickCmd.type)
        assertEquals("Learn Translate", clickCmd.targetName)

        val selectOn = parser.parse("Select on the update three.", WhatsAppAdapter.PACKAGE_NAME)
        assertTrue(selectOn is ParseResult.DirectFocusAction)
        val selectCmd = (selectOn as ParseResult.DirectFocusAction).command
        assertEquals(ProtectedCommandType.CLICK_TARGET, selectCmd.type)
        assertEquals("update three", selectCmd.targetName)
    }

    @Test
    fun `parses open youtube and defers other apps to AI launch tool`() {
        val openYt = parser.parse("Open YouTube.", "com.azaad.app")
        assertTrue(openYt is ParseResult.LocalWorkflow)
        val ytWf = (openYt as ParseResult.LocalWorkflow).workflows.single()
        assertEquals(WorkflowId.OPEN_APP, ytWf.workflowId)
        assertEquals(TargetApplication.YOUTUBE, ytWf.application)

        val launchOther = parser.parse("Launch Spotify", ChromeAdapter.PACKAGE_NAME)
        assertTrue(launchOther is ParseResult.NeedsInterpretation)

        val openOtherApp = parser.parse("Open Instagram app", ChromeAdapter.PACKAGE_NAME)
        assertTrue(openOtherApp is ParseResult.NeedsInterpretation)
    }
}
