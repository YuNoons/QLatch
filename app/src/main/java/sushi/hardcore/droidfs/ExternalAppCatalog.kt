package sushi.hardcore.droidfs

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import sushi.hardcore.droidfs.util.MimeTypeUtils
import java.util.Locale

/**
 * Installed applications which can open a given MIME type.
 * Used by the per-format "Open with" rule editor.
 */
object ExternalAppCatalog {
    data class AppOption(val packageName: String, val label: String)

    fun queryAppsForExtension(context: Context, extension: String): List<AppOption> {
        val mimeType = MimeTypeUtils.fromFileName("file.$extension", "*/*")
        return queryAppsForMime(context, mimeType)
    }

    fun queryAppsForExtensions(context: Context, extensions: List<String>): List<AppOption> {
        val found = LinkedHashMap<String, AppOption>()
        for (extension in extensions) {
            for (app in queryAppsForExtension(context, extension)) {
                if (!found.containsKey(app.packageName)) {
                    found[app.packageName] = app
                }
            }
        }
        return found.values.sortedBy { it.label.lowercase(Locale.getDefault()) }
    }

    fun queryAppsForMime(context: Context, mimeType: String): List<AppOption> {
        val packageManager = context.packageManager
        val ownPackages = setOf(
            context.packageName,
            context.packageName.removeSuffix(".debug"),
        )
        val found = LinkedHashMap<String, AppOption>()
        val intent = Intent(Intent.ACTION_VIEW).setType(mimeType)
        for (activity in packageManager.queryIntentActivities(intent, 0)) {
            val packageName = activity.activityInfo?.packageName ?: continue
            if (packageName in ownPackages) continue
            if (found.containsKey(packageName)) continue
            val label = activity.loadLabel(packageManager).toString()
                .ifBlank { packageName }
            found[packageName] = AppOption(packageName, label)
        }
        return found.values.sortedBy { it.label.lowercase(Locale.getDefault()) }
    }

    fun appLabel(context: Context, packageName: String): String? {
        return try {
            val packageManager = context.packageManager
            val info = packageManager.getApplicationInfo(packageName, 0)
            packageManager.getApplicationLabel(info).toString()
        } catch (_: PackageManager.NameNotFoundException) {
            null
        }
    }

    fun isInstalled(context: Context, packageName: String): Boolean {
        return try {
            context.packageManager.getApplicationInfo(packageName, 0)
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }
    }
}
