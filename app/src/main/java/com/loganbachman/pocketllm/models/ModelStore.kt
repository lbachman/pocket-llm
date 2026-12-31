package com.loganbachman.pocketllm.models

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.UUID

data class ImportedModel(
    val id: String,
    val displayName: String,
    val sizeBytes: Long,
    val importedAt: Long,
    val file: File,
)

/** Used serially on Dispatchers.IO by the import ViewModel. */
internal class ModelStore(context: Context) {
    private val resolver = context.applicationContext.contentResolver
    // Models are large and replaceable: persist them, but exclude them from Android backup.
    private val directory = File(context.noBackupFilesDir, "models")

    fun initialize(): List<ImportedModel> {
        ensureDirectory()
        directory.listFiles().orEmpty().filter {
            it.name.endsWith(".part") && isModelId(it.name.removeSuffix(".part"))
        }.forEach { it.deleteRecursively() }
        return listModels()
    }

    fun listModels(): List<ImportedModel> = directory.listFiles().orEmpty()
        .filter { it.isDirectory && isModelId(it.name) }
        .mapNotNull { folder ->
            try {
                val metadata = JSONObject(File(folder, "metadata.json").readText())
                val model = File(folder, "model.gguf")
                val size = metadata.getLong("sizeBytes")
                if (!model.isFile || size != model.length()) null else ImportedModel(
                    id = folder.name,
                    displayName = metadata.getString("displayName"),
                    sizeBytes = size,
                    importedAt = metadata.getLong("importedAt"),
                    file = model,
                )
            } catch (_: Exception) {
                // A corrupt record must not prevent other imported models from appearing.
                null
            }
        }.sortedByDescending { it.importedAt }

    suspend fun import(uri: Uri, onProgress: (Long, Long?) -> Unit): ImportedModel {
        ensureDirectory()
        val coroutine = currentCoroutineContext()
        var displayName = "Imported model.gguf"
        var expectedSize: Long? = null
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameColumn = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeColumn = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (nameColumn >= 0 && !cursor.isNull(nameColumn)) {
                        displayName = cursor.getString(nameColumn).ifBlank { displayName }
                    }
                    if (sizeColumn >= 0 && !cursor.isNull(sizeColumn)) {
                        expectedSize = cursor.getLong(sizeColumn).takeIf { it >= 0 }
                    }
                }
            }

        val id = UUID.randomUUID().toString()
        val staging = File(directory, "$id.part")
        val committed = File(directory, id)
        if (!staging.mkdir()) throw IOException("Could not prepare storage for this import.")
        try {
            coroutine.ensureActive()
            onProgress(0, expectedSize)
            val source = resolver.openInputStream(uri)
                ?: throw IOException("Could not open this file. Please select it again.")
            var lastProgressAt = 0L
            val size = GgufFileImporter().copy(
                source = source,
                destination = File(staging, "model.gguf"),
                expectedSize = expectedSize,
                availableBytes = { directory.usableSpace },
                checkCancelled = { coroutine.ensureActive() },
                onProgress = { bytes ->
                    val now = android.os.SystemClock.elapsedRealtime()
                    if (now - lastProgressAt >= 100) {
                        onProgress(bytes, expectedSize)
                        lastProgressAt = now
                    }
                },
            )
            val importedAt = System.currentTimeMillis()
            File(staging, "metadata.json").writeText(JSONObject().apply {
                put("displayName", displayName)
                put("sizeBytes", size)
                put("importedAt", importedAt)
            }.toString())
            coroutine.ensureActive()
            // Commit file and metadata together; interrupted imports remain invisible.
            if (!staging.renameTo(committed)) throw IOException("Could not finish saving this model.")
            return ImportedModel(id, displayName, size, importedAt, File(committed, "model.gguf"))
        } finally {
            if (staging.exists()) staging.deleteRecursively()
        }
    }

    private fun ensureDirectory() {
        if (!directory.isDirectory && !directory.mkdirs()) {
            throw IOException("Could not create the model folder.")
        }
    }

    private fun isModelId(name: String): Boolean =
        runCatching { UUID.fromString(name).toString() == name }.getOrDefault(false)
}
