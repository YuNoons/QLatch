package sushi.hardcore.droidfs.explorers

import sushi.hardcore.droidfs.FileTypes
import sushi.hardcore.droidfs.collation.getCollationKeyForFileName
import sushi.hardcore.droidfs.filesystems.Stat
import sushi.hardcore.droidfs.util.PathUtils
import java.text.Collator

class ExplorerElement(val name: String, val stat: Stat, val parentPath: String) {
    val fullPath: String = PathUtils.pathJoin(parentPath.ifEmpty { "/" }, name)
    val collationKey = Collator.getInstance().getCollationKeyForFileName(fullPath)

    val isDirectory: Boolean
        get() = stat.type == Stat.S_IFDIR

    val isRegularFile: Boolean
        get() = stat.type == Stat.S_IFREG

    val isSymlink: Boolean
        get() = stat.type == Stat.S_IFLNK

    val isParentFolder: Boolean
        get() = stat.type == Stat.PARENT_FOLDER_TYPE

    companion object {
        @JvmStatic
        //this function is needed because I had some problems calling the constructor from JNI, probably due to arguments with default values
        fun new(name: String, elementType: Int, size: Long, mTime: Long, parentPath: String): ExplorerElement {
            return ExplorerElement(name, Stat(elementType, size, mTime*1000), parentPath)
        }

        private fun foldersFirst(a: ExplorerElement, b: ExplorerElement, default: () -> Int): Int {
            return if (a.isDirectory && b.isRegularFile) {
                -1
            } else if (b.isDirectory && a.isRegularFile) {
                1
            } else {
                default()
            }
        }
        private fun doSort(a: ExplorerElement, b: ExplorerElement, foldersFirst: Boolean, sorter: () -> Int): Int {
            return if (b.isParentFolder) {
                1
            } else if (a.isParentFolder) {
                -1
            } else {
                if (foldersFirst) {
                    foldersFirst(a, b, sorter)
                } else {
                    sorter()
                }
            }
        }
        private fun typeRank(element: ExplorerElement): Int {
            return when {
                element.isDirectory -> 0
                FileTypes.isImage(element.name) -> 1
                FileTypes.isVideo(element.name) -> 2
                FileTypes.isAudio(element.name) -> 3
                FileTypes.isPDF(element.name) || FileTypes.isText(element.name) -> 4
                else -> 5
            }
        }

        private fun compareType(a: ExplorerElement, b: ExplorerElement): Int {
            val rank = typeRank(a).compareTo(typeRank(b))
            return if (rank != 0) rank else a.collationKey.compareTo(b.collationKey)
        }

        fun sortBy(sortOrder: String, foldersFirst: Boolean, explorerElements: MutableList<ExplorerElement>) {
            val descending = sortOrder.endsWith("_desc")
            val criterion = sortOrder.removeSuffix("_desc")
            val comparator = when (criterion) {
                "size" -> Comparator<ExplorerElement> { a, b -> a.stat.size.compareTo(b.stat.size) }
                "date" -> Comparator<ExplorerElement> { a, b -> a.stat.mTime.compareTo(b.stat.mTime) }
                "type" -> Comparator<ExplorerElement> { a, b -> compareType(a, b) }
                else -> Comparator<ExplorerElement> { a, b -> a.collationKey.compareTo(b.collationKey) }
            }
            explorerElements.sortWith { a, b ->
                doSort(a, b, foldersFirst) {
                    if (descending) comparator.compare(b, a) else comparator.compare(a, b)
                }
            }
        }
    }
}