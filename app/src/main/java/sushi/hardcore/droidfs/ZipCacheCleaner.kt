package sushi.hardcore.droidfs

import android.content.Context
import java.io.File
import java.util.concurrent.TimeUnit

/** Cleans temporary ZIP exports/imports without touching other app cache files. */
object ZipCacheCleaner {
    private const val EXPORT_DIR = "zip_export"
    private const val IMPORT_DIR = "zip_import"
    private val MAX_AGE_MS = TimeUnit.MINUTES.toMillis(30)

    fun cleanup(context: Context) {
        val now = System.currentTimeMillis()
        for (name in listOf(EXPORT_DIR, IMPORT_DIR)) {
            val dir = File(context.cacheDir, name)
            dir.listFiles()?.forEach { file ->
                if (file.name.endsWith(".tmp") || now - file.lastModified() > MAX_AGE_MS) {
                    runCatching { file.deleteRecursively() }
                }
            }
        }
    }

    fun clear(context: Context) {
        for (name in listOf(EXPORT_DIR, IMPORT_DIR, "shared_volumes")) {
            runCatching { File(context.cacheDir, name).deleteRecursively() }
        }
    }

    fun exportDir(context: Context): File {
        return File(context.cacheDir, EXPORT_DIR).apply { mkdirs() }
    }

    fun importDir(context: Context): File {
        return File(context.cacheDir, IMPORT_DIR).apply { mkdirs() }
    }
}
