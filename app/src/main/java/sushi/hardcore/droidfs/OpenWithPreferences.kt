package sushi.hardcore.droidfs

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import androidx.annotation.StringRes
import java.util.Locale

/**
 * Per-category default application for opening files.
 *
 * A category setting is used when there is no explicit per-extension rule
 * from [FileOpenRules]. A saved app package is checked again before use, so an
 * uninstalled app falls back to the built-in viewer.
 */
object OpenWithPreferences {
    const val INTERNAL = "internal"

    enum class Category(
        val prefsKey: String,
        val mimeTypes: List<String>,
        @StringRes val labelRes: Int,
    ) {
        IMAGE("open_with_image", listOf("image/*"), R.string.open_with_images),
        VIDEO("open_with_video", listOf("video/*"), R.string.open_with_videos),
        AUDIO("open_with_audio", listOf("audio/*"), R.string.open_with_audio),
        PDF("open_with_pdf", listOf("application/pdf"), R.string.open_with_pdf),
        TEXT("open_with_text", listOf("text/plain", "text/*"), R.string.open_with_text),
    }

    data class AppOption(val packageName: String, val label: String)

    fun categoryFor(path: String): Category? {
        return when {
            FileTypes.isImage(path) -> Category.IMAGE
            FileTypes.isVideo(path) -> Category.VIDEO
            FileTypes.isAudio(path) -> Category.AUDIO
            FileTypes.isPDF(path) -> Category.PDF
            FileTypes.isText(path) -> Category.TEXT
            else -> null
        }
    }

    fun configuredPackage(
        context: Context,
        prefs: SharedPreferences,
        category: Category,
    ): String? {
        val packageName = prefs.getString(category.prefsKey, INTERNAL) ?: return null
        if (packageName == INTERNAL) return null
        return if (isInstalled(context, packageName)) packageName else null
    }

    fun configuredPackageForPath(
        context: Context,
        prefs: SharedPreferences,
        path: String,
    ): String? {
        val category = categoryFor(path) ?: return null
        return configuredPackage(context, prefs, category)
    }

    fun choiceLabel(
        context: Context,
        prefs: SharedPreferences,
        category: Category,
    ): String {
        val packageName = configuredPackage(context, prefs, category)
        return if (packageName == null) {
            context.getString(R.string.open_with_builtin)
        } else {
            appLabel(context, packageName) ?: context.getString(R.string.open_with_builtin)
        }
    }

    fun buildSummary(context: Context, prefs: SharedPreferences): String {
        val configuredCount = Category.entries.count { category ->
            configuredPackage(context, prefs, category) != null
        }
        return if (configuredCount == 0) {
            context.getString(R.string.open_with_summary_default)
        } else {
            context.getString(R.string.open_with_summary_count, configuredCount)
        }
    }

    fun queryApps(context: Context, category: Category): List<AppOption> {
        val packageManager = context.packageManager
        val ownPackages = setOf(
            context.packageName,
            context.packageName.removeSuffix(".debug"),
        )
        val found = LinkedHashMap<String, AppOption>()
        for (mimeType in category.mimeTypes) {
            val intent = Intent(Intent.ACTION_VIEW).setType(mimeType)
            val activities = packageManager.queryIntentActivities(intent, 0)
            for (activity in activities) {
                val packageName = activity.activityInfo?.packageName ?: continue
                if (packageName in ownPackages) continue
                if (found.containsKey(packageName)) continue
                val label = activity.loadLabel(packageManager).toString()
                    .ifBlank { packageName }
                found[packageName] = AppOption(packageName, label)
            }
        }
        return found.values.sortedBy { it.label.lowercase(Locale.getDefault()) }
    }

    fun isInstalled(context: Context, packageName: String): Boolean {
        return try {
            context.packageManager.getApplicationInfo(packageName, 0)
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }
    }

    private fun appLabel(context: Context, packageName: String): String? {
        return try {
            val packageManager = context.packageManager
            val info = packageManager.getApplicationInfo(packageName, 0)
            packageManager.getApplicationLabel(info).toString()
        } catch (_: PackageManager.NameNotFoundException) {
            null
        }
    }
}
