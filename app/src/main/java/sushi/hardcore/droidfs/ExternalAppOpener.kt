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
    ) {
        val prefs = PreferenceManager.getDefaultSharedPreferences(activity)
        val showWarning = prefs.getBoolean(Constants.PREF_SHOW_EXTERNAL_OPEN_WARNING, true)
        if (!showWarning) {
            exportAndOpen(activity, path, size, volumeId, onLaunched, targetPackage)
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
                exportAndOpen(activity, path, size, volumeId, onLaunched, targetPackage)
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
                val (intent, error) = fileShare.openWith(exportedFile, size, volumeId, targetPackage)
                if (intent == null) {
                    exportedFile.free()
                    return Pair(null, error)
                }
                if (intent.resolveActivity(activity.packageManager) == null) {
                    exportedFile.free()
                    TemporaryFileProvider.instance.wipe()
                    return Pair(null, R.string.open_with_app_missing)
                }
                return Pair(
                    if (targetPackage == null) {
                        Intent.createChooser(
                            intent,
                            activity.getString(R.string.open_in_another_app)
                        )
                    } else {
                        intent
                    },
                    null
                )
            }
        }.startTask(activity.lifecycleScope) { (intent, error) ->
            app.isExporting = false
            if (intent == null) {
                if (error == R.string.open_with_app_missing) {
                    showOpenError(activity, R.string.open_with_app_missing)
                } else {
                    showError(activity, error ?: R.string.export_failed_export)
                }
            } else {
                app.isStartingExternalApp = true
                try {
                    activity.startActivity(intent)
                    onLaunched()
                } catch (_: ActivityNotFoundException) {
                    app.isStartingExternalApp = false
                    TemporaryFileProvider.instance.wipe()
                    showOpenError(activity, R.string.open_with_app_missing)
                } catch (_: Exception) {
                    app.isStartingExternalApp = false
                    TemporaryFileProvider.instance.wipe()
                    showOpenError(activity, R.string.open_with_app_missing)
                }
            }
        }
    }

    private fun showOpenError(activity: BaseActivity, errorResId: Int) {
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.error)
            .setMessage(errorResId)
            .setPositiveButton(R.string.ok, null)
            .show()
    }

    private fun showError(activity: BaseActivity, errorResId: Int) {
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
