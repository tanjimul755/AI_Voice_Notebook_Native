package com.example.data

import com.example.audio.AudioFileManager
import com.example.model.VoiceNote
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.io.File

/**
 * Repository interface defining data operations for Voice Notes.
 * Abstracts the Room persistence and audio file deletion.
 */
interface VoiceNoteRepository {
    fun getAllNotes(): Flow<List<VoiceNote>>
    fun searchNotes(query: String): Flow<List<VoiceNote>>
    suspend fun getNoteById(id: Long): VoiceNote?
    suspend fun saveNote(
        title: String,
        file: File,
        durationMs: Long,
        tags: String = "",
        transcription: String? = null
    ): VoiceNote
    suspend fun updateNoteTitle(id: Long, newTitle: String)
    suspend fun updateTranscription(id: Long, transcription: String)
    suspend fun editTranscription(id: Long, newTranscription: String)
    suspend fun undoTranscription(id: Long): Boolean
    suspend fun updateReminder(id: Long, reminderTimestamp: Long?)
    suspend fun updateReminderDetails(
        id: Long,
        timestamp: Long?,
        task: String?,
        isEnabled: Boolean,
        status: String
    )
    suspend fun getActiveFutureReminders(currentTime: Long): List<VoiceNote>
    suspend fun findActiveReminderByQuery(query: String): VoiceNote?
    suspend fun toggleStarred(id: Long)
    suspend fun toggleArchived(id: Long)
    suspend fun setNotesArchived(ids: List<Long>, archived: Boolean)
    suspend fun deleteNote(note: VoiceNote): Boolean
    suspend fun deleteNotes(notes: List<VoiceNote>): Int
    suspend fun getAllNotesSnapshot(): List<VoiceNote>
    suspend fun deleteAllNotes(): Int
}

class VoiceNoteRepositoryImpl(
    private val dao: VoiceNoteDao,
    private val audioFileManager: AudioFileManager
) : VoiceNoteRepository {

    override fun getAllNotes(): Flow<List<VoiceNote>> {
        return dao.getAllVoiceNotes().map { list ->
            list.map { it.toDomain() }
        }
    }

    override fun searchNotes(query: String): Flow<List<VoiceNote>> {
        return dao.searchVoiceNotes(query).map { list ->
            list.map { it.toDomain() }
        }
    }

    override suspend fun getNoteById(id: Long): VoiceNote? {
        return dao.getVoiceNoteById(id)?.toDomain()
    }

    override suspend fun saveNote(
        title: String,
        file: File,
        durationMs: Long,
        tags: String,
        transcription: String?
    ): VoiceNote {
        audioFileManager.syncFileToSelectedFolder(file)
        val fileSize = file.length()
        val entity = VoiceNoteEntity(
            title = title.ifBlank { "Voice Note" },
            filePath = file.absolutePath,
            durationMs = durationMs,
            fileSizeBytes = fileSize,
            createdAtTimestamp = System.currentTimeMillis(),
            transcription = transcription,
            tags = tags,
            isStarred = false
        )
        val insertedId = dao.insertVoiceNote(entity)
        return entity.copy(id = insertedId).toDomain()
    }

    override suspend fun updateNoteTitle(id: Long, newTitle: String) {
        if (newTitle.isNotBlank()) {
            dao.updateTitle(id, newTitle.trim())
        }
    }

    override suspend fun updateTranscription(id: Long, transcription: String) {
        dao.updateTranscription(id, transcription.trim())
    }

    override suspend fun editTranscription(id: Long, newTranscription: String) {
        val current = dao.getVoiceNoteById(id)
        if (current != null) {
            val oldTranscription = current.transcription
            dao.updateTranscriptionWithHistory(id, newTranscription.trim(), oldTranscription)
        }
    }

    override suspend fun undoTranscription(id: Long): Boolean {
        val current = dao.getVoiceNoteById(id)
        return if (current != null && current.previousTranscription != null) {
            val prev = current.previousTranscription
            val now = current.transcription
            dao.updateTranscriptionWithHistory(id, prev, now)
            true
        } else {
            false
        }
    }

    override suspend fun updateReminder(id: Long, reminderTimestamp: Long?) {
        dao.updateReminder(id, reminderTimestamp)
    }

    override suspend fun updateReminderDetails(
        id: Long,
        timestamp: Long?,
        task: String?,
        isEnabled: Boolean,
        status: String
    ) {
        dao.updateReminderDetails(id, timestamp, task, isEnabled, status)
    }

    override suspend fun getActiveFutureReminders(currentTime: Long): List<VoiceNote> {
        return dao.getActiveFutureReminders(currentTime).map { it.toDomain() }
    }

    override suspend fun findActiveReminderByQuery(query: String): VoiceNote? {
        return dao.findActiveReminderByQuery(query)?.toDomain()
    }

    override suspend fun toggleStarred(id: Long) {
        dao.toggleStarred(id)
    }

    override suspend fun toggleArchived(id: Long) {
        dao.toggleArchived(id)
    }

    override suspend fun setNotesArchived(ids: List<Long>, archived: Boolean) {
        if (ids.isEmpty()) return
        ids.chunked(500).forEach { chunk ->
            dao.setArchivedByIds(chunk, archived)
        }
    }

    override suspend fun deleteNote(note: VoiceNote): Boolean {
        // 1. Delete the physical audio file from device storage
        audioFileManager.deleteAudioFile(note.filePath)
        // 2. Delete the database record
        dao.deleteVoiceNoteById(note.id)
        return true
    }

    override suspend fun deleteNotes(notes: List<VoiceNote>): Int {
        if (notes.isEmpty()) return 0
        audioFileManager.deleteAllAudioFiles(notes.map { it.filePath })
        notes.map { it.id }.chunked(500).forEach { chunk ->
            dao.deleteVoiceNotesByIds(chunk)
        }
        return notes.size
    }

    override suspend fun getAllNotesSnapshot(): List<VoiceNote> {
        return dao.getAllVoiceNotesOnce().map { it.toDomain() }
    }

    override suspend fun deleteAllNotes(): Int {
        val allNotes = dao.getAllVoiceNotesOnce()
        audioFileManager.deleteAllAudioFiles(allNotes.map { it.filePath })
        dao.deleteAllVoiceNotes()
        return allNotes.size
    }
}
