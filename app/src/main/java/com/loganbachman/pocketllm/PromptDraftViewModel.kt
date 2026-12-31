package com.loganbachman.pocketllm

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel

/** Editor state is independent of model loading, and updates synchronously for the IME. */
class PromptDraftViewModel(private val savedState: SavedStateHandle) : ViewModel() {
    private val restoredText = savedState.get<String>(TEXT_KEY).orEmpty()

    var value by mutableStateOf(
        TextFieldValue(
            text = restoredText,
            selection = TextRange(
                (savedState.get<Int>(SELECTION_START_KEY) ?: restoredText.length).coerceIn(0, restoredText.length),
                (savedState.get<Int>(SELECTION_END_KEY) ?: restoredText.length).coerceIn(0, restoredText.length),
            ),
        )
    )
        private set

    fun updateValue(updated: TextFieldValue) {
        // Retain the complete value, including the keyboard's in-progress composition.
        value = updated
        savedState[TEXT_KEY] = updated.text
        savedState[SELECTION_START_KEY] = updated.selection.start
        savedState[SELECTION_END_KEY] = updated.selection.end
    }

    fun clear() = updateValue(TextFieldValue())

    private companion object {
        const val TEXT_KEY = "prompt.text"
        const val SELECTION_START_KEY = "prompt.selection.start"
        const val SELECTION_END_KEY = "prompt.selection.end"
    }
}
