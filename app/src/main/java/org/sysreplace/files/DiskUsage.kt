package org.sysreplace.files

import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.util.PriorityQueue

/** A folder or file in the Disk usage tab. For a folder, [size] and [files] count everything inside it. */
data class Entry(val path: String, val name: String, val size: Long, val dir: Boolean, val files: Int = 0)

/** What's in one folder: its subfolders (biggest first) and the biggest files anywhere inside it. */
data class Usage(val dir: String, val total: Long, val files: Int, val folders: List<Entry>, val biggest: List<Entry>)

object DiskUsage {
    const val TOP = 100

    /**
     * Walks [dir] once: adds every file to the subfolder it's in and keeps the [TOP] biggest files.
     * Links aren't followed and folders that can't be read are skipped. Stops early when [active] turns false.
     */
    fun measure(dir: File, active: () -> Boolean, progress: (Int) -> Unit): Usage {
        val start = dir.toPath()
        val sizes = HashMap<String, Long>()
        val counts = HashMap<String, Int>()
        dir.listFiles()?.forEach { if (it.isDirectory) { sizes[it.name] = 0L; counts[it.name] = 0 } }
        val top = PriorityQueue<Entry>(TOP + 1, compareBy { it.size })   // smallest on top, so it's dropped first
        var total = 0L
        var n = 0
        Files.walkFileTree(start, object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(d: Path, attrs: BasicFileAttributes) =
                if (active()) FileVisitResult.CONTINUE else FileVisitResult.TERMINATE

            override fun visitFile(f: Path, attrs: BasicFileAttributes): FileVisitResult {
                if (!attrs.isRegularFile) return FileVisitResult.CONTINUE
                val size = attrs.size()
                total += size
                n++
                val rel = start.relativize(f)
                if (rel.nameCount > 1) {
                    val first = rel.getName(0).toString()
                    sizes[first] = (sizes[first] ?: 0L) + size
                    counts[first] = (counts[first] ?: 0) + 1
                }
                if (top.size < TOP || size > top.peek()!!.size) {
                    top.add(Entry(f.toString(), f.fileName.toString(), size, dir = false))
                    if (top.size > TOP) top.poll()
                }
                if (n % 500 == 0) progress(n)
                return FileVisitResult.CONTINUE
            }

            override fun visitFileFailed(f: Path, e: IOException) = FileVisitResult.CONTINUE
        })
        val folders = sizes.map { (name, size) -> Entry("${dir.path}/$name", name, size, dir = true, files = counts[name] ?: 0) }
            .sortedWith(compareByDescending<Entry> { it.size }.thenBy { it.name.lowercase() })
        return Usage(dir.path, total, n, folders, top.sortedByDescending { it.size })
    }

    /** [u] after the file [e] inside it was deleted, without walking the folder again. */
    fun without(u: Usage, e: Entry): Usage {
        if (!e.path.startsWith(u.dir + "/")) return u
        val first = e.path.removePrefix(u.dir + "/").substringBefore('/', "")
        return u.copy(
            total = u.total - e.size,
            files = u.files - 1,
            folders = if (first.isEmpty()) u.folders else u.folders.map {
                if (it.name == first) it.copy(size = it.size - e.size, files = it.files - 1) else it
            }.sortedWith(compareByDescending<Entry> { it.size }.thenBy { it.name.lowercase() }),
            biggest = u.biggest.filter { it.path != e.path },
        )
    }
}
