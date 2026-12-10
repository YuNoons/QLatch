package sushi.hardcore.droidfs.add_volume

import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.LayoutInflater
import android.view.View
import android.widget.RadioButton
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import sushi.hardcore.droidfs.LoadingTask
import sushi.hardcore.droidfs.R
import sushi.hardcore.droidfs.Theme
import sushi.hardcore.droidfs.VolumeData
import sushi.hardcore.droidfs.VolumeDatabase
import sushi.hardcore.droidfs.VolumeIntentResolver
import sushi.hardcore.droidfs.filesystems.EncryptedVolume
import sushi.hardcore.droidfs.util.Compat
import sushi.hardcore.droidfs.util.PathUtils
import sushi.hardcore.droidfs.util.ZipUtils
import java.io.File

/**
 * "Select file" action: work with a single file.
 *
 *  - A file belonging to an encrypted volume (config, marker, or any file
 *    inside a volume directory): the volume is added to the main list and opened.
 *  - A received volume ZIP archive (the transfer scenario): it can be
 *    unpacked and opened as a volume, or encrypted again.
 *  - Any regular file: it is encrypted into a NEW volume (password +
 *    fingerprint save), with the option to delete the original and to send
 *    the volume as a ZIP archive to another QLatch user.
 */
class SelectFileFragment : PickTargetFragment() {

    companion object {
        private const val KEY_THEME_VALUE = "theme"

        fun newInstance(theme: Theme): SelectFileFragment {
            return SelectFileFragment().apply {
                arguments = Bundle().apply {
                    putParcelable(KEY_THEME_VALUE, theme)
                }
            }
        }
    }

    private lateinit var theme: Theme
    private lateinit var volumeDatabase: VolumeDatabase
    private lateinit var filesDir: String

    override val titleResId = R.string.action_select_file

    private val pickFile =
        registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) onFilePicked(uri)
        }

    // radio options shown for a regular file / zip file
    private val optionViews = ArrayList<Pair<View, RadioButton>>()

    override fun onUiCreated() {
        arguments?.let { arguments ->
            theme = Compat.getParcelable(arguments, KEY_THEME_VALUE)!!
        }
        volumeDatabase = VolumeDatabase(requireContext())
        filesDir = requireContext().filesDir.path
        setExplanation(R.string.select_file_explanation)
        setPickButton(R.string.pick_file, R.drawable.icon_file_unknown)
    }

    override fun onPickButtonClicked() {
        launchPickerWithPermissions {
            app.markExternalAppLaunched()
            try {
                pickFile.launch(arrayOf("*/*"))
            } catch (_: android.content.ActivityNotFoundException) {
                app.cancelExternalAppLaunch()
                MaterialAlertDialogBuilder(requireContext())
                    .setTitle(R.string.error)
                    .setMessage(R.string.open_tree_failed)
                    .setPositiveButton(R.string.ok, null)
                    .show()
            }
        }
    }

    override fun onPermissionsGranted() {
        onPickButtonClicked()
    }

    private fun queryFileSize(uri: Uri): Long {
        return try {
            requireContext().contentResolver
                .query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getLong(0) else -1L
                } ?: -1L
        } catch (e: Exception) {
            -1L
        }
    }

    private fun onFilePicked(uri: Uri) {
        // 1) Does the file belong to an existing volume?
        val resolved = VolumeIntentResolver.resolve(requireContext(), uri, volumeDatabase)
        if (resolved != null) {
            val engineName = getString(
                if (resolved.volumeData.type == EncryptedVolume.GOCRYPTFS_VOLUME_TYPE) R.string.gocryptfs
                else R.string.cryfs
            )
            val state = if (resolved.isSavedInDb) getString(R.string.volume_state_in_list)
            else getString(R.string.volume_state_not_in_list)
            showSummary(
                resolved.volumeData.shortName,
                resolved.volumeData.name,
                getString(R.string.file_belongs_to_volume, engineName, state),
            )
            showWarning(null)
            clearOptions()
            if (resolved.isSavedInDb) {
                setAction(R.string.open) {
                    with(activity as AddVolumeActivity) {
                        openVolume(resolved.volumeData, true)
                    }
                }
            } else {
                setAction(R.string.add_and_open) {
                    volumeDatabase.saveVolume(resolved.volumeData)
                    with(activity as AddVolumeActivity) {
                        openVolume(resolved.volumeData, true)
                    }
                }
            }
            return
        }

        // 2) Regular file: gather info
        val displayName = PathUtils.getFilenameFromURI(requireContext(), uri)
        if (displayName.isNullOrEmpty()) {
            showWarning(getString(R.string.file_name_unknown))
            hideAction()
            clearOptions()
            return
        }
        val path = VolumeIntentResolver.resolveFilePath(requireContext(), uri)
            ?: PathUtils.getFullPathFromDocumentUri(uri, requireContext())
        val size = queryFileSize(uri)
        val sizeText = if (size >= 0) PathUtils.formatSize(size) else null
        val isZip = displayName.lowercase().endsWith(".zip")

        showSummary(
            displayName,
            path ?: uri.toString(),
            if (sizeText != null) getString(R.string.file_size_info, sizeText) else null,
        )

        if (isZip) {
            // 3) Received volume archive: offer to unpack & open, or to encrypt it
            setupOptions(
                R.string.zip_options_label,
                Pair(R.string.zip_option_unpack, R.string.zip_option_unpack_details),
                Pair(R.string.zip_option_encrypt, R.string.zip_option_encrypt_details),
            )
            if (path == null) {
                showWarning(getString(R.string.zip_path_unknown))
                setOptionEnabled(0, false)
            } else {
                showWarning(null)
            }
            setAction(R.string.action_continue) {
                if (selectedOption == 0) {
                    unpackZipAsVolume(uri, path!!, displayName)
                } else {
                    encryptFile(uri, path, displayName, size)
                }
            }
        } else {
            // 4) Regular file: encrypt into a new volume
            setupOptions(
                R.string.file_destination_label,
                Pair(R.string.destination_hidden_volume, R.string.destination_hidden_volume_details),
                Pair(R.string.destination_next_to_file, R.string.destination_next_to_file_details),
            )
            if (path == null) {
                // Without a real path we can still import the file via SAF
                // into a hidden volume, but not next to the original.
                showWarning(getString(R.string.file_path_unknown))
                setOptionEnabled(1, false)
            } else {
                showWarning(null)
            }
            setAction(R.string.encrypt_file) {
                encryptFile(uri, path, displayName, size)
            }
        }
    }

    // ------------------------------------------------------------------
    // Options (radio rows) helpers
    // ------------------------------------------------------------------

    private fun clearOptions() {
        optionViews.clear()
        binding.containerExtra.removeAllViews()
    }

    private fun setupOptions(labelResId: Int, vararg options: Pair<Int, Int>) {
        clearOptions()
        binding.containerExtra.addView(TextView(requireContext()).apply {
            text = getString(labelResId)
            textSize = 16f
        })
        options.forEachIndexed { index, (titleRes, detailsRes) ->
            val row = LayoutInflater.from(requireContext())
                .inflate(R.layout.view_radio_option, binding.containerExtra, false)
            row.findViewById<TextView>(R.id.title).text = getString(titleRes)
            row.findViewById<TextView>(R.id.details).text = getString(detailsRes)
            val radio = row.findViewById<RadioButton>(R.id.radio)
            radio.isChecked = index == 0
            row.setOnClickListener { selectOption(index) }
            optionViews.add(Pair(row, radio))
            binding.containerExtra.addView(row)
        }
    }

    private fun selectOption(index: Int) {
        optionViews.forEachIndexed { i, (_, radio) -> radio.isChecked = i == index }
    }

    private fun setOptionEnabled(index: Int, enabled: Boolean) {
        optionViews.getOrNull(index)?.let { (row, radio) ->
            row.isEnabled = enabled
            radio.isEnabled = enabled
            if (!enabled && radio.isChecked && optionViews.size > 1) {
                selectOption(if (index == 0) 1 else 0)
            }
        }
    }

    private val selectedOption: Int
        get() {
            optionViews.forEachIndexed { index, (_, radio) ->
                if (radio.isChecked) return index
            }
            return 0
        }

    // ------------------------------------------------------------------
    // ZIP -> volume
    // ------------------------------------------------------------------

    private fun unpackZipAsVolume(uri: Uri, zipPath: String, displayName: String) {
        val zipFile = File(zipPath)
        val parent = zipFile.parentFile
        if (parent == null || !parent.canWrite()) {
            showDirectoryNotWritable(zipPath)
            return
        }
        val baseName = displayName.substringBeforeLast('.')
        var dstDir = File(parent, "${baseName}_unpacked")
        var suffix = 2
        while (dstDir.exists()) {
            dstDir = File(parent, "${baseName}_unpacked_$suffix")
            suffix++
        }
        val dstPath = dstDir.path
        object : LoadingTask<String?>(requireActivity() as AppCompatActivity, R.string.unpacking_zip) {
            override suspend fun doTask(): String? {
                val ok = requireContext().contentResolver.openInputStream(uri)?.use { stream ->
                    ZipUtils.unpackZip(stream, dstDir)
                } ?: false
                if (!ok) return null
                // find the volume directory (root, or the single top-level subdirectory)
                if (EncryptedVolume.getVolumeType(dstPath) >= 0) return dstPath
                val children = dstDir.listFiles()?.filter { it.isDirectory }
                if (children?.size == 1) {
                    val child = children.first()
                    if (EncryptedVolume.getVolumeType(child.path) >= 0) return child.path
                }
                return null
            }
        }.startTask(lifecycleScope) { volumePath ->
            if (!isAdded) return@startTask
            if (volumePath == null) {
                MaterialAlertDialogBuilder(requireContext())
                    .setTitle(R.string.error)
                    .setMessage(getString(R.string.zip_not_a_volume, dstPath))
                    .setPositiveButton(R.string.ok, null)
                    .show()
            } else {
                val volumeType = EncryptedVolume.getVolumeType(volumePath)
                val volumeData = VolumeData(VolumeData.newUuid(), volumePath, false, volumeType)
                // If the volume is already in the list under another path spelling,
                // open that entry instead of silently doing nothing.
                val toOpen = if (volumeDatabase.saveVolume(volumeData)) {
                    volumeData
                } else {
                    volumeDatabase.getVolumes().firstOrNull { savedVolume ->
                        !savedVolume.isHidden && PathUtils.isSamePath(savedVolume.name, volumePath)
                    }
                }
                if (toOpen != null) {
                    with(activity as AddVolumeActivity) {
                        openVolume(toOpen, true)
                    }
                } else {
                    Toast.makeText(requireContext(), R.string.volume_save_error, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // Regular file -> new volume
    // ------------------------------------------------------------------

    private fun encryptFile(uri: Uri, path: String?, displayName: String, size: Long) {
        val addActivity = activity as? AddVolumeActivity ?: return
        val useHidden = selectedOption == 0
        // Build a free, understandable volume path for the new volume
        val volumePath: String
        val destinationDir: File
        if (useHidden) {
            val volumesDir = File(PathUtils.pathJoin(filesDir, VolumeData.VOLUMES_DIRECTORY))
            volumesDir.mkdirs()
            destinationDir = volumesDir
            var candidate = File(volumesDir, displayName)
            var suffix = 2
            while (candidate.exists()) {
                candidate = File(volumesDir, "$displayName ($suffix)")
                suffix++
            }
            volumePath = candidate.path
        } else {
            if (path == null) {
                showWarning(getString(R.string.file_path_unknown))
                return
            }
            val srcFile = File(path)
            val parent = srcFile.parentFile
            if (parent == null || !parent.canWrite()) {
                showDirectoryNotWritable(path)
                return
            }
            destinationDir = parent
            var candidate = File(parent, "${srcFile.name}_encrypted")
            var suffix = 2
            while (candidate.exists()) {
                candidate = File(parent, "${srcFile.name}_encrypted_$suffix")
                suffix++
            }
            volumePath = candidate.path
        }
        // Safety margin check before starting a long encryption task
        if (size > 0) {
            val usableSpace = destinationDir.usableSpace
            val required = size + (size / 20) + (8L * 1024 * 1024)
            if (required > usableSpace) {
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
                return
            }
        }
        addActivity.createVolume(
            volumePath,
            useHidden,
            sourceFileUri = uri.toString(),
            sourceFilePath = path,
            sourceFileName = displayName,
        )
    }
}
