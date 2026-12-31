package org.sysreplace.files

import android.content.Context
import android.media.MediaScannerConnection
import android.util.LruCache
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.io.File

/**
 * Copy, move and delete run here, not in a screen's scope: turning the phone or switching dark mode recreates the
 * screen, which would otherwise cancel them halfway. Their progress lives here too, so the new screen shows it.
 */
internal object FileOps {
    /** Main thread for state and toasts (a toast from a worker thread crashes); the file work itself runs in
     *  withContext(Dispatchers.IO). SupervisorJob: one failed job doesn't stop the others. */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** Commander's running copy, move or delete, and the "already there" question it is waiting on. */
    var work by mutableStateOf<Work?>(null)
    var conflict by mutableStateOf<Conflict?>(null)

    /** The Files tab's running delete or paste, as one line of text. */
    var working by mutableStateOf<String?>(null)

    /** Goes up each time one finishes, so the listings on screen read their folders again. */
    var finished by mutableIntStateOf(0)
}

/** Tells the media scanner about changed files (app context: the screen that started the job may be gone). */
internal fun mediaScan(ctx: Context, files: List<File>) {
    if (files.isNotEmpty()) MediaScannerConnection.scanFile(ctx.applicationContext, files.map { it.absolutePath }.toTypedArray(), null, null)
}

/** Item counts of folders, checked against the folder's date: a listing would otherwise read every subfolder again
 *  each time. LruCache is thread-safe, and both tabs list on IO threads. */
private val counts = LruCache<String, Pair<Long, Int>>(4000)

internal fun itemCount(f: File, modified: Long): Int {
    counts.get(f.absolutePath)?.let { (m, n) -> if (m == modified) return n }
    val n = f.list()?.size ?: 0
    counts.put(f.absolutePath, modified to n)
    return n
}

/** Whether [a] and [b] are the same file on disk (e.g. "a.txt" and "A.txt" on storage that ignores case). */
internal fun sameFile(a: File, b: File): Boolean =
    runCatching { java.nio.file.Files.isSameFile(a.toPath(), b.toPath()) }.getOrDefault(false)

/** Renames [target] to [dst] when only the case of the name changes: storage that ignores case sees [dst] as taken
 *  (it is the file itself), so it goes through a temporary name, and back if the second step fails. */
internal fun renameCase(target: File, dst: File): Boolean {
    val tmp = File(target.parentFile, ".rename-${System.nanoTime()}")
    if (!target.renameTo(tmp)) return false
    if (tmp.renameTo(dst)) return true
    tmp.renameTo(target)
    return false
}
