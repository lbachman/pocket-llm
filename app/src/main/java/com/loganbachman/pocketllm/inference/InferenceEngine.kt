package com.loganbachman.pocketllm.inference

import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/** All operations run on the session's single worker thread. */
interface InferenceEngine : AutoCloseable {
    fun load(file: File, cancelled: AtomicBoolean): String
    fun generate(prompt: String, cancelled: AtomicBoolean, maxTokens: Int = 256, onText: (String) -> Unit = {}): GenerationResult
    fun unload()
}

data class GenerationResult(val text: String, val outputTokens: Int, val limitReached: Boolean)

internal class NativeGenerationResult(val bytes: ByteArray, val outputTokens: Int, val limitReached: Boolean)

/** Decodes complete characters as token bytes arrive on the inference worker. */
internal class TokenStream(private val onText: (String) -> Unit) {
    private val decoder = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPLACE)
    private var remainder = byteArrayOf()

    fun accept(bytes: ByteArray) {
        val input = ByteBuffer.wrap(if (remainder.isEmpty()) bytes else remainder + bytes)
        val chars = CharBuffer.allocate(input.remaining())
        decoder.decode(input, chars, false)
        remainder = ByteArray(input.remaining()).also { input.get(it) }
        chars.flip()
        if (chars.hasRemaining()) onText(chars.toString())
    }
}

internal class NativeBridge {
    external fun create(): Long
    external fun load(handle: Long, path: String, cancelled: AtomicBoolean): String
    external fun generate(handle: Long, prompt: ByteArray, maxTokens: Int, cancelled: AtomicBoolean, stream: TokenStream): NativeGenerationResult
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

    override fun generate(prompt: String, cancelled: AtomicBoolean, maxTokens: Int, onText: (String) -> Unit): GenerationResult {
        check(handle != 0L) { "Load a model before sending a prompt." }
        require(prompt.isNotBlank()) { "Enter a prompt before sending." }
        require(prompt.length <= 65536) { "Shorten the prompt and try again." }
        require(maxTokens in 1..256) { "The response limit must be between 1 and 256 tokens." }
        val result = bridge.generate(handle, prompt.toByteArray(Charsets.UTF_8), maxTokens, cancelled, TokenStream(onText))
        return GenerationResult(result.bytes.toString(Charsets.UTF_8), result.outputTokens, result.limitReached)
    }

    override fun close() {
        if (handle != 0L) {
            bridge.destroy(handle)
            handle = 0L
        }
    }
}
