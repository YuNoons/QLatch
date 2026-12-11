package sushi.hardcore.droidfs

import android.util.Log
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import sushi.hardcore.droidfs.databinding.DialogLoadingBinding

abstract class LoadingTask<T>(val activity: FragmentActivity, loadingMessageResId: Int) {
    private val dialogLoading = MaterialAlertDialogBuilder(activity)
        .setView(
            DialogLoadingBinding.inflate(activity.layoutInflater).apply {
                textMessage.text = activity.getString(loadingMessageResId)
            }.root
        )
        .setTitle(R.string.loading)
        .setCancelable(false)
        .create()

    abstract suspend fun doTask(): T

    fun startTask(scope: CoroutineScope, onDone: (T) -> Unit) {
        startTask(scope, onDone, null)
    }

    fun startTask(
        scope: CoroutineScope,
        onDone: (T) -> Unit,
        onFinally: (() -> Unit)?,
    ) {
        // The activity may already be gone when a caller starts a task from a
        // delayed callback or a rotated screen. Never create/show a dialog then.
        if (activity.isFinishing || activity.isDestroyed) {
            onFinally?.invoke()
            return
        }
        dialogLoading.show()
        scope.launch {
            var completed = false
            var result: T? = null
            try {
                result = withContext(Dispatchers.IO) {
                    doTask()
                }
                completed = true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("LoadingTask", "Task failed", e)
                if (activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) &&
                    !activity.isFinishing &&
                    !activity.isDestroyed
                ) {
                    MaterialAlertDialogBuilder(activity)
                        .setTitle(R.string.error)
                        .setMessage(
                            activity.getString(
                                R.string.unexpected_error_msg,
                                e.message ?: e.javaClass.simpleName,
                            )
                        )
                        .setPositiveButton(R.string.ok, null)
                        .show()
                }
            } finally {
                if (dialogLoading.isShowing) {
                    runCatching { dialogLoading.dismiss() }
                }
                runCatching { onFinally?.invoke() }
            }
            if (completed && !activity.isFinishing && !activity.isDestroyed) {
                @Suppress("UNCHECKED_CAST")
                onDone(result as T)
            }
        }
    }
}
