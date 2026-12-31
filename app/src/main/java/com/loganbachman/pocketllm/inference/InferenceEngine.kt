package com.loganbachman.pocketllm.inference

import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/** All operations run on the session's single worker thread. */
interface InferenceEngine : AutoCloseable {
    fun load(file: File, cancelled: AtomicBoolean): String
    fun unload()
}

internal class NativeBridge {
    external fun create(): Long
    external fun load(handle: Long, path: String, cancelled: AtomicBoolean): String
    external fun unload(handle: Long)
    external fun destroy(handle: Long)
}

internal class LlamaInferenceEngine : InferenceEngine {
    private var handle = 0L
    private val bridge by lazy {
        System.loadLibrary("pocketllm")
        NativeBridge()
    }

    override fun load(file: File, cancelled: AtomicBoolean): String {
        check(file.isFile && file.canRead()) { "The saved model cannot be read. Please import it again." }
        if (handle == 0L) handle = bridge.create()
        check(handle != 0L) { "Could not initialize the model engine." }
        return bridge.load(handle, file.absolutePath, cancelled)
    }

    override fun unload() {
        if (handle != 0L) bridge.unload(handle)
    }

    override fun close() {
        if (handle != 0L) {
            bridge.destroy(handle)
            handle = 0L
        }
    }
}
