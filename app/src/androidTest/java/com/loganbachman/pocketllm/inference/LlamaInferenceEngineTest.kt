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
                engine.unload()
                assertTrue(engine.load(fixture, AtomicBoolean(false)).isNotBlank())
                engine.unload()
            } finally { engine.close() }
        } finally { fixture.delete() }
    }
}
