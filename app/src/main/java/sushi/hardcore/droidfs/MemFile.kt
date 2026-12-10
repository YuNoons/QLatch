package sushi.hardcore.droidfs

import android.os.ParcelFileDescriptor
import android.system.Os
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
