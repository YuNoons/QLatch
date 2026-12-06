package sushi.hardcore.droidfs.file_viewers

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import android.view.MotionEvent
import androidx.media3.exoplayer.ExoPlayer
import sushi.hardcore.droidfs.databinding.ActivityAudioPlayerBinding

@OptIn(UnstableApi::class)
class AudioPlayer: MediaPlayer() {
    private lateinit var binding: ActivityAudioPlayerBinding
    private lateinit var swipeDetector: ViewerSwipeDetector

    override fun viewFile() {
        binding = ActivityAudioPlayerBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.openExternalButton.setOnClickListener {
            confirmOpenInAnotherApp()
        }
        swipeDetector = ViewerSwipeDetector(
            context = this,
            // Swiping must not fire while the user drags the seek bar or
            // starts a gesture on the player controls / buttons: those are
            // horizontal drags that belong to the controls, not to track navigation.
            canSwipe = { ev ->
                !ViewerSwipeDetector.isEventInsideView(ev, binding.audioController) &&
                    !ViewerSwipeDetector.isEventInsideView(ev, binding.openExternalButton)
            },
            onSwipeNext = { skipToNextMediaItem() },
            onSwipePrevious = { skipToPreviousMediaItem() },
        )
        super.viewFile()
    }

    override fun getFileType(): String {
        return "audio"
    }

    override fun bindPlayer(player: ExoPlayer) {
        binding.audioController.player = player
    }

    override fun onNewFileName(fileName: String) {
        val pos = getPlaylistPositionLabel()
        binding.musicTitle.text = if (pos != null) "$fileName ($pos)" else fileName
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (::swipeDetector.isInitialized) {
            swipeDetector.onTouchEvent(ev)
        }
        return super.dispatchTouchEvent(ev)
    }
}