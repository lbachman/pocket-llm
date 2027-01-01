package com.loganbachman.pocketllm

import android.app.KeyguardManager
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.Assert.assertEquals

class PromptComposerTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Before fun clearDraft() {
        compose.activityRule.scenario.onActivity {
            it.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        val keyguard = InstrumentationRegistry.getInstrumentation().targetContext
            .getSystemService(KeyguardManager::class.java)
        compose.waitUntil(120_000) { !keyguard.isKeyguardLocked }
        compose.onNodeWithTag("prompt_input").performTextReplacement("")
    }

    @Test fun entersMultilineTextAndReplacesSelectedWords() {
        val input = compose.onNodeWithTag("prompt_input")
        input.performTextInput("First line\nSecond line")
        input.performTextInputSelection(TextRange(0, 5))
        input.performTextInput("Edited")
        input.assertTextContains("Edited line\nSecond line")
    }

    @Test fun clearsWhitespaceAndDisablesClearForAnEmptyDraft() {
        val clear = compose.onNodeWithText("Clear prompt")
        clear.assertIsNotEnabled()
        val input = compose.onNodeWithTag("prompt_input")
        input.performTextInput("  \n  ")
        input.assertTextContains("  \n  ")
        clear.assertIsEnabled().performClick()
        assertEquals("", input.fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
        clear.assertIsNotEnabled()
    }

    @Test fun activityRecreationPreservesDraftAndCursorWithoutALoadedModel() {
        val input = compose.onNodeWithTag("prompt_input")
        input.performTextInput("A draft\nwith a second line")
        input.performTextInputSelection(TextRange(3))
        compose.activityRule.scenario.recreate()
        input.assertTextContains("A draft\nwith a second line")
        assertEquals(TextRange(3), input.fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange])
    }

    @Test fun sendStaysDisabledWithoutALoadedModelEvenWithText() {
        compose.onNodeWithTag("prompt_input").performTextInput("Hello")
        compose.onNodeWithTag("send_prompt").assertIsNotEnabled()
    }

    @Test fun stopReplacesSendIgnoresBlankDraftAndDisablesWhileStopping() {
        val generating = mutableStateOf(true)
        val stopping = mutableStateOf(false)
        val draft = mutableStateOf(TextFieldValue(""))
        var stops = 0
        var sends = 0
        compose.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                MaterialTheme {
                    PromptComposer(
                        value = draft.value,
                        onValueChange = { draft.value = it },
                        onClear = { draft.value = TextFieldValue("") },
                        modelReady = !generating.value,
                        busy = generating.value,
                        generating = generating.value,
                        stopping = stopping.value,
                        onSend = { sends++ },
                        onStop = { stops++; stopping.value = true },
                    )
                }
            }
        }
        compose.onNodeWithTag("send_prompt").assertDoesNotExist()
        compose.onNodeWithTag("stop_generation").assertIsEnabled().performClick()
        compose.onNodeWithTag("stop_generation").assertIsNotEnabled().assertTextContains("Stopping…")
        compose.onNodeWithTag("prompt_input").performTextInput("Next prompt")
        compose.runOnIdle {
            assertEquals(1, stops)
            generating.value = false
            stopping.value = false
        }
        compose.onNodeWithTag("stop_generation").assertDoesNotExist()
        compose.onNodeWithTag("prompt_input").assertTextContains("Next prompt")
        compose.onNodeWithTag("send_prompt").assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(1, sends) }
    }
}
