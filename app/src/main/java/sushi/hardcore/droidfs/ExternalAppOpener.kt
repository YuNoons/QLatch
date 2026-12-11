package sushi.hardcore.droidfs

import android.content.ActivityNotFoundException
import android.content.Intent
import android.view.LayoutInflater
import android.widget.TextView
import androidx.lifecycle.lifecycleScope
import androidx.preference.PreferenceManager
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import sushi.hardcore.droidfs.content_providers.TemporaryFileProvider
import sushi.hardcore.droidfs.explorers.ExplorerElement
import sushi.hardcore.droidfs.filesystems.EncryptedVolume
import sushi.hardcore.droidfs.util.PathUtils
import java.io.File

/**
 * Exports a file from an open volume to a temporary content provider and opens it
 * with an external application chosen by the user.
 *
 * Supports a "Don't show again" checkbox persisted in SharedPreferences
 * ([Constants.PREF_SHOW_EXTERNAL_OPEN_WARNING]) that can be re-enabled in Settings.
 */
object ExternalAppOpener {

    fun isWarningEnabled(activity: BaseActivity): Boolean {
        val prefs = PreferenceManager.getDefaultSharedPreferences(activity)
        return prefs.getBoolean(Constants.PREF_SHOW_EXTERNAL_OPEN_WARNING, true)
    }

    fun confirm(
        activity: BaseActivity,
        path: String,
        size: Long,
        volumeId: Int,
        onLaunched: () -> Unit = {},
        targetPackage: String? = null,
        sortOrder: String = "name",
        foldersFirst: Boolean = true,
    ) {
        val prefs = PreferenceManager.getDefaultSharedPreferences(activity)
        val showWarning = prefs.getBoolean(Constants.PREF_SHOW_EXTERNAL_OPEN_WARNING, true)
        val browseSiblings = prefs.getBoolean(
            Constants.PREF_EXTERNAL_OPEN_BROWSE_SIBLINGS,
            true,
        )
        if (!showWarning) {
            exportAndOpen(
                activity = activity,
                path = path,
                size = size,
                volumeId = volumeId,
                onLaunched = onLaunched,
                targetPackage = targetPackage,
                browseSiblings = browseSiblings,
                sortOrder = sortOrder,
                foldersFirst = foldersFirst,
            )
            return
        }

        val dialogView = LayoutInflater.from(activity)
            .inflate(R.layout.dialog_external_open_warning, null, false)
        val fileName = File(path).name
        dialogView.findViewById<TextView>(R.id.text_external_file_name).text =
            activity.getString(R.string.external_open_file_label, fileName)
        val dontShowAgainCheckbox =
            dialogView.findViewById<MaterialCheckBox>(R.id.checkbox_dont_show_again)

        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.open_in_another_app)
            .setView(dialogView)
            .setPositiveButton(R.string.open) { _, _ ->
                if (dontShowAgainCheckbox.isChecked) {
                    prefs.edit()
                        .putBoolean(Constants.PREF_SHOW_EXTERNAL_OPEN_WARNING, false)
                        .apply()
                }
                exportAndOpen(
                    activity = activity,
                    path = path,
                    size = size,
                    volumeId = volumeId,
                    onLaunched = onLaunched,
                    targetPackage = targetPackage,
                    browseSiblings = browseSiblings,
                    sortOrder = sortOrder,
                    foldersFirst = foldersFirst,
                )
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun exportAndOpen(
        activity: BaseActivity,
        path: String,
        size: Long,
        volumeId: Int,
        onLaunched: () -> Unit,
        targetPackage: String?,
        browseSiblings: Boolean,
        sortOrder: String,
        foldersFirst: Boolean,
    ) {
        val app = activity.application as VolumeManagerApp
        val exportedFile = runCatching {
            TemporaryFileProvider.instance.encryptedFileProvider.createFile(path, size)
        }.getOrNull()
        if (exportedFile == null) {
            showError(activity, R.string.export_failed_create)
            return
        }
        val messageResId = when (exportedFile) {
            is EncryptedFileProvider.ExportedMemFile -> R.string.export_mem
            is EncryptedFileProvider.ExportedDiskFile -> R.string.export_disk
            else -> R.string.loading_msg_export
        }
        val fileShare = FileShare(activity)
        app.isExporting = true
        object : LoadingTask<Pair<Intent?, Int?>>(activity, messageResId) {
            override suspend fun doTask(): Pair<Intent?, Int?> {
                return try {
                    val mediaKind = when {
                        FileTypes.isImage(path) -> "image"
                        FileTypes.isVideo(path) -> "video"
                        FileTypes.isAudio(path) -> "audio"
                        else -> null
                    }
                    val siblingSelection = if (browseSiblings && mediaKind != null) {
                        val volume = app.volumeManager.getVolume(volumeId)
                        if (volume == null || volume.isClosed()) {
                            null
                        } else {
                            runCatching {
                                buildSiblingSelection(
                                    volume = volume,
                                    path = path,
                                    mediaKind = mediaKind,
                                    sortOrder = sortOrder,
                                    foldersFirst = foldersFirst,
                                )
                            }.getOrNull()
                        }
                    } else {
                        null
                    }

                    val pair = if (siblingSelection != null) {
                        val siblingPair = fileShare.openWithSiblings(
                            initialExportedFile = exportedFile,
                            siblings = siblingSelection.siblings,
                            initialIndex = siblingSelection.initialIndex,
                            volumeId = volumeId,
                            folderName = siblingSelection.folderName,
                            mimeWildcard = "${mediaKind ?: "application"}/*",
                            includePlayerPlaylistExtras = mediaKind == "video" || mediaKind == "audio",
                            targetPackage = targetPackage,
                        )
                        if (siblingPair.first != null) {
                            siblingPair
                        } else {
                            val freshFile = TemporaryFileProvider.instance
                                .encryptedFileProvider.createFile(path, size)
                            if (freshFile != null) {
                                exportedFile.free()
                                fileShare.openWith(freshFile, size, volumeId, targetPackage)
                            } else {
                                Pair(null, R.string.export_failed_create)
                            }
                        }
                    } else {
                        fileShare.openWith(exportedFile, size, volumeId, targetPackage)
                    }

                    val intent = pair.first
                    val error = pair.second
                    if (intent != null && intent.clipData != null &&
                        intent.resolveActivity(activity.packageManager) == null
                    ) {
                        intent.clipData = null
                        intent.removeExtra("position")
                        intent.removeExtra("video_list")
                        intent.removeExtra("video_list.name")
                        intent.removeExtra("video_list.is_explicit")
                    }
                    if (intent == null) {
                        exportedFile.free()
                        Pair(null, error)
                    } else if (intent.resolveActivity(activity.packageManager) == null) {
                        TemporaryFileProvider.wipeIfInitialized()
                        Pair(null, R.string.open_with_app_missing)
                    } else {
                        Pair(
                            if (targetPackage == null) {
                                Intent.createChooser(
                                    intent,
                                    activity.getString(R.string.open_in_another_app)
                                ).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            } else {
                                intent
                            },
                            null
                        )
                    }
                } catch (_: Exception) {
                    runCatching { exportedFile.free() }
                    Pair(null, R.string.export_failed_export)
                }
            }
        }.startTask(
            scope = activity.lifecycleScope,
            onDone = { (intent, error) ->
            if (intent == null) {
                if (error == R.string.open_with_app_missing) {
                    showOpenError(activity, R.string.open_with_app_missing)
                } else {
                    showError(activity, error ?: R.string.export_failed_export)
                }
            } else {
                app.markExternalAppLaunched()
                try {
                    activity.startActivity(intent)
                    onLaunched()
                } catch (_: ActivityNotFoundException) {
                    app.cancelExternalAppLaunch()
                    TemporaryFileProvider.wipeIfInitialized()
                    showOpenError(activity, R.string.open_with_app_missing)
                } catch (_: Exception) {
                    app.cancelExternalAppLaunch()
                    TemporaryFileProvider.wipeIfInitialized()
                    showOpenError(activity, R.string.open_with_app_missing)
                }
            }
            },
            onFinally = { app.isExporting = false },
        )
    }

    private data class SiblingSelection(
        val siblings: List<TemporaryFileProvider.SiblingSpec>,
        val initialIndex: Int,
        val folderName: String,
    )

    private fun buildSiblingSelection(
        volume: EncryptedVolume,
        path: String,
        mediaKind: String,
        sortOrder: String,
        foldersFirst: Boolean,
    ): SiblingSelection? {
        val parentPath = PathUtils.getParentPath(path)
        val siblings = volume.readDir(parentPath)
            ?.filter { element ->
                element.isRegularFile && when (mediaKind) {
                    "image" -> FileTypes.isImage(element.name)
                    "video" -> FileTypes.isVideo(element.name)
                    "audio" -> FileTypes.isAudio(element.name)
                    else -> false
                }
            }
            ?.toMutableList()
            ?: return null
        if (siblings.size <= 1) return null
        ExplorerElement.sortBy(sortOrder, foldersFirst, siblings)
        val currentIndex = siblings.indexOfFirst { it.fullPath == path }
        if (currentIndex < 0) return null

        var start = (currentIndex - 25).coerceAtLeast(0)
        var end = (start + 50).coerceAtMost(siblings.size)
        start = (end - 50).coerceAtLeast(0)
        val selected = siblings.subList(start, end)
        val specs = selected.map {
            TemporaryFileProvider.SiblingSpec(
                path = it.fullPath,
                size = it.stat.size,
                lastModifiedMs = it.stat.mTime,
            )
        }
        return SiblingSelection(
            siblings = specs,
            initialIndex = currentIndex - start,
            folderName = File(parentPath).name.ifBlank { "QLatch" },
        )
    }

    private fun showOpenError(activity: BaseActivity, errorResId: Int) {
        if (activity.isFinishing || activity.isDestroyed) return
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.error)
            .setMessage(errorResId)
            .setPositiveButton(R.string.ok, null)
            .show()
    }

    private fun showError(activity: BaseActivity, errorResId: Int) {
        if (activity.isFinishing || activity.isDestroyed) return
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.error)
            .setMessage(
                activity.getString(
                    R.string.tmp_export_failed,
                    activity.getString(errorResId)
                )
            )
            .setPositiveButton(R.string.ok, null)
            .show()
    }
}
