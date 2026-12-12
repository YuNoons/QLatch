package sushi.hardcore.droidfs

import android.widget.Toast
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import androidx.preference.PreferenceManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import sushi.hardcore.droidfs.databinding.DialogOpenVolumeBinding
import sushi.hardcore.droidfs.filesystems.EncryptedVolume
import sushi.hardcore.droidfs.util.UIUtils
import java.util.Arrays

/** Asks for device authentication before deleting closed volumes from disk. */
object DeleteAuthGate {

    fun authorize(
        activity: FragmentActivity,
        volumes: List<VolumeData>,
        volumeManager: VolumeManager,
        filesDir: String,
        onAuthorized: () -> Unit,
        onDenied: () -> Unit = {},
    ) {
        if (volumes.isEmpty()) {
            onAuthorized()
            return
        }
        val prefs = PreferenceManager.getDefaultSharedPreferences(activity)
        if (!prefs.getBoolean("protect_volume_delete", true)) {
            onAuthorized()
            return
        }
        if (volumes.all { volumeManager.isOpen(it) }) {
            onAuthorized()
            return
        }

        val authenticators = BiometricManager.Authenticators.BIOMETRIC_STRONG or
            BiometricManager.Authenticators.BIOMETRIC_WEAK or
            BiometricManager.Authenticators.DEVICE_CREDENTIAL
        if (BiometricManager.from(activity).canAuthenticate(authenticators) ==
            BiometricManager.BIOMETRIC_SUCCESS
        ) {
            val prompt = BiometricPrompt(
                activity,
                ContextCompat.getMainExecutor(activity),
                object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                        onAuthorized()
                    }

                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                        Toast.makeText(activity, R.string.delete_auth_cancelled, Toast.LENGTH_SHORT).show()
                        onDenied()
                    }
                }
            )
            val info = BiometricPrompt.PromptInfo.Builder()
                .setTitle(activity.getString(R.string.delete_auth_title))
                .setSubtitle(activity.getString(R.string.delete_auth_subtitle))
                .setAllowedAuthenticators(authenticators)
                .build()
            prompt.authenticate(info)
            return
        }

        val closed = volumes.filterNot { volumeManager.isOpen(it) }
        if (closed.size == 1) {
            requestVolumePassword(activity, closed.first(), volumeManager, filesDir, onAuthorized, onDenied)
        } else {
            MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.delete_auth_title)
                .setMessage(R.string.delete_auth_no_lock_multiple)
                .setPositiveButton(R.string.ok, null)
                .setOnDismissListener { onDenied() }
                .show()
        }
    }

    private fun requestVolumePassword(
        activity: FragmentActivity,
        volume: VolumeData,
        volumeManager: VolumeManager,
        filesDir: String,
        onAuthorized: () -> Unit,
        onDenied: () -> Unit,
    ) {
        val binding = DialogOpenVolumeBinding.inflate(activity.layoutInflater)
        binding.checkboxDefaultOpen.visibility = android.view.View.GONE
        binding.checkboxSavePassword.visibility = android.view.View.GONE
        val dialog = MaterialAlertDialogBuilder(activity)
            .setTitle(activity.getString(R.string.open_dialog_title, volume.shortName))
            .setMessage(R.string.delete_auth_password_message)
            .setView(binding.root)
            .setNegativeButton(R.string.cancel) { _, _ -> onDenied() }
            .setPositiveButton(R.string.open, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val password = UIUtils.encodeEditTextContent(binding.editPassword)
                binding.editPassword.text?.clear()
                object : LoadingTask<Boolean>(activity, R.string.loading_msg_open) {
                    override suspend fun doTask(): Boolean {
                        return try {
                            val result = EncryptedVolume.init(volume, filesDir, password, null, null)
                            val opened = result.volume
                            opened?.closeVolume()
                            opened != null
                        } finally {
                            Arrays.fill(password, 0)
                        }
                    }
                }.startTask(activity.lifecycleScope) { success ->
                    if (success) {
                        dialog.dismiss()
                        onAuthorized()
                    } else {
                        Toast.makeText(activity, R.string.wrong_password, Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
        dialog.setOnDismissListener { binding.editPassword.text?.clear() }
        dialog.show()
    }
}
