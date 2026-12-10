package sushi.hardcore.droidfs.add_volume

import android.annotation.SuppressLint
import android.os.Bundle
import android.text.InputType
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import sushi.hardcore.droidfs.BuildConfig
import sushi.hardcore.droidfs.Constants
import sushi.hardcore.droidfs.FingerprintProtector
import sushi.hardcore.droidfs.LoadingTask
import sushi.hardcore.droidfs.R
import sushi.hardcore.droidfs.Theme
import sushi.hardcore.droidfs.VolumeData
import sushi.hardcore.droidfs.VolumeDatabase
import sushi.hardcore.droidfs.VolumeManagerApp
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import sushi.hardcore.droidfs.databinding.FileSystemRadioBinding
import sushi.hardcore.droidfs.databinding.FragmentCreateVolumeBinding
import sushi.hardcore.droidfs.filesystems.CryfsVolume
import sushi.hardcore.droidfs.filesystems.EncryptedVolume
import sushi.hardcore.droidfs.filesystems.GocryptfsVolume
import sushi.hardcore.droidfs.util.Compat
import sushi.hardcore.droidfs.util.ObjRef
import sushi.hardcore.droidfs.util.UIUtils
import sushi.hardcore.droidfs.util.PathUtils
import java.io.File
import java.util.Arrays

/**
 * Creates a new encrypted volume (gocryptfs or CryFS) at the given path, opens it,
 * saves it to the main volume list and hands the rest of the flow (import of the
 * source folder or file, "delete the originals?" question, share, explorer) over to
 * [AddVolumeActivity.onVolumeCreated].
 */
class CreateVolumeFragment: Fragment() {
    internal data class FileSystemInfo(val nameResource: Int, val detailsResource: Int, val ciphersResource: Int)

    /**
     * Outcome of the volume creation task.
     */
    private enum class CreateStatus {
        /** Created, opened and saved: continue the flow in the activity. */
        SUCCESS,
        /** The creation itself failed (bad path, existing volume, engine error). */
        CREATE_FAILED,
        /**
         * The volume was created on disk but could not be opened afterwards.
         * The incomplete volume was rolled back (removed from disk) and NOT saved:
         * the user can simply retry. Previously this case was reported as success,
         * which left an empty, unusable volume in the main list.
         */
        OPEN_FAILED,
        /** The destination already contains files (or another volume). */
        TARGET_NOT_EMPTY,
        /** The source folder could not be moved aside to free its original path. */
        SOURCE_MOVE_FAILED,
    }

    private class CreateResult(
        val status: CreateStatus,
        val volumeType: Byte = -1,
        val targetName: String? = null,
        val sourceFolderPath: String? = null,
        val deleteSourceAfterImport: Boolean = false,
    )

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
        private const val KEY_REPLACE_SOURCE_FOLDER = "replace_source_folder"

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
            replaceSourceFolder: Boolean = false,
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
                    putBoolean(KEY_REPLACE_SOURCE_FOLDER, replaceSourceFolder)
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
    private var replaceSourceFolder: Boolean = false
    private var sourceFolderDeleteAfterImport: Boolean = false
    private var sourceFileUri: String? = null
    private var sourceFilePath: String? = null
    private var sourceFileName: String? = null
    private lateinit var volumeDatabase: VolumeDatabase
    private var fingerprintProtector: FingerprintProtector? = null
    private var hashStorageReset = false
    private lateinit var filesDirPath: String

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
            replaceSourceFolder = arguments.getBoolean(KEY_REPLACE_SOURCE_FOLDER)
            sourceFileUri = arguments.getString(KEY_SOURCE_FILE_URI)
            sourceFilePath = arguments.getString(KEY_SOURCE_FILE_PATH)
            sourceFileName = arguments.getString(KEY_SOURCE_FILE_NAME)
            arguments.getBoolean(KEY_PIN_PASSWORDS)
        }
        filesDirPath = requireContext().filesDir.path
        volumeDatabase = VolumeDatabase(requireContext())
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M) {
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

    /**
     * Removes the files written by a failed creation attempt, so no half-created
     * volume directory is left behind:
     *  - if the directory did not exist before the attempt, it is removed entirely;
     *  - if it existed (the "create volume here" flow always uses an empty folder),
     *    only the engine's own files are removed.
     */
    private fun isCreationStillNeeded(): Boolean {
        return isAdded &&
            activity?.isFinishing == false &&
            activity?.isDestroyed == false
    }

    private fun rollbackCreatedVolume(dirExistedBefore: Boolean) {
        val dir = File(volumePath)
        if (dirExistedBefore) {
            listOf(GocryptfsVolume.CONFIG_FILE_NAME, CryfsVolume.CONFIG_FILE_NAME).forEach {
                File(dir, it).delete()
            }
        } else {
            PathUtils.recursiveRemoveDirectory(dir)
        }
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
            val useGocryptfs = getSelectedFileSystemInfo() == GOCRYPTFS_INFO
            object: LoadingTask<CreateResult>(requireActivity() as AppCompatActivity, R.string.loading_msg_create) {

                override suspend fun doTask(): CreateResult {
                    val volumeFile = File(volumePath)
                    val originalSourceDir = sourceFolderToEncrypt?.let { File(it) }
                    var movedSourceDir: File? = null
                    var keepMovedSource = false
                    try {
                        if (replaceSourceFolder && originalSourceDir != null) {
                            val sourceParent = originalSourceDir.parentFile
                            if (sourceParent == null || !sourceParent.canWrite()) {
                                return CreateResult(CreateStatus.SOURCE_MOVE_FAILED)
                            }
                            var tempDir = File(
                                sourceParent,
                                ".${originalSourceDir.name}.qlatch-tmp-${System.currentTimeMillis()}"
                            )
                            var attempt = 0
                            while (tempDir.exists()) {
                                tempDir = File(
                                    sourceParent,
                                    ".${originalSourceDir.name}.qlatch-tmp-${System.currentTimeMillis()}-${attempt++}"
                                )
                            }
                            if (!originalSourceDir.renameTo(tempDir)) {
                                return CreateResult(CreateStatus.SOURCE_MOVE_FAILED)
                            }
                            movedSourceDir = tempDir
                        }
                        val dirExistedBefore = volumeFile.exists()
                        // Pre-checks with clear errors instead of generic engine failures
                        if (dirExistedBefore && !volumeFile.isDirectory) {
                            return CreateResult(CreateStatus.TARGET_NOT_EMPTY, targetName = volumeFile.name)
                        }
                        if (!dirExistedBefore) {
                            if (!volumeFile.mkdirs()) {
                                return CreateResult(CreateStatus.CREATE_FAILED, targetName = volumeFile.name)
                            }
                        }
                        if (EncryptedVolume.getVolumeType(volumePath) >= 0) {
                            // there is already an encrypted volume at this path
                            return CreateResult(CreateStatus.TARGET_NOT_EMPTY, targetName = volumeFile.name)
                        }
                        val children = volumeFile.list()
                        if (children != null && children.isNotEmpty()) {
                            // A new volume may only be created in an empty (or fresh)
                            // directory. This also catches races with another process.
                            return CreateResult(CreateStatus.TARGET_NOT_EMPTY, targetName = volumeFile.name)
                        }
                        if (useGocryptfs) {
                            val xchacha = when (binding.spinnerCipher.selectedItemPosition) {
                                0 -> -1   // auto
                                1 -> 0    // AES-GCM
                                else -> 1 // XChaCha20-Poly1305
                            }
                            val hashBuffer = returnedHash?.apply {
                                value = ByteArray(GocryptfsVolume.KeyLen)
                            }?.value
                            val result = GocryptfsVolume.createAndOpenVolume(
                                volumePath,
                                password,
                                false,
                                xchacha,
                                hashBuffer,
                                encryptedVolume,
                            )
                            Arrays.fill(password, 0)
                            return when {
                                result >= 0 -> {
                                    if (!isCreationStillNeeded() ||
                                        !currentCoroutineContext().isActive
                                    ) {
                                        encryptedVolume.value?.closeVolume()
                                        encryptedVolume.value = null
                                        rollbackCreatedVolume(dirExistedBefore)
                                        CreateResult(CreateStatus.CREATE_FAILED)
                                    } else {
                                        keepMovedSource = true
                                        CreateResult(
                                            CreateStatus.SUCCESS,
                                            EncryptedVolume.GOCRYPTFS_VOLUME_TYPE,
                                            sourceFolderPath = movedSourceDir?.path ?: sourceFolderToEncrypt,
                                            deleteSourceAfterImport = replaceSourceFolder,
                                        )
                                    }
                                }
                                result == GocryptfsVolume.CREATE_RESULT_OPEN_FAILED -> {
                                    rollbackCreatedVolume(dirExistedBefore)
                                    CreateResult(CreateStatus.OPEN_FAILED)
                                }
                                else -> {
                                    // creation failed: remove anything the engine may
                                    // have written so the destination stays clean
                                    rollbackCreatedVolume(dirExistedBefore)
                                    CreateResult(CreateStatus.CREATE_FAILED)
                                }
                            }
                        } else {
                            encryptedVolume.value = CryfsVolume.create(
                                volumePath,
                                CryfsVolume.getLocalStateDir(filesDirPath),
                                password,
                                returnedHash,
                                resources.getStringArray(R.array.cryfs_encryption_ciphers)[binding.spinnerCipher.selectedItemPosition],
                            )
                            Arrays.fill(password, 0)
                            return if (encryptedVolume.value != null) {
                                if (!isCreationStillNeeded() ||
                                    !currentCoroutineContext().isActive
                                ) {
                                    encryptedVolume.value?.closeVolume()
                                    encryptedVolume.value = null
                                    rollbackCreatedVolume(dirExistedBefore)
                                    CreateResult(CreateStatus.CREATE_FAILED)
                                } else {
                                    keepMovedSource = true
                                    CreateResult(
                                        CreateStatus.SUCCESS,
                                        EncryptedVolume.CRYFS_VOLUME_TYPE,
                                        sourceFolderPath = movedSourceDir?.path ?: sourceFolderToEncrypt,
                                        deleteSourceAfterImport = replaceSourceFolder,
                                    )
                                }
                            } else {
                                rollbackCreatedVolume(dirExistedBefore)
                                CreateResult(CreateStatus.CREATE_FAILED)
                            }
                        }
                    } finally {
                        // If creation failed, put the original folder back where it was.
                        if (!keepMovedSource && movedSourceDir != null && originalSourceDir != null) {
                            movedSourceDir.renameTo(originalSourceDir)
                        }
                    }
                }
            }.startTask(lifecycleScope) { result ->
                if (!isAdded) {
                    if (result.status == CreateStatus.SUCCESS) {
                        encryptedVolume.value?.closeVolume()
                        encryptedVolume.value = null
                        val movedPath = result.sourceFolderPath
                        val originalPath = sourceFolderToEncrypt
                        GlobalScope.launch(Dispatchers.IO) {
                            PathUtils.recursiveRemoveDirectory(File(volumePath))
                            if (result.deleteSourceAfterImport &&
                                movedPath != null &&
                                originalPath != null &&
                                movedPath != originalPath
                            ) {
                                File(movedPath).renameTo(File(originalPath))
                            }
                        }
                    }
                    return@startTask
                }
                when (result.status) {
                    CreateStatus.SUCCESS -> {
                        sourceFolderToEncrypt = result.sourceFolderPath
                        sourceFolderDeleteAfterImport = result.deleteSourceAfterImport
                        onCreated(result.volumeType, encryptedVolume.value, returnedHash)
                    }
                    CreateStatus.SOURCE_MOVE_FAILED -> {
                        MaterialAlertDialogBuilder(requireContext())
                            .setTitle(R.string.error)
                            .setMessage(R.string.source_folder_move_failed)
                            .setPositiveButton(R.string.ok, null)
                            .show()
                    }
                    CreateStatus.OPEN_FAILED -> {
                        MaterialAlertDialogBuilder(requireContext())
                            .setTitle(R.string.error)
                            .setMessage(R.string.create_volume_open_failed)
                            .setPositiveButton(R.string.ok, null)
                            .show()
                    }
                    CreateStatus.CREATE_FAILED -> {
                        MaterialAlertDialogBuilder(requireContext())
                            .setTitle(R.string.error)
                            .setMessage(R.string.create_volume_failed)
                            .setPositiveButton(R.string.ok, null)
                            .show()
                    }
                    CreateStatus.TARGET_NOT_EMPTY -> {
                        MaterialAlertDialogBuilder(requireContext())
                            .setTitle(R.string.error)
                            .setMessage(getString(R.string.create_volume_target_not_empty, result.targetName ?: volumePath))
                            .setPositiveButton(R.string.ok, null)
                            .show()
                    }
                }
            }
        }
    }

    private fun onCreated(volumeType: Byte, openedVolume: EncryptedVolume?, returnedHash: ObjRef<ByteArray?>?) {
        val addActivity = activity as? AddVolumeActivity
        if (addActivity == null || !isAdded) {
            // The fragment died with its activity: close the native session so the
            // volume does not stay open invisibly.
            openedVolume?.closeVolume()
            return
        }
        val volumeName = if (isHiddenVolume) File(volumePath).name else volumePath
        val volume = VolumeData(VolumeData.newUuid(), volumeName, isHiddenVolume, volumeType)
        // The new volume is ALWAYS saved to the main list, so it is still there after
        // an app restart and can be removed by the user. upsertVolume() also refreshes
        // a stale row pointing at the same path (wrong engine type or old fingerprint
        // hash) instead of failing and leaving it behind.
        val isVolumeSaved = volumeDatabase.upsertVolume(volume)
        val volumeId = openedVolume?.let {
            (addActivity.application as? VolumeManagerApp)?.volumeManager?.insert(it, volume)
        }
        if (volumeId == null) {
            openedVolume?.closeVolume()
            addActivity.onVolumeCreated(volume, null, isVolumeSaved, null, null, null, null)
            return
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
                        addActivity.onVolumeCreated(
                            volume, volumeId, isVolumeSaved,
                            sourceFolderToEncrypt, sourceFileUri, sourceFilePath, sourceFileName,
                            sourceFolderDeleteAfterImport,
                        )
                    }
                    override fun onFailed(pending: Boolean) {
                        if (!pending) {
                            Arrays.fill(returnedHash.value!!, 0)
                            addActivity.onVolumeCreated(
                                volume, volumeId, isVolumeSaved,
                                sourceFolderToEncrypt, sourceFileUri, sourceFilePath, sourceFileName,
                                sourceFolderDeleteAfterImport,
                            )
                        }
                    }
                }
                it.savePasswordHash(volume, returnedHash.value!!)
            }
        } else {
            addActivity.onVolumeCreated(
                volume, volumeId, isVolumeSaved,
                sourceFolderToEncrypt, sourceFileUri, sourceFilePath, sourceFileName,
                sourceFolderDeleteAfterImport,
            )
        }
    }

    override fun onStop() {
        super.onStop()
        binding.editPassword.text.clear()
        binding.editPasswordConfirm.text.clear()
    }
}
