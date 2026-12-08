package sushi.hardcore.droidfs.explorers

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.addCallback
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isVisible
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import sushi.hardcore.droidfs.BaseActivity
import sushi.hardcore.droidfs.Constants
import sushi.hardcore.droidfs.ExternalAppOpener
import sushi.hardcore.droidfs.FileOpenRules
import sushi.hardcore.droidfs.FileShare
import sushi.hardcore.droidfs.FileTypes
import sushi.hardcore.droidfs.LoadingTask
import sushi.hardcore.droidfs.OpenWithPreferences
import sushi.hardcore.droidfs.R
import sushi.hardcore.droidfs.VolumeManagerApp
import sushi.hardcore.droidfs.adapters.ExplorerElementAdapter
import sushi.hardcore.droidfs.adapters.OpenAsDialogAdapter
import sushi.hardcore.droidfs.content_providers.TemporaryFileProvider
import sushi.hardcore.droidfs.databinding.DialogSortBinding
import sushi.hardcore.droidfs.file_operations.FileOperationService
import sushi.hardcore.droidfs.file_operations.OperationFile
import sushi.hardcore.droidfs.file_operations.TaskResult
import sushi.hardcore.droidfs.file_viewers.AudioPlayer
import sushi.hardcore.droidfs.file_viewers.ImageViewer
import sushi.hardcore.droidfs.file_viewers.PdfViewer
import sushi.hardcore.droidfs.file_viewers.TextEditor
import sushi.hardcore.droidfs.file_viewers.VideoPlayer
import sushi.hardcore.droidfs.filesystems.EncryptedVolume
import sushi.hardcore.droidfs.filesystems.Stat
import sushi.hardcore.droidfs.util.PathUtils
import sushi.hardcore.droidfs.util.finishOnClose
import sushi.hardcore.droidfs.widgets.EditTextDialog

open class BaseExplorerActivity : BaseActivity(), ExplorerElementAdapter.Listener {
    private var foldersFirst = true
    private var mapFolders = true
    private var currentSortOrder = "name"
    private val supportedSortOrders = setOf(
        "name", "size", "date", "type",
        "name_desc", "size_desc", "date_desc", "type_desc",
    )
    protected var volumeId = -1
    protected lateinit var encryptedVolume: EncryptedVolume
    protected lateinit var volumeName: String
    private lateinit var explorerViewModel: ExplorerViewModel
    protected var currentDirectoryPath: String = ""
        set(value) {
            field = value
            explorerViewModel.currentDirectoryPath = value
            currentPathText.text = getString(R.string.location, value)
        }
    protected lateinit var fileOperationService: FileOperationService
    protected val activityScope = MainScope()
    private var directoryRefreshJob: Job? = null
    private var allExplorerElements: MutableList<ExplorerElement> = mutableListOf()
    protected var explorerElements: MutableList<ExplorerElement> = mutableListOf()
    protected lateinit var explorerAdapter: ExplorerElementAdapter
    protected lateinit var app: VolumeManagerApp
    private var usf_open = false
    private var waitingForExternalApp = false
    private lateinit var linearLayoutManager: LinearLayoutManager
    private var isUsingListLayout = true
    private lateinit var layoutIcon: ImageButton
    private lateinit var recycler_view_explorer: RecyclerView
    private lateinit var refresher: SwipeRefreshLayout
    private lateinit var loader: ProgressBar
    private lateinit var textDirEmpty: TextView
    private lateinit var currentPathText: TextView
    private lateinit var numberOfFilesText: TextView
    private lateinit var numberOfFoldersText: TextView
    private lateinit var totalSizeText: TextView
    private var searchInput: EditText? = null
    private var clearSearchBtn: ImageButton? = null
    private var searchQuery: String = ""
    protected val fileShare by lazy { FileShare(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        app = application as VolumeManagerApp
        volumeName = intent.getStringExtra("volumeName") ?: ""
        volumeId = intent.getIntExtra("volumeId", -1)
        val volume = app.volumeManager.getVolume(volumeId)
        if (volume == null) {
            // The volume was locked (auto-lock on screen off / background) before this
            // screen could start. Show a clear message instead of crashing.
            Toast.makeText(this, R.string.volume_locked, Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        encryptedVolume = volume.also { finishOnClose(it) }
        foldersFirst = sharedPrefs.getBoolean("folders_first", true)
        mapFolders = sharedPrefs.getBoolean("map_folders", true)
        loadUnsafeFeatures()
        val savedSortOrder = sharedPrefs.getString(Constants.SORT_ORDER_KEY, "name")
        currentSortOrder = if (savedSortOrder != null && savedSortOrder in supportedSortOrders) {
            savedSortOrder
        } else {
            "name"
        }
        init()
        recycler_view_explorer = findViewById(R.id.recycler_view_explorer)
        refresher = findViewById(R.id.refresher)
        loader = findViewById(R.id.loader)
        textDirEmpty = findViewById(R.id.text_dir_empty)
        currentPathText = findViewById(R.id.current_path_text)
        numberOfFilesText = findViewById(R.id.number_of_files_text)
        numberOfFoldersText = findViewById(R.id.number_of_folders_text)
        totalSizeText = findViewById(R.id.total_size_text)
        setSupportActionBar(findViewById(R.id.toolbar))
        title = ""
        setVolumeNameTitle()
        setupSearchBar()
        explorerAdapter = ExplorerElementAdapter(
            this,
            if (sharedPrefs.getBoolean("thumbnails", true)) {
                app.volumeManager.getImageLoader(volumeId)
            } else {
                null
            },
            sharedPrefs.getBoolean("animate_thumbnails", false),
            this,
        )
        explorerViewModel = ViewModelProvider(this).get(ExplorerViewModel::class.java)
        currentDirectoryPath = explorerViewModel.currentDirectoryPath
        linearLayoutManager = LinearLayoutManager(this@BaseExplorerActivity)
        recycler_view_explorer.adapter = explorerAdapter
        isUsingListLayout = sharedPrefs.getBoolean("useListLayout", true)
        layoutIcon = findViewById(R.id.layout_icon)
        setRecyclerViewLayout()
        onBackPressedDispatcher.addCallback(this) {
            if (explorerAdapter.selectedItems.isEmpty()) {
                if (searchQuery.isNotEmpty()) {
                    searchInput?.setText("")
                } else {
                    val parentPath = PathUtils.getParentPath(currentDirectoryPath)
                    if (parentPath == currentDirectoryPath) {
                        isEnabled = false
                        onBackPressedDispatcher.onBackPressed()
                    } else {
                        changeCurrentDirectory(PathUtils.getParentPath(currentDirectoryPath))
                    }
                }
            } else {
                unselectAll()
            }
        }
        layoutIcon.setOnClickListener {
            toggleListGridLayout()
        }
        refresher.setOnRefreshListener {
            val prefix = if (currentDirectoryPath == "/") "/" else "$currentDirectoryPath/"
            app.volumeManager.evictImageCache(volumeId) { it.startsWith(prefix) }
            refreshCurrentDirectory()
            refresher.isRefreshing = false
        }
        bindFileOperationService()
        findViewById<View>(R.id.info_bar)?.let {
            applyHorizonalDisplayCutoutInsets(it)
        }
    }

    private fun setupSearchBar() {
        searchInput = findViewById(R.id.input_explorer_search)
        clearSearchBtn = findViewById(R.id.btn_clear_search)
        searchInput?.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                searchQuery = s?.toString()?.trim().orEmpty()
                clearSearchBtn?.isVisible = searchQuery.isNotEmpty()
                if (directoryRefreshJob?.isActive != true) {
                    applyFilterAndDisplay()
                }
            }
            override fun afterTextChanged(s: Editable?) {}
        })
        clearSearchBtn?.setOnClickListener {
            searchInput?.setText("")
        }
    }

    protected fun toggleListGridLayout() {
        isUsingListLayout = !isUsingListLayout
        setRecyclerViewLayout()
        recycler_view_explorer.recycledViewPool.clear()
        with(sharedPrefs.edit()) {
            putBoolean("useListLayout", isUsingListLayout)
            apply()
        }
    }

    class ExplorerViewModel : ViewModel() {
        var currentDirectoryPath = "/"
    }

    private fun setRecyclerViewLayout() {
        layoutIcon.setImageResource(
            if (isUsingListLayout) {
                recycler_view_explorer.layoutManager = linearLayoutManager
                explorerAdapter.isUsingListLayout = true
                R.drawable.icon_view_grid
            } else {
                val displayMetrics = resources.displayMetrics
                val columnsNumber = (displayMetrics.widthPixels / displayMetrics.density / 200 + 0.5).toInt().coerceAtLeast(2)
                recycler_view_explorer.layoutManager = GridLayoutManager(this, columnsNumber)
                explorerAdapter.isUsingListLayout = false
                R.drawable.icon_view_list
            }
        )
    }

    protected open fun loadUnsafeFeatures() {
        usf_open = sharedPrefs.getBoolean("usf_open", false)
    }

    protected open fun init() {
        setContentView(R.layout.activity_explorer)
    }

    protected open fun bindFileOperationService() {
        FileOperationService.bind(this) {
            fileOperationService = it
        }
    }

    private fun startFileViewer(cls: Class<*>, filePath: String) {
        val intent = Intent(this, cls).apply {
            putExtra("path", filePath)
            putExtra("volumeId", volumeId)
            putExtra("sortOrder", currentSortOrder)
        }
        startActivity(intent)
    }

    protected fun onExportFailed(errorResId: Int) {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.error)
            .setMessage(getString(R.string.tmp_export_failed, getString(errorResId)))
            .setPositiveButton(R.string.ok, null)
            .show()
    }

    protected fun confirmOpenInAnotherApp(path: String, size: Long) {
        ExternalAppOpener.confirm(
            this,
            path,
            size,
            volumeId,
            onLaunched = { waitingForExternalApp = true },
        )
    }

    protected fun confirmOpenWithPackage(path: String, size: Long, packageName: String) {
        ExternalAppOpener.confirm(
            this,
            path,
            size,
            volumeId,
            onLaunched = { waitingForExternalApp = true },
            targetPackage = packageName,
        )
    }

    private fun openInBuiltInViewerOrAsk(explorerElement: ExplorerElement) {
        val fullPath = explorerElement.fullPath
        when {
            FileTypes.isImage(fullPath) -> startFileViewer(ImageViewer::class.java, fullPath)
            FileTypes.isVideo(fullPath) -> startFileViewer(VideoPlayer::class.java, fullPath)
            FileTypes.isText(fullPath) -> startFileViewer(TextEditor::class.java, fullPath)
            FileTypes.isPDF(fullPath) -> startFileViewer(PdfViewer::class.java, fullPath)
            FileTypes.isAudio(fullPath) -> startFileViewer(AudioPlayer::class.java, fullPath)
            else -> showOpenAsDialog(explorerElement)
        }
    }

    private fun showOpenAsDialog(explorerElement: ExplorerElement) {
        val path = explorerElement.fullPath
        val adapter = OpenAsDialogAdapter(this, usf_open)
        MaterialAlertDialogBuilder(this)
            .setSingleChoiceItems(adapter, -1) { dialog, which ->
                when (adapter.getItem(which)) {
                    "image" -> startFileViewer(ImageViewer::class.java, path)
                    "video" -> startFileViewer(VideoPlayer::class.java, path)
                    "audio" -> startFileViewer(AudioPlayer::class.java, path)
                    "pdf" -> startFileViewer(PdfViewer::class.java, path)
                    "text" -> startFileViewer(TextEditor::class.java, path)
                    "external" -> if (usf_open) {
                        confirmOpenInAnotherApp(path, explorerElement.stat.size)
                    }
                }
                dialog.dismiss()
            }
            .setTitle(getString(R.string.open_as) + ':')
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    protected fun createNewFile(flags: Int, callback: (Long) -> Unit) {
        EditTextDialog(this, R.string.enter_file_name)
            .onSubmit {
                if (it.isEmpty()) {
                    Toast.makeText(this, R.string.error_filename_empty, Toast.LENGTH_SHORT).show()
                    createNewFile(flags, callback)
                } else {
                    val filePath = PathUtils.pathJoin(currentDirectoryPath, it)
                    val handleID = encryptedVolume.create(filePath, flags)
                    if (handleID == -1L) {
                        MaterialAlertDialogBuilder(this)
                            .setTitle(R.string.error)
                            .setMessage(R.string.file_creation_failed)
                            .setPositiveButton(R.string.ok, null)
                            .show()
                    } else {
                        callback(handleID)
                    }
                }
            }.show()
    }

    private fun setVolumeNameTitle() {
        supportActionBar?.title = getString(R.string.volume, volumeName)
    }

    override fun onSelectionChanged(size: Int) {
        if (size == 0) {
            setVolumeNameTitle()
        } else {
            supportActionBar?.title = getString(R.string.elements_selected, size, explorerElements.count { !it.isParentFolder })
        }
    }

    override fun onQuickExternalOpenClick(position: Int) {
        if (position !in explorerElements.indices) return
        val element = explorerElements[position]
        if (element.isRegularFile) {
            confirmOpenInAnotherApp(element.fullPath, element.stat.size)
        }
    }

    override fun onExplorerElementClick(position: Int) {
        if (explorerAdapter.selectedItems.isEmpty()) {
            val element = explorerElements[position]
            val fullPath = element.fullPath
            when {
                element.isDirectory -> {
                    changeCurrentDirectory(fullPath)
                }
                element.isParentFolder -> {
                    changeCurrentDirectory(PathUtils.getParentPath(currentDirectoryPath))
                }
                else -> {
                    openFileElement(element)
                }
            }
        }
        invalidateOptionsMenu()
    }

    /**
     * Resolution order:
     * 1. An explicit extension rule from FileOpenRules.
     * 2. The category app selected in "Open with".
     * 3. The built-in viewer.
     */
    protected fun openFileElement(element: ExplorerElement) {
        val path = element.fullPath
        when (FileOpenRules.resolveAction(sharedPrefs, path)) {
            FileOpenRules.OpenAction.EXTERNAL -> {
                openFileExternally(element)
            }
            FileOpenRules.OpenAction.INTERNAL -> {
                openInBuiltInViewerOrAsk(element)
            }
            FileOpenRules.OpenAction.ASK -> {
                val appPackage = OpenWithPreferences.configuredPackageForPath(
                    this,
                    sharedPrefs,
                    path,
                )
                if (appPackage != null) {
                    openFileExternally(element)
                } else {
                    openInBuiltInViewerOrAsk(element)
                }
            }
        }
    }

    private fun openFileExternally(element: ExplorerElement) {
        val appPackage = OpenWithPreferences.configuredPackageForPath(
            this,
            sharedPrefs,
            element.fullPath,
        )
        if (appPackage != null) {
            confirmOpenWithPackage(element.fullPath, element.stat.size, appPackage)
        } else {
            confirmOpenInAnotherApp(element.fullPath, element.stat.size)
        }
    }

    override fun onExplorerElementLongClick(position: Int): Boolean {
        invalidateOptionsMenu()
        return false
    }

    protected fun unselectAll(notifyChange: Boolean = true) {
        explorerAdapter.unSelectAll(notifyChange)
        invalidateOptionsMenu()
    }

    private fun applyFilterAndDisplay() {
        val filtered = if (searchQuery.isEmpty()) {
            allExplorerElements.toMutableList()
        } else {
            allExplorerElements.filter {
                it.isParentFolder || it.name.contains(searchQuery, ignoreCase = true)
            }.toMutableList()
        }
        ExplorerElement.sortBy(currentSortOrder, foldersFirst, filtered)
        explorerElements = filtered
        unselectAll(false)
        loader.isVisible = false
        recycler_view_explorer.isVisible = true
        textDirEmpty.isVisible = explorerElements.none { !it.isParentFolder }
        explorerAdapter.explorerElements = explorerElements
    }

    private suspend fun recursiveSetSize(directory: ExplorerElement) {
        yield()
        for (child in encryptedVolume.readDir(directory.fullPath) ?: return) {
            if (child.isDirectory) {
                recursiveSetSize(child)
            }
            directory.stat.size += child.stat.size
        }
    }

    private fun displayNumberOfElements(textView: TextView, stringIdSingular: Int, stringIdPlural: Int, count: Int) {
        with(textView) {
            visibility = if (count == 0) {
                View.GONE
            } else {
                text = if (count == 1) {
                    getString(stringIdSingular)
                } else {
                    getString(stringIdPlural, count)
                }
                View.VISIBLE
            }
        }
    }

    protected fun changeCurrentDirectory(path: String) {
        if (searchQuery.isNotEmpty()) {
            searchQuery = ""
            searchInput?.setText("")
        }
        currentDirectoryPath = path
        refreshCurrentDirectory {
            recycler_view_explorer.scrollToPosition(0)
        }
    }

    protected fun refreshCurrentDirectory(onDisplayed: (() -> Unit)? = null) {
        val previousJob = directoryRefreshJob
        directoryRefreshJob = lifecycleScope.launch {
            previousJob?.cancelAndJoin()
            recycler_view_explorer.isVisible = false
            loader.isVisible = true
            val loaded = encryptedVolume.readDir(currentDirectoryPath) ?: return@launch
            if (currentDirectoryPath != "/") {
                loaded.add(
                    0,
                    ExplorerElement("..", Stat.parentFolderStat(), parentPath = currentDirectoryPath)
                )
            }
            allExplorerElements = loaded
            displayNumberOfElements(numberOfFilesText, R.string.one_file, R.string.multiple_files, loaded.count { it.isRegularFile })
            displayNumberOfElements(numberOfFoldersText, R.string.one_folder, R.string.multiple_folders, loaded.count { it.isDirectory })
            var totalSize: Long = 0
            if (mapFolders) {
                withContext(Dispatchers.IO) {
                    for (element in loaded) {
                        if (element.isDirectory) {
                            recursiveSetSize(element)
                        }
                        totalSize += element.stat.size
                    }
                }
            } else {
                totalSize = loaded.filter { !it.isParentFolder }.sumOf { it.stat.size }
            }
            applyFilterAndDisplay()
            totalSizeText.text = getString(R.string.total_size, PathUtils.formatSize(totalSize))
            onDisplayed?.invoke()
        }
    }

    protected fun askLockVolume() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.warning)
            .setMessage(R.string.ask_lock_volume)
            .setPositiveButton(R.string.ok) { _, _ ->
                app.volumeManager.closeVolume(volumeId)
                TemporaryFileProvider.instance.wipe()
                finish()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    protected fun openSortDialog() {
        val binding = DialogSortBinding.inflate(layoutInflater)
        val descending = currentSortOrder.endsWith("_desc")
        val criterion = currentSortOrder.removeSuffix("_desc")
        binding.radioGroupSortCriterion.check(
            when (criterion) {
                "size" -> R.id.radio_sort_size
                "date" -> R.id.radio_sort_date
                "type" -> R.id.radio_sort_type
                else -> R.id.radio_sort_name
            }
        )
        binding.radioGroupSortDirection.check(
            if (descending) R.id.radio_sort_descending else R.id.radio_sort_ascending
        )

        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.sort_by)
            .setView(binding.root)
            .setPositiveButton(R.string.apply, null)
            .setNegativeButton(R.string.cancel, null)
            .create()

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val selectedCriterion = when (binding.radioGroupSortCriterion.checkedRadioButtonId) {
                    R.id.radio_sort_size -> "size"
                    R.id.radio_sort_date -> "date"
                    R.id.radio_sort_type -> "type"
                    else -> "name"
                }
                val selectedDescending =
                    binding.radioGroupSortDirection.checkedRadioButtonId == R.id.radio_sort_descending
                currentSortOrder = if (selectedDescending) {
                    "${selectedCriterion}_desc"
                } else {
                    selectedCriterion
                }
                sharedPrefs.edit()
                    .putString(Constants.SORT_ORDER_KEY, currentSortOrder)
                    .apply()
                if (directoryRefreshJob?.isActive != true) {
                    applyFilterAndDisplay()
                }
                dialog.dismiss()
            }
        }
        dialog.show()
    }

    private fun createFolder(folderName: String) {
        if (folderName.isEmpty()) {
            Toast.makeText(this, R.string.error_filename_empty, Toast.LENGTH_SHORT).show()
        } else {
            if (!encryptedVolume.mkdir(PathUtils.pathJoin(currentDirectoryPath, folderName))) {
                MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.error)
                    .setMessage(R.string.error_mkdir)
                    .setPositiveButton(R.string.ok, null)
                    .show()
            } else {
                refreshCurrentDirectory()
                invalidateOptionsMenu()
            }
        }
    }

    protected fun openDialogCreateFolder() {
        EditTextDialog(this, R.string.enter_folder_name)
            .onSubmit(::createFolder)
            .show()
    }

    protected fun checkPathOverwrite(items: List<OperationFile>, dstDirectoryPath: String, callback: (List<OperationFile>?) -> Unit) {
        val srcDirectoryPath = items[0].parentPath
        val dstPaths = HashSet<String>()
        for (i in items.indices) {
            if (items[i].dstPath == null) {
                items[i].dstPath = PathUtils.pathJoin(dstDirectoryPath, PathUtils.getRelativePath(srcDirectoryPath, items[i].srcPath))
            }
            val collision = items[i].dstPath in dstPaths
            if (items[i].overwriteConfirmed || !(collision || encryptedVolume.pathExists(items[i].dstPath!!))) {
                dstPaths.add(items[i].dstPath!!)
            } else {
                MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.warning)
                    .setMessage(
                        getString(
                            if (collision) {
                                R.string.file_collision_question
                            } else {
                                if (items[i].isDirectory) {
                                    R.string.dir_overwrite_question
                                } else {
                                    R.string.file_overwrite_question
                                }
                            },
                            items[i].dstPath
                        )
                    )
                    .setPositiveButton(R.string.yes) { _, _ ->
                        items[i].overwriteConfirmed = true
                        checkPathOverwrite(items, dstDirectoryPath, callback)
                    }
                    .setNegativeButton(R.string.no) { _, _ ->
                        EditTextDialog(this, R.string.enter_new_name)
                            .setSelectedText(items[i].name)
                            .onSubmit {
                                items[i].dstPath = PathUtils.pathJoin(dstDirectoryPath, PathUtils.getRelativePath(srcDirectoryPath, items[i].parentPath), it)
                                if (items[i].isDirectory) {
                                    for (j in items.indices) {
                                        if (PathUtils.isChildOf(items[j].srcPath, items[i].srcPath)) {
                                            items[j].dstPath = PathUtils.pathJoin(items[i].dstPath!!, PathUtils.getRelativePath(items[i].srcPath, items[j].srcPath))
                                        }
                                    }
                                }
                                checkPathOverwrite(items, dstDirectoryPath, callback)
                            }
                            .setOnCancelListener {
                                callback(null)
                            }.show()
                    }
                    .setOnCancelListener {
                        callback(null)
                    }
                    .show()
                return
            }
        }
        callback(items)
    }

    protected fun onTaskResult(
        result: TaskResult<out String?>,
        failedErrorMessage: Int,
        successMessage: Int = -1,
        onSuccess: (() -> Unit)? = null,
    ) {
        when (result.state) {
            TaskResult.State.SUCCESS -> {
                if (onSuccess == null) {
                    Toast.makeText(this, successMessage, Toast.LENGTH_SHORT).show()
                } else {
                    onSuccess()
                }
            }
            TaskResult.State.FAILED -> {
                MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.error)
                    .setMessage(getString(failedErrorMessage, result.failedItem))
                    .setPositiveButton(R.string.ok, null)
                    .show()
            }
            TaskResult.State.ERROR -> result.showErrorAlertDialog(this)
            TaskResult.State.CANCELLED -> {}
        }
    }

    protected fun importFilesFromUris(uris: List<Uri>, callback: () -> Unit) {
        val items = ArrayList<OperationFile>()
        for (uri in uris) {
            val fileName = PathUtils.getFilenameFromURI(this, uri)
            if (fileName == null) {
                MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.error)
                    .setMessage(getString(R.string.error_retrieving_filename, uri))
                    .setPositiveButton(R.string.ok, null)
                    .show()
                items.clear()
                break
            } else {
                items.add(OperationFile(PathUtils.pathJoin(currentDirectoryPath, fileName), Stat.S_IFREG))
            }
        }
        if (items.size > 0) {
            checkPathOverwrite(items, currentDirectoryPath) { checkedItems ->
                checkedItems?.let {
                    activityScope.launch {
                        val result = fileOperationService.importFilesFromUris(volumeId, checkedItems.map { it.dstPath!! }, uris)
                        onTaskResult(result, R.string.import_failed, onSuccess = callback)
                        refreshCurrentDirectory()
                    }
                }
            }
        }
    }

    private fun showRenameDialog(element: ExplorerElement, preselectedText: String) {
        EditTextDialog(this, R.string.rename_title)
            .setSelectedText(preselectedText)
            .onSubmit { newName ->
                if (newName.isEmpty()) {
                    Toast.makeText(this, R.string.error_filename_empty, Toast.LENGTH_SHORT).show()
                    showRenameDialog(element, element.name)
                    return@onSubmit
                }
                val dstPath = if (newName.startsWith("/")) {
                    newName
                } else {
                    PathUtils.pathJoin(currentDirectoryPath, newName)
                }
                val lastComponent = newName.substringAfterLast('/')
                if (lastComponent.isEmpty() || lastComponent == "." || lastComponent == "..") {
                    checkRenameOverwrite(element, newName, PathUtils.pathJoin(dstPath, element.name))
                } else {
                    checkRenameOverwrite(element, newName, dstPath)
                }
            }
            .show()
    }

    private fun askRenameOverwrite(messageResId: Int, dstPath: String, element: ExplorerElement, newName: String, onConfirm: () -> Unit) {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.warning)
            .setMessage(getString(messageResId, dstPath, element.name))
            .setPositiveButton(R.string.yes) { _, _ -> onConfirm() }
            .setNegativeButton(R.string.no) { _, _ -> showRenameDialog(element, newName) }
            .show()
    }

    private fun checkRenameOverwrite(element: ExplorerElement, newName: String, dstPath: String) {
        val attr = encryptedVolume.getAttr(dstPath)
        when {
            attr == null -> rename(element, dstPath)
            attr.type == Stat.S_IFDIR ->
                askRenameOverwrite(R.string.rename_into_dir_question, dstPath, element, newName) {
                    checkRenameOverwrite(element, newName, PathUtils.pathJoin(dstPath, element.name))
                }
            element.isDirectory -> {
                Toast.makeText(this, R.string.error_is_file, Toast.LENGTH_SHORT).show()
                showRenameDialog(element, newName)
            }
            else ->
                askRenameOverwrite(R.string.file_overwrite_question, dstPath, element, newName) {
                    rename(element, dstPath)
                }
        }
    }

    private fun rename(element: ExplorerElement, dstPath: String) {
        if (!encryptedVolume.rename(element.fullPath, dstPath)) {
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.error)
                .setMessage(getString(R.string.rename_failed, element.name))
                .setPositiveButton(R.string.ok, null)
                .show()
        } else {
            val normalizedPath = PathUtils.normalizePath(dstPath)
            app.volumeManager.evictImageCache(volumeId) { it == normalizedPath }
            refreshCurrentDirectory {
                invalidateOptionsMenu()
            }
        }
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menu.findItem(R.id.rename).isVisible = false
        menu.findItem(R.id.open_as)?.isVisible = false
        menu.findItem(R.id.external_open)?.isVisible = false
        val noItemSelected = explorerAdapter.selectedItems.isEmpty()
        menu.findItem(R.id.sort).isVisible = noItemSelected
        menu.findItem(R.id.lock).isVisible = noItemSelected
        menu.findItem(R.id.close).isVisible = noItemSelected
        supportActionBar?.setDisplayHomeAsUpEnabled(!noItemSelected)
        if (!noItemSelected) {
            if (explorerAdapter.selectedItems.size == 1) {
                menu.findItem(R.id.rename).isVisible = true
                if (explorerElements[explorerAdapter.selectedItems.first()].isRegularFile) {
                    menu.findItem(R.id.open_as)?.isVisible = true
                    menu.findItem(R.id.external_open)?.isVisible = true
                }
            }
        }
        return super.onCreateOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            android.R.id.home -> {
                unselectAll()
                true
            }
            R.id.sort -> {
                openSortDialog()
                true
            }
            R.id.rename -> {
                val explorerElement = explorerElements[explorerAdapter.selectedItems.first()]
                showRenameDialog(explorerElement, explorerElement.name)
                true
            }
            R.id.open_as -> {
                showOpenAsDialog(explorerElements[explorerAdapter.selectedItems.first()])
                true
            }
            R.id.external_open -> {
                val explorerElement = explorerElements[explorerAdapter.selectedItems.first()]
                confirmOpenInAnotherApp(explorerElement.fullPath, explorerElement.stat.size)
                true
            }
            R.id.close -> {
                finish()
                true
            }
            R.id.lock -> {
                askLockVolume()
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (!isChangingConfigurations) {
            activityScope.cancel()
        }
    }

    override fun onResume() {
        super.onResume()
        if (waitingForExternalApp || app.isStartingExternalApp) {
            waitingForExternalApp = false
            app.isStartingExternalApp = false
            TemporaryFileProvider.instance.wipe()
        }
        refreshCurrentDirectory()
    }
}
