package sushi.hardcore.droidfs

import android.content.Intent
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.view.HapticFeedbackConstants
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.Toast
import androidx.activity.addCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.isVisible
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.launch
import sushi.hardcore.droidfs.Constants.DEFAULT_VOLUME_KEY
import sushi.hardcore.droidfs.adapters.VolumeAdapter
import sushi.hardcore.droidfs.add_volume.Action
import sushi.hardcore.droidfs.add_volume.AddVolumeActivity
import sushi.hardcore.droidfs.add_volume.AddVolumeMenuAdapter
import sushi.hardcore.droidfs.content_providers.TemporaryFileProvider
import sushi.hardcore.droidfs.content_providers.VolumeProvider
import sushi.hardcore.droidfs.databinding.ActivityMainBinding
import sushi.hardcore.droidfs.databinding.DialogDeleteVolumeBinding
import sushi.hardcore.droidfs.explorers.ExplorerRouter
import sushi.hardcore.droidfs.file_operations.FileOperationService
import sushi.hardcore.droidfs.file_operations.TaskResult
import sushi.hardcore.droidfs.util.IntentUtils
import sushi.hardcore.droidfs.util.PathUtils
import sushi.hardcore.droidfs.widgets.EditTextDialog
import java.io.File

class MainActivity : BaseActivity(), VolumeAdapter.Listener {
    companion object {
        private const val OPEN_DEFAULT_VOLUME = "openDefault"
    }

    private lateinit var binding: ActivityMainBinding
    private lateinit var volumeDatabase: VolumeDatabase
    private lateinit var volumeManager: VolumeManager
    private lateinit var volumeAdapter: VolumeAdapter
    private lateinit var volumeOpener: VolumeOpener
    private val securityCardObserver = object : VolumeManager.Observer {
        override fun onVolumeStateChanged(volume: VolumeData) {
            refreshSecurityCard()
        }

        override fun onAllVolumesClosed() {
            refreshSecurityCard()
        }
    }

    private fun refreshSecurityCard() {
        runOnUiThread {
            if (isFinishing || isDestroyed) return@runOnUiThread
            volumeAdapter.refresh()
            updateEmptyState()
            updateSecurityStatusCard()
        }
    }

    private var addVolume = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if ((explorerRouter.pickMode || explorerRouter.dropMode) && result.resultCode != AddVolumeActivity.RESULT_USER_BACK) {
            setResult(result.resultCode, result.data) // forward result
            finish()
        }
    }
    private var selectedVolumePosition: Int? = null
    private var changePassword = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        selectedVolumePosition?.let { unselect(it) }
    }
    private val pickDirectory = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null)
            onDirectoryPicked(uri)
    }
    private lateinit var fileOperationService: FileOperationService
    private lateinit var explorerRouter: ExplorerRouter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setSupportActionBar(findViewById(R.id.toolbar))
        if (sharedPrefs.getBoolean("applicationFirstOpening", true)) {
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.warning)
                .setMessage(R.string.usf_home_warning_msg)
                .setCancelable(false)
                .setPositiveButton(R.string.see_unsafe_features) { _, _ ->
                    val intent = Intent(this, SettingsActivity::class.java)
                    intent.putExtra("screen", "UnsafeFeaturesSettingsFragment")
                    startActivity(intent)
                }
                .setNegativeButton(R.string.ok, null)
                .setOnDismissListener {
                    with(sharedPrefs.edit()) {
                        putBoolean("applicationFirstOpening", false)
                        apply()
                    }
                }
                .show()
        }
        explorerRouter = ExplorerRouter(this, intent)
        volumeManager = (application as VolumeManagerApp).volumeManager
        volumeDatabase = VolumeDatabase(this)
        volumeAdapter = VolumeAdapter(
            this,
            volumeDatabase,
            volumeManager,
            !explorerRouter.pickMode && !explorerRouter.dropMode,
            !explorerRouter.dropMode,
            this,
        )
        binding.recyclerViewVolumes.adapter = volumeAdapter
        binding.recyclerViewVolumes.layoutManager = LinearLayoutManager(this)
        updateEmptyState()
        if (explorerRouter.pickMode) {
            title = getString(R.string.select_volume)
        }
        applyAccentToMainViews()
        setupSecurityStatusCard()

        binding.fab.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            if (explorerRouter.pickMode || explorerRouter.dropMode) {
                // external apps just need to open an existing volume
                launchAddVolumeAction(Action.SELECT_VOLUME)
            } else {
                showAddVolumeMenu()
            }
        }
        volumeOpener = VolumeOpener(this)
        onBackPressedDispatcher.addCallback(this) {
            if (volumeAdapter.selectedItems.isNotEmpty()) {
                unselectAll()
            } else {
                isEnabled = false
                onBackPressedDispatcher.onBackPressed()
            }
        }
        val openedFromExternalIntent = handleExternalVolumeIntent(intent)
        if (!openedFromExternalIntent) {
            volumeOpener.defaultVolumeName?.let { name ->
                val state = savedInstanceState?.getBoolean(OPEN_DEFAULT_VOLUME)
                if (state == true || state == null) {
                    try {
                        val volumeData = volumeAdapter.volumes.first { it.name == name }
                        if (!volumeManager.isOpen(volumeData)) {
                            openVolume(volumeData)
                        }
                    } catch (e: NoSuchElementException) {
                        unsetDefaultVolume()
                    }
                }
            }
        }
        FileOperationService.bind(this) {
            fileOperationService = it
        }
    }

    override fun onDestroy() {
        volumeManager.unobserve(securityCardObserver)
        if (::volumeAdapter.isInitialized) {
            volumeAdapter.destroy()
        }
        super.onDestroy()
    }

    /**
     * The "+" menu: four clearly named actions. The old raw "add volume"
     * screen (path typing, "remember volume" switch) is gone: each action
     * now has a predictable, single purpose.
     */
    private fun showAddVolumeMenu() {
        val items = listOf(
            AddVolumeMenuAdapter.MenuAction(
                Action.SELECT_VOLUME,
                R.string.action_select_volume,
                R.string.action_select_volume_desc,
                R.drawable.icon_volume,
            ),
            AddVolumeMenuAdapter.MenuAction(
                Action.SELECT_FOLDER,
                R.string.action_select_folder,
                R.string.action_select_folder_desc,
                R.drawable.icon_folder,
            ),
            AddVolumeMenuAdapter.MenuAction(
                Action.SELECT_FILE,
                R.string.action_select_file,
                R.string.action_select_file_desc,
                R.drawable.icon_file_unknown,
            ),
            AddVolumeMenuAdapter.MenuAction(
                Action.HIDDEN_VOLUME,
                R.string.action_hidden_volume,
                R.string.action_hidden_volume_desc,
                R.drawable.icon_hidden,
            ),
        )
        val adapter = AddVolumeMenuAdapter(this, items)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.add_volume)
            .setAdapter(adapter) { _, which ->
                launchAddVolumeAction(items[which].action)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun launchAddVolumeAction(action: Action) {
        addVolume.launch(Intent(this, AddVolumeActivity::class.java).also { addIntent ->
            if (explorerRouter.dropMode || explorerRouter.pickMode) {
                IntentUtils.forwardIntent(intent, addIntent)
            }
            addIntent.putExtra(AddVolumeActivity.EXTRA_ACTION, action.name)
        })
    }

    private fun applyAccentToMainViews() {
        val accent = currentAccentColor()
        val accentSoft = currentAccentSoftColor()
        val onAccent = currentOnAccentColor()

        binding.fab.backgroundTintList = ColorStateList.valueOf(accent)
        binding.fab.iconTint = ColorStateList.valueOf(onAccent)
        binding.fab.setTextColor(onAccent)

        binding.iconSecurityBadgeContainer.backgroundTintList = ColorStateList.valueOf(accentSoft)
        binding.iconSecurityBadge.imageTintList = ColorStateList.valueOf(accent)
        binding.textSecurityBadgePill.backgroundTintList = ColorStateList.valueOf(accentSoft)
        binding.textSecurityBadgePill.setTextColor(accent)
    }

    private fun setupSecurityStatusCard() {
        val showCard = !explorerRouter.pickMode && !explorerRouter.dropMode
        binding.cardSecurityStatus.isVisible = showCard
        if (!showCard) return

        binding.cardSecurityStatus.setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java).apply {
                putExtra("screen", "UnsafeFeaturesSettingsFragment")
            })
        }

        binding.btnLockAllVolumes.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            volumeManager.closeAll()
            TemporaryFileProvider.wipeIfInitialized()
            volumeAdapter.refresh()
            updateSecurityStatusCard()
            Toast.makeText(this, R.string.all_volumes_locked, Toast.LENGTH_SHORT).show()
        }

        updateSecurityStatusCard()
    }

    private fun updateSecurityStatusCard() {
        if (!binding.cardSecurityStatus.isVisible) return
        val openCount = volumeAdapter.volumes.count { volumeManager.isOpen(it) }
        val autoLockEnabled = !sharedPrefs.getBoolean("usf_background", false)

        if (openCount > 0) {
            binding.textSecurityTitle.text = getString(R.string.status_volumes_unlocked, openCount)
            binding.textSecuritySubtitle.text = getString(R.string.status_keys_in_ram_hint)
            binding.textSecurityBadgePill.isVisible = false
            binding.btnLockAllVolumes.isVisible = true
        } else {
            binding.btnLockAllVolumes.isVisible = false
            binding.textSecurityBadgePill.isVisible = true
            if (autoLockEnabled) {
                binding.textSecurityTitle.text = getString(R.string.status_autolock_active)
                binding.textSecuritySubtitle.text = getString(R.string.status_autolock_active_desc)
                binding.textSecurityBadgePill.text = getString(R.string.status_on)
            } else {
                binding.textSecurityTitle.text = getString(R.string.status_autolock_relaxed)
                binding.textSecuritySubtitle.text = getString(R.string.status_autolock_relaxed_desc)
                binding.textSecurityBadgePill.text = getString(R.string.status_bg)
            }
        }
    }

    private fun updateEmptyState() {
        binding.textNoVolumes.isVisible = volumeAdapter.volumes.isEmpty()
    }

    private fun quickToggleLightDarkTheme() {
        val nextMode = if (theme.isLightTheme(this)) Theme.MODE_DARK else Theme.MODE_LIGHT
        val editor = sharedPrefs.edit()
            .putString(Constants.PREF_THEME_MODE, nextMode)
            .putBoolean("black_theme", false)
        if (theme.color == Theme.ACCENT_DYNAMIC) {
            editor.putString(Constants.PREF_ACCENT_COLOR, Theme.ACCENT_SKY)
        }
        editor.apply()
        recreate()
    }

    override fun onStart() {
        super.onStart()
        // check if theme was changed (by SettingsActivity or ThemeAppearanceSheet)
        val newTheme = Theme.fromSharedPrefs(sharedPrefs)
        if (newTheme != theme) {
            recreate()
        } else {
            volumeAdapter.refresh()
            invalidateOptionsMenu()
            updateEmptyState()
            updateSecurityStatusCard()
            // refresh this in case another instance of MainActivity changes its value
            volumeOpener.defaultVolumeName = sharedPrefs.getString(DEFAULT_VOLUME_KEY, null)
            volumeManager.unobserve(securityCardObserver)
            volumeManager.observe(securityCardObserver)
        }
    }

    override fun onStop() {
        super.onStop()
        volumeManager.unobserve(securityCardObserver)
        volumeOpener.wipeSensitive()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(OPEN_DEFAULT_VOLUME, false)
    }

    override fun onSelectionChanged(size: Int) {
        title = if (size == 0) {
            getString(R.string.app_name)
        } else {
            getString(R.string.elements_selected, size, volumeAdapter.volumes.size)
        }
    }

    override fun onVolumeItemClick(volume: VolumeData, position: Int) {
        if (volumeAdapter.selectedItems.isEmpty())
            openVolume(volume)
        else
            invalidateOptionsMenu()
    }

    override fun onVolumeItemLongClick() {
        invalidateOptionsMenu()
    }

    private fun unselectAll(notifyChange: Boolean = true) {
        volumeAdapter.unSelectAll(notifyChange)
        invalidateOptionsMenu()
    }

    private fun unselect(position: Int) {
        volumeAdapter.unselect(position)
        invalidateOptionsMenu()
    }

    private fun removeVolume(volume: VolumeData) {
        val wasDefault = volume.name == volumeOpener.defaultVolumeName
        volumeManager.getVolumeId(volume)?.let { volumeManager.closeVolume(it) }
        volumeDatabase.removeVolume(volume)
        if (wasDefault) {
            unsetDefaultVolume()
        }
    }

    private fun deleteHiddenVolumeAsync(
        volumes: List<VolumeData>,
        index: Int,
        nextApplyToAll: Boolean?,
    ) {
        val volume = volumes[index]
        val wasDefault = volume.name == volumeOpener.defaultVolumeName
        volumeManager.getVolumeId(volume)?.let { volumeManager.closeVolume(it) }
        val dir = File(volume.getFullPath(filesDir.path))
        object : LoadingTask<Boolean>(this, R.string.file_op_delete_msg) {
            override suspend fun doTask(): Boolean {
                return PathUtils.recursiveRemoveDirectory(dir)
            }
        }.startTask(lifecycleScope) { deleted ->
            if (!deleted) {
                Log.w("MainActivity", "Incomplete deletion of hidden volume: ${volume.name}")
                Toast.makeText(
                    this,
                    R.string.volume_content_delete_incomplete,
                    Toast.LENGTH_LONG
                ).show()
            }
            // Remove the list entry after the deletion attempt, even if some
            // files could not be deleted, so the warning is actionable.
            volumeDatabase.removeVolume(volume)
            if (wasDefault) {
                unsetDefaultVolume()
            }
            removeVolumes(volumes, index + 1, nextApplyToAll)
        }
    }

    private fun removeVolumes(volumes: List<VolumeData>, i: Int = 0, doDeleteVolumeContent: Boolean? = null) {
        if (i < volumes.size) {
            if (volumes[i].isHidden) {
                if (doDeleteVolumeContent == null) {
                    val dialogBinding = DialogDeleteVolumeBinding.inflate(layoutInflater)
                    dialogBinding.textContent.text = getString(R.string.delete_hidden_volume_question, volumes[i].name)
                    // show checkbox only if there is at least one other hidden volume
                    for (j in (i + 1 until volumes.size)) {
                        if (volumes[j].isHidden) {
                            dialogBinding.checkboxApplyToAll.visibility = View.VISIBLE
                            break
                        }
                    }
                    MaterialAlertDialogBuilder(this)
                        .setTitle(R.string.warning)
                        .setView(dialogBinding.root)
                        .setPositiveButton(R.string.forget_only) { _, _ ->
                            removeVolume(volumes[i])
                            removeVolumes(volumes, i + 1, if (dialogBinding.checkboxApplyToAll.isChecked) false else null)
                        }
                        .setNegativeButton(R.string.delete_volume) { _, _ ->
                            deleteHiddenVolumeAsync(
                                volumes,
                                i,
                                if (dialogBinding.checkboxApplyToAll.isChecked) true else null,
                            )
                        }
                        .setOnCancelListener {
                            volumeAdapter.refresh()
                            invalidateOptionsMenu()
                            updateSecurityStatusCard()
                        }
                        .show()
                } else {
                    if (doDeleteVolumeContent) {
                        deleteHiddenVolumeAsync(volumes, i, doDeleteVolumeContent)
                    } else {
                        removeVolume(volumes[i])
                        removeVolumes(volumes, i + 1, doDeleteVolumeContent)
                    }
                }
            } else {
                removeVolume(volumes[i])
                removeVolumes(volumes, i + 1, doDeleteVolumeContent)
            }
        } else {
            volumeAdapter.refresh()
            invalidateOptionsMenu()
            updateEmptyState()
            updateSecurityStatusCard()
        }
    }

    private fun unsetDefaultVolume() {
        with(sharedPrefs.edit()) {
            remove(DEFAULT_VOLUME_KEY)
            apply()
        }
        volumeOpener.defaultVolumeName = null
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            android.R.id.home -> {
                if (explorerRouter.pickMode || explorerRouter.dropMode) {
                    finish()
                } else {
                    unselectAll()
                }
                true
            }
            R.id.toggle_theme_mode -> {
                quickToggleLightDarkTheme()
                true
            }
            R.id.appearance -> {
                ThemeAppearanceSheet.show(this, sharedPrefs) {
                    recreate()
                }
                true
            }
            R.id.select_all -> {
                volumeAdapter.selectAll()
                invalidateOptionsMenu()
                true
            }
            R.id.lock -> {
                volumeAdapter.selectedItems.forEach {
                    volumeManager.getVolumeId(volumeAdapter.volumes[it])?.let { id ->
                        volumeManager.closeVolume(id)
                    }
                }
                unselectAll()
                updateSecurityStatusCard()
                true
            }
            R.id.remove -> {
                val selectedVolumes = volumeAdapter.selectedItems.map { i -> volumeAdapter.volumes[i] }
                removeVolumes(selectedVolumes)
                true
            }
            R.id.delete_password_hash -> {
                for (i in volumeAdapter.selectedItems) {
                    if (volumeDatabase.removeHash(volumeAdapter.volumes[i]))
                        volumeAdapter.onVolumeDataChanged(i)
                }
                unselectAll(false)
                true
            }
            R.id.change_password -> {
                selectedVolumePosition = volumeAdapter.selectedItems.elementAt(0)
                changePassword.launch(Intent(this, ChangePasswordActivity::class.java).apply {
                    putExtra("volume", volumeAdapter.volumes[selectedVolumePosition!!])
                })
                true
            }
            R.id.remove_default_open -> {
                unsetDefaultVolume()
                unselect(volumeAdapter.selectedItems.first())
                true
            }
            R.id.copy -> {
                selectedVolumePosition = volumeAdapter.selectedItems.elementAt(0)
                val volume = volumeAdapter.volumes[selectedVolumePosition!!]
                if (volume.isHidden) {
                    (application as VolumeManagerApp).markExternalAppLaunched()
                    PathUtils.safePickDirectory(pickDirectory, this)
                } else {
                    val hiddenVolumeFile = File(VolumeData.getHiddenVolumeFullPath(filesDir.path, volume.shortName))
                    if (hiddenVolumeFile.exists()) {
                        MaterialAlertDialogBuilder(this)
                            .setTitle(R.string.error)
                            .setMessage(R.string.hidden_volume_already_exists)
                            .setPositiveButton(R.string.ok, null)
                            .show()
                    } else {
                        unselect(selectedVolumePosition!!)
                        copyVolume(
                            DocumentFile.fromFile(File(volume.name)),
                            DocumentFile.fromFile(hiddenVolumeFile.parentFile!!),
                        ) {
                            VolumeData(
                                VolumeData.newUuid(),
                                volume.shortName,
                                true,
                                volume.type,
                                volume.encryptedHash,
                                volume.iv
                            )
                        }
                    }
                }
                true
            }
            R.id.rename -> {
                val position = volumeAdapter.selectedItems.elementAt(0)
                renameVolume(volumeAdapter.volumes[position], position)
                true
            }
            R.id.create_marker -> {
                val position = volumeAdapter.selectedItems.elementAt(0)
                val volume = volumeAdapter.volumes[position]
                val marker = VolumeIntentResolver.createMarkerFile(volume, filesDir.path)
                Toast.makeText(
                    this,
                    if (marker != null) getString(R.string.volume_marker_created, marker.name)
                    else getString(R.string.volume_marker_failed),
                    Toast.LENGTH_LONG
                ).show()
                unselect(position)
                true
            }
            R.id.settings -> {
                val intent = Intent(this, SettingsActivity::class.java)
                startActivity(intent)
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.main_activity, menu)
        val isSelecting = volumeAdapter.selectedItems.isNotEmpty()
        val normalMode = !explorerRouter.pickMode && !explorerRouter.dropMode

        menu.findItem(R.id.toggle_theme_mode)?.isVisible = normalMode && !isSelecting
        menu.findItem(R.id.appearance)?.isVisible = normalMode && !isSelecting
        menu.findItem(R.id.settings).isVisible = normalMode && !isSelecting
        menu.findItem(R.id.select_all).isVisible = isSelecting
        menu.findItem(R.id.lock).isVisible = isSelecting && volumeAdapter.selectedItems.any { i ->
            volumeManager.isOpen(volumeAdapter.volumes[i])
        }
        menu.findItem(R.id.remove).isVisible = isSelecting
        menu.findItem(R.id.delete_password_hash).isVisible =
            isSelecting &&
                !volumeAdapter.selectedItems.any { i -> volumeAdapter.volumes[i].encryptedHash == null }
        val onlyOneSelected = volumeAdapter.selectedItems.size == 1
        val onlyOneAndWriteable =
            onlyOneSelected &&
                volumeAdapter.volumes[volumeAdapter.selectedItems.first()].canWrite(filesDir.path)
        menu.findItem(R.id.change_password).isVisible = onlyOneAndWriteable
        menu.findItem(R.id.remove_default_open).isVisible =
            onlyOneSelected &&
                volumeAdapter.volumes[volumeAdapter.selectedItems.first()].name == volumeOpener.defaultVolumeName
        with(menu.findItem(R.id.copy)) {
            isVisible = onlyOneSelected
            if (isVisible) {
                setTitle(
                    if (volumeAdapter.volumes[volumeAdapter.selectedItems.elementAt(0)].isHidden)
                        R.string.copy_hidden_volume
                    else
                        R.string.copy_external_volume
                )
            }
        }
        menu.findItem(R.id.rename).isVisible = onlyOneAndWriteable && !volumeManager.isOpen(volumeAdapter.volumes[volumeAdapter.selectedItems.first()])
        menu.findItem(R.id.create_marker)?.isVisible = onlyOneAndWriteable && !volumeAdapter.volumes[volumeAdapter.selectedItems.first()].isHidden
        supportActionBar?.setDisplayHomeAsUpEnabled(isSelecting || explorerRouter.pickMode || explorerRouter.dropMode)
        return true
    }

    private fun onDirectoryPicked(uri: Uri) {
        val volume = volumeAdapter.volumes[selectedVolumePosition!!]
        unselect(selectedVolumePosition!!)
        val dstDocumentFile = DocumentFile.fromTreeUri(this, uri)
        if (dstDocumentFile == null) {
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.error)
                .setMessage(R.string.path_error)
                .setPositiveButton(R.string.ok, null)
                .show()
        } else {
            copyVolume(
                DocumentFile.fromFile(File(volume.getFullPath(filesDir.path))),
                dstDocumentFile,
            ) { dstRootDirectory ->
                dstRootDirectory.name?.let { name ->
                    val path = PathUtils.getFullPathFromTreeUri(dstRootDirectory.uri, this)
                    if (path == null) null
                    else VolumeData(
                        VolumeData.newUuid(),
                        PathUtils.pathJoin(path, name),
                        false,
                        volume.type,
                        volume.encryptedHash,
                        volume.iv
                    )
                }
            }
        }
    }

    private fun copyVolume(srcDocumentFile: DocumentFile, dstDocumentFile: DocumentFile, getResultVolume: (DocumentFile) -> VolumeData?) {
        lifecycleScope.launch {
            val result = fileOperationService.copyVolume(srcDocumentFile, dstDocumentFile)
            when (result.taskResult.state) {
                TaskResult.State.SUCCESS -> {
                    result.dstRootDirectory?.let {
                        getResultVolume(it)?.let { volume ->
                            volumeDatabase.saveVolume(volume)
                            volumeAdapter.apply {
                                volumes = volumeDatabase.getVolumes()
                                notifyItemInserted(volumes.size)
                            }
                            updateEmptyState()
                            Toast.makeText(this@MainActivity, R.string.copy_success, Toast.LENGTH_SHORT).show()
                        }
                    }
                }
                TaskResult.State.FAILED -> {
                    MaterialAlertDialogBuilder(this@MainActivity)
                        .setTitle(R.string.error)
                        .setMessage(getString(R.string.copy_failed, result.taskResult.failedItem!!.name))
                        .setPositiveButton(R.string.ok, null)
                        .show()
                }
                TaskResult.State.ERROR -> result.taskResult.showErrorAlertDialog(this@MainActivity)
                TaskResult.State.CANCELLED -> {}
            }
        }
    }

    private fun renameVolume(volume: VolumeData, position: Int) {
        EditTextDialog(this, R.string.new_volume_name)
            .setSelectedText(volume.shortName)
            .onSubmit { newName: String ->
                val srcPath = File(volume.getFullPath(filesDir.path))
                val dstPath = File(srcPath.parent, newName).canonicalFile
                val newDBName: String
                val success = if (volume.isHidden) {
                    if (newName.contains(PathUtils.SEPARATOR)) {
                        Toast.makeText(this, R.string.error_slash_in_name, Toast.LENGTH_SHORT)
                            .show()
                        renameVolume(volume, position)
                        return@onSubmit
                    }
                    newDBName = newName
                    srcPath.renameTo(dstPath)
                } else {
                    newDBName = dstPath.path
                    DocumentFile.fromFile(srcPath).renameTo(newName)
                }
                if (success) {
                    volumeDatabase.renameVolume(volume, newDBName)
                    VolumeProvider.notifyRootsChanged(this)
                    volumeAdapter.onVolumeDataChanged(position)
                    unselect(position)
                    if (volume.name == volumeOpener.defaultVolumeName) {
                        with(sharedPrefs.edit()) {
                            putString(DEFAULT_VOLUME_KEY, newDBName)
                            apply()
                        }
                        volumeOpener.defaultVolumeName = newDBName
                    }
                } else {
                    Toast.makeText(this, R.string.volume_rename_failed, Toast.LENGTH_SHORT).show()
                }
            }
            .show()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleExternalVolumeIntent(intent)
    }

    private fun handleExternalVolumeIntent(incomingIntent: Intent?): Boolean {
        if (incomingIntent?.action != Intent.ACTION_VIEW) return false
        val dataUri = incomingIntent.data ?: return false
        // Consume the action so configuration changes don't re-trigger it endlessly
        incomingIntent.action = Intent.ACTION_MAIN

        val resolved = VolumeIntentResolver.resolve(this, dataUri, volumeDatabase)
        if (resolved == null) {
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.open_volume_failed)
                .setMessage(R.string.intent_volume_not_found)
                .setPositiveButton(R.string.ok, null)
                .show()
            return true
        }

        if (!resolved.isSavedInDb) {
            // Ask before permanently adding a volume discovered via an external intent:
            // the user may just want a one-shot open, and a cancelled password dialog
            // must not leave an unwanted entry in the volume list.
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.intent_volume_found_title)
                .setMessage(getString(R.string.intent_volume_remember_msg, resolved.volumeData.shortName))
                .setPositiveButton(R.string.intent_volume_save_and_open) { _, _ ->
                    if (volumeDatabase.saveVolume(resolved.volumeData)) {
                        volumeAdapter.refresh()
                        updateEmptyState()
                    } else {
                        Toast.makeText(this, R.string.volume_save_error, Toast.LENGTH_SHORT).show()
                    }
                    openVolume(resolved.volumeData, isSaved = true)
                }
                .setNegativeButton(R.string.intent_volume_open_once) { _, _ ->
                    openVolume(resolved.volumeData, isSaved = false)
                }
                .show()
            return true
        }
        openVolume(resolved.volumeData, isSaved = true)
        return true
    }

    private fun openVolume(volume: VolumeData, isSaved: Boolean = true) {
        volumeOpener.openVolume(volume, isSaved, object : VolumeOpener.VolumeOpenerCallbacks {
            override fun onHashStorageReset() {
                volumeAdapter.refresh()
            }

            override fun onVolumeOpened(id: Int) {
                startActivity(explorerRouter.getExplorerIntent(id, volume.shortName))
                if (explorerRouter.dropMode || explorerRouter.pickMode) {
                    finish()
                }
            }
        })
    }

    override fun onResume() {
        super.onResume()
        UpdateManager.installPendingIfAllowed(this)
        if (!explorerRouter.pickMode && !explorerRouter.dropMode &&
            !sharedPrefs.getBoolean("applicationFirstOpening", true)
        ) {
            UpdateManager.maybeAutoCheck(this)
        }
    }

}
