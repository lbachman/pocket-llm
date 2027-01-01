package com.loganbachman.pocketllm

import android.app.KeyguardManager
import android.view.WindowManager
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.loganbachman.pocketllm.inference.ModelSessionState
import com.loganbachman.pocketllm.inference.PromptSubmissionState
import org.json.JSONObject
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import java.io.File

/** A real-model UI test, enabled by the instrumentation argument modelPath. */
class PromptSubmissionEndToEndTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun sendsThroughTheLoadedModelAndKeepsTheReplyAcrossRecreation() {
        lateinit var viewModel: ModelImportViewModel
        compose.activityRule.scenario.onActivity {
            it.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            viewModel = ViewModelProvider(it)[ModelImportViewModel::class.java]
        }
        val keyguard = InstrumentationRegistry.getInstrumentation().targetContext
            .getSystemService(KeyguardManager::class.java)
        compose.waitUntil(120_000) { !keyguard.isKeyguardLocked }
        compose.waitUntil(10_000) { !viewModel.state.value.initializing }
        assertTrue("Fixture was not listed", viewModel.state.value.models.any { it.id == FIXTURE_ID })
        val prompt = "Reply with exactly the word hello."
        compose.onNodeWithTag("prompt_input").performTextReplacement(prompt)
        compose.onNodeWithContentDescription("Open navigation menu").performClick()
        compose.onNodeWithText("Models").performClick()
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasTestTag("model_$FIXTURE_ID"))
        compose.onNode(hasText("Load model") and hasAnyAncestor(hasTestTag("model_$FIXTURE_ID")))
            .performScrollTo().performClick()
        compose.waitUntil(120_000) { viewModel.sessionState.value !is ModelSessionState.Loading }
        assertTrue("Real test model did not load", viewModel.sessionState.value is ModelSessionState.Ready)
        compose.onNodeWithContentDescription("Open navigation menu").performClick()
        compose.onNodeWithText("Chat").performClick()
        compose.onNodeWithTag("prompt_input").assertTextContains(prompt)
        compose.onNodeWithTag("send_prompt").assertIsEnabled().performClick()
        compose.activityRule.scenario.recreate()
        compose.activityRule.scenario.onActivity {
            it.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        compose.waitUntil(120_000) { viewModel.sessionState.value !is ModelSessionState.Generating }
        val completed = viewModel.conversation.value.last()
        assertTrue("Expected a real completed response, got $completed", completed is PromptSubmissionState.Completed)
        completed as PromptSubmissionState.Completed
        assertEquals(prompt, completed.prompt)
        assertTrue(completed.result.text.isNotBlank())
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasTestTag("prompt_reply"))
        compose.onNodeWithTag("prompt_reply").performScrollTo()
        compose.onNodeWithText(completed.result.text).assertExists()
        val history = compose.onNodeWithTag("conversation").fetchSemanticsNode().boundsInRoot
        val input = compose.onNodeWithTag("prompt_input").fetchSemanticsNode().boundsInRoot
        assertTrue("Conversation must end above the pinned prompt field", history.bottom <= input.top)
        compose.onNodeWithTag("prompt_input").assertTextContains(prompt)
    }

    @Test fun stopsStreamingKeepsPartialReplyAcrossRecreationAndCanSendAgain() {
        lateinit var viewModel: ModelImportViewModel
        compose.activityRule.scenario.onActivity {
            it.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            viewModel = ViewModelProvider(it)[ModelImportViewModel::class.java]
        }
        val keyguard = InstrumentationRegistry.getInstrumentation().targetContext
            .getSystemService(KeyguardManager::class.java)
        compose.waitUntil(120_000) { !keyguard.isKeyguardLocked }
        compose.waitUntil(10_000) { !viewModel.state.value.initializing }
        compose.runOnIdle { viewModel.loadModel(FIXTURE_ID) }
        compose.waitUntil(120_000) { viewModel.sessionState.value !is ModelSessionState.Loading }
        assertTrue(viewModel.sessionState.value is ModelSessionState.Ready)
        val prompt = "Write a very long story about a journey, with many chapters and details."
        compose.onNodeWithTag("prompt_input").performTextReplacement(prompt)
        compose.onNodeWithTag("send_prompt").assertIsEnabled().performClick()
        compose.waitUntil(120_000) {
            (viewModel.conversation.value.lastOrNull() as? PromptSubmissionState.Running)?.text?.isNotEmpty() == true ||
                viewModel.sessionState.value is ModelSessionState.Ready
        }
        val running = viewModel.conversation.value.last() as PromptSubmissionState.Running
        compose.onNodeWithTag("stop_generation").assertIsEnabled().performClick()
        compose.waitUntil(120_000) { viewModel.sessionState.value is ModelSessionState.Ready }
        val stopped = viewModel.conversation.value.single() as PromptSubmissionState.Stopped
        assertTrue(stopped.text.startsWith(running.text))
        compose.onNodeWithText("Stopped").assertExists()
        compose.onNodeWithTag("prompt_input").assertTextContains(prompt)
        compose.activityRule.scenario.recreate()
        compose.onNodeWithText("Stopped").assertExists()
        compose.onNodeWithText(stopped.text).assertExists()
        compose.onNodeWithTag("prompt_input").assertTextContains(prompt)
        compose.onNodeWithTag("prompt_input").performTextReplacement("Reply with exactly the word hello.")
        compose.onNodeWithTag("send_prompt").assertIsEnabled().performClick()
        compose.waitUntil(120_000) { viewModel.sessionState.value is ModelSessionState.Ready }
        assertEquals(stopped, viewModel.conversation.value.first())
        assertTrue(viewModel.conversation.value.last() is PromptSubmissionState.Completed)
    }

    companion object {
        private const val FIXTURE_ID = "d2a823a0-977f-4bf4-85b9-87effac6f315"
        private var fixtureDirectory: File? = null

        @JvmStatic @BeforeClass fun prepareModel() {
            val path = InstrumentationRegistry.getArguments().getString("modelPath")
            assumeTrue("Pass modelPath to run the real-model UI test", !path.isNullOrBlank())
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val directory = File(context.noBackupFilesDir, "models/$FIXTURE_ID")
            check(!directory.exists()) { "A model already uses the reserved device-test ID; refusing to overwrite it." }
            check(directory.mkdirs())
            fixtureDirectory = directory
            val model = File(directory, "model.gguf")
            File(path!!).inputStream().use { input -> model.outputStream().use { input.copyTo(it) } }
            File(directory, "metadata.json").writeText(JSONObject().apply {
                put("displayName", "PLLM-2 device test model")
                put("sizeBytes", model.length())
                put("importedAt", System.currentTimeMillis())
            }.toString())
        }

        @JvmStatic @AfterClass fun removeModel() {
            fixtureDirectory?.deleteRecursively()
            fixtureDirectory = null
        }
    }
}
