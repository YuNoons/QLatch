package sushi.hardcore.droidfs.add_volume

import android.net.Uri
import android.os.Bundle
import android.view.MenuItem
import android.widget.Toast
import androidx.activity.addCallback
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import sushi.hardcore.droidfs.*
import sushi.hardcore.droidfs.databinding.ActivityAddVolumeBinding
import sushi.hardcore.droidfs.explorers.ExplorerRouter
import sushi.hardcore.droidfs.file_operations.FileOperationService
import sushi.hardcore.droidfs.file_operations.TaskResult
import sushi.hardcore.droidfs.VolumeZipExporter
import sushi.hardcore.droidfs.ZipCacheCleaner
import sushi.hardcore.droidfs.util.PathUtils
import java.io.File

class AddVolumeActivity : BaseActivity() {

    companion object {
        const val RESULT_USER_BACK = 10
        const val EXTRA_ACTION = "action"
        const val EXTRA_ZIP_URI = "zip_uri"
    }

    private lateinit var binding: ActivityAddVolumeBinding
    private lateinit var explorerRouter: ExplorerRouter
    private lateinit var volumeOpener: VolumeOpener
    var fileOperationService: FileOperationService? = null
        private set
    private lateinit var action: Action

    /**
     * True while a volume creation + first import is running. The volumes are then
     * protected from auto-lock (see [VolumeManagerApp.beginVolumeOperation]) so the
     * import cannot be cancelled halfway by a screen-off event, and the back button
     * is disabled to keep the completion dialogs (e.g. "delete the original folder?")
     * attached to a living activity.
     */
    private var volumeOperationActive = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityAddVolumeBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setSupportActionBar(findViewById(R.id.toolbar))
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        explorerRouter = ExplorerRouter(this, intent)
        volumeOpener = VolumeOpener(this)
        FileOperationService.bind(this) {
            fileOperationService = it
        }
        val intentAction = Action.fromString(intent.extras?.getString(EXTRA_ACTION))
        // Pick/drop mode (external apps) always defaults to "Select volume"
        action = intentAction ?: Action.SELECT_VOLUME
        if (savedInstanceState == null) {
            supportFragmentManager
                .beginTransaction()
                .add(
                    R.id.fragment_container,
                    fragmentForAction(action),
                )
                .commit()
        }
        onBackPressedDispatcher.addCallback(this) {
            if (volumeOperationActive) {
                // Leaving now would destroy the completion dialogs of a running
                // encryption. The task itself can be cancelled from its notification.
                Toast.makeText(this@AddVolumeActivity, R.string.operation_in_progress_wait, Toast.LENGTH_SHORT).show()
            } else {
                setResult(RESULT_USER_BACK)
                isEnabled = false
                onBackPressedDispatcher.onBackPressed()
            }
        }
    }

    private fun fragmentForAction(action: Action): Fragment {
        return when (action) {
            Action.SELECT_VOLUME -> SelectVolumeFragment.newInstance(theme, explorerRouter.pickMode)
            Action.SELECT_FOLDER -> SelectFolderFragment.newInstance(theme)
            Action.SELECT_FILE -> SelectFileFragment.newInstance(theme)
            Action.HIDDEN_VOLUME -> HiddenVolumeFragment.newInstance(theme)
            Action.IMPORT_ZIP -> ImportZipFragment.newInstance(theme)
        }
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == android.R.id.home) {
            if (volumeOperationActive) {
                Toast.makeText(this, R.string.operation_in_progress_wait, Toast.LENGTH_SHORT).show()
            } else if (supportFragmentManager.backStackEntryCount > 0) {
                supportFragmentManager.popBackStack()
            } else {
                setResult(RESULT_USER_BACK)
                finish()
            }
            return true
        }
        return super.onOptionsItemSelected(item)
    }

    /**
     * Sets the activity title according to the fragment currently on screen.
     * [titleResId] is a string resource naming the current action.
     */
    fun onActionChanged(titleResId: Int) {
        title = getString(titleResId)
    }

    private val app get() = application as VolumeManagerApp

    private fun beginVolumeOperation() {
        app.beginVolumeOperation()
        volumeOperationActive = true
    }

    /**
     * Idempotent: may be called both from the file operation's completion callback
     * (always fired by the service when the task ends, even if this activity's
     * coroutine was cancelled) and from the local terminal paths.
     */
    private fun endVolumeOperation() {
        if (volumeOperationActive) {
            volumeOperationActive = false
            app.endVolumeOperation()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        // Safety net against a leaked operation guard (e.g. the service died before
        // finishing the task). Releasing here can only interrupt an already-lost task.
        endVolumeOperation()
    }

    fun startExplorer(volumeId: Int, volumeShortName: String) {
        startActivity(explorerRouter.getExplorerIntent(volumeId, volumeShortName))
        finish()
    }

    /**
     * Opens the given volume and starts the explorer. If the volume was auto-locked
     * while the operation was finishing (screen off during a long import), it is
     * unlocked again with the standard password/fingerprint dialog instead of
     * silently doing nothing or crashing.
     */
    private fun startExplorerWithVolume(volume: VolumeData, volumeId: Int) {
        if ((application as VolumeManagerApp).volumeManager.getVolume(volumeId) != null) {
            startExplorer(volumeId, volume.shortName)
        } else {
            volumeOpener.openVolume(volume, true, object : VolumeOpener.VolumeOpenerCallbacks {
                override fun onVolumeOpened(id: Int) {
                    startExplorer(id, volume.shortName)
                }
            })
        }
    }

    fun openVolume(volume: VolumeData, isVolumeSaved: Boolean) {
        volumeOpener.openVolume(volume, isVolumeSaved, object : VolumeOpener.VolumeOpenerCallbacks {
            override fun onVolumeOpened(id: Int) {
                startExplorer(id, volume.shortName)
            }
        })
    }

    fun createVolume(
        volumePath: String,
        isHidden: Boolean,
        sourceFolderToEncrypt: String? = null,
        sourceFileUri: String? = null,
        sourceFilePath: String? = null,
        sourceFileName: String? = null,
        replaceSourceFolder: Boolean = false,
    ) {
        supportFragmentManager
            .beginTransaction()
            .replace(
                R.id.fragment_container,
                CreateVolumeFragment.newInstance(
                    theme,
                    volumePath,
                    isHidden,
                    sharedPrefs.getBoolean(Constants.PIN_PASSWORDS_KEY, false),
                    sharedPrefs.getBoolean("usf_fingerprint", false),
                    sourceFolderToEncrypt,
                    sourceFileUri,
                    sourceFilePath,
                    sourceFileName,
                    replaceSourceFolder,
                )
            )
            .addToBackStack(null)
            .commit()
    }

    /**
     * Called by [CreateVolumeFragment] once the volume has been created, opened and
     * saved to the list. Everything that must happen afterwards (import of the source
     * folder or file, "delete the originals?" question, share-as-ZIP offer, opening
     * the explorer) is driven HERE, on the activity lifecycle: it no longer dies with
     * the fragment when the fragment is popped or recreated.
     */
    fun onVolumeCreated(
        volume: VolumeData,
        volumeId: Int?,
        isVolumeSaved: Boolean,
        sourceFolderToEncrypt: String?,
        sourceFileUri: String?,
        sourceFilePath: String?,
        sourceFileName: String?,
        deleteSourceAfterImport: Boolean = false,
    ) {
        if (!isVolumeSaved) {
            // The volume could not be saved to the list (database error): inform
            // the user instead of silently continuing.
            Toast.makeText(this, getString(R.string.volume_save_error), Toast.LENGTH_LONG).show()
        }
        if (volumeId == null) {
            // Defensive: the creation flow should have handled this before.
            endVolumeOperation()
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.error)
                .setMessage(R.string.create_volume_failed)
                .setPositiveButton(R.string.ok) { _, _ -> finish() }
                .show()
            return
        }
        when {
            sourceFolderToEncrypt != null ->
                importSourceFolder(volumeId, volume, sourceFolderToEncrypt, deleteSourceAfterImport)
            sourceFileUri != null ->
                importSourceFile(volumeId, volume, sourceFileUri, sourceFilePath, sourceFileName)
            else -> {
                endVolumeOperation()
                startExplorerWithVolume(volume, volumeId)
            }
        }
    }

    private fun deleteDirectoryAsync(dir: File, onFinished: (Boolean) -> Unit) {
        object : LoadingTask<Boolean>(this, R.string.file_op_delete_msg) {
            override suspend fun doTask(): Boolean {
                return PathUtils.recursiveRemoveDirectory(dir)
            }
        }.startTask(lifecycleScope, onFinished)
    }

    /**
     * Encrypts the content of a plain folder into the freshly created volume, then
     * asks whether the original folder must be deleted.
     */
    private fun importSourceFolder(
        volumeId: Int,
        volume: VolumeData,
        srcPath: String,
        deleteSourceAfterImport: Boolean,
    ) {
        val service = fileOperationService
        val srcDir = File(srcPath)
        val keptPathMessage = if (deleteSourceAfterImport) {
            "\n\n" + getString(R.string.encrypt_folder_replacement_kept, srcDir.path)
        } else {
            ""
        }
        if (service == null) {
            // The service binding has not completed (or was dropped): never silently
            // open an empty volume pretending the folder was encrypted.
            endVolumeOperation()
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.error)
                .setMessage(getString(R.string.encrypt_folder_service_unavailable) + keptPathMessage)
                .setCancelable(false)
                .setPositiveButton(R.string.ok) { _, _ ->
                    startExplorerWithVolume(volume, volumeId)
                }
                .show()
            return
        }
        beginVolumeOperation()
        lifecycleScope.launch {
            try {
                val importRes = service.importLocalDirectory(volumeId, "/", srcDir) {
                    // Fired by the service when the task is over, even if this
                    // coroutine was cancelled meanwhile (activity destroyed).
                    endVolumeOperation()
                }
                when (importRes.taskResult.state) {
                    TaskResult.State.SUCCESS -> {
                        if (deleteSourceAfterImport) {
                            deleteDirectoryAsync(srcDir) { deleted ->
                                val message = if (deleted) {
                                    getString(R.string.encrypt_folder_replaced_message, volume.shortName)
                                } else {
                                    getString(R.string.originals_delete_failed) + keptPathMessage
                                }
                                MaterialAlertDialogBuilder(this@AddVolumeActivity)
                                    .setTitle(R.string.encrypt_folder_done_title)
                                    .setMessage(message)
                                    .setCancelable(false)
                                    .setPositiveButton(R.string.ok) { _, _ ->
                                        startExplorerWithVolume(volume, volumeId)
                                    }
                                    .show()
                            }
                        } else {
                            MaterialAlertDialogBuilder(this@AddVolumeActivity)
                                .setTitle(R.string.encrypt_folder_done_title)
                                .setMessage(getString(R.string.encrypt_folder_delete_source_msg, srcDir.name, importRes.importedFileCount))
                                .setCancelable(false)
                                .setPositiveButton(R.string.delete_originals) { _, _ ->
                                    deleteDirectoryAsync(srcDir) { deleted ->
                                        Toast.makeText(
                                            this@AddVolumeActivity,
                                            if (deleted) R.string.originals_deleted else R.string.originals_delete_failed,
                                            Toast.LENGTH_SHORT
                                        ).show()
                                        startExplorerWithVolume(volume, volumeId)
                                    }
                                }
                                .setNegativeButton(R.string.keep_originals) { _, _ ->
                                    startExplorerWithVolume(volume, volumeId)
                                }
                                .show()
                        }
                    }
                    TaskResult.State.FAILED -> {
                        MaterialAlertDialogBuilder(this@AddVolumeActivity)
                            .setTitle(R.string.error)
                            .setMessage(
                                getString(
                                    R.string.encrypt_folder_partial_error,
                                    importRes.taskResult.failedItem ?: srcDir.name
                                ) + keptPathMessage
                            )
                            .setPositiveButton(R.string.ok) { _, _ ->
                                startExplorerWithVolume(volume, volumeId)
                            }
                            .show()
                    }
                    TaskResult.State.ERROR -> {
                        MaterialAlertDialogBuilder(this@AddVolumeActivity)
                            .setTitle(R.string.error)
                            .setMessage(
                                getString(
                                    R.string.task_failed,
                                    importRes.taskResult.errorMessage
                                ) + keptPathMessage
                            )
                            .setPositiveButton(R.string.ok) { _, _ ->
                                startExplorerWithVolume(volume, volumeId)
                            }
                            .show()
                    }
                    TaskResult.State.CANCELLED -> {
                        // Tell the user the new volume is incomplete instead of
                        // silently opening it as if everything had been encrypted.
                        MaterialAlertDialogBuilder(this@AddVolumeActivity)
                            .setTitle(R.string.warning)
                            .setMessage(
                                getString(
                                    R.string.encrypt_folder_cancelled,
                                    importRes.importedFileCount,
                                    importRes.totalFileCount,
                                ) + keptPathMessage
                            )
                            .setPositiveButton(R.string.ok) { _, _ ->
                                startExplorerWithVolume(volume, volumeId)
                            }
                            .show()
                    }
                }
            } catch (e: CancellationException) {
                // The activity is being destroyed (this coroutine's scope is dead).
                // The import continues in the file operation service; its completion
                // callback will release the operation guard. The original folder is
                // always kept, so no data is lost - the user just misses this dialog.
                throw e
            } finally {
                // Local terminal safety: if the task already finished, the guard can
                // be released here too (idempotent). If it did not start at all
                // (exception before start), this is the only release.
                endVolumeOperation()
            }
        }
    }

    /**
     * Single-file encryption flow: imports the file, offers to delete the
     * original, then offers to send the volume as a ZIP archive so another
     * QLatch user can decrypt it with the same password.
     */
    private fun importSourceFile(
        volumeId: Int,
        volume: VolumeData,
        sourceFileUri: String,
        sourceFilePath: String?,
        sourceFileName: String?,
    ) {
        val service = fileOperationService
        val fileName = sourceFileName
            ?: PathUtils.getFilenameFromURI(this, Uri.parse(sourceFileUri))
            ?: "file"
        if (service == null) {
            endVolumeOperation()
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.error)
                .setMessage(getString(R.string.encrypt_folder_service_unavailable))
                .setCancelable(false)
                .setPositiveButton(R.string.ok) { _, _ ->
                    startExplorerWithVolume(volume, volumeId)
                }
                .show()
            return
        }
        beginVolumeOperation()
        lifecycleScope.launch {
            try {
                val dstPath = PathUtils.pathJoin("/", fileName)
                val result = service.importFilesFromUris(volumeId, listOf(dstPath), listOf(Uri.parse(sourceFileUri))) {
                    endVolumeOperation()
                }
                when (result.state) {
                    TaskResult.State.SUCCESS -> {
                        askDeleteOriginalFileThenShare(volumeId, volume, sourceFilePath)
                    }
                    TaskResult.State.FAILED -> {
                        MaterialAlertDialogBuilder(this@AddVolumeActivity)
                            .setTitle(R.string.error)
                            .setMessage(getString(R.string.import_failed, fileName))
                            .setPositiveButton(R.string.ok) { _, _ ->
                                startExplorerWithVolume(volume, volumeId)
                            }
                            .show()
                    }
                    TaskResult.State.ERROR -> {
                        MaterialAlertDialogBuilder(this@AddVolumeActivity)
                            .setTitle(R.string.error)
                            .setMessage(getString(R.string.task_failed, result.errorMessage))
                            .setPositiveButton(R.string.ok) { _, _ ->
                                startExplorerWithVolume(volume, volumeId)
                            }
                            .show()
                    }
                    TaskResult.State.CANCELLED -> {
                        MaterialAlertDialogBuilder(this@AddVolumeActivity)
                            .setTitle(R.string.warning)
                            .setMessage(R.string.encrypt_file_cancelled)
                            .setPositiveButton(R.string.ok) { _, _ ->
                                startExplorerWithVolume(volume, volumeId)
                            }
                            .show()
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } finally {
                endVolumeOperation()
            }
        }
    }

    private fun askDeleteOriginalFileThenShare(volumeId: Int, volume: VolumeData, sourceFilePath: String?) {
        val srcFile = sourceFilePath?.let { File(it) }
        if (srcFile != null && srcFile.exists() && srcFile.canWrite()) {
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.file_encrypted_done_title)
                .setMessage(getString(R.string.file_encrypted_delete_source_msg, srcFile.name, volume.shortName))
                .setCancelable(false)
                .setPositiveButton(R.string.delete_originals) { _, _ ->
                    val deleted = srcFile.delete()
                    Toast.makeText(
                        this,
                        if (deleted) R.string.originals_deleted else R.string.originals_delete_failed,
                        Toast.LENGTH_SHORT
                    ).show()
                    offerShareVolumeZip(volumeId, volume)
                }
                .setNegativeButton(R.string.keep_originals) { _, _ ->
                    offerShareVolumeZip(volumeId, volume)
                }
                .show()
        } else {
            offerShareVolumeZip(volumeId, volume)
        }
    }

    /**
     * Transfer scenario: pack the whole volume folder into a ZIP, share it
     * with any app, and explain to the recipient how to open it.
     */
    private fun offerShareVolumeZip(volumeId: Int, volume: VolumeData) {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.send_volume_title)
            .setMessage(getString(R.string.send_volume_msg, volume.shortName))
            .setPositiveButton(R.string.send_volume_zip) { _, _ ->
                val app = application as VolumeManagerApp
                app.volumeManager.getVolumeId(volume)?.let { app.volumeManager.closeVolume(it) }
                val exportDir = ZipCacheCleaner.exportDir(this)
                val zipFile = File(exportDir, "${volume.shortName}_${System.currentTimeMillis()}.zip")
                lifecycleScope.launch(Dispatchers.IO) {
                    val result = VolumeZipExporter.exportToFile(
                        this@AddVolumeActivity,
                        volume,
                        filesDir.path,
                        zipFile,
                    )
                    withContext(Dispatchers.Main) {
                        if (!result.isSuccess) {
                            runCatching { zipFile.delete() }
                            Toast.makeText(this@AddVolumeActivity, R.string.send_volume_zip_failed, Toast.LENGTH_SHORT).show()
                            startExplorerWithVolume(volume, volumeId)
                            return@withContext
                        }
                        val uri = runCatching {
                            androidx.core.content.FileProvider.getUriForFile(
                                this@AddVolumeActivity,
                                "$packageName.file_provider",
                                zipFile,
                            )
                        }.getOrNull()
                        if (uri == null) {
                            runCatching { zipFile.delete() }
                            Toast.makeText(this@AddVolumeActivity, R.string.send_volume_zip_failed, Toast.LENGTH_SHORT).show()
                        } else {
                            val shareIntent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                                type = "application/zip"
                                putExtra(android.content.Intent.EXTRA_STREAM, uri)
                                putExtra(android.content.Intent.EXTRA_SUBJECT, zipFile.name)
                                addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            try {
                                startActivity(android.content.Intent.createChooser(shareIntent, getString(R.string.share_chooser)))
                            } catch (_: Exception) {
                                runCatching { zipFile.delete() }
                                Toast.makeText(this@AddVolumeActivity, R.string.send_volume_zip_failed, Toast.LENGTH_SHORT).show()
                            }
                        }
                        startExplorerWithVolume(volume, volumeId)
                    }
                }
            }
            .setNegativeButton(R.string.not_now) { _, _ ->
                startExplorerWithVolume(volume, volumeId)
            }
            .show()
    }
}
