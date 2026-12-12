package sushi.hardcore.droidfs.add_volume

import android.net.Uri
import android.view.LayoutInflater
import android.widget.RadioButton
import android.widget.Toast
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import sushi.hardcore.droidfs.R
import sushi.hardcore.droidfs.Theme
import sushi.hardcore.droidfs.VolumeData
import sushi.hardcore.droidfs.VolumeDatabase
import sushi.hardcore.droidfs.VolumeZipImporter
import sushi.hardcore.droidfs.util.Compat
import sushi.hardcore.droidfs.util.PathUtils
import sushi.hardcore.droidfs.widgets.EditTextDialog
import java.io.File

class ImportZipFragment : PickTargetFragment() {

    companion object {
        private const val KEY_THEME_VALUE = "theme"

        fun newInstance(theme: Theme): ImportZipFragment {
            return ImportZipFragment().apply {
                arguments = android.os.Bundle().apply {
                    putParcelable(KEY_THEME_VALUE, theme)
                }
            }
        }
    }

    private lateinit var volumeDatabase: VolumeDatabase
    private lateinit var filesDir: String
    private var zipUri: Uri? = null
    private var zipName: String = ""
    private var useHidden = true
    private var externalParent: File? = null

    private val pickZip = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            zipUri = uri
            zipName = PathUtils.getFilenameFromURI(requireContext(), uri) ?: "volume.zip"
            showSummary(
                zipName,
                uri.toString(),
                getString(R.string.zip_import_selected),
            )
            showWarning(null)
            setAction(R.string.zip_import_start) { startImport() }
        }
    }

    private val pickDestination = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            val path = PathUtils.getFullPathFromTreeUri(uri, requireContext())
            if (path == null) {
                showPathResolveError()
                useHidden = true
                selectDestination(0)
            } else {
                externalParent = File(path)
                useHidden = false
                selectDestination(1)
            }
        }
    }

    override val titleResId = R.string.action_import_zip

    override fun onUiCreated() {
        volumeDatabase = VolumeDatabase(requireContext())
        filesDir = requireContext().filesDir.path
        setExplanation(R.string.zip_import_explanation)
        setPickButton(R.string.zip_import_pick, R.drawable.icon_file_unknown)
        addDestinationOptions()
        setAction(R.string.zip_import_start) { startImport() }
        hideAction()
        activity?.intent?.getStringExtra(AddVolumeActivity.EXTRA_ZIP_URI)?.let { uriString ->
            runCatching { Uri.parse(uriString) }.getOrNull()?.let { uri ->
                zipUri = uri
                zipName = PathUtils.getFilenameFromURI(requireContext(), uri) ?: "volume.zip"
                showSummary(zipName, uri.toString(), getString(R.string.zip_import_selected))
                setAction(R.string.zip_import_start) { startImport() }
            }
        }
    }

    override fun onPickButtonClicked() {
        pickZip.launch(arrayOf("application/zip", "application/octet-stream", "*/*"))
    }

    override fun onPermissionsGranted() {
        onPickButtonClicked()
    }

    private fun addDestinationOptions() {
        val container = binding.containerExtra
        container.removeAllViews()
        container.addView(TextView(requireContext()).apply {
            text = getString(R.string.zip_import_destination)
            textSize = 16f
        })
        val rows = listOf(
            R.string.destination_hidden_volume,
            R.string.destination_external_folder,
        )
        rows.forEachIndexed { index, label ->
            val row = LayoutInflater.from(requireContext())
                .inflate(R.layout.view_radio_option, container, false)
            row.findViewById<TextView>(R.id.title).text = getString(label)
            row.findViewById<TextView>(R.id.details).text = getString(
                if (index == 0) R.string.destination_hidden_volume_details
                else R.string.zip_import_external_details
            )
            val radio = row.findViewById<RadioButton>(R.id.radio)
            row.setOnClickListener {
                if (index == 0) {
                    useHidden = true
                    selectDestination(0)
                } else {
                    pickDestination.launch(null)
                }
            }
            container.addView(row)
            if (index == 0) radio.isChecked = true
        }
    }

    private fun selectDestination(index: Int) {
        val container = binding.containerExtra
        for (i in 0 until container.childCount) {
            val child = container.getChildAt(i)
            val radio = child.findViewById<RadioButton>(R.id.radio) ?: continue
            radio.isChecked = (i == index + 1)
        }
    }

    private fun startImport() {
        if (zipUri == null) {
            showWarning(getString(R.string.zip_import_pick_first))
            return
        }
        val suggested = sanitizeVolumeName(zipName.substringBeforeLast('.'))
        EditTextDialog(requireActivity(), R.string.zip_import_name_title)
            .setSelectedText(suggested)
            .onSubmit { entered ->
                startImportWithName(entered.trim())
            }
            .show()
    }

    private fun startImportWithName(baseNameInput: String) {
        val uri = zipUri ?: run {
            showWarning(getString(R.string.zip_import_pick_first))
            return
        }
        if (baseNameInput.isEmpty() ||
            baseNameInput == "." ||
            baseNameInput == ".." ||
            baseNameInput.contains('/') ||
            baseNameInput.contains('\\')
        ) {
            Toast.makeText(requireContext(), R.string.invalid_volume_name, Toast.LENGTH_SHORT).show()
            return
        }
        val baseName = sanitizeVolumeName(baseNameInput)
        val target = if (useHidden) {
            var candidate = File(VolumeData.getHiddenVolumeFullPath(filesDir, baseName))
            var suffix = 2
            while (candidate.exists()) {
                candidate = File(VolumeData.getHiddenVolumeFullPath(filesDir, "${baseName}_$suffix"))
                suffix++
            }
            candidate
        } else {
            val parent = externalParent ?: run {
                showWarning(getString(R.string.zip_import_folder_first))
                return
            }
            var candidate = File(parent, baseName)
            var suffix = 2
            while (candidate.exists()) {
                candidate = File(parent, "${baseName}_$suffix")
                suffix++
            }
            candidate
        }

        hideAction()
        object : sushi.hardcore.droidfs.LoadingTask<VolumeZipImporter.Result>(
            requireActivity() as AppCompatActivity,
            R.string.unpacking_zip,
        ) {
            override suspend fun doTask(): VolumeZipImporter.Result {
                val input = requireContext().contentResolver.openInputStream(uri)
                    ?: return VolumeZipImporter.Result(error = VolumeZipImporter.Error.OPEN_FAILED)
                return input.use {
                    VolumeZipImporter.importZip(requireContext(), it, target, zipName)
                }
            }
        }.startTask(lifecycleScope) { result ->
            if (!isAdded) return@startTask
            if (result.error != null || result.path == null) {
                showImportError(result.error)
                setAction(R.string.zip_import_start) { startImport() }
                return@startTask
            }
            val path = result.path
            val volume = VolumeData(
                VolumeData.newUuid(),
                if (useHidden) target.name else path,
                useHidden,
                result.volumeType,
            )
            val saved = volumeDatabase.saveVolume(volume)
            if (!saved) {
                val existing = volumeDatabase.getVolumes().firstOrNull { savedVolume ->
                    !savedVolume.isHidden && PathUtils.isSamePath(savedVolume.name, path)
                }
                if (existing == null) {
                    showWarning(getString(R.string.volume_save_error))
                    return@startTask
                }
                (activity as? AddVolumeActivity)?.openVolume(existing, true)
            } else {
                (activity as? AddVolumeActivity)?.openVolume(volume, true)
            }
        }
    }

    private fun sanitizeVolumeName(name: String): String {
        return name.replace(Regex("[\\\\/:*?\"<>|]"), "_")
            .trim()
            .ifBlank { "volume" }
    }

    private fun showImportError(error: VolumeZipImporter.Error?) {
        val message = when (error) {
            VolumeZipImporter.Error.NOT_A_VOLUME -> R.string.zip_import_not_volume
            VolumeZipImporter.Error.ZIP_SLIP -> R.string.zip_import_unsafe
            VolumeZipImporter.Error.NO_SPACE -> R.string.zip_import_no_space
            VolumeZipImporter.Error.TARGET_EXISTS -> R.string.zip_import_target_exists
            VolumeZipImporter.Error.INVALID_ZIP -> R.string.zip_import_invalid
            else -> R.string.zip_import_failed
        }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.error)
            .setMessage(message)
            .setPositiveButton(R.string.ok, null)
            .show()
    }
}
