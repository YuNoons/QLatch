package sushi.hardcore.droidfs.file_viewers

import android.view.Menu
import android.view.MenuItem
import android.view.MotionEvent
import androidx.lifecycle.lifecycleScope
import app.grapheneos.pdfviewer.PdfViewer
import kotlinx.coroutines.launch
import java.io.ByteArrayInputStream
import java.io.File

class PdfViewer : FileViewerActivity() {
    init {
        applyCustomTheme = false
    }

    private lateinit var pdfViewer: PdfViewer
    private lateinit var swipeDetector: ViewerSwipeDetector

    override fun getFileType(): String {
        return "pdf"
    }

    override fun viewFile() {
        pdfViewer = PdfViewer(this)
        swipeDetector = ViewerSwipeDetector(
            context = this,
            onSwipeNext = { onNavigatePlaylist(true) },
            onSwipePrevious = { onNavigatePlaylist(false) },
        )
        loadCurrentPdf()
        lifecycleScope.launch {
            createPlaylist()
            updateTitleWithPosition()
            invalidateOptionsMenu()
        }
    }

    private fun updateTitleWithPosition() {
        val fileName = File(fileViewerViewModel.filePath!!).name
        val pos = getPlaylistPositionLabel()
        title = if (pos != null) "$fileName ($pos)" else fileName
    }

    private fun loadCurrentPdf() {
        val currentPath = fileViewerViewModel.filePath ?: return
        val fileName = File(currentPath).name
        updateTitleWithPosition()
        val fileSize = encryptedVolume.getAttr(currentPath)?.size
        loadWholeFile(currentPath, fileSize) { bytes ->
            pdfViewer.loadPdf(ByteArrayInputStream(bytes), fileName, fileSize)
        }
    }

    override fun onNavigatePlaylist(forward: Boolean) {
        lifecycleScope.launch {
            if (playlistNext(forward)) {
                loadCurrentPdf()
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
        pdfViewer.onCreateOptionMenu(menu)
        addPlaylistNavMenuItems(menu)
        addOpenInAnotherAppMenuItem(menu)
        return super.onCreateOptionsMenu(menu)
    }

    override fun onResume() {
        super.onResume()
        pdfViewer.onResume()
    }

    override fun onDestroy() {
        super.onDestroy()
        pdfViewer.onDestroy()
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        return pdfViewer.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return pdfViewer.onOptionsItemSelected(item) || super.onOptionsItemSelected(item)
    }
}
