package sushi.hardcore.droidfs

import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.text.format.Formatter
import android.util.Log
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import androidx.preference.PreferenceManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Self-update support: checks the latest GitHub release, downloads its APK and
 * opens the system package installer.
 */
object UpdateManager {
    private const val TAG = "UpdateManager"

    private data class ReleaseInfo(
        val version: String,
        val tag: String,
        val notes: String,
        val apkUrl: String?,
        val apkSize: Long,
        val apkName: String?,
        val versionCode: Int?,
    )

    private data class AssetInfo(
        val name: String,
        val url: String,
        val size: Long,
    )

    private var checkJob: Job? = null
    private var downloadJob: Job? = null
    private var pendingApk: File? = null

    fun maybeAutoCheck(activity: BaseActivity) {
        if (!UpdateConfig.isConfigured()) return
        val prefs = PreferenceManager.getDefaultSharedPreferences(activity)
        if (!prefs.getBoolean(UpdateConfig.PREF_AUTO_CHECK, false)) return
        val lastCheck = prefs.getLong(UpdateConfig.PREF_LAST_CHECK, 0L)
        if (System.currentTimeMillis() - lastCheck < UpdateConfig.AUTO_CHECK_INTERVAL_MS) return
        checkForUpdates(activity, manual = false)
    }

    fun checkForUpdates(activity: BaseActivity, manual: Boolean) {
        if (checkJob?.isActive == true) return
        if (!UpdateConfig.isConfigured()) {
            if (manual) {
                showMessage(activity, activity.getString(R.string.update_repo_not_configured))
            }
            return
        }
        if (manual) {
            Toast.makeText(activity, R.string.checking_updates, Toast.LENGTH_SHORT).show()
        }
        checkJob = activity.lifecycleScope.launch {
            try {
                val release = withContext(Dispatchers.IO) { fetchLatestRelease() }
                PreferenceManager.getDefaultSharedPreferences(activity)
                    .edit()
                    .putLong(UpdateConfig.PREF_LAST_CHECK, System.currentTimeMillis())
                    .apply()

                if (!isReleaseNewer(release, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE)) {
                    if (manual) {
                        Toast.makeText(
                            activity,
                            activity.getString(R.string.up_to_date, BuildConfig.VERSION_NAME),
                            Toast.LENGTH_LONG
                        ).show()
                    }
                    return@launch
                }
                if (release.apkUrl == null) {
                    if (manual) {
                        showMessage(activity, activity.getString(R.string.update_no_apk_asset))
                    }
                    return@launch
                }
                if (!activity.isFinishing && !activity.isDestroyed) {
                    showUpdateDialog(activity, release)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Failed to check updates", e)
                if (manual) {
                    showMessage(
                        activity,
                        activity.getString(
                            R.string.update_check_failed,
                            e.message ?: e.javaClass.simpleName
                        )
                    )
                }
            } finally {
                checkJob = null
            }
        }
    }

    private fun showUpdateDialog(activity: BaseActivity, release: ReleaseInfo) {
        val message = buildString {
            append(
                activity.getString(
                    R.string.update_available_message,
                    release.version,
                    BuildConfig.VERSION_NAME,
                    BuildConfig.VERSION_CODE
                )
            )
            if (release.notes.isNotBlank()) {
                append("\n\n")
                append(release.notes.take(1200))
            }
        }
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.update_available_title)
            .setMessage(message)
            .setPositiveButton(R.string.download_and_install) { _, _ ->
                startDownload(activity, release)
            }
            .setNegativeButton(R.string.later, null)
            .show()
    }

    private fun startDownload(activity: BaseActivity, release: ReleaseInfo) {
        if (downloadJob?.isActive == true) return
        val apkUrl = release.apkUrl ?: run {
            showMessage(activity, activity.getString(R.string.update_no_apk_asset))
            return
        }

        val view = activity.layoutInflater.inflate(R.layout.dialog_update_progress, null, false)
        val progressBar = view.findViewById<ProgressBar>(R.id.update_progress_bar)
        val progressText = view.findViewById<TextView>(R.id.text_update_progress)
        progressBar.isIndeterminate = release.apkSize <= 0
        progressText.text = activity.getString(R.string.update_download_starting)

        val dialog = MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.update_downloading)
            .setView(view)
            .setNegativeButton(R.string.cancel, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.setOnClickListener {
                downloadJob?.cancel()
                dialog.dismiss()
            }
        }
        dialog.setOnCancelListener { downloadJob?.cancel() }
        dialog.show()

        val updatesDir = File(activity.cacheDir, "updates")
        if (!updatesDir.exists() && !updatesDir.mkdirs()) {
            dialog.dismiss()
            showMessage(activity, activity.getString(R.string.update_download_failed, "cache"))
            return
        }
        val safeVersion = release.version.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val partFile = File(updatesDir, "QLatch-$safeVersion.apk.part")
        val apkFile = File(updatesDir, "QLatch-$safeVersion.apk")
        if (partFile.exists()) partFile.delete()

        downloadJob = activity.lifecycleScope.launch {
            var completed = false
            try {
                withContext(Dispatchers.IO) {
                    downloadFile(apkUrl, partFile, release.apkSize) { percent, downloaded, total ->
                        activity.runOnUiThread {
                            if (total > 0) {
                                progressBar.isIndeterminate = false
                                progressBar.progress = percent
                                progressText.text = activity.getString(
                                    R.string.update_download_progress,
                                    percent,
                                    Formatter.formatShortFileSize(activity, downloaded),
                                    Formatter.formatShortFileSize(activity, total)
                                )
                            } else {
                                progressBar.isIndeterminate = true
                                progressText.text = activity.getString(
                                    R.string.update_downloaded_size,
                                    Formatter.formatShortFileSize(activity, downloaded)
                                )
                            }
                        }
                    }
                }
                if (!partFile.exists() || partFile.length() == 0L) {
                    throw IOException("Downloaded file is empty")
                }
                if (apkFile.exists()) apkFile.delete()
                if (!partFile.renameTo(apkFile)) {
                    partFile.copyTo(apkFile, overwrite = true)
                    partFile.delete()
                }
                val verifyError = withContext(Dispatchers.IO) {
                    verifyDownloadedApk(activity, apkFile)
                }
                if (verifyError != null) {
                    apkFile.delete()
                    dialog.dismiss()
                    showMessage(activity, verifyError)
                    return@launch
                }
                completed = true
                dialog.dismiss()
                installApk(activity, apkFile)
            } catch (e: CancellationException) {
                dialog.dismiss()
                if (partFile.exists()) partFile.delete()
                throw e
            } catch (e: Exception) {
                dialog.dismiss()
                if (partFile.exists()) partFile.delete()
                showMessage(
                    activity,
                    activity.getString(
                        R.string.update_download_failed,
                        e.message ?: e.javaClass.simpleName
                    )
                )
            } finally {
                if (!completed && partFile.exists()) partFile.delete()
                downloadJob = null
            }
        }
    }

    private suspend fun downloadFile(
        urlString: String,
        target: File,
        expectedSize: Long,
        onProgress: (percent: Int, downloaded: Long, total: Long) -> Unit,
    ) {
        val url = URL(urlString)
        if (!url.protocol.equals("https", ignoreCase = true)) {
            throw IOException("Only HTTPS downloads are allowed")
        }
        val connection = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = UpdateConfig.REQUEST_TIMEOUT_MS
            readTimeout = UpdateConfig.REQUEST_TIMEOUT_MS
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", UpdateConfig.USER_AGENT)
            setRequestProperty("Accept", "application/octet-stream")
            setRequestProperty("Accept-Encoding", "identity")
        }
        try {
            val code = connection.responseCode
            if (code !in 200..299) {
                throw IOException("HTTP $code")
            }
            val total = connection.contentLength.toLong().takeIf { it > 0 } ?: expectedSize
            var downloaded = 0L
            var lastPercent = -1
            connection.inputStream.use { input ->
                FileOutputStream(target).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        downloaded += read
                        val percent = if (total > 0) {
                            ((downloaded * 100) / total).toInt().coerceIn(0, 100)
                        } else {
                            -1
                        }
                        if (percent != lastPercent) {
                            lastPercent = percent
                            onProgress(percent, downloaded, total)
                        }
                    }
                    output.flush()
                }
            }
            if (total > 0 && downloaded < total) {
                throw IOException("Incomplete download")
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun verifyDownloadedApk(activity: BaseActivity, apkFile: File): String? {
        val packageManager = activity.packageManager
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            @Suppress("DEPRECATION")
            PackageManager.GET_SIGNATURES
        }
        val archive = try {
            packageManager.getPackageArchiveInfo(apkFile.absolutePath, flags)
        } catch (e: Exception) {
            null
        } ?: return activity.getString(
            R.string.update_apk_verify_failed,
            "package info",
        )
        if (archive.packageName != activity.packageName) {
            return activity.getString(
                R.string.update_apk_wrong_package,
                archive.packageName ?: "?",
            )
        }
        val archiveCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            archive.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            archive.versionCode.toLong()
        }
        if (archiveCode < BuildConfig.VERSION_CODE) {
            return activity.getString(
                R.string.update_apk_older,
                archiveCode,
                BuildConfig.VERSION_CODE,
            )
        }
        val archiveSignature = firstSignature(archive)
            ?: return activity.getString(R.string.update_apk_verify_failed, "signature")
        val installed = try {
            packageManager.getPackageInfo(activity.packageName, flags)
        } catch (e: Exception) {
            null
        } ?: return activity.getString(R.string.update_apk_verify_failed, "installed package")
        val installedSignature = firstSignature(installed)
            ?: return activity.getString(R.string.update_apk_verify_failed, "signature")
        if (!archiveSignature.contentEquals(installedSignature)) {
            return activity.getString(R.string.update_apk_signature_mismatch)
        }
        return null
    }

    private fun firstSignature(info: PackageInfo): ByteArray? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signingInfo = info.signingInfo ?: return null
            return (signingInfo.apkContentsSigners.firstOrNull()
                ?: signingInfo.signingCertificateHistory.firstOrNull())?.toByteArray()
        }
        @Suppress("DEPRECATION")
        return info.signatures?.firstOrNull()?.toByteArray()
    }

    private fun installApk(activity: BaseActivity, apkFile: File) {
        if (!apkFile.exists()) {
            showMessage(activity, activity.getString(R.string.update_install_failed, "file not found"))
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !activity.packageManager.canRequestPackageInstalls()
        ) {
            pendingApk = apkFile
            showInstallPermissionDialog(activity)
            return
        }
        openInstaller(activity, apkFile)
    }

    fun installPendingIfAllowed(activity: BaseActivity) {
        val apkFile = pendingApk ?: return
        if (!apkFile.exists()) {
            pendingApk = null
            return
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
            activity.packageManager.canRequestPackageInstalls()
        ) {
            pendingApk = null
            MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.update_install_ready_title)
                .setMessage(R.string.update_install_ready_message)
                .setPositiveButton(R.string.install) { _, _ -> openInstaller(activity, apkFile) }
                .setNegativeButton(R.string.cancel) { _, _ -> apkFile.delete() }
                .show()
        }
    }

    private fun showInstallPermissionDialog(activity: BaseActivity) {
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.update_install_permission_title)
            .setMessage(R.string.update_install_permission_message)
            .setPositiveButton(R.string.open_settings) { _, _ ->
                try {
                    activity.startActivity(
                        Intent(
                            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:${activity.packageName}")
                        )
                    )
                } catch (_: ActivityNotFoundException) {
                    try {
                        activity.startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS))
                    } catch (e: Exception) {
                        Toast.makeText(
                            activity,
                            activity.getString(
                                R.string.update_install_failed,
                                e.message ?: e.javaClass.simpleName
                            ),
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            }
            .setNegativeButton(R.string.cancel) { _, _ ->
                pendingApk?.delete()
                pendingApk = null
            }
            .show()
    }

    private fun openInstaller(activity: BaseActivity, apkFile: File) {
        try {
            val uri = FileProvider.getUriForFile(
                activity,
                "${activity.packageName}.file_provider",
                apkFile
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            activity.startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            showMessage(
                activity,
                activity.getString(
                    R.string.update_install_failed,
                    e.message ?: "no package installer"
                )
            )
        } catch (e: Exception) {
            showMessage(
                activity,
                activity.getString(
                    R.string.update_install_failed,
                    e.message ?: e.javaClass.simpleName
                )
            )
        }
    }

    private fun fetchLatestRelease(): ReleaseInfo {
        val connection = (URL(UpdateConfig.LATEST_RELEASE_API).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = UpdateConfig.REQUEST_TIMEOUT_MS
            readTimeout = UpdateConfig.REQUEST_TIMEOUT_MS
            instanceFollowRedirects = true
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", UpdateConfig.USER_AGENT)
            setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
        }
        try {
            val code = connection.responseCode
            val body = (if (code in 200..299) connection.inputStream else connection.errorStream)
                ?.bufferedReader()
                ?.use { it.readText() }
                ?: ""
            if (code !in 200..299) {
                throw IOException("GitHub API HTTP $code")
            }
            val json = JSONObject(body)
            val tag = json.optString("tag_name").ifBlank { json.optString("name") }
            val version = tag.trim().removePrefix("v").removePrefix("V")
            if (version.isBlank()) throw IOException("Empty release version")

            val apkAssets = ArrayList<AssetInfo>()
            val assets = json.optJSONArray("assets")
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val asset = assets.optJSONObject(i) ?: continue
                    val name = asset.optString("name")
                    val url = asset.optString("browser_download_url")
                    if (name.endsWith(".apk", ignoreCase = true) && url.startsWith("https://")) {
                        apkAssets.add(AssetInfo(name, url, asset.optLong("size", -1L)))
                    }
                }
            }
            val preferred = apkAssets.firstOrNull {
                it.name.contains("arm64-v8a", ignoreCase = true)
            } ?: apkAssets.firstOrNull {
                it.name.contains("universal", ignoreCase = true)
            } ?: apkAssets.firstOrNull()

            return ReleaseInfo(
                version = version,
                tag = tag,
                notes = json.optString("body").trim(),
                apkUrl = preferred?.url,
                apkSize = preferred?.size ?: -1L,
                apkName = preferred?.name,
                versionCode = parseVersionCodeFromName(preferred?.name),
            )
        } finally {
            connection.disconnect()
        }
    }

    private fun isReleaseNewer(
        release: ReleaseInfo,
        currentVersion: String,
        currentVersionCode: Int,
    ): Boolean {
        val versionComparison = compareVersions(release.version, currentVersion)
        if (versionComparison != 0) {
            return versionComparison > 0
        }
        val releaseCode = release.versionCode ?: return false
        return releaseCode > currentVersionCode
    }

    private fun compareVersions(latest: String, current: String): Int {
        val latestParts = versionParts(latest)
        val currentParts = versionParts(current)
        if (latestParts.isEmpty() || currentParts.isEmpty()) return 0
        val count = maxOf(latestParts.size, currentParts.size)
        for (i in 0 until count) {
            val latestPart = latestParts.getOrElse(i) { 0 }
            val currentPart = currentParts.getOrElse(i) { 0 }
            if (latestPart != currentPart) {
                return if (latestPart > currentPart) 1 else -1
            }
        }
        return 0
    }

    internal fun isVersionNewer(latest: String, current: String): Boolean {
        return compareVersions(latest, current) > 0
    }

    private fun parseVersionCodeFromName(assetName: String?): Int? {
        if (assetName.isNullOrBlank()) return null
        val match = Regex("(?i)(?:code|build|vc)[-_]?(\\d+)").find(assetName)
        return match?.groupValues?.getOrNull(1)?.toIntOrNull()
    }

    private fun versionParts(value: String): List<Int> {
        val cleaned = value.trim()
            .removePrefix("v")
            .removePrefix("V")
            .substringBefore('-')
            .substringBefore('+')
        return Regex("\\d+").findAll(cleaned)
            .mapNotNull { it.value.toIntOrNull() }
            .toList()
    }

    private fun showMessage(activity: BaseActivity, message: String) {
        if (activity.isFinishing || activity.isDestroyed) return
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.error)
            .setMessage(message)
            .setPositiveButton(R.string.ok, null)
            .show()
    }
}
