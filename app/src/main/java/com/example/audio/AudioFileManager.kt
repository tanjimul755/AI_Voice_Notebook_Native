package com.example.audio

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val TAG = "AudioFileManager"

/**
 * Manages persistent audio file storage for AI Voice Notebook.
 * Supports both default app-private storage (`filesDir/voice_notes`) and
 * a user-selected custom storage folder (via Android Storage Access Framework
 * `OpenDocumentTree` URIs or direct directory paths).
 */
class AudioFileManager(private val context: Context) {

    @Volatile
    private var customStorageFolderUri: String? = null

    private val defaultRecordingsDir: File
        get() {
            val dir = File(context.filesDir, "voice_notes")
            if (!dir.exists()) {
                dir.mkdirs()
            }
            return dir
        }

    /**
     * Resolves a writable File directory when a local filesystem folder is configured,
     * or falls back to internal `filesDir/voice_notes` (used as working/native path
     * for MediaRecorder, MediaPlayer, and Whisper when a SAF `content://` tree URI is active).
     */
    private val activeLocalDir: File
        get() {
            val customUri = customStorageFolderUri
            if (!customUri.isNullOrBlank() && !customUri.startsWith("content://")) {
                val cleanPath = if (customUri.startsWith("file://")) {
                    Uri.parse(customUri).path ?: customUri
                } else {
                    customUri
                }
                val dir = File(cleanPath)
                if (dir.exists() || dir.mkdirs()) {
                    if (dir.canWrite()) {
                        return dir
                    }
                }
            }
            return defaultRecordingsDir
        }

    fun setCustomStorageFolder(uriString: String?) {
        customStorageFolderUri = uriString?.takeIf { it.isNotBlank() }
    }

    fun getCustomStorageFolderUri(): String? = customStorageFolderUri

    /**
     * Creates a new unique file handle in the active recordings directory.
     */
    fun createOutputFile(): File {
        val timeStamp = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.getDefault()).format(Date())
        val fileName = "VN_${timeStamp}.m4a"
        return File(activeLocalDir, fileName)
    }

    /**
     * Checks if a file exists on disk.
     */
    fun fileExists(filePath: String): Boolean {
        val file = File(filePath)
        return file.exists() && file.length() > 0
    }

    /**
     * Returns the size of an audio file in bytes.
     */
    fun getFileSize(filePath: String): Long {
        val file = File(filePath)
        return if (file.exists()) file.length() else 0L
    }

    /**
     * Copies a locally recorded audio file into the user-selected Storage Access Framework
     * folder (or custom local directory) if configured.
     */
    fun syncFileToSelectedFolder(localFile: File): Boolean {
        if (!localFile.exists() || localFile.length() == 0L) return false
        val uriStr = customStorageFolderUri ?: return true

        if (!uriStr.startsWith("content://")) {
            // If using a local filesystem directory, migrate/copy if not already inside it
            val targetDir = activeLocalDir
            val destFile = File(targetDir, localFile.name)
            if (localFile.absolutePath == destFile.absolutePath) return true
            return try {
                localFile.copyTo(destFile, overwrite = true)
                true
            } catch (e: Exception) {
                Log.w(TAG, "Could not copy audio to local folder: ${e.message}")
                false
            }
        }

        return try {
            val treeUri = Uri.parse(uriStr)
            val treeDocId = DocumentsContract.getTreeDocumentId(treeUri)
            val parentDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, treeDocId)

            // Replace any existing file with the same name to prevent duplicate "(1)" entries
            deleteFromSafTree(treeUri, localFile.name)

            val createdUri = DocumentsContract.createDocument(
                context.contentResolver,
                parentDocUri,
                "audio/mp4",
                localFile.name
            ) ?: return false

            context.contentResolver.openOutputStream(createdUri)?.use { out ->
                localFile.inputStream().use { input ->
                    input.copyTo(out)
                }
            }
            true
        } catch (e: Exception) {
            Log.w(TAG, "Failed to sync recording to SAF folder: ${e.message}")
            false
        }
    }

    /**
     * Copies all existing recorded files into the newly selected storage folder.
     * Returns the count of files successfully synced/migrated.
     */
    fun syncExistingFilesToSelectedFolder(filePaths: List<String>): Int {
        if (customStorageFolderUri.isNullOrBlank()) return 0
        var synced = 0
        for (path in filePaths) {
            val file = File(path)
            if (file.exists() && file.length() > 0L) {
                if (syncFileToSelectedFolder(file)) {
                    synced++
                }
            }
        }
        return synced
    }

    /**
     * Safely deletes an audio file from persistent storage and any mirrored SAF folder.
     */
    fun deleteAudioFile(filePath: String): Boolean {
        var deleted = true
        try {
            val file = File(filePath)
            val fileName = file.name
            if (file.exists()) {
                deleted = file.delete()
            }
            val uriStr = customStorageFolderUri
            if (!uriStr.isNullOrBlank()) {
                if (uriStr.startsWith("content://")) {
                    deleteFromSafTree(Uri.parse(uriStr), fileName)
                } else {
                    val customCopy = File(activeLocalDir, fileName)
                    if (customCopy.exists()) {
                        customCopy.delete()
                    }
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
            deleted = false
        }
        return deleted
    }

    /**
     * Permanently deletes all voice note audio files from default storage and any selected folder.
     */
    fun deleteAllAudioFiles(knownFilePaths: List<String> = emptyList()) {
        knownFilePaths.forEach { deleteAudioFile(it) }
        try {
            defaultRecordingsDir.listFiles()?.forEach { file ->
                if (file.isFile) {
                    file.delete()
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error clearing default recordings directory: ${e.message}")
        }
        val uriStr = customStorageFolderUri
        if (!uriStr.isNullOrBlank() && !uriStr.startsWith("content://")) {
            try {
                activeLocalDir.listFiles()?.forEach { file ->
                    if (file.isFile && file.extension.equals("m4a", ignoreCase = true)) {
                        file.delete()
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Error clearing custom local recordings directory: ${e.message}")
            }
        }
    }

    /**
     * Resolves a human-readable folder name for a SAF `OpenDocumentTree` URI or path.
     */
    fun resolveFolderDisplayName(uri: Uri): String {
        return try {
            if (uri.scheme == "content" && DocumentsContract.isTreeUri(uri)) {
                val treeDocId = DocumentsContract.getTreeDocumentId(uri)
                if (treeDocId.contains(':')) {
                    val parts = treeDocId.split(':', limit = 2)
                    val volume = if (parts[0].equals("primary", ignoreCase = true)) {
                        "Internal Storage"
                    } else {
                        parts[0]
                    }
                    val subPath = parts[1].trim('/')
                    if (subPath.isBlank()) volume else "$volume / $subPath"
                } else {
                    treeDocId
                }
            } else {
                uri.lastPathSegment?.takeIf { it.isNotBlank() } ?: uri.toString()
            }
        } catch (_: Exception) {
            uri.lastPathSegment ?: uri.toString()
        }
    }

    private fun deleteFromSafTree(treeUri: Uri, targetFileName: String) {
        try {
            val treeDocId = DocumentsContract.getTreeDocumentId(treeUri)
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, treeDocId)
            val projection = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME
            )
            context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                val idIdx = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameIdx = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                while (cursor.moveToNext()) {
                    val docName = cursor.getString(nameIdx)
                    if (docName == targetFileName) {
                        val childDocId = cursor.getString(idIdx)
                        val childDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, childDocId)
                        DocumentsContract.deleteDocument(context.contentResolver, childDocUri)
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Could not clean SAF file '$targetFileName': ${e.message}")
        }
    }

    companion object {
        /**
         * Formats milliseconds into a human-readable mm:ss or hh:mm:ss format.
         */
        fun formatDuration(durationMs: Long): String {
            val totalSeconds = (durationMs / 1000).coerceAtLeast(0)
            val minutes = totalSeconds / 60
            val seconds = totalSeconds % 60
            val hours = minutes / 60

            return if (hours > 0) {
                String.format(Locale.getDefault(), "%02d:%02d:%02d", hours, minutes % 60, seconds)
            } else {
                String.format(Locale.getDefault(), "%02d:%02d", minutes, seconds)
            }
        }

        /**
         * Formats byte size into readable KB or MB.
         */
        fun formatFileSize(bytes: Long): String {
            if (bytes <= 0) return "0 KB"
            val kb = bytes / 1024.0
            return if (kb >= 1024.0) {
                String.format(Locale.getDefault(), "%.1f MB", kb / 1024.0)
            } else {
                String.format(Locale.getDefault(), "%.0f KB", kb)
            }
        }

        /**
         * Formats epoch timestamp into a friendly date/time string.
         */
        fun formatTimestamp(timestampMs: Long): String {
            val sdf = SimpleDateFormat("MMM d, yyyy • h:mm a", Locale.getDefault())
            return sdf.format(Date(timestampMs))
        }
    }
}
