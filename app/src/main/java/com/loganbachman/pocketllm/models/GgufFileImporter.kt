package com.loganbachman.pocketllm.models

import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Checks the container header, not full tensor integrity or engine compatibility. */
internal class GgufFileImporter {
    fun copy(
        source: InputStream,
        destination: File,
        expectedSize: Long?,
        availableBytes: () -> Long,
        checkCancelled: () -> Unit = {},
        onProgress: (Long) -> Unit = {},
    ): Long {
        try {
            DataInputStream(source.buffered()).use { input ->
                if (expectedSize != null && expectedSize > availableBytes() - STORAGE_RESERVE) {
                    throw IOException("Not enough free storage to import this model.")
                }
                val header = ByteArray(24)
                try {
                    input.readFully(header)
                } catch (_: java.io.EOFException) {
                    throw IOException("This file is too short to be a GGUF model.")
                }
                if (!header.copyOfRange(0, 4).contentEquals(byteArrayOf(71, 71, 85, 70))) {
                    throw IOException("Choose a GGUF model file. This file is not GGUF.")
                }
                val values = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
                val version = values.getInt(4)
                if (version !in 2..3) {
                    throw IOException("This GGUF version is not supported. Choose a version 2 or 3 model.")
                }
                if (values.getLong(8) <= 0 || values.getLong(16) < 0) {
                    throw IOException("This GGUF file has an invalid model header.")
                }

                var copied = header.size.toLong()
                destination.outputStream().buffered().use { output ->
                    output.write(header)
                    val buffer = ByteArray(1024 * 1024)
                    while (true) {
                        checkCancelled()
                        val count = input.read(buffer)
                        if (count == -1) break
                        if (availableBytes() - count < STORAGE_RESERVE) {
                            throw IOException("Storage is running low. The incomplete import was removed.")
                        }
                        output.write(buffer, 0, count)
                        copied += count
                        if (expectedSize != null && copied > expectedSize) {
                            throw IOException("The selected file changed during import. Please try again.")
                        }
                        onProgress(copied)
                    }
                }
                if (copied == header.size.toLong() || (expectedSize != null && copied != expectedSize)) {
                    throw IOException("The model file is incomplete. Download it again and retry.")
                }
                checkCancelled()
                onProgress(copied)
                return copied
            }
        } catch (error: Exception) {
            destination.delete()
            throw error
        }
    }

    companion object {
        private const val STORAGE_RESERVE = 64L * 1024 * 1024
    }
}
