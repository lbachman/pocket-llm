package com.loganbachman.pocketllm

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Card
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp

@Composable
internal fun PromptComposer(
    value: TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
    onClear: () -> Unit,
    modelReady: Boolean,
    busy: Boolean,
    generating: Boolean,
    onSend: () -> Unit,
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.prompt_heading), style = MaterialTheme.typography.titleMedium)
            OutlinedTextField(
                value = value,
                onValueChange = onValueChange,
                label = { Text(stringResource(R.string.prompt_label)) },
                placeholder = { Text(stringResource(R.string.prompt_placeholder)) },
                minLines = 3,
                maxLines = 8,
                singleLine = false,
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Sentences,
                    imeAction = ImeAction.Default,
                ),
                modifier = Modifier.fillMaxWidth().testTag("prompt_input"),
            )
            Text(stringResource(R.string.prompt_draft_hint), style = MaterialTheme.typography.bodySmall)
            Text(stringResource(when {
                generating -> R.string.prompt_generating
                !modelReady -> R.string.prompt_load_model_hint
                else -> R.string.prompt_single_request_hint
            }), style = MaterialTheme.typography.bodySmall)
            Button(
                onClick = onSend,
                enabled = modelReady && !busy && !generating && value.text.isNotBlank(),
                modifier = Modifier.fillMaxWidth().testTag("send_prompt"),
            ) {
                Text(stringResource(if (generating) R.string.prompt_generating else R.string.send_prompt))
            }
            TextButton(onClick = onClear, enabled = value.text.isNotEmpty()) {
                Text(stringResource(R.string.clear_prompt))
            }
        }
    }
}
