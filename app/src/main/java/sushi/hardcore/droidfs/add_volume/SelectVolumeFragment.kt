package sushi.hardcore.droidfs.add_volume

import android.net.Uri
import android.os.Bundle
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.isVisible
import com.google.android.material.card.MaterialCardView
import sushi.hardcore.droidfs.R
import sushi.hardcore.droidfs.Theme
import sushi.hardcore.droidfs.VolumeData
import sushi.hardcore.droidfs.VolumeDatabase
import sushi.hardcore.droidfs.filesystems.EncryptedVolume
import sushi.hardcore.droidfs.util.Compat
import sushi.hardcore.droidfs.util.PathUtils
import java.io.File

/**
 * "Select volume" action: pick an EXISTING encrypted volume (gocryptfs/CryFS)
 * from storage. The volume is ALWAYS saved to the main volume list, so it is
 * still there after an app restart and can be removed from the list by the
 * user at any time.
 */
class SelectVolumeFragment : PickTargetFragment() {

    companion object {
        private const val KEY_THEME_VALUE = "theme"
        private const val KEY_PICK_MODE = "pick"

        fun newInstance(theme: Theme, pickMode: Boolean): SelectVolumeFragment {
            return SelectVolumeFragment().apply {
                arguments = Bundle().apply {
                    putParcelable(KEY_THEME_VALUE, theme)
                    putBoolean(KEY_PICK_MODE, pickMode)
                }
            }
        }
    }

    private lateinit var theme: Theme
    private var pickMode = false
    private lateinit var volumeDatabase: VolumeDatabase
    private lateinit var filesDir: String

    override val titleResId = R.string.action_select_volume

    private val pickDirectory =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            if (uri != null) onDirectoryPicked(uri)
        }

    override fun onUiCreated() {
        arguments?.let { arguments ->
            theme = Compat.getParcelable(arguments, KEY_THEME_VALUE)!!
            pickMode = arguments.getBoolean(KEY_PICK_MODE)
        }
        volumeDatabase = VolumeDatabase(requireContext())
        filesDir = requireContext().filesDir.path
        setExplanation(if (pickMode) R.string.select_volume_explanation_pick else R.string.select_volume_explanation)
        setPickButton(R.string.pick_volume_folder, R.drawable.icon_folder_search)
        refreshDiscoveredHiddenVolumes()
    }

    override fun onPickButtonClicked() {
        launchPickerWithPermissions {
            app.markExternalAppLaunched()
            PathUtils.safePickDirectory(pickDirectory, requireContext())
        }
    }

    override fun onPermissionsGranted() {
        onPickButtonClicked()
    }

    private fun onDirectoryPicked(uri: Uri) {
        val path = PathUtils.getFullPathFromTreeUri(uri, requireContext())
        if (path == null) {
            // Never leave the user with an empty screen: explain what happened
            showPathResolveError()
            return
        }
        val dir = File(path)
        if (!dir.canRead()) {
            showWarning(getString(R.string.volume_not_accessible))
            showSummary(dir.name ?: path, path, null)
            hideAction()
            return
        }
        val volumeType = EncryptedVolume.getVolumeType(path)
        if (volumeType < 0) {
            // Clear error instead of the old silent "create" behaviour
            showSummary(dir.name ?: path, path, null)
            showWarning(getString(R.string.not_a_volume_error))
            hideAction()
            return
        }
        val engineName = getString(
            if (volumeType == EncryptedVolume.GOCRYPTFS_VOLUME_TYPE) R.string.gocryptfs
            else R.string.cryfs
        )
        // try to find the volume in the saved list (compare paths, resolving
        // symlinks: /sdcard/X and /storage/emulated/0/X are the same volume)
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
        } else {
            if (!dir.canWrite()) {
                // Read-only location (e.g. secondary SD card): warn but allow to open
                showWarning(getString(R.string.add_cant_write_warning))
            } else {
                showWarning(null)
            }
            val volumeData = VolumeData(VolumeData.newUuid(), path, false, volumeType)
            showSummary(
                volumeData.shortName,
                path,
                getString(R.string.volume_type_and_state, engineName, getString(R.string.volume_state_not_in_list)),
            )
            // Mandatory save to the main list, then open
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
    }

    /**
     * Engineering improvement: hidden volumes that exist on disk but are no
     * longer in the volume list (e.g. created with "remember" disabled in an
     * old version, or after a database issue) used to require manual path
     * typing. Now they are simply listed and can be re-added with one tap.
     */
    private fun refreshDiscoveredHiddenVolumes() {
        if (pickMode) return
        val container = binding.containerExtra
        container.removeAllViews()
        val volumesDir = File(PathUtils.pathJoin(filesDir, VolumeData.VOLUMES_DIRECTORY))
        val savedHiddenNames = volumeDatabase.getVolumes()
            .filter { it.isHidden }
            .map { it.name }
            .toHashSet()
        val found = volumesDir.listFiles()
            ?.filter { dir ->
                dir.isDirectory && !savedHiddenNames.contains(dir.name) &&
                    EncryptedVolume.getVolumeType(dir.path) >= 0
            }
            ?.sortedBy { it.name.lowercase() }
            ?: return
        if (found.isEmpty()) return

        val label = TextView(requireContext()).apply {
            text = getString(R.string.hidden_volumes_found)
            textSize = 16f
        }
        container.addView(label)
        val density = resources.displayMetrics.density
        found.forEach { dir ->
            val volumeType = EncryptedVolume.getVolumeType(dir.path)
            val engineName = getString(
                if (volumeType == EncryptedVolume.GOCRYPTFS_VOLUME_TYPE) R.string.gocryptfs
                else R.string.cryfs
            )
            val texts = LinearLayout(requireContext()).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(
                    (16 * density).toInt(), (12 * density).toInt(),
                    (16 * density).toInt(), (12 * density).toInt()
                )
            }
            texts.addView(TextView(requireContext()).apply {
                text = dir.name
                textSize = 16f
            })
            texts.addView(TextView(requireContext()).apply {
                text = getString(R.string.hidden_volume_type, engineName)
                textSize = 13f
                setTextColor(
                    androidx.core.content.ContextCompat.getColor(
                        requireContext(), android.R.color.darker_gray
                    )
                )
            })
            val card = MaterialCardView(requireContext()).apply {
                radius = 12 * density
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    val volumeData = VolumeData(
                        VolumeData.newUuid(), dir.name, true,
                        EncryptedVolume.getVolumeType(dir.path)
                    )
                    if (volumeDatabase.saveVolume(volumeData)) {
                        with(activity as AddVolumeActivity) {
                            openVolume(volumeData, true)
                        }
                    } else {
                        val existing = volumeDatabase.getVolumes().firstOrNull { savedVolume ->
                            savedVolume.isHidden && savedVolume.name == dir.name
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
            card.addView(texts)
            container.addView(card)
        }
        container.isVisible = true
    }
}
