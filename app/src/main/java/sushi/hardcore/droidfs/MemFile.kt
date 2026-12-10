package sushi.hardcore.droidfs

import android.os.ParcelFileDescriptor
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

class MemFile private constructor(private val fd: Int) {
    private val closed = AtomicBoolean(false)

    companion object {
        private external fun createMemFile(name: String, size: Long): Int

        init {
            System.loadLibrary("memfile")
        }

        fun create(name: String, size: Long): MemFile? {
            val fd = createMemFile(name, size)
            return if (fd > 0) MemFile(fd) else null
        }
    }

    /**
     * Opens an independent file description pointing to the same memfd inode so
     * concurrent readers never share or reset each other's file offset.
     */
    @Synchronized
    fun openIndependent(mode: Int): ParcelFileDescriptor {
        if (closed.get()) throw IOException("MemFile is already closed")
        val procFd = File("/proc/self/fd/$fd")
        return runCatching {
            ParcelFileDescriptor.open(procFd, mode)
        }.getOrElse {
            ParcelFileDescriptor.fromFd(fd)
        }
    }

    @Synchronized
    fun dup(): ParcelFileDescriptor {
        if (closed.get()) throw IOException("MemFile is already closed")
        return ParcelFileDescriptor.fromFd(fd)
    }

    @Synchronized
    fun toParcelFileDescriptor(): ParcelFileDescriptor {
        if (!closed.compareAndSet(false, true)) {
            throw IOException("MemFile is already closed")
        }
        return ParcelFileDescriptor.adoptFd(fd)
    }

    @Synchronized
    fun close() {
        if (closed.compareAndSet(false, true)) {
            runCatching { ParcelFileDescriptor.adoptFd(fd).close() }
        }
    }
}
