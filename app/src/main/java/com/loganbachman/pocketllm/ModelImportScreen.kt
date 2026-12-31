package com.loganbachman.pocketllm

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.text.format.Formatter
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
fun ModelImportScreen(viewModel: ModelImportViewModel, promptViewModel: PromptDraftViewModel) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val session by viewModel.sessionState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(viewModel::import)
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().safeDrawingPadding().imePadding(),
        contentPadding = PaddingValues(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Pocket LLM", style = MaterialTheme.typography.headlineLarge)
                Text("Bring your own model", style = MaterialTheme.typography.titleLarge)
                Text("Import a GGUF file from your phone to get started.")
            }
        }
        item {
            ModelSessionCard(session, viewModel::unloadModel, viewModel::cancelModelLoad)
        }
        item(key = "prompt_composer") {
            PromptComposer(promptViewModel.value, promptViewModel::updateValue, promptViewModel::clear)
        }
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
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(model.displayName, style = MaterialTheme.typography.titleMedium)
                    Text("${Formatter.formatFileSize(context, model.sizeBytes)} · Saved on this device")
                    val loaded = (session as? ModelSessionState.Ready)?.model?.id == model.id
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
