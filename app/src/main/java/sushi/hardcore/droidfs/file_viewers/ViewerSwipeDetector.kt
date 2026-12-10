package sushi.hardcore.droidfs.file_viewers

import android.content.Context
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs

/**
 * Lightweight horizontal swipe detector for viewers (PDF, Text, Audio) that avoids
 * interfering with vertical scrolling or multi-touch pinch-to-zoom gestures.
 */
class ViewerSwipeDetector(
    context: Context,
    private val canSwipe: (MotionEvent) -> Boolean = { true },
    private val onSwipeNext: () -> Unit,
    private val onSwipePrevious: () -> Unit,
) {
    /** True while a "save changes?"-style dialog is being shown, to avoid stacked dialogs on rapid swipes. */
    private var dialogActive = false

    /** Called by the host to temporarily block swipes while a modal dialog is visible. */
    fun setDialogActive(active: Boolean) {
        dialogActive = active
        if (active) tracking = false
    }

    companion object {
        /** Returns true if the event's coordinates fall inside the view's on-screen bounds. */
        fun isEventInsideView(ev: MotionEvent, view: View): Boolean {
            val location = IntArray(2)
            view.getLocationOnScreen(location)
            return ev.rawX >= location[0] && ev.rawX < location[0] + view.width &&
                ev.rawY >= location[1] && ev.rawY < location[1] + view.height
        }
    }
    private val minDistancePx = 80f * context.resources.displayMetrics.density
    private var downX = 0f
    private var downY = 0f
    private var tracking = false
    private var multiTouchDetected = false

    fun onTouchEvent(ev: MotionEvent) {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x
                downY = ev.y
                tracking = !dialogActive && canSwipe(ev)
                multiTouchDetected = false
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                // Pinch-zoom or multi-finger gesture: abort swipe tracking
                multiTouchDetected = true
                tracking = false
            }
            MotionEvent.ACTION_UP -> {
                if (tracking && !multiTouchDetected && canSwipe(ev)) {
                    val dx = ev.x - downX
                    val dy = ev.y - downY
                    if (abs(dx) >= minDistancePx && abs(dx) > abs(dy) * 2.2f) {
                        if (dx < 0) {
                            onSwipeNext()
                        } else {
                            onSwipePrevious()
                        }
                    }
                }
                tracking = false
            }
            MotionEvent.ACTION_CANCEL -> {
                tracking = false
            }
        }
    }
}
