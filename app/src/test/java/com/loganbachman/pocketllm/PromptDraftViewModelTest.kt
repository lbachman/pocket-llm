package com.loganbachman.pocketllm

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.lifecycle.SavedStateHandle
import org.junit.Assert.*
import org.junit.Test

class PromptDraftViewModelTest {
    @Test fun preservesWhitespaceSelectionAndKeyboardCompositionWhileEditing() {
        val viewModel = PromptDraftViewModel(SavedStateHandle())
        val draft = TextFieldValue("  First line\nSecond line  ", TextRange(4, 9), TextRange(2, 12))
        viewModel.updateValue(draft)
        assertEquals(draft, viewModel.value)
    }

    @Test fun restoresDraftAndReversedSelectionFromSavedState() {
        val savedState = SavedStateHandle()
        val viewModel = PromptDraftViewModel(savedState)
        viewModel.updateValue(TextFieldValue("First\nSecond", TextRange(9, 2), TextRange(0, 5)))
        val restoredState = SavedStateHandle(savedState.keys().associateWith { savedState.get<Any?>(it) })
        val restored = PromptDraftViewModel(restoredState)
        assertEquals("First\nSecond", restored.value.text)
        assertEquals(TextRange(9, 2), restored.value.selection)
        assertNull(restored.value.composition)
    }

    @Test fun clearAlsoClearsTheRestoredDraftAndSelection() {
        val savedState = SavedStateHandle()
        val viewModel = PromptDraftViewModel(savedState)
        viewModel.updateValue(TextFieldValue("Draft", TextRange(3)))
        viewModel.clear()
        assertEquals(TextFieldValue(), viewModel.value)
        val restoredState = SavedStateHandle(savedState.keys().associateWith { savedState.get<Any?>(it) })
        assertEquals(TextFieldValue(), PromptDraftViewModel(restoredState).value)
    }

    @Test fun clampsRestoredCursorPositionsToTheText() {
        val savedState = SavedStateHandle(mapOf(
            "prompt.text" to "Short",
            "prompt.selection.start" to 100,
            "prompt.selection.end" to -5,
        ))
        assertEquals(TextRange(5, 0), PromptDraftViewModel(savedState).value.selection)
    }
}
