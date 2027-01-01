package com.loganbachman.pocketllm.inference

import com.loganbachman.pocketllm.models.ImportedModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

sealed interface ModelSessionState {
    data object Unloaded : ModelSessionState
    data class Loading(val model: ImportedModel, val cancelling: Boolean = false) : ModelSessionState
    data class Ready(val model: ImportedModel, val description: String) : ModelSessionState
    data class Generating(val ready: Ready, val stopping: Boolean = false) : ModelSessionState
    data object Unloading : ModelSessionState
    data class Error(val message: String) : ModelSessionState
}

val ModelSessionState.isBusy: Boolean
    get() = this is ModelSessionState.Loading || this is ModelSessionState.Unloading || this is ModelSessionState.Generating

sealed interface PromptSubmissionState {
    data class Running(val prompt: String, val modelName: String, val text: String = "", val stopping: Boolean = false) : PromptSubmissionState
    data class Completed(val prompt: String, val modelName: String, val result: GenerationResult) : PromptSubmissionState
    data class Stopped(val prompt: String, val modelName: String, val text: String) : PromptSubmissionState
    data class Failed(val prompt: String, val modelName: String, val message: String, val partialText: String) : PromptSubmissionState
}

/** Owns native resources independently of Compose, and serializes every engine operation. */
internal class ModelSession(
    private val engine: InferenceEngine,
    private val checkMemory: (ImportedModel) -> Unit = {},
) : AutoCloseable {
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "PocketLlmEngine")
    }
    private val dispatcher = executor.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val mutableState = MutableStateFlow<ModelSessionState>(ModelSessionState.Unloaded)
    val state = mutableState.asStateFlow()
    private val mutableConversation = MutableStateFlow<List<PromptSubmissionState>>(emptyList())
    val conversation = mutableConversation.asStateFlow()
    private var cancelled = AtomicBoolean(false)
    private var closed = false

    @Synchronized
    fun load(model: ImportedModel) {
        if (closed || state.value.isBusy || (state.value as? ModelSessionState.Ready)?.model?.id == model.id) return
        val cancellation = AtomicBoolean(false)
        cancelled = cancellation
        mutableState.value = ModelSessionState.Loading(model)
        scope.launch {
            var ready = false
            try {
                engine.unload()
                if (cancellation.get()) throw CancellationException()
                checkMemory(model)
                val description = engine.load(model.file, cancellation)
                synchronized(this@ModelSession) {
                    if (cancellation.get() || closed) throw CancellationException()
                    ready = true
                    mutableState.value = ModelSessionState.Ready(model, description)
                }
            } catch (_: CancellationException) {
                mutableState.value = ModelSessionState.Unloaded
            } catch (_: LinkageError) {
                mutableState.value = ModelSessionState.Error("The model engine could not start on this device. This build requires ARM64 Android.")
            } catch (error: Exception) {
                mutableState.value = ModelSessionState.Error(error.message ?: "Could not load this model.")
            } finally {
                if (!ready) engine.unload()
            }
        }
    }

    @Synchronized
    fun cancelLoad() {
        val loading = state.value as? ModelSessionState.Loading ?: return
        cancelled.set(true)
        mutableState.value = loading.copy(cancelling = true)
    }

    @Synchronized
    fun unload() {
        if (closed || state.value.isBusy) return
        mutableState.value = ModelSessionState.Unloading
        scope.launch {
            try {
                engine.unload()
                mutableState.value = ModelSessionState.Unloaded
            } catch (error: Exception) {
                mutableState.value = ModelSessionState.Error(error.message ?: "Could not unload this model.")
            }
        }
    }

    @Synchronized
    fun submit(prompt: String): Boolean {
        val ready = state.value as? ModelSessionState.Ready ?: return false
        if (closed || prompt.isBlank()) return false
        val cancellation = AtomicBoolean(false)
        cancelled = cancellation
        val generating = ModelSessionState.Generating(ready)
        mutableState.value = generating
        val previous = conversation.value
        mutableConversation.value = previous + PromptSubmissionState.Running(prompt, ready.model.displayName)
        scope.launch {
            val partial = StringBuilder()
            try {
                val result = engine.generate(prompt, cancellation) { delta ->
                    synchronized(this@ModelSession) {
                        if (!closed && !cancellation.get()) {
                            partial.append(delta)
                            mutableConversation.value = previous + PromptSubmissionState.Running(prompt, ready.model.displayName, partial.toString())
                        }
                    }
                }
                synchronized(this@ModelSession) {
                    if (closed || cancellation.get()) throw CancellationException()
                    mutableConversation.value = previous + PromptSubmissionState.Completed(prompt, ready.model.displayName, result)
                }
            } catch (_: CancellationException) {
                mutableConversation.value = previous + PromptSubmissionState.Stopped(prompt, ready.model.displayName, partial.toString())
            } catch (_: LinkageError) {
                mutableConversation.value = previous + PromptSubmissionState.Failed(prompt, ready.model.displayName, "The model engine could not generate a reply on this device.", partial.toString())
            } catch (error: Exception) {
                synchronized(this@ModelSession) {
                    mutableConversation.value = previous + if (cancellation.get()) {
                        PromptSubmissionState.Stopped(prompt, ready.model.displayName, partial.toString())
                    } else {
                        PromptSubmissionState.Failed(prompt, ready.model.displayName, error.message ?: "Could not generate a reply. Please try again.", partial.toString())
                    }
                }
            } finally {
                synchronized(this@ModelSession) {
                    if (!closed && cancelled === cancellation) mutableState.value = ready
                }
            }
        }
        return true
    }

    @Synchronized
    fun stopGeneration() {
        val generating = state.value as? ModelSessionState.Generating ?: return
        if (closed || generating.stopping) return
        cancelled.set(true)
        mutableState.value = generating.copy(stopping = true)
        val turns = conversation.value
        val running = turns.lastOrNull() as? PromptSubmissionState.Running ?: return
        mutableConversation.value = turns.dropLast(1) + running.copy(stopping = true)
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        cancelled.set(true)
        scope.cancel()
        // Queue destruction after any native load returns; never free a handle in use.
        executor.execute {
            try { engine.close() } finally { dispatcher.close() }
        }
    }
}
