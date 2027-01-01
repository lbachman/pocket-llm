package com.loganbachman.pocketllm

import android.app.Application
import android.app.ActivityManager
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.loganbachman.pocketllm.models.ImportedModel
import com.loganbachman.pocketllm.models.ModelStore
import com.loganbachman.pocketllm.inference.LlamaInferenceEngine
import com.loganbachman.pocketllm.inference.ModelSession
import com.loganbachman.pocketllm.inference.isBusy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class ModelImportState(
    val initializing: Boolean = true,
    val importing: Boolean = false,
    val copiedBytes: Long = 0,
    val totalBytes: Long? = null,
    val models: List<ImportedModel> = emptyList(),
    val message: String? = null,
    val isError: Boolean = false,
)

class ModelImportViewModel(application: Application) : AndroidViewModel(application) {
    private val store = ModelStore(application)
    private val mutableState = MutableStateFlow(ModelImportState())
    val state = mutableState.asStateFlow()
    private var importJob: Job? = null
    private val session = ModelSession(LlamaInferenceEngine()) { model ->
        val memory = ActivityManager.MemoryInfo()
        application.getSystemService(ActivityManager::class.java).getMemoryInfo(memory)
        if (memory.lowMemory || memory.availMem < model.sizeBytes + 256L * 1024 * 1024) {
            throw java.io.IOException("Not enough available memory. Close other apps or choose a smaller model.")
        }
    }
    val sessionState = session.state
    val conversation = session.conversation

    init {
        viewModelScope.launch {
            try {
                val models = withContext(Dispatchers.IO) { store.initialize() }
                mutableState.update { it.copy(initializing = false, models = models) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                mutableState.update {
                    it.copy(initializing = false, message = "Could not read saved models. Restart the app to retry.", isError = true)
                }
            }
        }
    }

    fun import(uri: Uri) {
        if (state.value.initializing || state.value.importing || sessionState.value.isBusy) return
        mutableState.update {
            it.copy(importing = true, copiedBytes = 0, totalBytes = null, message = null, isError = false)
        }
        importJob = viewModelScope.launch {
            try {
                val model = withContext(Dispatchers.IO) {
                    store.import(uri) { copied, total ->
                        mutableState.update { it.copy(copiedBytes = copied, totalBytes = total) }
                    }
                }
                mutableState.update { it.copy(message = "Imported ${model.displayName}", isError = false) }
            } catch (cancelled: CancellationException) {
                mutableState.update { it.copy(message = "Import cancelled.", isError = false) }
                throw cancelled
            } catch (error: Exception) {
                mutableState.update {
                    it.copy(message = error.message ?: "Could not import this model. Please try again.", isError = true)
                }
            } finally {
                // Also reconcile a commit that completed immediately before cancellation.
                withContext(NonCancellable + Dispatchers.IO) {
                    val models = store.listModels()
                    mutableState.update { it.copy(importing = false, models = models) }
                }
            }
        }
    }

    fun cancelImport() {
        importJob?.cancel()
    }

    fun loadModel(id: String) {
        if (state.value.initializing || state.value.importing) return
        state.value.models.find { it.id == id }?.let(session::load)
    }

    fun unloadModel() = session.unload()
    fun cancelModelLoad() = session.cancelLoad()
    fun stopGeneration() = session.stopGeneration()

    fun submitPrompt(prompt: String): Boolean {
        if (state.value.initializing || state.value.importing) return false
        return session.submit(prompt)
    }

    override fun onCleared() {
        session.close()
        super.onCleared()
    }
}
