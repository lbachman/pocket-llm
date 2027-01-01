package com.loganbachman.pocketllm

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.text.format.Formatter
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.loganbachman.pocketllm.inference.ModelSessionState
import com.loganbachman.pocketllm.inference.isBusy
import com.loganbachman.pocketllm.inference.PromptSubmissionState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController

private data class ModelDownloadOption(
    val nameRes: Int,
    val detailsRes: Int,
    val guidanceRes: Int,
    val urlRes: Int,
)

private val modelDownloads = listOf(
    ModelDownloadOption(R.string.model_tiny_name, R.string.model_tiny_details, R.string.model_tiny_guidance, R.string.model_tiny_url),
    ModelDownloadOption(R.string.model_starter_name, R.string.model_starter_details, R.string.model_starter_guidance, R.string.model_starter_url),
    ModelDownloadOption(R.string.model_balanced_name, R.string.model_balanced_details, R.string.model_balanced_guidance, R.string.model_balanced_url),
    ModelDownloadOption(R.string.model_larger_name, R.string.model_larger_details, R.string.model_larger_guidance, R.string.model_larger_url),
)

@Composable
internal fun ChatScreen(viewModel: ModelImportViewModel, promptViewModel: PromptDraftViewModel) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val session by viewModel.sessionState.collectAsStateWithLifecycle()
    val conversation by viewModel.conversation.collectAsStateWithLifecycle()
    val listState = rememberLazyListState()
    var displayedTurns by rememberSaveable { mutableIntStateOf(0) }
    LaunchedEffect(conversation.size) {
        if (conversation.size > displayedTurns) listState.scrollToItem(0)
        displayedTurns = conversation.size
    }
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    Column(Modifier.fillMaxSize().imePadding()) {
        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).fillMaxWidth().testTag("conversation"),
            reverseLayout = true,
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(conversation.size, key = { conversation.lastIndex - it }) { position ->
                val index = conversation.lastIndex - position
                PromptReplyCard(conversation[index], position == 0)
            }
        }
        PromptComposer(
            value = promptViewModel.value,
            onValueChange = promptViewModel::updateValue,
            onClear = promptViewModel::clear,
            modelReady = session is ModelSessionState.Ready,
            busy = state.initializing || state.importing || session.isBusy,
            generating = session is ModelSessionState.Generating,
            stopping = (session as? ModelSessionState.Generating)?.stopping == true,
            onStop = viewModel::stopGeneration,
            onSend = {
                if (viewModel.submitPrompt(promptViewModel.value.text)) {
                    keyboard?.hide()
                    focus.clearFocus()
                }
            },
        )
    }
}

@Composable
internal fun ModelsScreen(viewModel: ModelImportViewModel) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val session by viewModel.sessionState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(viewModel::import)
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item { ModelSessionCard(session, viewModel::unloadModel, viewModel::cancelModelLoad) }
        item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Import a model", style = MaterialTheme.typography.titleMedium)
                    Text("A copy is saved in Pocket LLM. The original file stays where it is, so allow space for both copies.")
                    Button(
                        onClick = { picker.launch(arrayOf("*/*")) },
                        enabled = !state.initializing && !state.importing && !session.isBusy,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(if (state.importing) "Importing…" else "Choose GGUF file")
                    }
                    if (state.initializing) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text("Checking saved models…")
                    }
                    if (state.importing) {
                        val total = state.totalBytes
                        if (total != null && total > 0) {
                            LinearProgressIndicator(
                                progress = { (state.copiedBytes.toFloat() / total).coerceIn(0f, 1f) },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        } else {
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                        }
                        val copied = Formatter.formatFileSize(context, state.copiedBytes)
                        Text(if (total != null) "$copied of ${Formatter.formatFileSize(context, total)}" else "$copied imported")
                        TextButton(onClick = viewModel::cancelImport) { Text("Cancel import") }
                    }
                    state.message?.let { message ->
                        Text(
                            message,
                            color = if (state.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }
                }
            }
        }
        item {
            Text("Imported models", style = MaterialTheme.typography.titleLarge)
            if (!state.initializing && state.models.isEmpty()) {
                Text("No models imported yet. Choose a downloaded .gguf file above.")
            }
        }
        items(state.models, key = { it.id }) { model ->
            Card(Modifier.fillMaxWidth().testTag("model_${model.id}")) {
                Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(model.displayName, style = MaterialTheme.typography.titleMedium)
                    Text("${Formatter.formatFileSize(context, model.sizeBytes)} · Saved on this device")
                    val loaded = (session as? ModelSessionState.Ready)?.model?.id == model.id ||
                        (session as? ModelSessionState.Generating)?.ready?.model?.id == model.id
                    val loading = (session as? ModelSessionState.Loading)?.model?.id == model.id
                    Button(
                        onClick = { viewModel.loadModel(model.id) },
                        enabled = !state.importing && !session.isBusy && !loaded,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(stringResource(when {
                            loaded -> R.string.model_loaded
                            loading -> R.string.model_loading
                            else -> R.string.load_model
                        }))
                    }
                }
            }
        }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.model_download_heading), style = MaterialTheme.typography.titleLarge)
                Text(stringResource(R.string.model_download_instructions))
                Text(stringResource(R.string.model_hardware_guidance), style = MaterialTheme.typography.bodySmall)
            }
        }
        items(modelDownloads, key = { it.nameRes }) { option ->
            ModelDownloadCard(option, enabled = !state.importing && !session.isBusy)
        }
        item {
            Text(
                "Imported models stay on this device. They are removed if you uninstall Pocket LLM or clear its app data.",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun ModelSessionCard(state: ModelSessionState, onUnload: () -> Unit, onCancel: () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.active_model), style = MaterialTheme.typography.titleMedium)
            when (state) {
                ModelSessionState.Unloaded -> Text(stringResource(R.string.no_model_loaded))
                is ModelSessionState.Loading -> {
                    Text(state.model.displayName)
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text(stringResource(if (state.cancelling) R.string.model_cancelling else R.string.model_loading))
                    TextButton(onClick = onCancel, enabled = !state.cancelling) {
                        Text(stringResource(R.string.cancel_model_load))
                    }
                }
                is ModelSessionState.Ready -> {
                    Text(state.model.displayName)
                    Text(stringResource(R.string.model_ready), color = MaterialTheme.colorScheme.primary)
                    OutlinedButton(onClick = onUnload) { Text(stringResource(R.string.unload_model)) }
                }
                is ModelSessionState.Generating -> {
                    Text(state.ready.model.displayName)
                    Text(stringResource(if (state.stopping) R.string.prompt_stopping else R.string.prompt_generating))
                }
                ModelSessionState.Unloading -> {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text(stringResource(R.string.model_unloading))
                }
                is ModelSessionState.Error -> Text(
                    state.message,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            Text(stringResource(R.string.model_unload_explanation), style = MaterialTheme.typography.bodySmall)
        }
    }
}

private val replyGradient = Brush.linearGradient(
    listOf(Color(0xFF172940), Color(0xFF28213D), Color(0xFF163338)),
)
private val ReplyAccent = Color(0xFFB6DAED)
private val ReplyText = Color(0xFFF3F2FA)

@Composable
private fun PromptReplyCard(state: PromptSubmissionState, latest: Boolean) {
    val prompt = when (state) {
        is PromptSubmissionState.Running -> state.prompt
        is PromptSubmissionState.Completed -> state.prompt
        is PromptSubmissionState.Stopped -> state.prompt
        is PromptSubmissionState.Failed -> state.prompt
    }
    val modelName = when (state) {
        is PromptSubmissionState.Running -> state.modelName
        is PromptSubmissionState.Completed -> state.modelName
        is PromptSubmissionState.Stopped -> state.modelName
        is PromptSubmissionState.Failed -> state.modelName
    }
    Card(Modifier.fillMaxWidth().then(if (latest) Modifier.testTag("prompt_reply") else Modifier)) {
        Column {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.you_heading), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                SelectionContainer { Text(prompt) }
            }
            androidx.compose.runtime.CompositionLocalProvider(androidx.compose.material3.LocalContentColor provides ReplyText) {
                Column(
                    Modifier.fillMaxWidth().background(replyGradient).padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(modelName, style = MaterialTheme.typography.labelLarge, color = ReplyAccent)
                    when (state) {
                        is PromptSubmissionState.Running -> {
                            if (state.text.isNotEmpty()) Text(state.text)
                            LinearProgressIndicator(Modifier.fillMaxWidth(), color = ReplyAccent, trackColor = Color(0xFF465169))
                            Text(stringResource(if (state.stopping) R.string.prompt_stopping else R.string.prompt_generating))
                        }
                        is PromptSubmissionState.Completed -> {
                            ReplyText(state.result.text)
                            if (state.result.limitReached) Text(stringResource(R.string.reply_limit), style = MaterialTheme.typography.bodySmall)
                        }
                        is PromptSubmissionState.Stopped -> {
                            if (state.text.isNotEmpty()) ReplyText(state.text)
                            Text(
                                stringResource(R.string.reply_stopped),
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                            )
                        }
                        is PromptSubmissionState.Failed -> {
                            if (state.partialText.isNotEmpty()) ReplyText(state.partialText)
                            Text(
                                state.message,
                                color = Color(0xFFFFB4B0),
                                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ModelDownloadCard(option: ModelDownloadOption, enabled: Boolean) {
    val context = LocalContext.current
    val downloadUrl = stringResource(option.urlRes)
    val modelName = stringResource(option.nameRes)

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(modelName, style = MaterialTheme.typography.titleMedium)
            Text(stringResource(option.detailsRes), color = MaterialTheme.colorScheme.primary)
            Text(stringResource(option.guidanceRes))
            OutlinedButton(
                onClick = {
                    try {
                        context.startActivity(
                            Intent(Intent.ACTION_VIEW, Uri.parse(downloadUrl))
                                .addCategory(Intent.CATEGORY_BROWSABLE)
                        )
                    } catch (_: ActivityNotFoundException) {
                        Toast.makeText(context, R.string.model_download_no_browser, Toast.LENGTH_LONG).show()
                    }
                },
                enabled = enabled,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(R.string.download_model, modelName))
            }
        }
    }
}

@Composable
private fun ReplyText(response: String) {
    if (response.isBlank()) {
        Text(stringResource(R.string.reply_empty))
        return
    }
    SelectionContainer { Text(response) }
    val context = LocalContext.current
    val label = stringResource(R.string.copy_response)
    TextButton(onClick = {
        val clipboard = context.getSystemService(android.content.ClipboardManager::class.java)
        clipboard.setPrimaryClip(android.content.ClipData.newPlainText(label, response))
        if (android.os.Build.VERSION.SDK_INT < 33) {
            android.widget.Toast.makeText(context, R.string.response_copied, android.widget.Toast.LENGTH_SHORT).show()
        }
    }) {
        Text(label, color = Color.White)
    }
}
