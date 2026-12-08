package sushi.hardcore.droidfs.add_volume

import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import sushi.hardcore.droidfs.LoadingTask
import sushi.hardcore.droidfs.R
import sushi.hardcore.droidfs.Theme
import sushi.hardcore.droidfs.VolumeData
import sushi.hardcore.droidfs.VolumeDatabase
import sushi.hardcore.droidfs.databinding.DialogEncryptFolderBinding
import sushi.hardcore.droidfs.filesystems.EncryptedVolume
import sushi.hardcore.droidfs.util.Compat
import sushi.hardcore.droidfs.util.PathUtils
import java.io.File

/**
 * "Select folder" action: supports any folder -
 *  - an existing encrypted volume -> added to the main list (mandatory) and opened;
 *  - an empty (or newly created) folder -> a new volume is created inside it;
 *  - a folder with files -> the user chooses the new volume name; the volume
 *    can either be created next to the folder or replace the folder in place.
 */
class SelectFolderFragment : PickTargetFragment() {

    companion object {
        private const val KEY_THEME_VALUE = "theme"

        fun newInstance(theme: Theme): SelectFolderFragment {
            return SelectFolderFragment().apply {
                arguments = Bundle().apply {
                    putParcelable(KEY_THEME_VALUE, theme)
                }
            }
        }
    }

    private lateinit var theme: Theme
    private lateinit var volumeDatabase: VolumeDatabase

    override val titleResId = R.string.action_select_folder

    private val pickDirectory =
        registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree()) { uri ->
            if (uri != null) onDirectoryPicked(uri)
        }

    override fun onUiCreated() {
        arguments?.let { arguments ->
            theme = Compat.getParcelable(arguments, KEY_THEME_VALUE)!!
        }
        volumeDatabase = VolumeDatabase(requireContext())
        setExplanation(R.string.select_folder_explanation)
        setPickButton(R.string.pick_directory, R.drawable.icon_folder_search)
    }

    override fun onPickButtonClicked() {
        launchPickerWithPermissions {
            app.isStartingExternalApp = true
            PathUtils.safePickDirectory(pickDirectory, requireContext())
        }
    }

    override fun onPermissionsGranted() {
        onPickButtonClicked()
    }

    private fun onDirectoryPicked(uri: Uri) {
        val path = PathUtils.getFullPathFromTreeUri(uri, requireContext())
        if (path == null) {
            showPathResolveError()
            return
        }
        val dir = File(path)
        val displayName = dir.name ?: path
        if (!dir.canRead()) {
            showSummary(displayName, path, null)
            showWarning(getString(R.string.volume_not_accessible))
            hideAction()
            return
        }
        val volumeType = EncryptedVolume.getVolumeType(path)
        if (volumeType >= 0) {
            // Existing volume: same behaviour as "Select volume" - always saved
            onExistingVolumePicked(dir, path, volumeType)
            return
        }
        val children = dir.list()
        if (children == null) {
            showSummary(displayName, path, null)
            showWarning(getString(R.string.volume_not_accessible))
            hideAction()
            return
        }
        if (children.isEmpty()) {
            // Empty folder: create a new volume inside it
            showSummary(displayName, path, getString(R.string.folder_empty_info))
            showWarning(null)
            if (!dir.canWrite()) {
                showDirectoryNotWritable(path)
                hideAction()
                return
            }
            setAction(R.string.create_volume_here) {
                (activity as AddVolumeActivity).createVolume(path, false)
            }
        } else {
            // Folder with files: encrypt its content into a new sibling volume
            onFolderWithFilesPicked(dir, children.size)
        }
    }

    private fun onExistingVolumePicked(dir: File, path: String, volumeType: Byte) {
        val engineName = getString(
            if (volumeType == EncryptedVolume.GOCRYPTFS_VOLUME_TYPE) R.string.gocryptfs
            else R.string.cryfs
        )
        // compare paths with symlink resolution (/sdcard/X vs /storage/emulated/0/X)
        val saved = volumeDatabase.getVolumes().firstOrNull { savedVolume ->
            !savedVolume.isHidden && PathUtils.isSamePath(savedVolume.name, path)
        }
        if (saved != null) {
            showSummary(
                saved.shortName,
                path,
                getString(R.string.volume_type_and_state, engineName, getString(R.string.volume_state_in_list)),
            )
            showWarning(null)
            setAction(R.string.open) {
                with(activity as AddVolumeActivity) {
                    openVolume(saved, true)
                }
            }
            return
        }
        if (!dir.canWrite()) {
            showSummary(dir.name ?: path, path, null)
            showWarning(getString(R.string.add_cant_write_warning))
            hideAction()
            return
        }
        val volumeData = VolumeData(VolumeData.newUuid(), path, false, volumeType)
        showSummary(
            volumeData.shortName,
            path,
            getString(R.string.volume_type_and_state, engineName, getString(R.string.volume_state_not_in_list)),
        )
        showWarning(null)
        setAction(R.string.add_and_open) {
            if (volumeDatabase.saveVolume(volumeData)) {
                with(activity as AddVolumeActivity) {
                    openVolume(volumeData, true)
                }
            } else {
                // Already in the list under another path spelling: open that entry
                // instead of doing nothing.
                val existing = volumeDatabase.getVolumes().firstOrNull { savedVolume ->
                    !savedVolume.isHidden && PathUtils.isSamePath(savedVolume.name, path)
                }
                if (existing != null) {
                    with(activity as AddVolumeActivity) {
                        openVolume(existing, true)
                    }
                } else {
                    Toast.makeText(
                        requireContext(),
                        R.string.volume_save_error,
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
    }

    private fun onFolderWithFilesPicked(srcDir: File, fileCount: Int) {
        val parentDir = srcDir.parentFile
        if (parentDir == null || !parentDir.canWrite()) {
            showSummary(srcDir.name, srcDir.path, null)
            showWarning(getString(R.string.folder_encrypt_no_writable_parent))
            hideAction()
            if (parentDir != null) showDirectoryNotWritable(srcDir.path)
            return
        }
        showSummary(
            srcDir.name,
            srcDir.path,
            getString(R.string.folder_with_files_info, fileCount),
        )
        showWarning(null)
        setAction(R.string.encrypt_into_new_volume) {
            showFolderNameDialog(srcDir, parentDir)
        }
    }

    private fun showFolderNameDialog(srcDir: File, parentDir: File) {
        val binding = DialogEncryptFolderBinding.inflate(layoutInflater)
        binding.editVolumeName.setText(srcDir.name)
        binding.checkboxReplaceSource.setOnCheckedChangeListener { _, checked ->
            binding.inputLayoutVolumeName.error = null
            if (checked) {
                binding.editVolumeName.setText(srcDir.name)
                binding.editVolumeName.isEnabled = false
                binding.inputLayoutVolumeName.isEnabled = false
            } else {
                binding.editVolumeName.isEnabled = true
                binding.inputLayoutVolumeName.isEnabled = true
            }
        }

        val dialog = MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.encrypt_existing_folder_title)
            .setView(binding.root)
            .setPositiveButton(R.string.encrypt_existing_folder_action, null)
            .setNegativeButton(R.string.cancel, null)
            .create()

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val replaceSource = binding.checkboxReplaceSource.isChecked
                val name = binding.editVolumeName.text.toString().trim()
                when {
                    name.isEmpty() -> {
                        binding.inputLayoutVolumeName.error = getString(R.string.empty_volume_name)
                        return@setOnClickListener
                    }
                    name == "." || name == ".." || name.contains('/') || name.contains('\\') -> {
                        binding.inputLayoutVolumeName.error = getString(R.string.invalid_volume_name)
                        return@setOnClickListener
                    }
                    replaceSource && name != srcDir.name -> {
                        binding.inputLayoutVolumeName.error = getString(R.string.invalid_volume_name)
                        return@setOnClickListener
                    }
                }
                val targetDir = if (replaceSource) srcDir else File(parentDir, name)
                if (!replaceSource && targetDir.exists()) {
                    binding.inputLayoutVolumeName.error = getString(R.string.volume_name_conflict)
                    return@setOnClickListener
                }
                binding.inputLayoutVolumeName.error = null
                dialog.dismiss()
                startFolderEncryption(srcDir, parentDir, targetDir, replaceSource)
            }
        }
        dialog.show()
    }

    private fun startFolderEncryption(
        srcDir: File,
        parentDir: File,
        targetDir: File,
        replaceSource: Boolean,
    ) {
        // Estimate the folder size first so the user doesn't end up with
        // a half-encrypted volume after running out of disk space mid-task.
        object : LoadingTask<Pair<Long, Long>>(
            requireActivity() as AppCompatActivity,
            R.string.discovering_files
        ) {
            override suspend fun doTask(): Pair<Long, Long> {
                var srcBytes = 0L
                val visited = HashSet<String>()
                fun walk(dir: File) {
                    val canonical = runCatching { dir.canonicalPath }.getOrDefault(dir.absolutePath)
                    if (!visited.add(canonical)) return
                    dir.listFiles()?.forEach { child ->
                        if (child.isDirectory) {
                            walk(child)
                        } else if (child.isFile) {
                            srcBytes += child.length()
                        }
                    }
                }
                walk(srcDir)
                return Pair(srcBytes, parentDir.usableSpace)
            }
        }.startTask(lifecycleScope) { (srcBytes, usableSpace) ->
            if (!isAdded) return@startTask
            // gocryptfs/CryFS overhead is small but not zero: require a safety margin
            val required = srcBytes + (srcBytes / 20) + (8L * 1024 * 1024)
            if (srcBytes > 0 && required > usableSpace) {
                MaterialAlertDialogBuilder(requireContext())
                    .setTitle(R.string.error)
                    .setMessage(
                        getString(
                            R.string.encrypt_folder_no_space,
                            PathUtils.formatSize(required),
                            PathUtils.formatSize(usableSpace),
                        )
                    )
                    .setPositiveButton(R.string.ok, null)
                    .show()
            } else {
                (activity as? AddVolumeActivity)?.createVolume(
                    targetDir.path,
                    false,
                    sourceFolderToEncrypt = srcDir.path,
                    replaceSourceFolder = replaceSource,
                )
            }
        }
    }
}
