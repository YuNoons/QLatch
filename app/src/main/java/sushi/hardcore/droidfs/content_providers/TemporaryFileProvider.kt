package sushi.hardcore.droidfs.content_providers

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.BaseColumns
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.launch
import sushi.hardcore.droidfs.BuildConfig
import sushi.hardcore.droidfs.EncryptedFileProvider
import sushi.hardcore.droidfs.VolumeManager
import sushi.hardcore.droidfs.VolumeManagerApp
import sushi.hardcore.droidfs.util.AndroidUtils
import sushi.hardcore.droidfs.util.MimeTypeUtils
import sushi.hardcore.droidfs.util.Wiper
import java.io.File
import java.io.FileNotFoundException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

class TemporaryFileProvider : ContentProvider() {

    data class SiblingSpec(
        val path: String,
        val size: Long,
        val lastModifiedMs: Long,
    )

    private class ProvidedEntry(
        val id: Long,
        val path: String,
        val displayName: String,
        val size: Long,
        val lastModifiedMs: Long,
        val mimeType: String,
        val volumeId: Int,
        val generation: Long,
        @Volatile var cachedFile: EncryptedFileProvider.ExportedFile? = null,
        val exportLock: ReentrantLock = ReentrantLock(),
    )

    companion object {
        private const val TAG = "TemporaryFileProvider"
        private const val AUTHORITY = BuildConfig.APPLICATION_ID + ".temporary_provider"
        private val BASE_URI: Uri = Uri.parse("content://$AUTHORITY")

        private const val MAX_CACHED_FILES = 6
        private const val MAX_CACHED_BYTES = 64L * 1024L * 1024L

        private val DEFAULT_PROJECTION = arrayOf(
            OpenableColumns.DISPLAY_NAME,
            OpenableColumns.SIZE,
        )

        lateinit var instance: TemporaryFileProvider
            private set

        fun isInitialized(): Boolean = ::instance.isInitialized

        fun wipeIfInitialized() {
            if (isInitialized()) instance.wipe()
        }

        fun wipeVolumeIfInitialized(volumeId: Int) {
            if (isInitialized()) instance.wipeVolume(volumeId)
        }
    }

    private val usfSafWriteDelegate = AndroidUtils.LiveBooleanPreference("usf_saf_write", false)
    private val usfSafWrite by usfSafWriteDelegate
    private lateinit var volumeManager: VolumeManager
    lateinit var encryptedFileProvider: EncryptedFileProvider

    private val stateLock = Any()
    private val entries = ConcurrentHashMap<Uri, ProvidedEntry>()
    private val lruCache = LinkedHashMap<Uri, ProvidedEntry>(MAX_CACHED_FILES + 2, 0.75f, true)
    @Volatile
    private var pinnedUri: Uri? = null
    private var cachedBytes: Long = 0L
    private val sessionGeneration = AtomicLong(0L)
    private val entryIdCounter = AtomicLong(1L)

    override fun onCreate(): Boolean {
        return context?.let {
            volumeManager = (it.applicationContext as VolumeManagerApp).volumeManager
            usfSafWriteDelegate.init(it)
            encryptedFileProvider = EncryptedFileProvider(it)
            instance = this
            val tmpFilesDir = EncryptedFileProvider.getTmpFilesDir(it)
            val success = tmpFilesDir.exists() || tmpFilesDir.mkdirs()
            GlobalScope.launch(Dispatchers.IO) {
                tmpFilesDir.listFiles()?.forEach { file -> Wiper.wipe(file) }
            }
            success
        } ?: false
    }

    /**
     * Eagerly exports a single file (sharing and non-media external open).
     */
    fun exportFile(
        exportedFile: EncryptedFileProvider.ExportedFile,
        size: Long,
        volumeId: Int,
    ): Uri? {
        val volume = volumeManager.getVolume(volumeId) ?: return null
        if (volume.isClosed()) return null
        if (!encryptedFileProvider.exportFile(exportedFile, volume)) {
            return null
        }
        val displayName = File(exportedFile.path).name
        val mimeType = MimeTypeUtils.fromFileName(displayName, "application/octet-stream")
        val lastModifiedMs = runCatching {
            volume.getAttr(exportedFile.path)?.mTime ?: 0L
        }.getOrDefault(0L)
        val uri = BASE_URI.buildUpon()
            .appendPath("${UUID.randomUUID()}-$displayName")
            .build()
        val entry = ProvidedEntry(
            id = entryIdCounter.getAndIncrement(),
            path = exportedFile.path,
            displayName = displayName,
            size = size,
            lastModifiedMs = lastModifiedMs,
            mimeType = mimeType,
            volumeId = volumeId,
            generation = sessionGeneration.get(),
            cachedFile = exportedFile,
        )
        synchronized(stateLock) {
            entries[uri] = entry
        }
        return uri
    }

    /**
     * Registers sibling media entries. Only the current file is exported eagerly;
     * the others are decrypted lazily when the external gallery requests them.
     */
    fun createSiblingSession(
        volumeId: Int,
        siblings: List<SiblingSpec>,
        initialIndex: Int,
        preExportedInitial: EncryptedFileProvider.ExportedFile,
    ): List<Uri> {
        if (siblings.isEmpty() || initialIndex !in siblings.indices) return emptyList()
        val volume = volumeManager.getVolume(volumeId) ?: return emptyList()
        if (volume.isClosed()) return emptyList()
        if (!encryptedFileProvider.exportFile(preExportedInitial, volume)) {
            return emptyList()
        }

        val sessionToken = UUID.randomUUID().toString()
        val generation = sessionGeneration.get()
        val uris = ArrayList<Uri>(siblings.size)
        val toEvict = mutableListOf<EncryptedFileProvider.ExportedFile>()
        synchronized(stateLock) {
            for ((index, spec) in siblings.withIndex()) {
                val displayName = File(spec.path).name
                val mimeType = MimeTypeUtils.fromFileName(
                    displayName,
                    "application/octet-stream",
                )
                val uri = BASE_URI.buildUpon()
                    .appendPath(sessionToken)
                    .appendPath(index.toString())
                    .appendPath(displayName)
                    .build()
                val preExported = if (index == initialIndex) preExportedInitial else null
                val entry = ProvidedEntry(
                    id = entryIdCounter.getAndIncrement(),
                    path = spec.path,
                    displayName = displayName,
                    size = spec.size,
                    lastModifiedMs = spec.lastModifiedMs,
                    mimeType = mimeType,
                    volumeId = volumeId,
                    generation = generation,
                    cachedFile = preExported,
                )
                entries[uri] = entry
                if (preExported != null) {
                    lruCache[uri] = entry
                    cachedBytes += spec.size.coerceAtLeast(0L)
                    collectEvictionsLocked(uri, toEvict)
                }
                uris.add(uri)
            }
        }
        synchronized(stateLock) {
            pinnedUri = uris.getOrNull(initialIndex)
        }
        freeAsync(toEvict)
        return uris
    }

    private fun collectEvictionsLocked(
        protectedUri: Uri,
        out: MutableList<EncryptedFileProvider.ExportedFile>,
    ) {
        val iterator = lruCache.entries.iterator()
        while (iterator.hasNext() &&
            (lruCache.size > MAX_CACHED_FILES || cachedBytes > MAX_CACHED_BYTES)
        ) {
            val (key, candidate) = iterator.next()
            if (key == protectedUri || key == pinnedUri) continue
            iterator.remove()
            candidate.cachedFile?.let { file ->
                candidate.cachedFile = null
                cachedBytes = (cachedBytes - candidate.size.coerceAtLeast(0L)).coerceAtLeast(0L)
                out.add(file)
            }
        }
    }

    private fun ensureExported(
        uri: Uri,
        entry: ProvidedEntry,
    ): EncryptedFileProvider.ExportedFile? {
        entry.cachedFile?.let { existing ->
            if (existing.isValid && entry.generation == sessionGeneration.get()) {
                synchronized(stateLock) {
                    if (entries[uri] === entry) lruCache[uri] = entry
                }
                return existing
            }
        }

        return entry.exportLock.withLock {
            if (entry.generation != sessionGeneration.get() || entries[uri] !== entry) {
                return@withLock null
            }
            entry.cachedFile?.let { existing ->
                if (existing.isValid) return@withLock existing
            }

            val volume = volumeManager.getVolume(entry.volumeId) ?: return@withLock null
            if (volume.isClosed()) return@withLock null

            val actualSize = runCatching {
                volume.getAttr(entry.path)?.size
            }.getOrNull() ?: entry.size
            val exported = encryptedFileProvider.createFile(entry.path, actualSize)
                ?: return@withLock null
            val success = runCatching {
                encryptedFileProvider.exportFile(exported, volume)
            }.getOrDefault(false)
            if (!success) {
                exported.free()
                return@withLock null
            }

            val toEvict = mutableListOf<EncryptedFileProvider.ExportedFile>()
            val accepted = synchronized(stateLock) {
                if (entry.generation != sessionGeneration.get() ||
                    entries[uri] !== entry ||
                    volume.isClosed()
                ) {
                    false
                } else {
                    entry.cachedFile = exported
                    lruCache[uri] = entry
                    cachedBytes += actualSize.coerceAtLeast(0L)
                    collectEvictionsLocked(uri, toEvict)
                    true
                }
            }
            freeAsync(toEvict)
            if (!accepted) {
                exported.free()
                return@withLock null
            }
            exported
        }
    }

    override fun query(
        uri: Uri,
        projection: Array<String>?,
        selection: String?,
        selectionArgs: Array<String>?,
        sortOrder: String?,
    ): Cursor? {
        val entry = entries[uri] ?: return null
        if (entry.generation != sessionGeneration.get()) return null
        val volume = volumeManager.getVolume(entry.volumeId) ?: return null
        if (volume.isClosed()) return null

        val columns = if (projection.isNullOrEmpty()) DEFAULT_PROJECTION else projection
        val row = Array<Any?>(columns.size) { index ->
            when (columns[index]) {
                OpenableColumns.DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME -> entry.displayName
                OpenableColumns.SIZE,
                DocumentsContract.Document.COLUMN_SIZE -> entry.size
                MediaStore.MediaColumns.MIME_TYPE,
                DocumentsContract.Document.COLUMN_MIME_TYPE -> entry.mimeType
                MediaStore.MediaColumns.DATE_MODIFIED,
                MediaStore.MediaColumns.DATE_ADDED -> entry.lastModifiedMs / 1000L
                DocumentsContract.Document.COLUMN_LAST_MODIFIED -> entry.lastModifiedMs
                MediaStore.MediaColumns.TITLE -> entry.displayName.substringBeforeLast('.')
                BaseColumns._ID -> entry.id
                DocumentsContract.Document.COLUMN_DOCUMENT_ID -> uri.path ?: entry.displayName
                DocumentsContract.Document.COLUMN_FLAGS -> 0
                else -> null
            }
        }
        return MatrixCursor(columns, 1).apply { addRow(row) }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? {
        throw UnsupportedOperationException("Operation not supported")
    }

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<String>?,
    ): Int {
        throw UnsupportedOperationException("Operation not supported")
    }

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int {
        var cachedFile: EncryptedFileProvider.ExportedFile? = null
        val removed = synchronized(stateLock) {
            if (pinnedUri == uri) pinnedUri = null
            val wasCached = lruCache.remove(uri) != null
            val entry = entries.remove(uri)
            if (entry != null) {
                if (wasCached) {
                    cachedBytes = (cachedBytes - entry.size.coerceAtLeast(0L)).coerceAtLeast(0L)
                }
                cachedFile = entry.cachedFile
                entry.cachedFile = null
            }
            entry
        } ?: return 0
        cachedFile?.let { file -> freeAsync(listOf(file)) }
        return 1
    }

    override fun getType(uri: Uri): String =
        entries[uri]?.mimeType ?: "application/octet-stream"

    override fun getStreamTypes(uri: Uri, mimeTypeFilter: String): Array<String>? {
        return entries[uri]?.let { arrayOf(it.mimeType) }
    }

    override fun openTypedAssetFile(
        uri: Uri,
        mimeTypeFilter: String,
        opts: Bundle?,
    ): AssetFileDescriptor? {
        val pfd = openFile(uri, "r") ?: return null
        return AssetFileDescriptor(pfd, 0, AssetFileDescriptor.UNKNOWN_LENGTH)
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
        val entry = entries[uri] ?: throw FileNotFoundException("Unknown URI: $uri")
        if (entry.generation != sessionGeneration.get()) {
            throw FileNotFoundException("Session expired: $uri")
        }
        val volumeResources = volumeManager.getVolumeResources(entry.volumeId)
            ?: throw FileNotFoundException("Volume closed for $uri")
        if (volumeResources.volume.isClosed()) {
            throw FileNotFoundException("Volume closed for $uri")
        }

        return entry.exportLock.withLock {
            if (entry.generation != sessionGeneration.get() || entries[uri] !== entry) {
                throw FileNotFoundException("Session expired: $uri")
            }
            val exportedFile = ensureExported(uri, entry)
                ?: throw FileNotFoundException("Failed to decrypt $uri")

            val result = runCatching {
                encryptedFileProvider.openFile(
                    exportedFile,
                    mode,
                    volumeResources,
                    false,
                    usfSafWrite,
                )
            }.getOrElse { error ->
                Log.e(TAG, "openFile failed for $uri", error)
                throw FileNotFoundException("Failed to open $uri")
            }
            when (result.second) {
                EncryptedFileProvider.Error.SUCCESS -> result.first
                EncryptedFileProvider.Error.WRITE_ACCESS_DENIED -> {
                    Log.e(TAG, "Unauthorized write access requested from $callingPackage to $uri")
                    null
                }
                else -> {
                    result.second.log()
                    null
                }
            }
        }
    }

    fun wipeVolume(volumeId: Int) {
        val toFree = mutableListOf<EncryptedFileProvider.ExportedFile>()
        val urisToRevoke = mutableListOf<Uri>()
        synchronized(stateLock) {
            val matching = entries.entries
                .filter { it.value.volumeId == volumeId }
                .toList()
            for ((uri, entry) in matching) {
                entries.remove(uri)
                val wasCached = lruCache.remove(uri) != null
                if (pinnedUri == uri) {
                    pinnedUri = null
                }
                urisToRevoke.add(uri)
                entry.cachedFile?.let { file ->
                    entry.cachedFile = null
                    if (wasCached) {
                        cachedBytes = (cachedBytes - entry.size.coerceAtLeast(0L)).coerceAtLeast(0L)
                    }
                    toFree.add(file)
                }
            }
        }
        context?.let { ctx ->
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or
                Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            urisToRevoke.forEach { uri -> runCatching { ctx.revokeUriPermission(uri, flags) } }
        }
        freeAsync(toFree)
    }

    /**
     * Revokes access synchronously; physical wiping/close remains asynchronous.
     */
    fun wipe() {
        sessionGeneration.incrementAndGet()
        val toFree = mutableListOf<EncryptedFileProvider.ExportedFile>()
        val urisToRevoke = mutableListOf<Uri>()
        synchronized(stateLock) {
            for ((uri, entry) in entries) {
                urisToRevoke.add(uri)
                entry.cachedFile?.let { file ->
                    entry.cachedFile = null
                    toFree.add(file)
                }
            }
            entries.clear()
            lruCache.clear()
            pinnedUri = null
            cachedBytes = 0L
        }
        context?.let { ctx ->
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or
                Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            runCatching { ctx.revokeUriPermission(BASE_URI, flags) }
            urisToRevoke.forEach { uri -> runCatching { ctx.revokeUriPermission(uri, flags) } }
        }
        freeAsync(toFree)
    }

    private fun freeAsync(filesToFree: List<EncryptedFileProvider.ExportedFile>) {
        if (filesToFree.isEmpty()) return
        GlobalScope.launch(Dispatchers.IO) {
            filesToFree.forEach { file -> runCatching { file.free() } }
        }
    }
}
