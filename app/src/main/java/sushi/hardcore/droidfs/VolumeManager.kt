package sushi.hardcore.droidfs

import android.content.Context
import coil3.ImageLoader
import kotlinx.coroutines.CoroutineScope
import java.util.concurrent.ConcurrentHashMap
import sushi.hardcore.droidfs.content_providers.TemporaryFileProvider
import sushi.hardcore.droidfs.content_providers.VolumeProvider
import sushi.hardcore.droidfs.filesystems.EncryptedVolume
import sushi.hardcore.droidfs.util.Observable

class VolumeManager(private val context: Context): Observable<VolumeManager.Observer>() {
    interface Observer {
        fun onVolumeStateChanged(volume: VolumeData) {}
        fun onAllVolumesClosed() {}
    }

    private var id = 0
    private val volumes = ConcurrentHashMap<Int, VolumeResources>()
    private val volumesData = ConcurrentHashMap<VolumeData, Int>()

    @Synchronized
    fun insert(volume: EncryptedVolume, data: VolumeData): Int {
        // A stale session for the same VolumeData must not stay open invisibly.
        volumesData[data]?.let { previousId -> closeVolume(previousId) }
        val assignedId = id++
        volumes[assignedId] = VolumeResources(volume, context)
        volumesData[data] = assignedId
        observers.forEach { it.onVolumeStateChanged(data) }
        VolumeProvider.notifyRootsChanged(context)
        return assignedId
    }

    fun isOpen(volume: VolumeData): Boolean {
        return volumesData.containsKey(volume)
    }

    fun getVolumeId(volume: VolumeData): Int? {
        return volumesData[volume]
    }

    fun getVolume(id: Int): EncryptedVolume? {
        return volumes[id]?.volume
    }

    fun getVolumeData(volumeId: Int): VolumeData? {
        return volumesData.entries.firstOrNull { it.value == volumeId }?.key
    }

    fun getVolumeResources(volumeId: Int): VolumeResources? {
        return volumes[volumeId]
    }

    fun getCoroutineScope(volumeId: Int): CoroutineScope {
        return getVolumeResources(volumeId)!!.scope
    }

    fun getImageLoader(volumeId: Int): ImageLoader {
        return getVolumeResources(volumeId)!!.imageLoader
    }

    fun evictImageCache(volumeId: Int, shouldEvict: (String) -> Boolean) {
        getVolumeResources(volumeId)?.evictImageCache(shouldEvict)
    }

    fun listVolumes(): List<Pair<Int, VolumeData>> {
        return volumesData.map { (data, id) -> Pair(id, data) }
    }

    fun getVolumeCount() = volumes.size

    @Synchronized
    fun closeVolume(id: Int) {
        TemporaryFileProvider.wipeVolumeIfInitialized(id)
        volumes.remove(id)?.let { resources ->
            resources.destroy()
            resources.volume.closeVolume()
            volumesData.filter { it.value == id }.forEach { entry ->
                volumesData.remove(entry.key)
                observers.forEach { it.onVolumeStateChanged(entry.key) }
            }
            VolumeProvider.notifyRootsChanged(context)
        }
    }

    @Synchronized
    fun closeAll() {
        TemporaryFileProvider.wipeIfInitialized()
        val toClose = volumes.values.toList()
        volumes.clear()
        volumesData.clear()
        toClose.forEach {
            it.destroy()
            it.volume.closeVolume()
        }
        observers.forEach { it.onAllVolumesClosed() }
        VolumeProvider.notifyRootsChanged(context)
    }
}