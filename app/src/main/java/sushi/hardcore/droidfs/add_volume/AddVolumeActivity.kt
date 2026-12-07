package sushi.hardcore.droidfs.add_volume

import android.os.Bundle
import android.view.MenuItem
import androidx.activity.addCallback
import androidx.fragment.app.Fragment
import sushi.hardcore.droidfs.*
import sushi.hardcore.droidfs.databinding.ActivityAddVolumeBinding
import sushi.hardcore.droidfs.explorers.ExplorerRouter
import sushi.hardcore.droidfs.file_operations.FileOperationService

class AddVolumeActivity : BaseActivity() {

    companion object {
        const val RESULT_USER_BACK = 10
        const val EXTRA_ACTION = "action"
    }

    private lateinit var binding: ActivityAddVolumeBinding
    private lateinit var explorerRouter: ExplorerRouter
    private lateinit var volumeOpener: VolumeOpener
    var fileOperationService: FileOperationService? = null
        private set
    private lateinit var action: Action

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityAddVolumeBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setSupportActionBar(findViewById(R.id.toolbar))
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        explorerRouter = ExplorerRouter(this, intent)
        volumeOpener = VolumeOpener(this)
        FileOperationService.bind(this) {
            fileOperationService = it
        }
        val intentAction = Action.fromString(intent.extras?.getString(EXTRA_ACTION))
        // Pick/drop mode (external apps) always defaults to "Select volume"
        action = intentAction ?: Action.SELECT_VOLUME
        if (savedInstanceState == null) {
            supportFragmentManager
                .beginTransaction()
                .add(
                    R.id.fragment_container,
                    fragmentForAction(action),
                )
                .commit()
        }
        onBackPressedDispatcher.addCallback(this) {
            setResult(RESULT_USER_BACK)
            isEnabled = false
            onBackPressedDispatcher.onBackPressed()
        }
    }

    private fun fragmentForAction(action: Action): Fragment {
        return when (action) {
            Action.SELECT_VOLUME -> SelectVolumeFragment.newInstance(theme, explorerRouter.pickMode)
            Action.SELECT_FOLDER -> SelectFolderFragment.newInstance(theme)
            Action.SELECT_FILE -> SelectFileFragment.newInstance(theme)
            Action.HIDDEN_VOLUME -> HiddenVolumeFragment.newInstance(theme)
        }
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == android.R.id.home) {
            if (supportFragmentManager.backStackEntryCount > 0)
                supportFragmentManager.popBackStack()
            else {
                setResult(RESULT_USER_BACK)
                finish()
            }
        }
        return super.onOptionsItemSelected(item)
    }

    /**
     * Sets the activity title according to the fragment currently on screen.
     * [titleResId] is a string resource naming the current action.
     */
    fun onActionChanged(titleResId: Int) {
        title = getString(titleResId)
    }

    fun startExplorer(volumeId: Int, volumeShortName: String) {
        startActivity(explorerRouter.getExplorerIntent(volumeId, volumeShortName))
        finish()
    }

    fun onVolumeAdded() {
        setResult(RESULT_USER_BACK)
        finish()
    }

    fun openVolume(volume: VolumeData, isVolumeSaved: Boolean) {
        volumeOpener.openVolume(volume, isVolumeSaved, object : VolumeOpener.VolumeOpenerCallbacks {
            override fun onVolumeOpened(id: Int) {
                startExplorer(id, volume.shortName)
            }
        })
    }

    fun createVolume(
        volumePath: String,
        isHidden: Boolean,
        sourceFolderToEncrypt: String? = null,
        sourceFileUri: String? = null,
        sourceFilePath: String? = null,
        sourceFileName: String? = null,
    ) {
        supportFragmentManager
            .beginTransaction()
            .replace(
                R.id.fragment_container,
                CreateVolumeFragment.newInstance(
                    theme,
                    volumePath,
                    isHidden,
                    sharedPrefs.getBoolean(Constants.PIN_PASSWORDS_KEY, false),
                    sharedPrefs.getBoolean("usf_fingerprint", false),
                    sourceFolderToEncrypt,
                    sourceFileUri,
                    sourceFilePath,
                    sourceFileName,
                )
            )
            .addToBackStack(null)
            .commit()
    }
}
