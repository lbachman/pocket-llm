package com.loganbachman.pocketllm.inference

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(AndroidJUnit4::class)
class LlamaInferenceEngineTest {
    @Test fun invalidGgufFailsAndRepeatedUnloadAndCloseAreSafe() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("invalid-model", ".gguf", context.cacheDir)
        try {
            file.writeText("This is not a model")
            val engine = LlamaInferenceEngine()
            try {
                assertThrows(IOException::class.java) { engine.load(file, AtomicBoolean(false)) }
                engine.unload()
                engine.unload()
            } finally { engine.close(); engine.close() }
        } finally { file.delete() }
    }

    @Test fun submissionRequiresALoadedModel() {
        val engine = LlamaInferenceEngine()
        try {
            assertThrows(IllegalStateException::class.java) { engine.generate("Hello", AtomicBoolean(false), 8) }
        } finally { engine.close() }
    }

    @Test fun realModelLoadsUnloadsAndLoadsAgainWhenFixtureIsProvided() {
        val path = InstrumentationRegistry.getArguments().getString("modelPath")
        org.junit.Assume.assumeTrue("Pass -e modelPath with a real GGUF fixture", !path.isNullOrBlank())
        val source = File(path!!)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val fixture = File(context.cacheDir, "engine-test-model.gguf")
        source.inputStream().use { input -> fixture.outputStream().use { input.copyTo(it) } }
        try {
            val engine = LlamaInferenceEngine()
            try {
                assertTrue(engine.load(fixture, AtomicBoolean(false)).isNotBlank())
                val prompt = "Reply with exactly the word hello."
                val streamed = StringBuilder()
                val first = engine.generate(prompt, AtomicBoolean(false), 8) { streamed.append(it) }
                assertEquals(first.text, streamed.toString())
                assertTrue("Expected text from the loaded model", first.text.isNotBlank())
                assertTrue(first.outputTokens in 1..8)
                val repeated = engine.generate(prompt, AtomicBoolean(false), 8)
                assertEquals("Independent requests must not reuse prior KV state", first, repeated)
                assertThrows(IllegalArgumentException::class.java) {
                    engine.generate("word ".repeat(3000), AtomicBoolean(false), 8)
                }
                assertTrue(engine.generate("Say hi to 🌍. Answer briefly.", AtomicBoolean(false), 8).text.isNotBlank())
                assertThrows(java.util.concurrent.CancellationException::class.java) {
                    engine.generate("Hello", AtomicBoolean(true), 8)
                }
                val stop = AtomicBoolean(false)
                val partial = StringBuilder()
                assertThrows(java.util.concurrent.CancellationException::class.java) {
                    engine.generate("Write a long story about a journey.", stop) {
                        partial.append(it)
                        stop.set(true)
                    }
                }
                assertTrue("Expected a token before stopping", partial.isNotEmpty())
                assertTrue(engine.generate(prompt, AtomicBoolean(false), 8).text.isNotBlank())
                engine.unload()
                assertTrue(engine.load(fixture, AtomicBoolean(false)).isNotBlank())
                engine.unload()
            } finally { engine.close() }
        } finally { fixture.delete() }
    }
}
