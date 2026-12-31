package com.loganbachman.pocketllm.models

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CancellationException

class GgufFileImporterTest {
    @get:Rule val temporaryFolder = TemporaryFolder()
    private val importer = GgufFileImporter()
    private val ampleSpace = { 4L * 1024 * 1024 * 1024 }

    private fun fixture(version: Int = 3): ByteArray =
        ByteBuffer.allocate(256).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("GGUF".toByteArray(Charsets.US_ASCII))
            putInt(version)
            putLong(1)
            putLong(0)
        }.array()

    @Test fun copiesVersionTwoAndThreeWithoutChangingBytes() {
        for (version in 2..3) {
            val bytes = fixture(version)
            val destination = temporaryFolder.newFile("model-$version.gguf")
            var progress = 0L
            val size = importer.copy(bytes.inputStream(), destination, bytes.size.toLong(), ampleSpace,
                onProgress = { progress = it })
            assertArrayEquals(bytes, destination.readBytes())
            assertEquals(bytes.size.toLong(), size)
            assertEquals(size, progress)
        }
    }

    @Test fun handlesUnknownSizeAndShortStreamReads() {
        val bytes = fixture()
        val source = object : ByteArrayInputStream(bytes) {
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
                super.read(buffer, offset, minOf(length, 3))
        }
        val destination = temporaryFolder.newFile()
        importer.copy(source, destination, null, ampleSpace)
        assertArrayEquals(bytes, destination.readBytes())
    }

    @Test fun rejectsInvalidAndTruncatedHeaders() {
        for (bytes in listOf("not a model".toByteArray(), ByteArray(256), fixture(99), fixture().copyOf(24))) {
            assertFailedImport(bytes.inputStream(), bytes.size.toLong(), IOException::class.java)
        }
    }

    @Test fun rejectsSizeMismatch() {
        val bytes = fixture()
        assertFailedImport(bytes.inputStream(), 500L, IOException::class.java)
        assertFailedImport(bytes.inputStream(), 100L, IOException::class.java)
    }

    @Test fun rejectsInsufficientStorageBeforeReading() {
        val destination = temporaryFolder.newFile()
        val source = object : InputStream() {
            override fun read(): Int = throw AssertionError("Must check space before reading")
        }
        assertThrows(IOException::class.java) {
            importer.copy(source, destination, 1024, { 1024 })
        }
        assertFalse(destination.exists())
    }

    @Test fun removesPartialFileWhenStorageRunsOut() {
        val destination = temporaryFolder.newFile()
        var checks = 0
        assertThrows(IOException::class.java) {
            importer.copy(fixture().inputStream(), destination, 256,
                availableBytes = { if (++checks == 1) ampleSpace() else 0 })
        }
        assertFalse(destination.exists())
    }

    @Test fun cancellationRemovesPartialFileAndClosesSource() {
        var closed = false
        val source = object : ByteArrayInputStream(fixture()) {
            override fun close() { closed = true; super.close() }
        }
        val destination = temporaryFolder.newFile()
        assertThrows(CancellationException::class.java) {
            importer.copy(source, destination, null, ampleSpace,
                checkCancelled = { throw CancellationException() })
        }
        assertFalse(destination.exists())
        assertTrue(closed)
    }

    @Test fun readFailureRemovesPartialFile() {
        val bytes = fixture()
        val source = object : InputStream() {
            private var position = 0
            override fun read(): Int {
                if (position >= 100) throw IOException("Disconnected provider")
                return bytes[position++].toInt() and 0xff
            }
        }
        assertFailedImport(source, null, IOException::class.java)
    }

    private fun assertFailedImport(source: InputStream, size: Long?, error: Class<out Throwable>) {
        val destination = temporaryFolder.newFile()
        assertThrows(error) { importer.copy(source, destination, size, ampleSpace) }
        assertFalse(destination.exists())
    }
}
