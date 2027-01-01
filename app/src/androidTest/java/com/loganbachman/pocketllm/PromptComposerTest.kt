package com.loganbachman.pocketllm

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
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.Assert.assertEquals

class PromptComposerTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Before fun clearDraft() {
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
}
