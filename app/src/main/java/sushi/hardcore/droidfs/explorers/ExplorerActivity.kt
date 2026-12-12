package sushi.hardcore.droidfs.explorers

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.addCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.isVisible
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.floatingactionbutton.FloatingActionButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import sushi.hardcore.droidfs.LoadingTask
import sushi.hardcore.droidfs.MainActivity
import sushi.hardcore.droidfs.R
import sushi.hardcore.droidfs.SettingsActivity
import sushi.hardcore.droidfs.VolumeDatabase
import sushi.hardcore.droidfs.VolumeDeleter
import sushi.hardcore.droidfs.databinding.DialogDecryptVolumeBinding
import sushi.hardcore.droidfs.adapters.IconTextDialogAdapter
import sushi.hardcore.droidfs.content_providers.TemporaryFileProvider
import sushi.hardcore.droidfs.file_operations.OperationFile
import sushi.hardcore.droidfs.filesystems.Stat
import sushi.hardcore.droidfs.util.PathUtils
import sushi.hardcore.droidfs.widgets.EditTextDialog
import java.text.DateFormat
import java.util.Date

class ExplorerActivity : BaseExplorerActivity() {
    companion object {
        private enum class ItemsActions { NONE, COPY, MOVE }
    }

    private var usf_decrypt = false
    private var usf_share = false
    private val proposeWipe by lazy { sharedPrefs.getBoolean("propose_wipe_imported_files", true) }
    private var currentItemAction = ItemsActions.NONE
    private var decryptDestinationUri: Uri? = null
    private var decryptDialogBinding: DialogDecryptVolumeBinding? = null
    private val itemsToProcess = ArrayList<OperationFile>()
    private var actionBarController: ExplorerActionBarController? = null
    private var clipboardBanner: View? = null
    private var clipboardStatusText: TextView? = null

    private val unsafeFeaturesLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { _ ->
        loadUnsafeFeatures()
        syncModularActionBar()
    }
    private val pickFromOtherVolumes = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            result.data?.let { resultIntent ->
                val srcVolumeId = resultIntent.getIntExtra("volumeId", -1)
                val srcEncryptedVolume = app.volumeManager.getVolume(srcVolumeId)
                if (srcEncryptedVolume == null) {
                    // The source volume was locked while picking from it
                    Toast.makeText(this, R.string.volume_locked, Toast.LENGTH_SHORT).show()
                    return@let
                }
                val path = resultIntent.getStringExtra("path")
                if (path == null) { // multiple elements
                    val paths = resultIntent.getStringArrayListExtra("paths")
                    val types = resultIntent.getIntegerArrayListExtra("types")
                    if (types != null && paths != null) {
                        object : LoadingTask<List<OperationFile>>(this, R.string.discovering_files) {
                            override suspend fun doTask(): List<OperationFile> {
                                val operationFiles = ArrayList<OperationFile>()
                                for (i in paths.indices) {
                                    operationFiles.add(OperationFile(paths[i], types[i]))
                                    if (types[i] == Stat.S_IFDIR) {
                                        srcEncryptedVolume.recursiveMapFiles(paths[i])?.forEach {
                                            operationFiles.add(OperationFile.fromExplorerElement(it))
                                        }
                                    }
                                }
                                return operationFiles
                            }
                        }.startTask(lifecycleScope) { operationFiles ->
                            importFilesFromVolume(srcVolumeId, operationFiles)
                        }
                    }
                } else {
                    importFilesFromVolume(srcVolumeId, arrayListOf(OperationFile(path, Stat.S_IFREG)))
                }
            }
        }
    }
    private val pickFiles = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris != null) {
            for (uri in uris) {
                try {
                    contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                } catch (e: SecurityException) {
                    e.printStackTrace()
                }
            }
            importFilesFromUris(uris) {
                onImportComplete(uris)
            }
        }
    }
    private val pickExportDirectory = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            try {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            } catch (_: SecurityException) {
            }
            val items = explorerAdapter.selectedItems.map { i -> explorerElements[i] }
            activityScope.launch {
                val result = fileOperationService.exportFiles(volumeId, items, uri)
                onTaskResult(result, R.string.export_failed, R.string.success_export)
            }
        }
        unselectAll()
    }
    private val pickExportVolumeDirectory = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            try {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            } catch (_: SecurityException) {
            }
            decryptDestinationUri = uri
            decryptDialogBinding?.textDestinationPath?.text =
                PathUtils.getFullPathFromTreeUri(uri, this) ?: uri.path ?: uri.toString()
        }
    }

    private fun confirmExportSelected() {
        if (explorerAdapter.selectedItems.isEmpty() || !usf_decrypt) return
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.decrypt_warning_title)
            .setMessage(getString(R.string.decrypt_selected_warning_msg, explorerAdapter.selectedItems.size))
            .setPositiveButton(R.string.decrypt_continue) { _, _ ->
                app.markExternalAppLaunched()
                PathUtils.safePickDirectory(pickExportDirectory, this)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun confirmExportEntireVolume() {
        if (!usf_decrypt) return
        val binding = DialogDecryptVolumeBinding.inflate(layoutInflater)
        decryptDialogBinding = binding
        decryptDestinationUri = null
        binding.editOutputFolderName.setText(volumeName.ifBlank { "QLatch_Volume" })
        binding.textDestinationPath.text = getString(R.string.decrypt_no_destination)
        binding.btnPickDestination.setOnClickListener {
            app.markExternalAppLaunched()
            PathUtils.safePickDirectory(pickExportVolumeDirectory, this)
        }
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.decrypt_entire_volume)
            .setView(binding.root)
            .setPositiveButton(R.string.decrypt_continue, null)
            .setNegativeButton(R.string.cancel, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val folderName = binding.editOutputFolderName.text.toString().trim()
                if (folderName.isEmpty() ||
                    folderName == "." ||
                    folderName == ".." ||
                    folderName.contains('/') ||
                    folderName.contains('\\')
                ) {
                    binding.inputLayoutOutputFolderName.error =
                        getString(R.string.decrypt_invalid_folder_name)
                    return@setOnClickListener
                }
                val destination = decryptDestinationUri
                if (destination == null) {
                    Toast.makeText(this, R.string.decrypt_no_destination_selected, Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                binding.inputLayoutOutputFolderName.error = null
                val deleteSource = binding.checkboxDeleteSourceVolume.isChecked
                dialog.dismiss()
                startDecryptVolume(folderName, destination, deleteSource)
            }
        }
        dialog.setOnDismissListener { decryptDialogBinding = null }
        dialog.show()
    }

    private fun startDecryptVolume(folderName: String, destination: Uri, deleteSource: Boolean) {
        val sourceVolume = app.volumeManager.getVolumeData(volumeId)
        if (sourceVolume == null) {
            Toast.makeText(this, R.string.volume_locked, Toast.LENGTH_SHORT).show()
            return
        }
        val appContext = applicationContext
        val volumeManager = app.volumeManager
        val filesDirPath = filesDir.path
        activityScope.launch {
            val result = fileOperationService.exportEntireVolume(volumeId, folderName, destination)
            if (result.state != sushi.hardcore.droidfs.file_operations.TaskResult.State.SUCCESS) {
                onTaskResult(result, R.string.export_failed, R.string.success_export_volume)
                if (deleteSource) {
                    Toast.makeText(appContext, R.string.decrypt_source_kept, Toast.LENGTH_LONG).show()
                }
                return@launch
            }

            if (!deleteSource) {
                Toast.makeText(appContext, R.string.success_export_volume, Toast.LENGTH_SHORT).show()
                return@launch
            }

            // Deleting the source closes the volume. finishOnClose then destroys
            // ExplorerActivity and cancels activityScope, so database cleanup must
            // run in a NonCancellable block with application-scoped objects.
            val deleted = withContext(NonCancellable + Dispatchers.IO) {
                val deleter = VolumeDeleter(appContext, volumeManager)
                val database = VolumeDatabase(appContext)
                when (deleter.delete(sourceVolume, filesDirPath)) {
                    is VolumeDeleter.DeleteResult.Success,
                    is VolumeDeleter.DeleteResult.SuccessEmptyRootRemains -> {
                        database.removeHash(sourceVolume)
                        deleter.revokeSafPermissionIfUnused(sourceVolume, database)
                        database.removeVolume(sourceVolume)
                        true
                    }
                    else -> false
                }
            }
            Handler(Looper.getMainLooper()).post {
                Toast.makeText(
                    appContext,
                    if (deleted) R.string.decrypt_and_source_deleted else R.string.decrypt_source_kept,
                    Toast.LENGTH_LONG,
                ).show()
                if (deleted && !isDestroyed) {
                    finish()
                }
            }
        }
    }
    private val pickImportDirectory = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { rootUri ->
        rootUri?.let {
            contentResolver.takePersistableUriPermission(it, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            val tree = DocumentFile.fromTreeUri(this, it)!!
            val operation = OperationFile(PathUtils.pathJoin(currentDirectoryPath, tree.name!!), Stat.S_IFDIR)
            checkPathOverwrite(arrayListOf(operation), currentDirectoryPath) { checkedOperation ->
                checkedOperation?.let {
                    activityScope.launch {
                        val result = fileOperationService.importDirectory(volumeId, checkedOperation[0].dstPath!!, tree.uri)
                        onTaskResult(result.taskResult, R.string.import_failed) {
                            onImportComplete(result.uris, tree)
                        }
                        refreshCurrentDirectory()
                    }
                }
            }
        }
    }

    private fun importFilesFromVolume(srcVolumeId: Int, operationFiles: List<OperationFile>) {
        checkPathOverwrite(operationFiles, currentDirectoryPath) { items ->
            if (items != null) {
                explorerAdapter.loadThumbnails = false
                activityScope.launch {
                    onTaskResult(
                        fileOperationService.copyElements(
                            volumeId,
                            items,
                            srcVolumeId
                        ),
                        R.string.import_failed,
                        R.string.success_import
                    )
                    explorerAdapter.loadThumbnails = true
                    refreshCurrentDirectory()
                }
            }
        }
    }

    private fun onImportComplete(urisToWipe: List<Uri>, rootFile: DocumentFile? = null) {
        if (!proposeWipe) {
            Toast.makeText(this, R.string.success_import, Toast.LENGTH_SHORT).show()
            return
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.success_import)
            .setMessage(
                """
                ${getString(R.string.success_import_msg)}
                ${getString(R.string.ask_for_wipe)}
                """.trimIndent()
            )
            .setPositiveButton(R.string.yes) { _, _ ->
                activityScope.launch {
                    onTaskResult(
                        fileOperationService.wipeUris(urisToWipe, rootFile),
                        R.string.wipe_failed,
                        R.string.wipe_successful,
                    )
                }
            }
            .setNegativeButton(R.string.no, null)
            .show()
    }

    override fun loadUnsafeFeatures() {
        super.loadUnsafeFeatures()
        usf_decrypt = sharedPrefs.getBoolean("usf_decrypt", false)
        usf_share = sharedPrefs.getBoolean("usf_share", false)
    }

    override fun init() {
        super.init()
        onBackPressedDispatcher.addCallback(this) {
            if (currentItemAction != ItemsActions.NONE) {
                cancelItemAction()
                invalidateOptionsMenu()
            } else {
                isEnabled = false
                onBackPressedDispatcher.onBackPressed()
                isEnabled = true
            }
        }

        // Replace legacy FAB with the modular floating bottom action dock in ExplorerActivity
        findViewById<FloatingActionButton>(R.id.fab)?.isVisible = false
        val dockView = findViewById<View>(R.id.explorer_action_dock)
        dockView?.isVisible = true

        val dockContainer = findViewById<LinearLayout>(R.id.dock_actions_container)
        val configureDockBtn = findViewById<ImageButton>(R.id.btn_configure_dock)
        if (dockContainer != null && configureDockBtn != null) {
            actionBarController = ExplorerActionBarController(
                activity = this,
                prefs = sharedPrefs,
                buttonsContainer = dockContainer,
                configureButton = configureDockBtn,
                onActionClick = ::executeModularAction,
            )
        }

        // Smart clipboard banner for COPY / MOVE operations
        clipboardBanner = findViewById(R.id.clipboard_banner)
        clipboardStatusText = findViewById(R.id.text_clipboard_status)
        findViewById<MaterialButton>(R.id.btn_clipboard_paste)?.setOnClickListener {
            executeClipboardPaste()
        }
        findViewById<MaterialButton>(R.id.btn_clipboard_cancel)?.setOnClickListener {
            cancelItemAction()
            invalidateOptionsMenu()
        }
        updateClipboardBanner()
    }

    override fun onSelectionChanged(size: Int) {
        super.onSelectionChanged(size)
        syncModularActionBar()
    }

    private fun syncModularActionBar() {
        val selected = explorerAdapter.selectedItems
        val singleFile = selected.size == 1 &&
            selected.first() in explorerElements.indices &&
            explorerElements[selected.first()].isRegularFile
        actionBarController?.updateState(
            selectedCount = selected.size,
            hasSingleRegularFileSelected = singleFile,
            usfExportEnabled = usf_decrypt,
            usfShareEnabled = true,
        )
    }

    private fun updateClipboardBanner() {
        val banner = clipboardBanner ?: return
        if (currentItemAction == ItemsActions.NONE || itemsToProcess.isEmpty()) {
            banner.isVisible = false
            return
        }
        banner.isVisible = true
        clipboardStatusText?.text = if (currentItemAction == ItemsActions.COPY) {
            getString(R.string.clipboard_copy_status, itemsToProcess.size)
        } else {
            getString(R.string.clipboard_move_status, itemsToProcess.size)
        }
    }

    private fun showAddMenuDialog() {
        if (currentItemAction != ItemsActions.NONE) {
            openDialogCreateFolder()
            return
        }
        val adapter = IconTextDialogAdapter(this)
        adapter.items = listOf(
            listOf("importFromOtherVolumes", R.string.import_from_other_volume, R.drawable.icon_transfer),
            listOf("importFiles", R.string.import_files, R.drawable.icon_encrypt),
            listOf("importFolder", R.string.import_folder, R.drawable.icon_import_folder),
            listOf("createFile", R.string.new_file, R.drawable.icon_file_unknown),
            listOf("createFolder", R.string.mkdir, R.drawable.icon_create_new_folder)
        )
        MaterialAlertDialogBuilder(this)
            .setSingleChoiceItems(adapter, -1) { thisDialog, which ->
                when (adapter.getItem(which)) {
                    "importFromOtherVolumes" -> {
                        val intent = Intent(this, MainActivity::class.java)
                        intent.action = "pick"
                        pickFromOtherVolumes.launch(intent)
                    }
                    "importFiles" -> {
                        app.markExternalAppLaunched()
                        pickFiles.launch(arrayOf("*/*"))
                    }
                    "importFolder" -> {
                        app.markExternalAppLaunched()
                        pickImportDirectory.launch(null)
                    }
                    "createFile" -> {
                        createNewFile(0) {
                            encryptedVolume.closeFile(it)
                            refreshCurrentDirectory()
                            invalidateOptionsMenu()
                        }
                    }
                    "createFolder" -> {
                        openDialogCreateFolder()
                    }
                }
                thisDialog.dismiss()
            }
            .setTitle(getString(R.string.add))
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun executeModularAction(actionId: String) {
        when (actionId) {
            ExplorerActionRegistry.ACTION_ADD -> showAddMenuDialog()
            ExplorerActionRegistry.ACTION_NEW_FOLDER -> openDialogCreateFolder()
            ExplorerActionRegistry.ACTION_NEW_FILE -> {
                createNewFile(0) {
                    encryptedVolume.closeFile(it)
                    refreshCurrentDirectory()
                    invalidateOptionsMenu()
                }
            }
            ExplorerActionRegistry.ACTION_IMPORT_FILES -> {
                app.markExternalAppLaunched()
                pickFiles.launch(arrayOf("*/*"))
            }
            ExplorerActionRegistry.ACTION_IMPORT_FOLDER -> {
                app.markExternalAppLaunched()
                PathUtils.safePickDirectory(pickImportDirectory, this)
            }
            ExplorerActionRegistry.ACTION_OPEN_EXTERNAL -> {
                if (explorerAdapter.selectedItems.size == 1) {
                    val element = explorerElements[explorerAdapter.selectedItems.first()]
                    if (element.isRegularFile) {
                        confirmOpenInAnotherApp(element.fullPath, element.stat.size)
                    }
                }
            }
            ExplorerActionRegistry.ACTION_COPY -> startCopySelected()
            ExplorerActionRegistry.ACTION_MOVE -> startMoveSelected()
            ExplorerActionRegistry.ACTION_EXPORT -> {
                if (usf_decrypt) {
                    confirmExportSelected()
                }
            }
            ExplorerActionRegistry.ACTION_EXPORT_VOLUME -> {
                if (usf_decrypt) {
                    confirmExportEntireVolume()
                }
            }
            ExplorerActionRegistry.ACTION_SHARE -> requestShareSelected()
            ExplorerActionRegistry.ACTION_DELETE -> confirmDeleteSelected()
            ExplorerActionRegistry.ACTION_SORT -> openSortDialog()
            ExplorerActionRegistry.ACTION_QUICK_LOCK -> askLockVolume()
        }
    }

    private fun startCopySelected() {
        if (explorerAdapter.selectedItems.isEmpty()) return
        itemsToProcess.clear()
        for (i in explorerAdapter.selectedItems) {
            itemsToProcess.add(OperationFile.fromExplorerElement(explorerElements[i]))
        }
        currentItemAction = ItemsActions.COPY
        updateClipboardBanner()
        unselectAll()
    }

    private fun startMoveSelected() {
        if (explorerAdapter.selectedItems.isEmpty()) return
        itemsToProcess.clear()
        for (i in explorerAdapter.selectedItems) {
            itemsToProcess.add(OperationFile.fromExplorerElement(explorerElements[i]))
        }
        currentItemAction = ItemsActions.MOVE
        updateClipboardBanner()
        unselectAll()
    }

    private fun confirmDeleteSelected() {
        val size = explorerAdapter.selectedItems.size
        if (size == 0) return
        val dialog = MaterialAlertDialogBuilder(this)
        dialog.setTitle(R.string.warning)
        dialog.setPositiveButton(R.string.ok) { _, _ ->
            val items = explorerAdapter.selectedItems.map { i -> explorerElements[i] }
            activityScope.launch {
                fileOperationService.removeElements(volumeId, items)?.let { failedItem ->
                    MaterialAlertDialogBuilder(this@ExplorerActivity)
                        .setTitle(R.string.error)
                        .setMessage(getString(R.string.remove_failed, failedItem))
                        .setPositiveButton(R.string.ok, null)
                        .show()
                }
                refreshCurrentDirectory()
            }
            unselectAll()
        }
        dialog.setNegativeButton(R.string.cancel, null)
        if (size > 1) {
            dialog.setMessage(getString(R.string.multiple_delete_confirm, size.toString()))
        } else {
            dialog.setMessage(
                getString(
                    R.string.single_delete_confirm,
                    explorerAdapter.explorerElements[explorerAdapter.selectedItems.first()].name
                )
            )
        }
        dialog.show()
    }

    private fun requestShareSelected() {
        if (explorerAdapter.selectedItems.isEmpty()) return
        if (usf_share) {
            shareSelectedFiles()
            return
        }
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val padding = (20 * resources.displayMetrics.density).toInt()
            setPadding(padding, padding / 2, padding, 0)
        }
        container.addView(TextView(this).apply {
            text = getString(R.string.share_confirm_message)
        })
        val check = android.widget.CheckBox(this).apply {
            text = getString(R.string.share_confirm_enable)
            setPadding(0, (12 * resources.displayMetrics.density).toInt(), 0, 0)
        }
        container.addView(check)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.share_confirm_title)
            .setView(container)
            .setPositiveButton(R.string.share) { _, _ ->
                if (check.isChecked) {
                    usf_share = true
                    sharedPrefs.edit().putBoolean("usf_share", true).apply()
                    syncModularActionBar()
                }
                shareSelectedFiles()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun shareSelectedFiles() {
        if (explorerAdapter.selectedItems.isEmpty()) return
        val files = explorerAdapter.selectedItems.map { i ->
            explorerElements[i].let { Pair(it.fullPath, it.stat.size) }
        }
        app.isExporting = true
        object : LoadingTask<Pair<Intent?, Int?>>(this, R.string.loading_msg_export) {
            override suspend fun doTask(): Pair<Intent?, Int?> {
                return fileShare.share(files, volumeId)
            }
        }.startTask(lifecycleScope) { (intent, error) ->
            if (intent == null) {
                onExportFailed(error!!)
            } else {
                app.markExternalAppLaunched()
                try {
                    startActivity(Intent.createChooser(intent, getString(R.string.share_chooser)))
                } catch (_: Exception) {
                    app.cancelExternalAppLaunch()
                    TemporaryFileProvider.instance.wipe()
                    MaterialAlertDialogBuilder(this@ExplorerActivity)
                        .setTitle(R.string.error)
                        .setMessage(R.string.open_with_app_missing)
                        .setPositiveButton(R.string.ok, null)
                        .show()
                }
            }
            app.isExporting = false
        }
        unselectAll()
    }

    private fun executeClipboardPaste() {
        if (currentItemAction == ItemsActions.COPY) {
            object : LoadingTask<List<OperationFile>>(this, R.string.discovering_files) {
                override suspend fun doTask(): List<OperationFile> {
                    val items = itemsToProcess.toMutableList()
                    itemsToProcess.filter { it.isDirectory }.forEach { dir ->
                        encryptedVolume.recursiveMapFiles(dir.srcPath)?.forEach {
                            items.add(OperationFile.fromExplorerElement(it))
                        }
                    }
                    return items
                }
            }.startTask(lifecycleScope) { items ->
                checkPathOverwrite(items, currentDirectoryPath) {
                    it?.let { checkedItems ->
                        activityScope.launch {
                            onTaskResult(
                                fileOperationService.copyElements(volumeId, checkedItems),
                                R.string.copy_failed,
                                R.string.copy_success,
                            )
                            refreshCurrentDirectory()
                        }
                    }
                    cancelItemAction()
                    invalidateOptionsMenu()
                }
            }
        } else if (currentItemAction == ItemsActions.MOVE) {
            itemsToProcess.forEach {
                it.dstPath = PathUtils.pathJoin(currentDirectoryPath, it.name)
                it.overwriteConfirmed = false
            }
            val toMove = ArrayList<OperationFile>(itemsToProcess.size)
            val toClean = ArrayList<String>()
            prepareFilesForMove(
                itemsToProcess,
                toMove,
                toClean,
            ) {
                activityScope.launch {
                    onTaskResult(
                        fileOperationService.moveElements(volumeId, toMove, toClean),
                        R.string.move_failed,
                        R.string.move_success,
                    )
                    refreshCurrentDirectory()
                }
                cancelItemAction()
                invalidateOptionsMenu()
            }
        }
    }

    override fun onExplorerElementLongClick(position: Int): Boolean {
        if (position !in explorerElements.indices) return false
        val element = explorerElements[position]
        if (!element.isRegularFile) {
            return super.onExplorerElementLongClick(position)
        }
        cancelItemAction()
        unselectAll()
        syncModularActionBar()
        showFileContextMenu(position, element)
        return true
    }

    private fun showFileContextMenu(position: Int, element: ExplorerElement) {
        val actions = mutableListOf<Pair<Int, () -> Unit>>()
        actions.add(R.string.open to { openFileElement(element) })
        actions.add(R.string.open_in_another_app to {
            confirmOpenInAnotherApp(element.fullPath, element.stat.size)
        })
        actions.add(R.string.copy_menu_title to {
            explorerAdapter.selectOnly(position)
            startCopySelected()
        })
        actions.add(R.string.cut to {
            explorerAdapter.selectOnly(position)
            startMoveSelected()
        })
        if (usf_decrypt) {
            actions.add(R.string.action_bar_export to {
                explorerAdapter.selectOnly(position)
                confirmExportSelected()
            })
        }
        actions.add(R.string.share to {
            explorerAdapter.selectOnly(position)
            requestShareSelected()
        })
        actions.add(R.string.remove to {
            explorerAdapter.selectOnly(position)
            confirmDeleteSelected()
        })
        actions.add(R.string.properties to { showFileProperties(element) })

        MaterialAlertDialogBuilder(this)
            .setTitle(element.name)
            .setItems(actions.map { getString(it.first) }.toTypedArray()) { _, which ->
                actions[which].second()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun showFileProperties(element: ExplorerElement) {
        val modified = DateFormat.getDateTimeInstance(
            DateFormat.MEDIUM,
            DateFormat.SHORT,
        ).format(Date(element.stat.mTime))
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.properties)
            .setMessage(
                getString(
                    R.string.file_properties_format,
                    element.name,
                    element.fullPath,
                    PathUtils.formatSize(element.stat.size),
                    modified,
                )
            )
            .setPositiveButton(R.string.ok, null)
            .show()
    }

    private fun exportCurrentVolumeZip() {
        val volume = app.volumeManager.getVolumeData(volumeId)
        if (volume == null) {
            Toast.makeText(this, R.string.volume_locked, Toast.LENGTH_SHORT).show()
            return
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.zip_export_open_title)
            .setMessage(R.string.zip_export_open_msg)
            .setPositiveButton(R.string.zip_export_continue) { _, _ ->
                app.volumeManager.getVolumeId(volume)?.let { app.volumeManager.closeVolume(it) }
                val launch = Intent(this, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    putExtra(MainActivity.EXTRA_EXPORT_ZIP_VOLUME_UUID, volume.uuid)
                }
                startActivity(launch)
                finish()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.explorer, menu)
        val result = super.onCreateOptionsMenu(menu)
        if (currentItemAction != ItemsActions.NONE) {
            menu.findItem(R.id.validate).isVisible = true
            menu.findItem(R.id.export_volume_zip)?.isVisible = false
            menu.findItem(R.id.lock).isVisible = false
            menu.findItem(R.id.close).isVisible = false
            supportActionBar?.setDisplayHomeAsUpEnabled(true)
        } else {
            val anyItemSelected = explorerAdapter.selectedItems.isNotEmpty()
            menu.findItem(R.id.export_volume_zip)?.isVisible = !anyItemSelected
            menu.findItem(R.id.select_all).isVisible = anyItemSelected
            menu.findItem(R.id.delete).isVisible = anyItemSelected
            menu.findItem(R.id.copy).isVisible = anyItemSelected
            menu.findItem(R.id.cut).isVisible = anyItemSelected
            // Decrypting to plain storage is an unsafe feature: respect usf_decrypt
            menu.findItem(R.id.decrypt).isVisible = anyItemSelected && usf_decrypt
            menu.findItem(R.id.decrypt_volume)?.isVisible = !anyItemSelected && usf_decrypt
            if (anyItemSelected) {
                var containsDir = false
                for (i in explorerAdapter.selectedItems) {
                    if (explorerElements[i].isDirectory) {
                        containsDir = true
                        break
                    }
                }
                menu.findItem(R.id.share).isVisible = !containsDir
            }
        }
        return result
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            android.R.id.home -> {
                cancelItemAction()
                super.onOptionsItemSelected(item)
            }
            R.id.select_all -> {
                explorerAdapter.selectAll()
                invalidateOptionsMenu()
                true
            }
            R.id.cut -> {
                startMoveSelected()
                true
            }
            R.id.copy -> {
                startCopySelected()
                true
            }
            R.id.validate -> {
                executeClipboardPaste()
                true
            }
            R.id.delete -> {
                confirmDeleteSelected()
                true
            }
            R.id.share -> {
                requestShareSelected()
                true
            }
            R.id.export_volume_zip -> {
                exportCurrentVolumeZip()
                true
            }
            R.id.decrypt -> {
                if (usf_decrypt) {
                    confirmExportSelected()
                }
                true
            }
            R.id.decrypt_volume -> {
                if (usf_decrypt) {
                    confirmExportEntireVolume()
                }
                true
            }
            R.id.unsafe_features -> {
                unsafeFeaturesLauncher.launch(Intent(this, SettingsActivity::class.java).apply {
                    putExtra("screen", "UnsafeFeaturesSettingsFragment")
                })
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }

    private fun checkMoveOverwrite(items: List<OperationFile>, callback: (List<OperationFile>?) -> Unit) {
        for (item in items) {
            if (encryptedVolume.pathExists(item.dstPath!!) && !item.overwriteConfirmed) {
                MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.warning)
                    .setMessage(
                        getString(
                            if (item.isDirectory) {
                                R.string.dir_overwrite_question
                            } else {
                                R.string.file_overwrite_question
                            },
                            item.dstPath!!
                        )
                    )
                    .setPositiveButton(R.string.yes) { _, _ ->
                        item.overwriteConfirmed = true
                        checkMoveOverwrite(items, callback)
                    }.setNegativeButton(R.string.no) { _, _ ->
                        EditTextDialog(this, R.string.enter_new_name).setSelectedText(item.name)
                            .onSubmit {
                                item.dstPath = PathUtils.pathJoin(PathUtils.getParentPath(item.dstPath!!), it)
                                checkMoveOverwrite(items, callback)
                            }.show()
                    }
                    .show()
                return
            }
        }
        callback(items)
    }

    private fun prepareFilesForMove(
        items: List<OperationFile>,
        toMove: ArrayList<OperationFile>,
        toClean: ArrayList<String>,
        onReady: () -> Unit
    ) {
        checkMoveOverwrite(items) { checkedItems ->
            checkedItems?.let {
                for (item in checkedItems) {
                    if (!item.overwriteConfirmed || !item.isDirectory) {
                        toMove.add(item)
                    }
                }
                val toCheck = mutableListOf<OperationFile>()
                for (item in checkedItems) {
                    if (item.overwriteConfirmed && item.isDirectory) {
                        val children = encryptedVolume.readDir(item.srcPath)
                        children?.map {
                            OperationFile(it.fullPath, it.stat.type, PathUtils.pathJoin(item.dstPath!!, it.name))
                        }?.let { toCheck.addAll(it) }
                        toClean.add(item.srcPath)
                    }
                }
                if (toCheck.isEmpty()) {
                    onReady()
                } else {
                    prepareFilesForMove(toCheck, toMove, toClean, onReady)
                }
            }
        }
    }

    private fun cancelItemAction() {
        if (currentItemAction != ItemsActions.NONE) {
            currentItemAction = ItemsActions.NONE
            itemsToProcess.clear()
            updateClipboardBanner()
        }
    }

    override fun onResume() {
        super.onResume()
        actionBarController?.reloadAndRender()
    }
}
