package sushi.hardcore.droidfs.util

import java.io.File
import java.io.InputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Helpers used by the "send volume as ZIP" transfer scenario:
 * a QLatch volume is a directory, so the easiest way to hand it to
 * another user is a ZIP archive of that directory. The recipient
 * unpacks it and opens the folder as a volume with the same password.
 */
object ZipUtils {

    /**
     * Recursively packs [srcDir] into [dstZip] (entries are relative to [srcDir]).
     * Returns true on success.
     */
    fun zipDirectory(srcDir: File, dstZip: File): Boolean {
        return try {
            dstZip.parentFile?.mkdirs()
            ZipOutputStream(dstZip.outputStream().buffered()).use { zipStream ->
                fun walk(dir: File, prefix: String) {
                    dir.listFiles()?.forEach { child ->
                        val entryName = if (prefix.isEmpty()) child.name else "$prefix/${child.name}"
                        if (child.isDirectory) {
                            zipStream.putNextEntry(ZipEntry("$entryName/"))
                            zipStream.closeEntry()
                            walk(child, entryName)
                        } else {
                            zipStream.putNextEntry(ZipEntry(entryName))
                            child.inputStream().use { it.copyTo(zipStream) }
                            zipStream.closeEntry()
                        }
                    }
                }
                walk(srcDir, "")
            }
            true
        } catch (e: Exception) {
            dstZip.delete()
            false
        }
    }

    /**
     * Unpacks a ZIP stream into [dstDir]. Protects against path traversal
     * ("zip slip") by rejecting entries outside [dstDir].
     * Returns true on success.
     */
    fun unpackZip(inputStream: InputStream, dstDir: File): Boolean {
        return try {
            val canonicalDst = dstDir.canonicalPath
            ZipInputStream(inputStream.buffered()).use { zipStream ->
                var entry: ZipEntry? = zipStream.nextEntry
                while (entry != null) {
                    val outFile = File(dstDir, entry.name)
                    if (!outFile.canonicalPath.startsWith(canonicalDst + File.separator) &&
                        outFile.canonicalPath != canonicalDst
                    ) {
                        return false
                    }
                    if (entry.isDirectory) {
                        outFile.mkdirs()
                    } else {
                        outFile.parentFile?.mkdirs()
                        outFile.outputStream().use { zipStream.copyTo(it) }
                    }
                    zipStream.closeEntry()
                    entry = zipStream.nextEntry
                }
            }
            true
        } catch (e: Exception) {
            false
        }
    }
}
