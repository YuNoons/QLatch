package sushi.hardcore.droidfs

import android.annotation.SuppressLint
import android.os.Build
import android.text.InputType
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.Toast
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import androidx.preference.PreferenceManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import sushi.hardcore.droidfs.Constants.DEFAULT_VOLUME_KEY
import sushi.hardcore.droidfs.databinding.DialogOpenVolumeBinding
import sushi.hardcore.droidfs.filesystems.EncryptedVolume
import sushi.hardcore.droidfs.util.ObjRef
import sushi.hardcore.droidfs.util.UIUtils
import java.util.*

class VolumeOpener(
    private val activity: FragmentActivity,
) {
    interface VolumeOpenerCallbacks {
        fun onHashStorageReset() {}
        fun onVolumeOpened(id: Int)
    }

    private val volumeDatabase = VolumeDatabase(activity)
    private var fingerprintProtector: FingerprintProtector? = null
    private val sharedPrefs = PreferenceManager.getDefaultSharedPreferences(activity)
    private val theme = (activity as BaseActivity).theme
    var defaultVolumeName: String? = sharedPrefs.getString(DEFAULT_VOLUME_KEY, null)
    private var dialogBinding: DialogOpenVolumeBinding? = null
    private val volumeManager = (activity.application as VolumeManagerApp).volumeManager

    init {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            fingerprintProtector = FingerprintProtector.new(activity, volumeDatabase)
        }
    }

    private fun getErrorMsg(result: EncryptedVolume.InitResult): String {
        return if (result.errorStringId == 0) {
            activity.getString(R.string.unknown_error_code, result.errorCode)
        } else {
            activity.getString(result.errorStringId)
        }
    }

    @SuppressLint("NewApi") // fingerprintProtector is non-null only when SDK_INT >= 23
    fun openVolume(volume: VolumeData, isVolumeSaved: Boolean, callbacks: VolumeOpenerCallbacks) {
        val volumeId = volumeManager.getVolumeId(volume)
        if (volumeId == null) {
            if (volume.type == EncryptedVolume.GOCRYPTFS_VOLUME_TYPE && BuildConfig.GOCRYPTFS_DISABLED) {
                Toast.makeText(activity, R.string.gocryptfs_disabled, Toast.LENGTH_SHORT).show()
                return
            } else if (volume.type == EncryptedVolume.CRYFS_VOLUME_TYPE && BuildConfig.CRYFS_DISABLED) {
                Toast.makeText(activity, R.string.cryfs_disabled, Toast.LENGTH_SHORT).show()
                return
            }
            var askForPassword = true
            fingerprintProtector?.let { fingerprintProtector ->
                volume.encryptedHash?.let { encryptedHash ->
                    volume.iv?.let { iv ->
                        askForPassword = false
                        fingerprintProtector.listener = object : FingerprintProtector.Listener {
                            override fun onHashStorageReset() {
                                callbacks.onHashStorageReset()
                            }
                            override fun onPasswordHashDecrypted(hash: ByteArray) {
                                object : LoadingTask<EncryptedVolume.InitResult>(activity, R.string.loading_msg_open) {
                                    override suspend fun doTask(): EncryptedVolume.InitResult {
                                        val result = EncryptedVolume.init(volume, activity.filesDir.path, null, hash, null)
                                        Arrays.fill(hash, 0)
                                        return result
                                    }
                                }.startTask(activity.lifecycleScope) { result ->
                                    val encryptedVolume = result.volume
                                    if (encryptedVolume == null) {
                                        MaterialAlertDialogBuilder(activity)
                                            .setTitle(R.string.open_volume_failed)
                                            .setMessage(getErrorMsg(result))
                                            .setPositiveButton(R.string.ok, null)
                                            .show()
                                    } else {
                                        callbacks.onVolumeOpened(volumeManager.insert(encryptedVolume, volume))
                                    }
                                }
                            }
                            override fun onPasswordHashSaved() {}
                            override fun onFailed(pending: Boolean) {
                                if (!pending && sharedPrefs.getBoolean("passwordFallback", true)) {
                                    askForPassword(volume, isVolumeSaved, callbacks)
                                }
                            }
                        }
                        fingerprintProtector.loadPasswordHash(volume.shortName, encryptedHash, iv)
                    }
                }
            }
            if (askForPassword) {
                askForPassword(volume, isVolumeSaved, callbacks)
            }
        } else {
            callbacks.onVolumeOpened(volumeId)
        }
    }

    fun wipeSensitive() {
        dialogBinding?.editPassword?.text?.clear()
    }

    private fun onPasswordSubmitted(volume: VolumeData, isVolumeSaved: Boolean, callbacks: VolumeOpenerCallbacks) {
        val binding = dialogBinding ?: return
        dialogBinding = null
        if (binding.checkboxDefaultOpen.isChecked xor (defaultVolumeName == volume.name)) {
            with (sharedPrefs.edit()) {
                defaultVolumeName = if (binding.checkboxDefaultOpen.isChecked) {
                    putString(DEFAULT_VOLUME_KEY, volume.name)
                    volume.name
                } else {
                    remove(DEFAULT_VOLUME_KEY)
                    null
                }
                apply()
            }
        }
        val password = UIUtils.encodeEditTextContent(binding.editPassword)
        binding.editPassword.text?.clear()
        val savePasswordHash = binding.checkboxSavePassword.isChecked
        // openVolumeWithPassword is responsible for wiping the password
        openVolumeWithPassword(
            volume,
            password,
            isVolumeSaved,
            savePasswordHash,
            callbacks,
        )
    }

    private fun askForPassword(volume: VolumeData, isVolumeSaved: Boolean, callbacks: VolumeOpenerCallbacks, savePasswordHash: Boolean = false) {
        val binding = DialogOpenVolumeBinding.inflate(activity.layoutInflater)
        dialogBinding = binding
        if (isVolumeSaved) {
            if (!sharedPrefs.getBoolean("usf_fingerprint", false) || fingerprintProtector == null || volume.encryptedHash != null) {
                binding.checkboxSavePassword.visibility = View.GONE
            } else {
                binding.checkboxSavePassword.isChecked = savePasswordHash
            }
            binding.checkboxDefaultOpen.isChecked = defaultVolumeName == volume.name
        } else {
            binding.checkboxSavePassword.visibility = View.GONE
            binding.checkboxDefaultOpen.visibility = View.GONE
        }
        val dialog = MaterialAlertDialogBuilder(activity)
            .setTitle(activity.getString(R.string.open_dialog_title, volume.shortName))
            .setView(binding.root)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.open) { _, _ ->
                onPasswordSubmitted(volume, isVolumeSaved, callbacks)
            }
            .create()
        binding.editPassword.apply {
            setOnEditorActionListener { _, actionId, event ->
                val done = actionId == EditorInfo.IME_ACTION_DONE ||
                    actionId == EditorInfo.IME_ACTION_GO ||
                    actionId == EditorInfo.IME_ACTION_SEND ||
                    (event?.action == KeyEvent.ACTION_DOWN &&
                        event.keyCode == KeyEvent.KEYCODE_ENTER)
                if (!done) {
                    return@setOnEditorActionListener false
                }
                onPasswordSubmitted(volume, isVolumeSaved, callbacks)
                dialog.dismiss()
                true
            }
            if (sharedPrefs.getBoolean(Constants.PIN_PASSWORDS_KEY, false)) {
                inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            }
        }
        dialog.setOnDismissListener {
            if (dialogBinding === binding) {
                binding.editPassword.text?.clear()
                dialogBinding = null
            }
        }
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN)
        dialog.show()
    }

    private fun openVolumeWithPassword(volume: VolumeData, password: ByteArray, isVolumeSaved: Boolean, savePasswordHash: Boolean, callbacks: VolumeOpenerCallbacks) {
        val returnedHash: ObjRef<ByteArray?>? = if (savePasswordHash) {
            ObjRef(null)
        } else {
            null
        }
        object : LoadingTask<EncryptedVolume.InitResult>(activity, R.string.loading_msg_open) {
            override suspend fun doTask(): EncryptedVolume.InitResult {
                return try {
                    EncryptedVolume.init(volume, activity.filesDir.path, password, null, returnedHash)
                } finally {
                    Arrays.fill(password, 0)
                }
            }
        }.startTask(activity.lifecycleScope) { result ->
            val encryptedVolume = result.volume
            if (encryptedVolume == null) {
                MaterialAlertDialogBuilder(activity)
                    .setTitle(R.string.open_volume_failed)
                    .setMessage(getErrorMsg(result))
                    .setPositiveButton(R.string.ok) { _, _ ->
                        if (result.worthRetry) {
                            askForPassword(volume, isVolumeSaved, callbacks, savePasswordHash)
                        }
                    }
                    .show()
            } else {
                val hashBytes = returnedHash?.value
                val protector = fingerprintProtector
                @SuppressLint("NewApi") // protector is non-null only when SDK_INT >= 23
                if (savePasswordHash && hashBytes != null && protector != null) {
                    var isVolumeHandedOver = false
                    fun handOverOpenedVolume() {
                        if (isVolumeHandedOver) return
                        isVolumeHandedOver = true
                        Arrays.fill(hashBytes, 0)
                        callbacks.onVolumeOpened(volumeManager.insert(encryptedVolume, volume))
                    }
                    protector.listener = object : FingerprintProtector.Listener {
                        override fun onHashStorageReset() {
                            callbacks.onHashStorageReset()
                            handOverOpenedVolume()
                        }
                        override fun onPasswordHashDecrypted(hash: ByteArray) {}
                        override fun onPasswordHashSaved() {
                            handOverOpenedVolume()
                        }
                        override fun onFailed(pending: Boolean) {
                            // pending=true means a KeyStore dialog is still open.
                            // Never close the already opened volume while waiting.
                            if (!pending) {
                                Toast.makeText(
                                    activity,
                                    R.string.biometric_save_cancelled,
                                    Toast.LENGTH_SHORT
                                ).show()
                                handOverOpenedVolume()
                            }
                        }
                    }
                    protector.savePasswordHash(volume, hashBytes)
                } else {
                    hashBytes?.let { Arrays.fill(it, 0) }
                    callbacks.onVolumeOpened(volumeManager.insert(encryptedVolume, volume))
                }
            }
        }
    }
}