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
    data object Unloading : ModelSessionState
    data class Error(val message: String) : ModelSessionState
}

val ModelSessionState.isBusy: Boolean
    get() = this is ModelSessionState.Loading || this is ModelSessionState.Unloading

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
