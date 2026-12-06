package sushi.hardcore.droidfs.file_viewers

import android.annotation.SuppressLint
import android.system.OsConstants
import android.text.Editable
import android.text.TextWatcher
import android.view.Menu
import android.view.MenuItem
import android.view.MotionEvent
import android.view.ViewGroup
import android.widget.EditText
import android.widget.Toast
import androidx.activity.addCallback
import androidx.core.view.ViewCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.launch
import sushi.hardcore.droidfs.R
import java.io.File

class TextEditor : FileViewerActivity() {
    private lateinit var fileName: String
    private var editor: EditText? = null
    private var changedSinceLastSave = false
    private var suppressTextWatcher = false
    private var wordWrap = true
    private var backCallbackRegistered = false
    private var swipeDetectorDialogBlocked = false
    private lateinit var swipeDetector: ViewerSwipeDetector

    override fun getFileType(): String {
        return "text"
    }

    override fun viewFile() {
        swipeDetector = ViewerSwipeDetector(
            context = this,
            canSwipe = { _ ->
                // With word wrap off, the EditText scrolls horizontally: a horizontal
                // drag inside the editor must scroll the text, not change file.
                val ed = editor
                wordWrap && (ed == null || !ed.hasSelection())
            },
            onSwipeNext = { onNavigatePlaylist(true) },
            onSwipePrevious = { onNavigatePlaylist(false) },
        )
        loadCurrentTextFile()
        lifecycleScope.launch {
            createPlaylist()
            updateTitle()
            invalidateOptionsMenu()
        }
    }

    private fun updateTitle() {
        val pos = getPlaylistPositionLabel()
        val prefix = if (changedSinceLastSave) "*" else ""
        @SuppressLint("SetTextI18n")
        title = if (pos != null) "$prefix$fileName ($pos)" else "$prefix$fileName"
    }

    private fun loadCurrentTextFile() {
        val currentPath = fileViewerViewModel.filePath ?: return
        fileName = File(currentPath).name
        changedSinceLastSave = false
        updateTitle()
        // Release previous file text immediately before decrypting the next file
        editor?.let {
            suppressTextWatcher = true
            it.setText("")
            suppressTextWatcher = false
        }
        loadWholeFile(currentPath) { bytes ->
            try {
                val content = String(bytes)
                if (editor == null) {
                    loadLayout(content)
                } else {
                    suppressTextWatcher = true
                    editor?.setText(content)
                    suppressTextWatcher = false
                    changedSinceLastSave = false
                    updateTitle()
                }
                if (!backCallbackRegistered) {
                    backCallbackRegistered = true
                    onBackPressedDispatcher.addCallback(this) {
                        checkSaveBefore { goBackToExplorer() }
                    }
                }
            } catch (e: OutOfMemoryError) {
                MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.error)
                    .setMessage(R.string.outofmemoryerror_msg)
                    .setCancelable(false)
                    .setPositiveButton(R.string.ok) { _, _ -> goBackToExplorer() }
                    .show()
            }
        }
    }

    private fun loadLayout(fileContent: String) {
        if (wordWrap) {
            setContentView(R.layout.activity_text_editor_wrap)
        } else {
            setContentView(R.layout.activity_text_editor)
        }
        applyInsets()
        ViewCompat.requestApplyInsets(findViewById<ViewGroup>(android.R.id.content))
        setSupportActionBar(findViewById(R.id.toolbar))
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        val ed = findViewById<EditText>(R.id.text_editor)
        editor = ed
        suppressTextWatcher = true
        ed.setText(fileContent)
        suppressTextWatcher = false
        ed.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) {}
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                if (!suppressTextWatcher && !changedSinceLastSave) {
                    changedSinceLastSave = true
                    updateTitle()
                }
            }
        })
    }

    private fun save(): Boolean {
        val ed = editor ?: return false
        var success = false
        val content = ed.text.toString().toByteArray()
        val fileHandle = encryptedVolume.open(fileViewerViewModel.filePath!!, OsConstants.O_WRONLY)
        if (fileHandle != -1L) {
            var offset: Long = 0
            while (offset < content.size && encryptedVolume.write(fileHandle, offset, content, offset, content.size.toLong()).also { offset += it } > 0) {}
            if (offset == content.size.toLong()) {
                success = encryptedVolume.truncate(fileHandle, offset)
            }
            encryptedVolume.closeFile(fileHandle)
        }
        if (success) {
            changedSinceLastSave = false
            updateTitle()
            Toast.makeText(this, getString(R.string.file_saved), Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(this, getString(R.string.save_failed), Toast.LENGTH_SHORT).show()
        }
        return success
    }

    private fun checkSaveBefore(proceed: () -> Unit) {
        if (changedSinceLastSave) {
            swipeDetector.setDialogActive(true)
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.warning)
                .setMessage(R.string.ask_save)
                .setPositiveButton(R.string.save) { _, _ ->
                    if (save()) {
                        proceed()
                    }
                }
                .setNegativeButton(R.string.discard) { _, _ ->
                    changedSinceLastSave = false
                    proceed()
                }
                .setNeutralButton(R.string.cancel, null)
                .setOnDismissListener {
                    // also covers the neutral "cancel" button, where proceed() is never called
                    swipeDetector.setDialogActive(false)
                    swipeDetectorDialogBlocked = false
                }
                .show()
        } else {
            proceed()
        }
    }

    override fun onNavigatePlaylist(forward: Boolean) {
        // Rapid swipes while a "save?" dialog is already visible must not stack
        // a second dialog (the detector also blocks swipes, this is defense in depth).
        if (changedSinceLastSave) {
            if (!swipeDetectorDialogBlocked) {
                swipeDetectorDialogBlocked = true
                checkSaveBefore { swipeDetectorDialogBlocked = false; navigateNow(forward) }
            }
        } else {
            navigateNow(forward)
        }
    }

    private fun navigateNow(forward: Boolean) {
        lifecycleScope.launch {
            if (playlistNext(forward)) {
                loadCurrentTextFile()
                invalidateOptionsMenu()
            }
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (::swipeDetector.isInitialized) {
            swipeDetector.onTouchEvent(ev)
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.text_editor, menu)
        menu.findItem(R.id.word_wrap).isChecked = wordWrap
        addPlaylistNavMenuItems(menu)
        addOpenInAnotherAppMenuItem(menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            android.R.id.home -> {
                checkSaveBefore { goBackToExplorer() }
            }
            R.id.menu_save -> {
                save()
            }
            R.id.word_wrap -> {
                wordWrap = !item.isChecked
                loadLayout(editor?.text?.toString().orEmpty())
                invalidateOptionsMenu()
            }
            R.id.external_open -> {
                confirmOpenInAnotherApp()
            }
            else -> return super.onOptionsItemSelected(item)
        }
        return true
    }
}
