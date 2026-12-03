package com.anotir.stemlab.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.anotir.stemlab.separation.EngineType
import com.anotir.stemlab.separation.Stem
import com.anotir.stemlab.work.SeparationWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.UUID

/** Single source of truth for the song library and its on-disk stem files. */
class SongRepository(
    private val context: Context,
    private val dao: SongDao,
) {
    private val root = File(context.filesDir, "songs").apply { mkdirs() }

    val songs = dao.observeAll()
    fun observe(id: String) = dao.observe(id)
    suspend fun get(id: String) = dao.get(id)

    fun songDir(id: String) = File(root, id)
    fun sourceFile(id: String) = File(songDir(id), "source")
    fun stemFile(id: String, stem: Stem) = File(songDir(id), stem.fileName)

    /** Copies the picked document into private storage and queues it for separation. */
    suspend fun import(uri: Uri, engine: EngineType): String = withContext(Dispatchers.IO) {
        val id = UUID.randomUUID().toString()
        val dir = songDir(id).apply { mkdirs() }
        val title = displayName(uri)?.substringBeforeLast('.')?.takeIf { it.isNotBlank() } ?: "Música sem título"
        try {
            context.contentResolver.openInputStream(uri).use { input ->
                input ?: throw IOException("Não foi possível abrir o arquivo")
                sourceFile(id).outputStream().use { input.copyTo(it, 256 * 1024) }
            }
        } catch (e: Exception) {
            dir.deleteRecursively()
            throw e
        }
        dao.insert(Song(id = id, title = title, createdAt = System.currentTimeMillis(), status = SongStatus.QUEUED, stage = "Na fila", engine = engine.name))
        enqueue(id)
        id
    }

    suspend fun retry(id: String, engine: EngineType? = null) {
        if (engine != null) dao.setEngine(id, engine.name)
        dao.updateState(id, SongStatus.QUEUED, "Na fila", 0f, null)
        enqueue(id)
    }

    suspend fun rename(id: String, title: String) = dao.rename(id, title.trim())

    suspend fun setKey(id: String, root: Int, minor: Boolean) = dao.setKey(id, root, minor)

    /** Stems present on disk, in display order. A split lead/backing pair replaces the combined voice. */
    fun availableStems(id: String): List<Stem> {
        var present = Stem.entries.filter { stemFile(id, it).exists() }
        if (Stem.LEAD_VOCALS in present) present = present - Stem.VOCALS
        if (present.any { !it.isVoice && it != Stem.INSTRUMENTAL }) present = present - Stem.INSTRUMENTAL
        return present
    }

    suspend fun delete(id: String) = withContext(Dispatchers.IO) {
        WorkManager.getInstance(context).cancelUniqueWork(workName(id))
        dao.delete(id)
        songDir(id).deleteRecursively()
    }

    private fun enqueue(id: String) {
        val request = OneTimeWorkRequestBuilder<SeparationWorker>()
            .setInputData(workDataOf(SeparationWorker.KEY_SONG_ID to id))
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .addTag(SeparationWorker.TAG)
            .build()
        // One unique work per song; SeparationWorker serialises the heavy part with a process-wide lock.
        WorkManager.getInstance(context)
            .enqueueUniqueWork(workName(id), ExistingWorkPolicy.REPLACE, request)
    }

    private fun workName(id: String) = "separate-$id"

    private fun displayName(uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull() ?: uri.lastPathSegment
}
