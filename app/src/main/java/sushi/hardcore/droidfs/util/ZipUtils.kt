package sushi.hardcore.droidfs.util

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import sushi.hardcore.droidfs.filesystems.CryfsVolume
import sushi.hardcore.droidfs.filesystems.GocryptfsVolume
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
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

    data class ZipStats(
        val fileCount: Int,
        val totalBytes: Long,
        val hasVolumeConfig: Boolean,
    )

    /**
     * Streams an encrypted volume directory into [output]. The data is already
     * encrypted, so compression is disabled (level 0) to avoid wasting CPU.
     */
    fun zipFileTreeToStream(srcDir: File, output: OutputStream): ZipStats? {
        return try {
            var fileCount = 0
            var totalBytes = 0L
            var hasConfig = false
            val zipStream = ZipOutputStream(BufferedOutputStream(output, BUFFER_SIZE))
            zipStream.setLevel(Deflater.NO_COMPRESSION)
            zipStream.use { zip ->
                fun walk(dir: File, prefix: String) {
                    dir.listFiles()?.forEach { child ->
                        val entryName = if (prefix.isEmpty()) child.name else "$prefix/${child.name}"
                        if (child.isDirectory) {
                            zip.putNextEntry(ZipEntry("$entryName/"))
                            zip.closeEntry()
                            walk(child, entryName)
                        } else {
                            zip.putNextEntry(ZipEntry(entryName))
                            child.inputStream().use { input -> copyStream(input, zip) }
                            zip.closeEntry()
                            fileCount++
                            totalBytes += child.length()
                            if (isVolumeConfigName(child.name) && child.length() > 0) {
                                hasConfig = true
                            }
                        }
                    }
                }
                walk(srcDir, "")
            }
            ZipStats(fileCount, totalBytes, hasConfig)
        } catch (_: Exception) {
            null
        }
    }

    /** SAF variant of [zipFileTreeToStream] for a content:// tree. */
    fun zipDocumentTreeToStream(context: Context, treeUri: Uri, output: OutputStream): ZipStats? {
        val root = DocumentFile.fromTreeUri(context, treeUri) ?: return null
        return try {
            var fileCount = 0
            var totalBytes = 0L
            var hasConfig = false
            val zipStream = ZipOutputStream(BufferedOutputStream(output, BUFFER_SIZE))
            zipStream.setLevel(Deflater.NO_COMPRESSION)
            zipStream.use { zip ->
                fun walk(document: DocumentFile, prefix: String) {
                    document.listFiles().forEach { child ->
                        val name = child.name ?: return@forEach
                        val entryName = if (prefix.isEmpty()) name else "$prefix/$name"
                        if (child.isDirectory) {
                            zip.putNextEntry(ZipEntry("$entryName/"))
                            zip.closeEntry()
                            walk(child, entryName)
                        } else {
                            zip.putNextEntry(ZipEntry(entryName))
                            val input = context.contentResolver.openInputStream(child.uri)
                            if (input == null) {
                                zip.closeEntry()
                                return@forEach
                            }
                            input.use { stream -> copyStream(stream, zip) }
                            zip.closeEntry()
                            fileCount++
                            totalBytes += child.length()
                            if (isVolumeConfigName(name) && child.length() > 0) {
                                hasConfig = true
                            }
                        }
                    }
                }
                walk(root, "")
            }
            ZipStats(fileCount, totalBytes, hasConfig)
        } catch (_: Exception) {
            null
        }
    }

    fun validateZipFile(file: File): ZipStats? {
        return try {
            ZipFile(file).use { zip ->
                var fileCount = 0
                var totalBytes = 0L
                var hasConfig = false
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    if (entry.isDirectory) continue
                    fileCount++
                    totalBytes += entry.size.coerceAtLeast(0L)
                    if (isVolumeConfigName(File(entry.name).name) && entry.size != 0L) {
                        hasConfig = true
                    }
                }
                ZipStats(fileCount, totalBytes, hasConfig)
            }
        } catch (_: Exception) {
            null
        }
    }

    fun validateZipStream(input: InputStream): ZipStats? {
        return try {
            var fileCount = 0
            var totalBytes = 0L
            var hasConfig = false
            ZipInputStream(input.buffered(BUFFER_SIZE)).use { zip ->
                var entry = zip.nextEntry
                while (entry != null) {
                    if (!entry.isDirectory) {
                        fileCount++
                        totalBytes += entry.size.coerceAtLeast(0L)
                        if (isVolumeConfigName(File(entry.name).name) && entry.size != 0L) {
                            hasConfig = true
                        }
                    }
                    zip.closeEntry()
                    entry = zip.nextEntry
                }
            }
            ZipStats(fileCount, totalBytes, hasConfig)
        } catch (_: Exception) {
            null
        }
    }

    fun isVolumeConfigName(name: String): Boolean {
        return name == GocryptfsVolume.CONFIG_FILE_NAME ||
            name == CryfsVolume.CONFIG_FILE_NAME
    }

    private fun copyStream(input: InputStream, output: OutputStream) {
        val buffer = ByteArray(BUFFER_SIZE)
        while (true) {
            val read = input.read(buffer)
            if (read <= 0) break
            output.write(buffer, 0, read)
        }
    }

    private const val BUFFER_SIZE = 64 * 1024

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
