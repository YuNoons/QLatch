package sushi.hardcore.droidfs.add_volume

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import sushi.hardcore.droidfs.file_operations.TaskResult
import sushi.hardcore.droidfs.util.PathUtils
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import sushi.hardcore.droidfs.BuildConfig
import sushi.hardcore.droidfs.Constants
import sushi.hardcore.droidfs.FingerprintProtector
import sushi.hardcore.droidfs.LoadingTask
import sushi.hardcore.droidfs.R
import sushi.hardcore.droidfs.Theme
import sushi.hardcore.droidfs.VolumeData
import sushi.hardcore.droidfs.VolumeDatabase
import sushi.hardcore.droidfs.VolumeManagerApp
import sushi.hardcore.droidfs.databinding.FileSystemRadioBinding
import sushi.hardcore.droidfs.databinding.FragmentCreateVolumeBinding
import sushi.hardcore.droidfs.filesystems.CryfsVolume
import sushi.hardcore.droidfs.filesystems.EncryptedVolume
import sushi.hardcore.droidfs.filesystems.GocryptfsVolume
import sushi.hardcore.droidfs.util.Compat
import sushi.hardcore.droidfs.util.ObjRef
import sushi.hardcore.droidfs.util.UIUtils
import sushi.hardcore.droidfs.util.ZipUtils
import java.io.File
import java.util.Arrays

class CreateVolumeFragment: Fragment() {
    internal data class FileSystemInfo(val nameResource: Int, val detailsResource: Int, val ciphersResource: Int)

    companion object {
        private const val KEY_THEME_VALUE = "theme"
        private const val KEY_VOLUME_PATH = "path"
        private const val KEY_IS_HIDDEN = "hidden"
        private const val KEY_PIN_PASSWORDS = Constants.PIN_PASSWORDS_KEY
        private const val KEY_USF_FINGERPRINT = "fingerprint"
        private const val KEY_SOURCE_FOLDER = "source_folder"
        private const val KEY_SOURCE_FILE_URI = "source_file_uri"
        private const val KEY_SOURCE_FILE_PATH = "source_file_path"
        private const val KEY_SOURCE_FILE_NAME = "source_file_name"

        private val GOCRYPTFS_INFO = FileSystemInfo(
            R.string.gocryptfs,
            R.string.gocryptfs_details,
            R.array.gocryptfs_encryption_ciphers,
        )
        private val CRYFS_INFO = FileSystemInfo(
            R.string.cryfs,
            R.string.cryfs_details,
            R.array.cryfs_encryption_ciphers,
        )

        fun newInstance(
            theme: Theme,
            volumePath: String,
            isHidden: Boolean,
            pinPasswords: Boolean,
            usfFingerprint: Boolean,
            sourceFolderToEncrypt: String? = null,
            sourceFileUri: String? = null,
            sourceFilePath: String? = null,
            sourceFileName: String? = null,
        ): CreateVolumeFragment {
            return CreateVolumeFragment().apply {
                arguments = Bundle().apply {
                    putParcelable(KEY_THEME_VALUE, theme)
                    putString(KEY_VOLUME_PATH, volumePath)
                    putBoolean(KEY_IS_HIDDEN, isHidden)
                    putBoolean(KEY_PIN_PASSWORDS, pinPasswords)
                    putBoolean(KEY_USF_FINGERPRINT, usfFingerprint)
                    if (sourceFolderToEncrypt != null) {
                        putString(KEY_SOURCE_FOLDER, sourceFolderToEncrypt)
                    }
                    if (sourceFileUri != null) {
                        putString(KEY_SOURCE_FILE_URI, sourceFileUri)
                    }
                    if (sourceFilePath != null) {
                        putString(KEY_SOURCE_FILE_PATH, sourceFilePath)
                    }
                    if (sourceFileName != null) {
                        putString(KEY_SOURCE_FILE_NAME, sourceFileName)
                    }
                }
            }
        }
    }

    private lateinit var binding: FragmentCreateVolumeBinding
    private lateinit var theme: Theme
    private val fileSystemInfos = ArrayList<FileSystemInfo>(2)
    private lateinit var volumePath: String
    private var isHiddenVolume: Boolean = false
    private var usfFingerprint: Boolean = false
    private var sourceFolderToEncrypt: String? = null
    private var sourceFileUri: String? = null
    private var sourceFilePath: String? = null
    private var sourceFileName: String? = null
    private lateinit var volumeDatabase: VolumeDatabase
    private var fingerprintProtector: FingerprintProtector? = null
    private var hashStorageReset = false

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        binding = FragmentCreateVolumeBinding.inflate(layoutInflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val pinPasswords = requireArguments().let { arguments ->
            theme = Compat.getParcelable(arguments, KEY_THEME_VALUE)!!
            volumePath = arguments.getString(KEY_VOLUME_PATH)!!
            isHiddenVolume = arguments.getBoolean(KEY_IS_HIDDEN)
            usfFingerprint = arguments.getBoolean(KEY_USF_FINGERPRINT)
            sourceFolderToEncrypt = arguments.getString(KEY_SOURCE_FOLDER)
            sourceFileUri = arguments.getString(KEY_SOURCE_FILE_URI)
            sourceFilePath = arguments.getString(KEY_SOURCE_FILE_PATH)
            sourceFileName = arguments.getString(KEY_SOURCE_FILE_NAME)
            arguments.getBoolean(KEY_PIN_PASSWORDS)
        }
        volumeDatabase = VolumeDatabase(requireContext())
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            fingerprintProtector = FingerprintProtector.new(requireActivity(), volumeDatabase)
        }
        if (!usfFingerprint || fingerprintProtector == null) {
            binding.checkboxSavePassword.visibility = View.GONE
        }
        if (sourceFileUri != null) {
            // clearer title for the single-file encryption flow
            binding.buttonCreate.text = getString(R.string.encrypt_file)
        }
        if (!BuildConfig.GOCRYPTFS_DISABLED) {
            fileSystemInfos.add(GOCRYPTFS_INFO)
        }
        if (!BuildConfig.CRYFS_DISABLED) {
            fileSystemInfos.add(CRYFS_INFO)
        }
        val encryptionCipherAdapter = ArrayAdapter(
            requireContext(),
            android.R.layout.simple_spinner_item,
            resources.getStringArray(R.array.gocryptfs_encryption_ciphers).toMutableList()
        ).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        for ((i, fs) in fileSystemInfos.iterator().withIndex()) {
            with(FileSystemRadioBinding.inflate(layoutInflater, binding.radioGroupFilesystems, false)) {
                title.text = getString(fs.nameResource)
                details.text = getString(fs.detailsResource)
                radio.id = fs.nameResource // changing ID to a unique one to avoid conflicts
                root.setOnClickListener {
                    radio.performClick()
                }
                radio.setOnCheckedChangeListener { _, isChecked ->
                    if (isChecked) {
                        binding.radioGroupFilesystems.check(radio.id)
                        with(encryptionCipherAdapter) {
                            clear()
                            addAll(resources.getStringArray(fs.ciphersResource).asList())
                        }
                    }
                }
                binding.radioGroupFilesystems.addView(root)
                if (i == 0) {
                    radio.isChecked = true
                }
            }
        }
        binding.spinnerCipher.adapter = encryptionCipherAdapter
        if (pinPasswords) {
            arrayOf(binding.editPassword, binding.editPasswordConfirm).forEach {
                it.inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            }
        }
        binding.editPasswordConfirm.setOnEditorActionListener { _, _, _ ->
            createVolume()
            true
        }
        binding.buttonCreate.setOnClickListener {
            createVolume()
        }
    }

    override fun onViewStateRestored(savedInstanceState: Bundle?) {
        super.onViewStateRestored(savedInstanceState)
        (activity as AddVolumeActivity).onActionChanged(
            if (sourceFileUri != null) R.string.encrypt_file else R.string.create_volume
        )
    }

    private fun getSelectedFileSystemInfo(): FileSystemInfo {
        val checkedId = binding.radioGroupFilesystems.checkedRadioButtonId
        return fileSystemInfos.first { it.nameResource == checkedId }
    }

    private fun createVolume() {
        val password = UIUtils.encodeEditTextContent(binding.editPassword)
        val passwordConfirm = UIUtils.encodeEditTextContent(binding.editPasswordConfirm)
        if (!password.contentEquals(passwordConfirm)) {
            Toast.makeText(requireContext(), R.string.passwords_mismatch, Toast.LENGTH_SHORT).show()
            Arrays.fill(password, 0)
            Arrays.fill(passwordConfirm, 0)
        } else {
            Arrays.fill(passwordConfirm, 0)
            val returnedHash: ObjRef<ByteArray?>? = if (binding.checkboxSavePassword.isChecked) {
                ObjRef(null)
            } else {
                null
            }
            val encryptedVolume = ObjRef<EncryptedVolume?>(null)
            object: LoadingTask<Byte>(requireActivity() as AppCompatActivity, R.string.loading_msg_create) {
                private fun generateResult(success: Boolean, volumeType: Byte): Byte {
                    return if (success) {
                        volumeType
                    } else {
                        -1
                    }
                }

                override suspend fun doTask(): Byte {
                    val volumeFile = File(volumePath)
                    if (!volumeFile.exists())
                        volumeFile.mkdirs()
                    val result = if (getSelectedFileSystemInfo() == GOCRYPTFS_INFO) {
                        val xchacha = when (binding.spinnerCipher.selectedItemPosition) {
                            0 -> -1   // auto
                            1 -> 0    // AES-GCM
                            else -> 1 // XChaCha20-Poly1305
                        }
                        generateResult(GocryptfsVolume.createAndOpenVolume(
                            volumePath,
                            password,
                            false,
                            xchacha,
                            returnedHash?.apply {
                                value = ByteArray(GocryptfsVolume.KeyLen)
                            }?.value,
                            encryptedVolume,
                        ), EncryptedVolume.GOCRYPTFS_VOLUME_TYPE)
                    } else {
                        encryptedVolume.value = CryfsVolume.create(
                            volumePath,
                            CryfsVolume.getLocalStateDir(activity.filesDir.path),
                            password,
                            returnedHash,
                            resources.getStringArray(R.array.cryfs_encryption_ciphers)[binding.spinnerCipher.selectedItemPosition],
                        )
                        generateResult(encryptedVolume.value != null, EncryptedVolume.CRYFS_VOLUME_TYPE)
                    }
                    Arrays.fill(password, 0)
                    return result
                }
            }.startTask(lifecycleScope) { result ->
                if (result.compareTo(-1) == 0) {
                    MaterialAlertDialogBuilder(requireContext())
                        .setTitle(R.string.error)
                        .setMessage(R.string.create_volume_failed)
                        .setPositiveButton(R.string.ok, null)
                        .show()
                } else {
                    val volumeName = if (isHiddenVolume) File(volumePath).name else volumePath
                    val volume = VolumeData(VolumeData.newUuid(), volumeName, isHiddenVolume, result)
                    // The new volume is ALWAYS saved to the main list, so it is
                    // still there after an app restart and can be removed by the user.
                    var isVolumeSaved = false
                    volumeDatabase.apply {
                        if (isVolumeSaved(volumeName, isHiddenVolume)) // cleaning old saved path
                            removeVolume(volume)
                        isVolumeSaved = saveVolume(volume)
                    }
                    val volumeId = encryptedVolume.value?.let {
                        (activity?.application as VolumeManagerApp).volumeManager.insert(it, volume)
                    }
                    @SuppressLint("NewApi") // if fingerprintProtector is null checkboxSavePassword is hidden
                    if (isVolumeSaved && binding.checkboxSavePassword.isChecked && returnedHash != null) {
                        fingerprintProtector!!.let {
                            it.listener = object : FingerprintProtector.Listener {
                                override fun onHashStorageReset() {
                                    hashStorageReset = true
                                    // retry
                                    it.savePasswordHash(volume, returnedHash.value!!)
                                }
                                override fun onPasswordHashDecrypted(hash: ByteArray) {} // shouldn't happen here
                                override fun onPasswordHashSaved() {
                                    Arrays.fill(returnedHash.value!!, 0)
                                    onVolumeCreated(volumeId, volume, isVolumeSaved)
                                }
                                override fun onFailed(pending: Boolean) {
                                    if (!pending) {
                                        Arrays.fill(returnedHash.value!!, 0)
                                        onVolumeCreated(volumeId, volume, isVolumeSaved)
                                    }
                                }
                            }
                            it.savePasswordHash(volume, returnedHash.value!!)
                        }
                    } else {
                        onVolumeCreated(volumeId, volume, isVolumeSaved)
                    }
                }
            }
        }
    }

    private fun onVolumeCreated(id: Int?, volume: VolumeData, isVolumeSaved: Boolean) {
        val addActivity = activity as? AddVolumeActivity ?: return
        if (!isVolumeSaved) {
            // The volume could not be saved to the list (database error): inform
            // the user instead of silently continuing.
            Toast.makeText(
                requireContext(),
                getString(R.string.volume_save_error),
                Toast.LENGTH_LONG
            ).show()
        }
        if (id == null) {
            addActivity.finish()
            return
        }
        val srcFolder = sourceFolderToEncrypt
        if (srcFolder != null) {
            importSourceFolder(id, volume, addActivity, srcFolder)
        } else if (sourceFileUri != null) {
            importSourceFile(id, volume, addActivity)
        } else {
            addActivity.startExplorer(id, volume.shortName)
        }
    }

    private fun importSourceFolder(id: Int, volume: VolumeData, addActivity: AddVolumeActivity, srcPath: String) {
        val service = addActivity.fileOperationService
        if (service == null) {
            // The service binding has not completed (or was dropped): never silently
            // open an empty volume pretending the folder was encrypted.
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.error)
                .setMessage(getString(R.string.encrypt_folder_service_unavailable))
                .setCancelable(false)
                .setPositiveButton(R.string.ok) { _, _ ->
                    addActivity.startExplorer(id, volume.shortName)
                }
                .show()
            return
        }
        val srcDir = File(srcPath)
        lifecycleScope.launch {
            val importRes = service.importLocalDirectory(id, "/", srcDir)
            when (importRes.taskResult.state) {
                TaskResult.State.SUCCESS -> {
                    MaterialAlertDialogBuilder(requireContext())
                        .setTitle(R.string.encrypt_folder_done_title)
                        .setMessage(getString(R.string.encrypt_folder_delete_source_msg, srcDir.name, importRes.importedFileCount))
                        .setCancelable(false)
                        .setPositiveButton(R.string.delete_originals) { _, _ ->
                            val deleted = PathUtils.recursiveRemoveDirectory(srcDir)
                            Toast.makeText(
                                requireContext(),
                                if (deleted) R.string.originals_deleted else R.string.originals_delete_failed,
                                Toast.LENGTH_SHORT
                            ).show()
                            addActivity.startExplorer(id, volume.shortName)
                        }
                        .setNegativeButton(R.string.keep_originals) { _, _ ->
                            addActivity.startExplorer(id, volume.shortName)
                        }
                        .show()
                }
                TaskResult.State.FAILED -> {
                    MaterialAlertDialogBuilder(requireContext())
                        .setTitle(R.string.error)
                        .setMessage(getString(R.string.encrypt_folder_partial_error, importRes.taskResult.failedItem ?: srcDir.name))
                        .setPositiveButton(R.string.ok) { _, _ ->
                            addActivity.startExplorer(id, volume.shortName)
                        }
                        .show()
                }
                TaskResult.State.ERROR -> {
                    importRes.taskResult.showErrorAlertDialog(requireContext())
                    addActivity.startExplorer(id, volume.shortName)
                }
                TaskResult.State.CANCELLED -> {
                    // Tell the user the new volume is incomplete instead of
                    // silently opening it as if everything had been encrypted.
                    MaterialAlertDialogBuilder(requireContext())
                        .setTitle(R.string.warning)
                        .setMessage(getString(
                            R.string.encrypt_folder_cancelled,
                            importRes.importedFileCount,
                            importRes.totalFileCount,
                        ))
                        .setPositiveButton(R.string.ok) { _, _ ->
                            addActivity.startExplorer(id, volume.shortName)
                        }
                        .show()
                }
            }
        }
    }

    /**
     * Single-file encryption flow: imports the file, offers to delete the
     * original, then offers to send the volume as a ZIP archive so another
     * QLatch user can decrypt it with the same password.
     */
    private fun importSourceFile(id: Int, volume: VolumeData, addActivity: AddVolumeActivity) {
        val service = addActivity.fileOperationService
        val fileUri = sourceFileUri!!
        val fileName = sourceFileName ?: PathUtils.getFilenameFromURI(requireContext(), Uri.parse(fileUri)) ?: "file"
        if (service == null) {
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.error)
                .setMessage(getString(R.string.encrypt_folder_service_unavailable))
                .setCancelable(false)
                .setPositiveButton(R.string.ok) { _, _ ->
                    addActivity.startExplorer(id, volume.shortName)
                }
                .show()
            return
        }
        val dstPath = PathUtils.pathJoin("/", fileName)
        lifecycleScope.launch {
            val result = service.importFilesFromUris(id, listOf(dstPath), listOf(Uri.parse(fileUri)))
            when (result.state) {
                TaskResult.State.SUCCESS -> {
                    askDeleteOriginalFileThenShare(id, volume, addActivity)
                }
                TaskResult.State.FAILED -> {
                    MaterialAlertDialogBuilder(requireContext())
                        .setTitle(R.string.error)
                        .setMessage(getString(R.string.import_failed, fileName))
                        .setPositiveButton(R.string.ok) { _, _ ->
                            addActivity.startExplorer(id, volume.shortName)
                        }
                        .show()
                }
                TaskResult.State.ERROR -> {
                    result.showErrorAlertDialog(requireContext())
                    addActivity.startExplorer(id, volume.shortName)
                }
                TaskResult.State.CANCELLED -> {
                    MaterialAlertDialogBuilder(requireContext())
                        .setTitle(R.string.warning)
                        .setMessage(getString(R.string.encrypt_file_cancelled))
                        .setPositiveButton(R.string.ok) { _, _ ->
                            addActivity.startExplorer(id, volume.shortName)
                        }
                        .show()
                }
            }
        }
    }

    private fun askDeleteOriginalFileThenShare(id: Int, volume: VolumeData, addActivity: AddVolumeActivity) {
        val srcPath = sourceFilePath
        val srcFile = srcPath?.let { File(it) }
        if (srcFile != null && srcFile.exists() && srcFile.canWrite()) {
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.file_encrypted_done_title)
                .setMessage(getString(R.string.file_encrypted_delete_source_msg, srcFile.name, volume.shortName))
                .setCancelable(false)
                .setPositiveButton(R.string.delete_originals) { _, _ ->
                    val deleted = srcFile.delete()
                    Toast.makeText(
                        requireContext(),
                        if (deleted) R.string.originals_deleted else R.string.originals_delete_failed,
                        Toast.LENGTH_SHORT
                    ).show()
                    offerShareVolumeZip(id, volume, addActivity)
                }
                .setNegativeButton(R.string.keep_originals) { _, _ ->
                    offerShareVolumeZip(id, volume, addActivity)
                }
                .show()
        } else {
            offerShareVolumeZip(id, volume, addActivity)
        }
    }

    /**
     * Transfer scenario: pack the whole volume folder into a ZIP, share it
     * with any app, and explain to the recipient how to open it.
     */
    private fun offerShareVolumeZip(id: Int, volume: VolumeData, addActivity: AddVolumeActivity) {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.send_volume_title)
            .setMessage(getString(R.string.send_volume_msg, volume.shortName))
            .setPositiveButton(R.string.send_volume_zip) { _, _ ->
                lifecycleScope.launch(Dispatchers.IO) {
                    val sharedDir = File(requireContext().cacheDir, "shared_volumes")
                    sharedDir.mkdirs()
                    val zipFile = File(sharedDir, "${volume.shortName}.zip")
                    val ok = ZipUtils.zipDirectory(
                        File(volume.getFullPath(addActivity.filesDir.path)),
                        zipFile
                    )
                    withContext(Dispatchers.Main) {
                        if (!isAdded) return@withContext
                        if (!ok) {
                            Toast.makeText(requireContext(), R.string.send_volume_zip_failed, Toast.LENGTH_SHORT).show()
                            addActivity.startExplorer(id, volume.shortName)
                            return@withContext
                        }
                        val uri = try {
                            FileProvider.getUriForFile(
                                requireContext(),
                                "${requireContext().packageName}.file_provider",
                                zipFile
                            )
                        } catch (e: Exception) {
                            null
                        }
                        if (uri == null) {
                            Toast.makeText(requireContext(), R.string.send_volume_zip_failed, Toast.LENGTH_SHORT).show()
                        } else {
                            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                type = "application/zip"
                                putExtra(Intent.EXTRA_STREAM, uri)
                                putExtra(Intent.EXTRA_SUBJECT, "${volume.shortName}.zip")
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            try {
                                startActivity(Intent.createChooser(shareIntent, getString(R.string.share_chooser)))
                            } catch (e: Exception) {
                                Toast.makeText(requireContext(), R.string.send_volume_zip_failed, Toast.LENGTH_SHORT).show()
                            }
                        }
                        addActivity.startExplorer(id, volume.shortName)
                    }
                }
            }
            .setNegativeButton(R.string.not_now) { _, _ ->
                addActivity.startExplorer(id, volume.shortName)
            }
            .show()
    }

    override fun onStop() {
        super.onStop()
        binding.editPassword.text.clear()
        binding.editPasswordConfirm.text.clear()
    }
}
