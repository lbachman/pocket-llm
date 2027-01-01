package com.loganbachman.pocketllm.inference

import com.loganbachman.pocketllm.models.ImportedModel
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class ModelSessionTest {
    private fun model(id: String) = ImportedModel(id, "$id.gguf", 100, 0, File("$id.gguf"))

    @Test fun loadsSwitchesAndUnloadsInOrder() {
        val engine = FakeEngine()
        val session = ModelSession(engine)
        try {
            session.load(model("first"))
            await { session.state.value is ModelSessionState.Ready }
            session.load(model("second"))
            await { (session.state.value as? ModelSessionState.Ready)?.model?.id == "second" }
            assertEquals(listOf("unload", "load:first.gguf", "unload", "load:second.gguf"), engine.events.toList())
            session.unload()
            await { session.state.value == ModelSessionState.Unloaded }
            assertNull(engine.active)
        } finally { session.close() }
        assertTrue(engine.closed.await(5, TimeUnit.SECONDS))
    }

    @Test fun failedLoadReleasesResourcesAndAllowsRetry() {
        val engine = FakeEngine()
        val session = ModelSession(engine)
        try {
            engine.fail = true
            session.load(model("bad"))
            await { session.state.value is ModelSessionState.Error }
            engine.fail = false
            session.load(model("good"))
            await { session.state.value is ModelSessionState.Ready }
            assertEquals("good.gguf", engine.active)
        } finally { session.close() }
    }

    @Test fun closeDuringLoadCancelsBeforeDestroyingHandle() {
        val engine = FakeEngine(block = true)
        val session = ModelSession(engine)
        session.load(model("slow"))
        assertTrue(engine.started.await(5, TimeUnit.SECONDS))
        session.close()
        assertTrue(engine.closed.await(5, TimeUnit.SECONDS))
        assertTrue(engine.sawCancellation)
        assertNull(engine.active)
    }

    @Test fun cancelLoadDoesNotPublishReadyOrAcceptASecondConcurrentLoad() {
        val engine = FakeEngine(block = true)
        val session = ModelSession(engine)
        try {
            session.load(model("slow"))
            assertTrue(engine.started.await(5, TimeUnit.SECONDS))
            session.load(model("ignored"))
            session.cancelLoad()
            await { session.state.value == ModelSessionState.Unloaded }
            assertFalse(engine.events.contains("load:ignored.gguf"))
            assertTrue(engine.sawCancellation)
        } finally { session.close() }
    }

    @Test fun insufficientMemoryDoesNotCallNativeLoad() {
        val engine = FakeEngine()
        val session = ModelSession(engine) { throw IOException("Not enough memory") }
        try {
            session.load(model("large"))
            await { session.state.value is ModelSessionState.Error }
            assertFalse(engine.events.any { it.startsWith("load:") })
        } finally { session.close() }
    }

    @Test fun rejectsBlankAndUnloadedSubmissions() {
        val engine = FakeEngine()
        val session = ModelSession(engine)
        try {
            assertFalse(session.submit("hello"))
            session.load(model("chat"))
            await { session.state.value is ModelSessionState.Ready }
            assertFalse(session.submit("  \n  "))
            assertEquals(0, engine.prompts.size)
            assertTrue(session.conversation.value.isEmpty())
        } finally { session.close() }
    }

    @Test fun submitsExactPromptAndReturnsToReady() {
        val engine = FakeEngine()
        val session = ModelSession(engine)
        try {
            session.load(model("chat"))
            await { session.state.value is ModelSessionState.Ready }
            val prompt = "  Hello 🌍\n世界  "
            assertTrue(session.submit(prompt))
            await { session.state.value is ModelSessionState.Ready && session.conversation.value.lastOrNull() is PromptSubmissionState.Completed }
            assertEquals(listOf(prompt), engine.prompts.toList())
            val completed = session.conversation.value.lastOrNull() as PromptSubmissionState.Completed
            assertEquals(prompt, completed.prompt)
            assertEquals("Test reply", completed.result.text)
        } finally { session.close() }
    }

    @Test fun incompleteUtf8IsHeldAcrossTokenBoundaries() {
        val updates = mutableListOf<String>()
        val stream = TokenStream { updates.add(it) }
        val bytes = "🌍".toByteArray()
        stream.accept(byteArrayOf(65) + bytes.take(2).toByteArray())
        assertEquals(listOf("A"), updates)
        stream.accept(bytes.drop(2).toByteArray())
        assertEquals(listOf("A", "🌍"), updates)
    }

    @Test fun blocksDuplicateSendAndModelChangesDuringGeneration() {
        val engine = FakeEngine(blockGeneration = true)
        val session = ModelSession(engine)
        try {
            session.load(model("chat"))
            await { session.state.value is ModelSessionState.Ready }
            assertTrue(session.submit("first"))
            assertTrue(engine.generating.await(5, TimeUnit.SECONDS))
            assertEquals("Test", (session.conversation.value.last() as PromptSubmissionState.Running).text)
            assertFalse(session.submit("second"))
            session.load(model("ignored"))
            session.unload()
            assertTrue(session.state.value is ModelSessionState.Generating)
            engine.finishGeneration.countDown()
            await { session.state.value is ModelSessionState.Ready }
            assertEquals(listOf("first"), engine.prompts.toList())
            assertEquals("chat.gguf", engine.active)
        } finally { session.close() }
    }

    @Test fun generationFailureKeepsModelReadyAndAllowsRetry() {
        val engine = FakeEngine()
        val session = ModelSession(engine)
        try {
            session.load(model("chat"))
            await { session.state.value is ModelSessionState.Ready }
            engine.failGeneration = true
            session.submit("too long")
            await { session.state.value is ModelSessionState.Ready && session.conversation.value.lastOrNull() is PromptSubmissionState.Failed }
            assertEquals("chat.gguf", engine.active)
            engine.failGeneration = false
            val failure = session.conversation.value.single()
            assertTrue(session.submit("retry"))
            await { session.state.value is ModelSessionState.Ready && session.conversation.value.lastOrNull() is PromptSubmissionState.Completed }
            assertEquals(2, session.conversation.value.size)
            assertEquals(failure, session.conversation.value.first())
        } finally { session.close() }
    }

    @Test fun closeCancelsGenerationBeforeDestroyingTheEngine() {
        val engine = FakeEngine(blockGeneration = true)
        val session = ModelSession(engine)
        session.load(model("chat"))
        await { session.state.value is ModelSessionState.Ready }
        session.submit("hello")
        assertTrue(engine.generating.await(5, TimeUnit.SECONDS))
        session.close()
        assertTrue(engine.closed.await(5, TimeUnit.SECONDS))
        assertTrue(engine.sawCancellation)
        assertNull(engine.active)
    }

    @Test fun stopKeepsPartialReplyRejectsLateTokensAndWaitsForEngineCleanup() {
        // Exercise cooperative cancellation, a late successful return, and an abort error.
        for (outcome in StopOutcome.entries) {
            val engine = StoppingEngine(outcome)
            val session = ModelSession(engine)
            try {
                session.load(model("chat"))
                await { session.state.value is ModelSessionState.Ready }
                session.submit("earlier")
                await { session.state.value is ModelSessionState.Ready }
                val earlier = session.conversation.value.single()
                session.submit("stop this")
                assertTrue(engine.started.await(5, TimeUnit.SECONDS))

                session.stopGeneration()
                session.stopGeneration()
                assertTrue(engine.cancellation.get())
                assertTrue((session.state.value as ModelSessionState.Generating).stopping)
                val running = session.conversation.value.last() as PromptSubmissionState.Running
                assertTrue(running.stopping)
                assertEquals("Partial 🌍", running.text)
                assertFalse(session.submit("too soon"))
                session.load(model("ignored"))
                session.unload()
                assertEquals("chat.gguf", engine.active)

                engine.finish.countDown()
                await { session.state.value is ModelSessionState.Ready }
                val stopped = session.conversation.value.last() as PromptSubmissionState.Stopped
                assertEquals("Partial 🌍", stopped.text)
                assertEquals("stop this", stopped.prompt)
                assertEquals(earlier, session.conversation.value.first())
                assertEquals("chat.gguf", engine.active)
                session.stopGeneration() // An idle stop cannot poison the next request.
                assertTrue(session.submit("retry"))
                await { session.state.value is ModelSessionState.Ready }
                assertTrue(session.conversation.value.last() is PromptSubmissionState.Completed)
                assertEquals(stopped, session.conversation.value[1])
            } finally {
                engine.finish.countDown()
                session.close()
            }
        }
    }

    @Test fun canStopBeforeFirstTokenAndStopWhileIdleDoesNotCancelLoading() {
        val engine = StoppingEngine(StopOutcome.Cancel, initialText = "")
        val session = ModelSession(engine)
        try {
            session.stopGeneration()
            assertEquals(ModelSessionState.Unloaded, session.state.value)
            session.load(model("chat"))
            session.stopGeneration()
            await { session.state.value is ModelSessionState.Ready }
            session.submit("stop this")
            assertTrue(engine.started.await(5, TimeUnit.SECONDS))
            session.stopGeneration()
            engine.finish.countDown()
            await { session.state.value is ModelSessionState.Ready }
            assertEquals("", (session.conversation.value.single() as PromptSubmissionState.Stopped).text)
            session.unload()
            await { session.state.value == ModelSessionState.Unloaded }
        } finally {
            engine.finish.countDown()
            session.close()
        }
    }

    private enum class StopOutcome { Cancel, Return, Error }

    private class StoppingEngine(
        private val outcome: StopOutcome,
        private val initialText: String = "Partial 🌍",
    ) : InferenceEngine {
        val started = CountDownLatch(1)
        val finish = CountDownLatch(1)
        @Volatile lateinit var cancellation: AtomicBoolean
        @Volatile var active: String? = null

        override fun load(file: File, cancelled: AtomicBoolean): String {
            active = file.name
            return "Test model"
        }
        override fun generate(prompt: String, cancelled: AtomicBoolean, maxTokens: Int, onText: (String) -> Unit): GenerationResult {
            assertFalse("A previous stop leaked into a new request", cancelled.get())
            if (prompt == "stop this") {
                cancellation = cancelled
                onText(initialText)
                started.countDown()
                check(finish.await(5, TimeUnit.SECONDS))
                onText(" late text")
                when (outcome) {
                    StopOutcome.Cancel -> throw java.util.concurrent.CancellationException()
                    StopOutcome.Error -> throw IOException("Native abort")
                    StopOutcome.Return -> Unit
                }
            }
            return GenerationResult("Completed", 1, false)
        }
        override fun unload() { active = null }
        override fun close() { active = null }
    }

    private fun await(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!condition() && System.nanoTime() < deadline) Thread.sleep(5)
        assertTrue("Session did not reach the expected state", condition())
    }

    private class FakeEngine(private val block: Boolean = false, private val blockGeneration: Boolean = false) : InferenceEngine {
        val events = CopyOnWriteArrayList<String>()
        val started = CountDownLatch(1)
        val closed = CountDownLatch(1)
        val generating = CountDownLatch(1)
        val finishGeneration = CountDownLatch(1)
        val prompts = CopyOnWriteArrayList<String>()
        @Volatile var active: String? = null
        @Volatile var fail = false
        @Volatile var sawCancellation = false
        @Volatile var failGeneration = false
        override fun load(file: File, cancelled: AtomicBoolean): String {
            events += "load:${file.name}"
            started.countDown()
            if (block) {
                while (!cancelled.get()) Thread.sleep(5)
                sawCancellation = true
                throw java.util.concurrent.CancellationException()
            }
            active = file.name
            if (fail) throw IOException("Invalid model")
            return "Test model"
        }
        override fun unload() { events += "unload"; active = null }
        override fun generate(prompt: String, cancelled: AtomicBoolean, maxTokens: Int, onText: (String) -> Unit): GenerationResult {
            check(active != null)
            prompts += prompt
            onText("Test")
            generating.countDown()
            if (blockGeneration) {
                while (!finishGeneration.await(5, TimeUnit.MILLISECONDS)) {
                    if (cancelled.get()) {
                        sawCancellation = true
                        throw java.util.concurrent.CancellationException()
                    }
                }
            }
            if (failGeneration) throw IOException("Generation failed")
            return GenerationResult("Test reply", 2, false)
        }
        override fun close() { active = null; closed.countDown() }
    }
}
