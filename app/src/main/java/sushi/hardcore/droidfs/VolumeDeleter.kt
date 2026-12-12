package sushi.hardcore.droidfs

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Deletes the encrypted contents of a volume while keeping the database entry
 * untouched until the caller has confirmed the result.  The caller is
 * responsible for removing the database row, biometric hash and SAF grant.
 */
class VolumeDeleter(
    private val context: Context,
    private val volumeManager: VolumeManager,
) {
    companion object {
        private const val TAG = "VolumeDeleter"
    }

    sealed class DeleteResult {
        object Success : DeleteResult()
        object SuccessEmptyRootRemains : DeleteResult()
        object NoWritePermission : DeleteResult()
        data class PartialFailure(val remaining: Int) : DeleteResult()
        data class Error(val message: String?) : DeleteResult()
    }

    suspend fun delete(volume: VolumeData, filesDir: String): DeleteResult = withContext(Dispatchers.IO) {
        // Close the native session before touching files. This also releases
        // open file descriptors and makes CryFS flush its state.
        volumeManager.getVolumeId(volume)?.let { id ->
            runCatching { volumeManager.closeVolume(id) }
        }

        val rawPath = volume.getFullPath(filesDir)
        try {
            if (rawPath.startsWith("content://", ignoreCase = true)) {
                deleteSafTree(Uri.parse(rawPath))
            } else {
                deleteFileTree(File(rawPath), volume.isHidden)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to delete volume ${volume.shortName}", e)
            DeleteResult.Error(e.message)
        }
    }

    private fun deleteFileTree(dir: File, isHidden: Boolean): DeleteResult {
        if (!dir.exists()) return DeleteResult.Success
        if (!isHidden && !dir.canWrite()) {
            return DeleteResult.NoWritePermission
        }
        dir.deleteRecursively()
        if (!dir.exists()) return DeleteResult.Success
        if (dir.isDirectory && dir.listFiles().isNullOrEmpty()) {
            return DeleteResult.SuccessEmptyRootRemains
        }
        val remaining = countRemaining(dir)
        return if (remaining == 0) {
            DeleteResult.SuccessEmptyRootRemains
        } else {
            DeleteResult.PartialFailure(remaining)
        }
    }

    private fun deleteSafTree(treeUri: Uri): DeleteResult {
        val root = DocumentFile.fromTreeUri(context, treeUri)
            ?: return DeleteResult.Error("Cannot open volume folder")
        val hasPersistedWrite = context.contentResolver.persistedUriPermissions.any { permission ->
            permission.uri == treeUri && permission.isWritePermission
        }
        if (!hasPersistedWrite && !root.canWrite()) {
            return DeleteResult.NoWritePermission
        }

        var failed = 0
        fun deleteRecursively(node: DocumentFile): Boolean {
            if (node.isDirectory) {
                node.listFiles().forEach { child ->
                    if (!deleteRecursively(child)) failed++
                }
            }
            return node.delete()
        }
        deleteRecursively(root)

        val stillExists = root.exists()
        val children = if (stillExists) root.listFiles() else emptyArray()
        return when {
            !stillExists -> DeleteResult.Success
            children.isEmpty() -> DeleteResult.SuccessEmptyRootRemains
            else -> DeleteResult.PartialFailure(failed.coerceAtLeast(children.size))
        }
    }

    private fun countRemaining(file: File): Int {
        if (!file.exists()) return 0
        if (!file.isDirectory) return 1
        return file.listFiles()?.sumOf { countRemaining(it) } ?: 1
    }

    /**
     * Revokes a persisted SAF grant only when no other saved volume uses the
     * same tree. Safe to call after the database row has been removed.
     */
    fun revokeSafPermissionIfUnused(volume: VolumeData, database: VolumeDatabase) {
        if (!volume.name.startsWith("content://", ignoreCase = true)) return
        val stillUsed = database.getVolumes().any { it.name == volume.name }
        if (stillUsed) return
        runCatching {
            context.contentResolver.releasePersistableUriPermission(
                Uri.parse(volume.name),
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        }
    }
}
