package sushi.hardcore.droidfs.file_viewers

import android.graphics.Color
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.widget.Toast
import androidx.activity.viewModels
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import sushi.hardcore.droidfs.BaseActivity
import sushi.hardcore.droidfs.ExternalAppOpener
import sushi.hardcore.droidfs.FileTypes
import sushi.hardcore.droidfs.R
import sushi.hardcore.droidfs.VolumeManagerApp
import sushi.hardcore.droidfs.content_providers.TemporaryFileProvider
import sushi.hardcore.droidfs.explorers.ExplorerElement
import sushi.hardcore.droidfs.filesystems.EncryptedVolume
import sushi.hardcore.droidfs.util.PathUtils
import sushi.hardcore.droidfs.util.finishOnClose

abstract class FileViewerActivity : BaseActivity() {

    companion object {
        const val MENU_ID_VIEWER_PREV = 9001
        const val MENU_ID_VIEWER_NEXT = 9002
    }

    class FileViewerViewModel : ViewModel() {
        val playlist = mutableListOf<ExplorerElement>()
        var currentPlaylistIndex = -1
        var filePath: String? = null
    }

    protected open val blackBackground: Boolean = false
    protected lateinit var encryptedVolume: EncryptedVolume
    protected val volumeId: Int by lazy { intent.getIntExtra("volumeId", -1) }
    private lateinit var originalParentPath: String
    private lateinit var windowInsetsController: WindowInsetsControllerCompat
    private val playlistMutex = Mutex()
    private var currentLoadJob: Job? = null
    protected val fileViewerViewModel: FileViewerViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        windowInsetsController = WindowInsetsControllerCompat(window, window.decorView)
        windowInsetsController.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_DEFAULT
        if (blackBackground) {
            window.decorView.setBackgroundColor(Color.BLACK)
            windowInsetsController.isAppearanceLightStatusBars = false
            windowInsetsController.isAppearanceLightNavigationBars = false
        }
        if (fileViewerViewModel.filePath == null) {
            fileViewerViewModel.filePath = intent.getStringExtra("path")!!
        }
        originalParentPath = PathUtils.getParentPath(fileViewerViewModel.filePath!!)
        val volume = (application as VolumeManagerApp).volumeManager.getVolume(volumeId)
        if (volume == null) {
            // The volume was locked before the viewer could start
            Toast.makeText(this, R.string.volume_locked, Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        encryptedVolume = volume
        finishOnClose(encryptedVolume)
        viewFile()
    }

    open fun showPartialSystemUi() {
        windowInsetsController.show(WindowInsetsCompat.Type.systemBars())
    }

    open fun hideSystemUi() {
        windowInsetsController.hide(WindowInsetsCompat.Type.systemBars())
    }

    abstract fun getFileType(): String
    abstract fun viewFile()

    protected open fun onNavigatePlaylist(forward: Boolean) {}

    protected fun cancelCurrentFileLoad() {
        currentLoadJob?.cancel()
        currentLoadJob = null
    }

    /**
     * Loads a single file into memory, cancelling any in-flight load first so rapid swiping
     * never keeps multiple decrypted file buffers alive simultaneously.
     */
    protected fun loadWholeFile(path: String, fileSize: Long? = null, callback: (ByteArray) -> Unit) {
        currentLoadJob?.cancel()
        currentLoadJob = lifecycleScope.launch(Dispatchers.IO) {
            val (fileBytes, errorCode) = encryptedVolume.loadWholeFile(path, size = fileSize)
            if (isActive) {
                withContext(Dispatchers.Main) {
                    if (errorCode == 0) {
                        callback(fileBytes!!)
                    } else {
                        MaterialAlertDialogBuilder(this@FileViewerActivity)
                            .setTitle(R.string.error)
                            .setCancelable(false)
                            .setPositiveButton(R.string.ok) { _, _ -> goBackToExplorer() }
                            .setMessage(EncryptedVolume.loadWholeFileErrorToString(this@FileViewerActivity, errorCode))
                            .show()
                    }
                }
            }
        }
    }

    protected suspend fun createPlaylist() {
        playlistMutex.withLock {
            if (fileViewerViewModel.currentPlaylistIndex != -1) {
                return
            }
            withContext(Dispatchers.IO) {
                if (sharedPrefs.getBoolean("map_folders", true)) {
                    encryptedVolume.recursiveMapFiles(originalParentPath)
                } else {
                    encryptedVolume.readDir(originalParentPath)
                }?.filterTo(fileViewerViewModel.playlist) { e ->
                    e.isRegularFile && (FileTypes.isExtensionType(getFileType(), e.name) || fileViewerViewModel.filePath == e.fullPath)
                }
                val sortOrder = intent.getStringExtra("sortOrder") ?: "name"
                val foldersFirst = sharedPrefs.getBoolean("folders_first", true)
                ExplorerElement.sortBy(sortOrder, foldersFirst, fileViewerViewModel.playlist)
                fileViewerViewModel.currentPlaylistIndex = fileViewerViewModel.playlist.indexOfFirst { it.fullPath == fileViewerViewModel.filePath }
            }
        }
    }

    protected fun hasMultiplePlaylistItems(): Boolean {
        return fileViewerViewModel.playlist.size > 1
    }

    protected fun getPlaylistPositionLabel(): String? {
        val total = fileViewerViewModel.playlist.size
        val idx = fileViewerViewModel.currentPlaylistIndex
        return if (total > 1 && idx in 0 until total) {
            "${idx + 1} / $total"
        } else {
            null
        }
    }

    private fun updateCurrentItem() {
        val idx = fileViewerViewModel.currentPlaylistIndex
        if (idx in fileViewerViewModel.playlist.indices) {
            fileViewerViewModel.filePath = fileViewerViewModel.playlist[idx].fullPath
        }
    }

    protected fun setCurrentPlaylistIndex(index: Int) {
        if (index in fileViewerViewModel.playlist.indices) {
            fileViewerViewModel.currentPlaylistIndex = index
            updateCurrentItem()
        }
    }

    /**
     * Advances to the next or previous item in the current folder playlist.
     * Returns `true` if the active file actually changed.
     */
    protected suspend fun playlistNext(forward: Boolean): Boolean {
        createPlaylist()
        return playlistMutex.withLock {
            val size = fileViewerViewModel.playlist.size
            if (size <= 1) return@withLock false
            val previousIndex = fileViewerViewModel.currentPlaylistIndex.coerceAtLeast(0)
            fileViewerViewModel.currentPlaylistIndex = if (forward) {
                (previousIndex + 1).mod(size)
            } else {
                (previousIndex - 1).mod(size)
            }
            updateCurrentItem()
            fileViewerViewModel.currentPlaylistIndex != previousIndex
        }
    }

    protected suspend fun deleteCurrentFile(): Boolean {
        createPlaylist()
        return playlistMutex.withLock {
            if (encryptedVolume.deleteFile(fileViewerViewModel.filePath!!)) {
                fileViewerViewModel.playlist.removeAt(fileViewerViewModel.currentPlaylistIndex)
                if (fileViewerViewModel.playlist.isNotEmpty()) {
                    if (fileViewerViewModel.currentPlaylistIndex == fileViewerViewModel.playlist.size) {
                        fileViewerViewModel.currentPlaylistIndex = 0
                    }
                    updateCurrentItem()
                }
                true
            } else {
                false
            }
        }
    }

    protected fun goBackToExplorer() {
        cancelCurrentFileLoad()
        finish()
    }

    private var waitingForExternalApp = false

    protected fun addPlaylistNavMenuItems(menu: Menu) {
        if (!hasMultiplePlaylistItems()) return
        menu.add(Menu.NONE, MENU_ID_VIEWER_PREV, Menu.NONE, R.string.viewer_previous_file)
            .setIcon(R.drawable.icon_chevron_left)
            .setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
        menu.add(Menu.NONE, MENU_ID_VIEWER_NEXT, Menu.NONE, R.string.viewer_next_file)
            .setIcon(R.drawable.icon_chevron_right)
            .setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
    }

    /**
     * Adds the "Open in another app" action to a viewer toolbar menu.
     * The action is intentionally independent from the unsafe sharing preferences.
     */
    protected fun addOpenInAnotherAppMenuItem(menu: Menu) {
        menu.add(Menu.NONE, R.id.external_open, Menu.NONE, R.string.open_in_another_app)
            .setIcon(R.drawable.icon_open_in_new)
            .setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
    }

    protected fun confirmOpenInAnotherApp() {
        val path = fileViewerViewModel.filePath ?: return
        val size = encryptedVolume.getAttr(path)?.size ?: 0L
        ExternalAppOpener.confirm(
            this,
            path,
            size,
            volumeId,
            onLaunched = { waitingForExternalApp = true },
            sortOrder = intent.getStringExtra("sortOrder") ?: "name",
            foldersFirst = sharedPrefs.getBoolean("folders_first", true),
        )
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            R.id.external_open -> {
                confirmOpenInAnotherApp()
                true
            }
            MENU_ID_VIEWER_PREV -> {
                onNavigatePlaylist(false)
                true
            }
            MENU_ID_VIEWER_NEXT -> {
                onNavigatePlaylist(true)
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }

    override fun onResume() {
        super.onResume()
        val app = application as VolumeManagerApp
        if (waitingForExternalApp || app.isStartingExternalApp) {
            waitingForExternalApp = false
            app.isStartingExternalApp = false
            TemporaryFileProvider.instance.wipe()
        }
    }

    override fun onDestroy() {
        cancelCurrentFileLoad()
        super.onDestroy()
    }
}
