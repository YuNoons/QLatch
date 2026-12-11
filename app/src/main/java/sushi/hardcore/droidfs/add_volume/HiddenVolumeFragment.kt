package sushi.hardcore.droidfs.add_volume

import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import sushi.hardcore.droidfs.R
import sushi.hardcore.droidfs.Theme
import sushi.hardcore.droidfs.VolumeData
import sushi.hardcore.droidfs.VolumeDatabase
import sushi.hardcore.droidfs.databinding.FragmentHiddenVolumeBinding
import sushi.hardcore.droidfs.util.Compat
import java.io.File

/**
 * "Hidden volume" action: create a new volume inside the app's private
 * storage, invisible to other apps. The volume is always saved to the main
 * volume list (and can be removed from there by the user later).
 */
class HiddenVolumeFragment : Fragment() {

    companion object {
        private const val KEY_THEME_VALUE = "theme"

        fun newInstance(theme: Theme): HiddenVolumeFragment {
            return HiddenVolumeFragment().apply {
                arguments = Bundle().apply {
                    putParcelable(KEY_THEME_VALUE, theme)
                }
            }
        }
    }

    private lateinit var binding: FragmentHiddenVolumeBinding
    private lateinit var volumeDatabase: VolumeDatabase
    private lateinit var filesDir: String
    private var theme: Theme? = null

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        binding = FragmentHiddenVolumeBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        arguments?.let { theme = Compat.getParcelable(it, KEY_THEME_VALUE)!! }
        volumeDatabase = VolumeDatabase(requireContext())
        filesDir = requireContext().filesDir.path
        (activity as? AddVolumeActivity)?.onActionChanged(R.string.action_hidden_volume)
        binding.editVolumeName.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) {}
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                updateUi()
            }
        })
        binding.buttonCreate.setOnClickListener {
            onCreateClicked()
        }
        updateUi()
    }

    private fun currentName(): String = binding.editVolumeName.text.toString().trim()

    private fun isInvalidName(name: String): Boolean {
        return name.isEmpty() ||
            name == "." ||
            name == ".." ||
            name.contains('/') ||
            name.contains('\\')
    }

    private fun updateUi() {
        val name = currentName()
        var warning: String? = null
        if (name.isNotEmpty() && isInvalidName(name)) {
            warning = getString(R.string.invalid_volume_name)
        } else if (name.isNotEmpty()) {
            val volumePath = VolumeData.getHiddenVolumeFullPath(filesDir, name)
            if (volumeDatabase.isVolumeSaved(name, true)) {
                warning = getString(R.string.volume_already_saved)
            } else if (File(volumePath).exists()) {
                warning = getString(R.string.hidden_volume_directory_exists)
            }
        }
        binding.textWarning.apply {
            isVisible = warning != null
            text = warning ?: ""
        }
        binding.buttonCreate.isEnabled = name.isNotEmpty() && warning == null
    }

    private fun onCreateClicked() {
        val name = currentName()
        if (isInvalidName(name)) {
            Toast.makeText(requireContext(), R.string.invalid_volume_name, Toast.LENGTH_SHORT).show()
            return
        }
        val volumePath = VolumeData.getHiddenVolumeFullPath(filesDir, name)
        val existing = File(volumePath)
        if (existing.isDirectory && existing.list()?.isNotEmpty() == true) {
            Toast.makeText(requireContext(), R.string.dir_not_empty, Toast.LENGTH_SHORT).show()
            return
        }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.warning)
            .setMessage(R.string.hidden_volume_warning)
            .setPositiveButton(R.string.ok) { _, _ ->
                (activity as AddVolumeActivity).createVolume(volumePath, true)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }
}
