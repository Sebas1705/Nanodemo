package es.sebas1705.nanodemo.feature.lab.rag

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

/**
 * Documents persisted as JSON in app storage, one file per document so saving one does not rewrite the rest
 * (a document carries all of its chunk vectors). A file that cannot be read back is skipped, not fatal: it is
 * reported through `lastSkipped` so the UI can say so.
 *
 * Uses `kotlinx.serialization` and `java.io.File` only, so it runs in JVM unit tests with a temp directory.
 */
class RagDocumentStore(private val directory: File) {

    private val lock = Mutex()
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    /** Names of files that failed to load in the last [loadAll]. */
    var lastSkipped: List<String> = emptyList()
        private set

    private fun fileFor(id: String) = File(directory, id.replace(Regex("[^A-Za-z0-9_.-]"), "_") + ".json")

    suspend fun loadAll(): List<RagDocument> = withContext(Dispatchers.IO) {
        val skipped = mutableListOf<String>()
        val docs = directory.listFiles { f -> f.isFile && f.extension == "json" }.orEmpty().mapNotNull { file ->
            try {
                json.decodeFromString(RagDocument.serializer(), file.readText())
            } catch (e: Exception) {
                skipped += file.name
                null
            }
        }
        lastSkipped = skipped
        docs.sortedWith(compareBy({ it.origin != DocumentOrigin.SAMPLE }, { it.addedAtMs }, { it.title }))
    }

    /** Writes atomically if the caller still wants this version of the document. */
    suspend fun save(document: RagDocument, isWanted: () -> Boolean = { true }): Boolean = lock.withLock {
        withContext(Dispatchers.IO) {
            if (!isWanted()) return@withContext false
            directory.mkdirs()
            val target = fileFor(document.id)
            val temp = File(directory, target.name + ".part")
            try {
                temp.writeText(json.encodeToString(RagDocument.serializer(), document))
                ensureActive()
                if (!isWanted()) return@withContext false
                Files.move(temp.toPath(), target.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
                true
            } finally {
                temp.delete()
            }
        }
    }

    suspend fun delete(id: String) = lock.withLock {
        withContext(Dispatchers.IO) { deleteFile(fileFor(id)) }
    }

    suspend fun deleteAll() = lock.withLock {
        withContext(Dispatchers.IO) {
            if (!directory.exists()) return@withContext
            val files = directory.listFiles() ?: throw IOException("Could not list documents")
            files.forEach(::deleteFile)
        }
    }

    private fun deleteFile(file: File) {
        Files.deleteIfExists(file.toPath())
    }
}
