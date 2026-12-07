package sushi.hardcore.droidfs.add_volume

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import sushi.hardcore.droidfs.R
import sushi.hardcore.droidfs.VolumeManagerApp
import sushi.hardcore.droidfs.databinding.FragmentPickTargetBinding
import sushi.hardcore.droidfs.util.PathUtils

/**
 * Shared base for the "pick something from storage" fragments of the "+" menu.
 * Provides a single, predictable layout: an explanation, a pick button, a
 * clear summary card of what was selected (instead of a raw path in an
 * edit text), an optional warning and the main action button.
 */
abstract class PickTargetFragment : Fragment() {

    protected lateinit var binding: FragmentPickTargetBinding
        private set
    protected lateinit var app: VolumeManagerApp
        private set
    private var actionClickListener: (() -> Unit)? = null

    private val askStoragePermissions = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        if (result[Manifest.permission.READ_EXTERNAL_STORAGE] == true &&
            result[Manifest.permission.WRITE_EXTERNAL_STORAGE] == true
        ) {
            onPermissionsGranted()
        } else {
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.storage_perm_denied)
                .setMessage(R.string.storage_perm_denied_msg)
                .setCancelable(false)
                .setPositiveButton(R.string.ok, null)
                .show()
        }
    }

    /** Title of the current action, shown by the activity. */
    protected abstract val titleResId: Int

    /** Called when the user taps the main pick button. */
    protected abstract fun onPickButtonClicked()

    /** Called when storage permissions are granted and the picker can be launched. */
    protected abstract fun onPermissionsGranted()

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        binding = FragmentPickTargetBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        app = requireActivity().application as VolumeManagerApp
        binding.buttonPick.setOnClickListener { onPickButtonClicked() }
        binding.buttonAction.setOnClickListener { actionClickListener?.invoke() }
        onUiCreated()
        (activity as? AddVolumeActivity)?.onActionChanged(titleResId)
    }

    /** Subclasses set up their static UI here. */
    protected open fun onUiCreated() {}

    /**
     * QLatch needs direct file system access to the picked path (gocryptfs/CryFS
     * operate on real paths, not SAF streams), so storage permissions are verified
     * before opening the system picker.
     */
    protected fun launchPickerWithPermissions(launch: () -> Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            if (android.os.Environment.isExternalStorageManager()) {
                launch()
            } else {
                app.isStartingExternalApp = true
                startActivity(
                    Intent(
                        android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        Uri.parse("package:" + requireContext().packageName)
                    )
                )
            }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            if (
                ContextCompat.checkSelfPermission(
                    requireContext(),
                    Manifest.permission.READ_EXTERNAL_STORAGE
                ) + ContextCompat.checkSelfPermission(
                    requireContext(),
                    Manifest.permission.WRITE_EXTERNAL_STORAGE
                ) == PackageManager.PERMISSION_GRANTED
            ) {
                launch()
            } else {
                app.isStartingExternalApp = true
                askStoragePermissions.launch(
                    arrayOf(
                        Manifest.permission.READ_EXTERNAL_STORAGE,
                        Manifest.permission.WRITE_EXTERNAL_STORAGE
                    )
                )
            }
        } else {
            launch()
        }
    }

    protected fun setExplanation(resId: Int, vararg formatArgs: Any) {
        binding.textExplanation.text = getString(resId, *formatArgs)
    }

    protected fun setPickButton(labelResId: Int, iconResId: Int) {
        binding.buttonPick.text = getString(labelResId)
        binding.buttonPick.icon = ContextCompat.getDrawable(requireContext(), iconResId)
    }

    /**
     * Shows a clear, human readable summary of the selected item: a bold
     * display name, its full path and a status line describing what was
     * recognized. This replaces the old behaviour where the user was shown
     * either nothing or a raw absolute path.
     */
    protected fun showSummary(title: String, path: String, info: String?) {
        binding.cardSummary.isVisible = true
        binding.textSummaryTitle.text = title
        binding.textSummaryPath.text = path
        binding.textSummaryInfo.apply {
            isVisible = !info.isNullOrEmpty()
            text = info ?: ""
        }
    }

    protected fun showWarning(text: String?) {
        binding.textWarning.apply {
            isVisible = !text.isNullOrEmpty()
            this.text = text ?: ""
        }
    }

    protected fun setAction(labelResId: Int, listener: () -> Unit) {
        binding.buttonAction.isVisible = true
        binding.buttonAction.text = getString(labelResId)
        actionClickListener = listener
    }

    protected fun hideAction() {
        binding.buttonAction.isVisible = false
        actionClickListener = null
    }

    /**
     * Called when the SAF picker returned nothing usable. Gives the user an
     * actionable explanation instead of an empty screen.
     */
    protected fun showPathResolveError() {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.error)
            .setMessage(R.string.path_resolve_failed)
            .setPositiveButton(R.string.ok, null)
            .show()
    }

    /** Shows the dedicated dialog explaining that the SD card is not writable. */
    protected fun showDirectoryNotWritable(volumePath: String) {
        val dialog = MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.error)
            .setPositiveButton(R.string.ok, null)
        if (PathUtils.isPathOnExternalStorage(volumePath, requireContext())) {
            dialog.setView(
                sushi.hardcore.droidfs.databinding.DialogSdcardErrorBinding
                    .inflate(layoutInflater).apply {
                        path.text = PathUtils.getPackageDataFolder(requireContext())
                    }.root
            )
        } else {
            dialog.setMessage(R.string.create_cant_write_error_msg)
        }
        dialog.show()
    }
}
