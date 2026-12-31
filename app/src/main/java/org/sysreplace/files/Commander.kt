package org.sysreplace.files

import android.text.format.DateFormat
import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.DriveFileMove
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DriveFileRenameOutline
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.sysreplace.common.SRSettings
import java.io.File
import java.io.IOException

/*
 * Commander: two folders side by side (stacked on a phone held upright), Total Commander style.
 * Select in one panel, then copy or move into the folder the other panel shows.
 */

/** The nearest folder at or above [f] that exists inside shared storage. */
private fun existing(f: File): File {
    var d: File? = f
    while (d != null && !(d.absolutePath.startsWith(ROOT.absolutePath) && d.isDirectory)) d = d.parentFile
    return d ?: ROOT
}

/** "Storage/DCIM/Camera". */
private fun place(d: File, pl: Boolean): String {
    val rel = d.absolutePath.removePrefix(ROOT.absolutePath).trim('/')
    val root = if (pl) "Pamięć" else "Storage"
    return if (rel.isEmpty()) root else "$root/$rel"
}

/** One panel: its folder, sorting and selection. The folder and sorting are remembered between visits. */
private class Panel(val id: Int) {
    var path by mutableStateOf(existing(File(SRSettings.string("cmd_path_$id", ROOT.absolutePath))).absolutePath)
    var selected by mutableStateOf(setOf<String>())
    var sort by mutableStateOf(SRSettings.string("cmd_sort_$id", "name"))
    var desc by mutableStateOf(SRSettings.bool("cmd_desc_$id", false))
    var data by mutableStateOf<PanelData?>(null)
    var tick by mutableIntStateOf(0)
    /** The folder we just came up out of, to scroll back to it. */
    var cameFrom: String? = null
    val dir get() = File(path)
    val atRoot get() = path == ROOT.absolutePath

    fun go(f: File, from: String? = null) {
        path = existing(f).absolutePath
        selected = emptySet()
        cameFrom = from
        SRSettings.set("cmd_path_$id", path)
    }
    fun up() { if (!atRoot) dir.parentFile?.let { go(it, dir.name) } }
    fun sortBy(s: String) {
        if (s == sort) desc = !desc else { sort = s; desc = s != "name" }
        SRSettings.set("cmd_sort_$id", sort); SRSettings.set("cmd_desc_$id", desc)
    }
    fun toggle(f: File) { selected = if (f.absolutePath in selected) selected - f.absolutePath else selected + f.absolutePath }
}

private class PanelData(val path: String, val listing: Listing, val free: Long)

/** Folders first, then files, sorted as the panel says. */
private fun listPanel(dir: File, sort: String, desc: Boolean): PanelData {
    val stamp = dir.lastModified()  // before reading, so a change made meanwhile is caught next time
    val hidden = SRSettings.bool("files_hidden", false)
    val all = (dir.listFiles() ?: emptyArray()).filter { hidden || !it.name.startsWith(".") }
    val info = HashMap<String, RowInfo>(all.size * 2)
    for (f in all) {
        val d = f.isDirectory
        val m = f.lastModified()
        info[f.absolutePath] = RowInfo(d, m, if (d) 0 else f.length(), if (d) itemCount(f, m) else 0, iconOf(f, d))
    }
    fun i(f: File) = info.getValue(f.absolutePath)
    val byName = compareBy<File> { it.name.lowercase() }
    val order: Comparator<File> = when (sort) {
        "date" -> compareBy { i(it).modified }
        "size" -> compareBy { i(it).size }
        else -> byName
    }
    val sorted = all.sortedWith(compareBy<File> { !i(it).dir }.then(if (desc) order.reversed() else order).then(byName))
    return PanelData(dir.absolutePath, Listing(sorted, info, dir.absolutePath, stamp), dir.usableSpace)
}

private fun sizeOf(f: File): Long = if (f.isDirectory) (f.listFiles() ?: emptyArray()).sumOf { sizeOf(it) } else f.length()

/** A copy, move or delete in progress. Written by the worker thread, read by the progress dialog. */
internal class Work(val title: String, val count: Int) {
    @Volatile var name = ""
    @Volatile var index = 0
    @Volatile var done = 0L
    @Volatile var total = 0L
    var job: Job? = null
    fun snap() = WorkSnap(name, index, done, total)
}

internal data class WorkSnap(val name: String, val index: Int, val done: Long, val total: Long)

internal enum class Choice { Replace, Skip, Both }

/** "This name is already in the target folder": what to do, and whether for the rest too. */
internal class Conflict(val name: String, val where: String, val folder: Boolean, val answer: CompletableDeferred<Pair<Choice, Boolean>>)

private class Confirm(val title: String, val text: String, val button: String, val run: () -> Unit)

private fun checkAlive(job: Job) { if (!job.isActive) throw CancellationException() }

/** Copies [src] (a file or a whole folder) to [dst]. Files already at [dst] are replaced; folders are merged. */
private fun copyItem(src: File, dst: File, w: Work, job: Job) {
    checkAlive(job)
    if (src.isDirectory) {
        if (!dst.isDirectory && !dst.mkdirs()) throw IOException("Couldn't make ${dst.path}")
        for (c in src.listFiles() ?: throw IOException("Couldn't read ${src.path}")) copyItem(c, File(dst, c.name), w, job)
        dst.setLastModified(src.lastModified())
        return
    }
    w.name = src.name
    if (dst.isDirectory) throw IOException("${dst.path} is a folder")
    // Over an existing file: write next to it first, so stopping halfway keeps the old one.
    val out = if (dst.exists()) File(dst.parentFile, ".${dst.name}.part") else dst
    val buf = ByteArray(256 * 1024)
    try {
        src.inputStream().use { i ->
            out.outputStream().use { o ->
                while (true) {
                    checkAlive(job)
                    val n = i.read(buf)
                    if (n < 0) break
                    o.write(buf, 0, n)
                    w.done += n
                }
            }
        }
        if (out != dst && !out.renameTo(dst)) {
            dst.delete()
            if (!out.renameTo(dst)) throw IOException("Couldn't replace ${dst.path}")
        }
    } catch (e: Throwable) {
        out.delete()
        throw e
    }
    dst.setLastModified(src.lastModified())
}

/** Moves [src] to [dst]: a rename when it can be, else copy and delete. Folders are merged into an existing one. */
private fun moveItem(src: File, dst: File, w: Work, job: Job, size: Long = -1) {
    checkAlive(job)
    w.name = src.name
    if (!src.isDirectory) {
        if (dst.isDirectory) throw IOException("${dst.path} is a folder")
        val s = src.length()
        if (src.renameTo(dst)) { w.done += s; return }
        copyItem(src, dst, w, job)
        if (!src.delete()) throw IOException("Couldn't remove ${src.path}")
        return
    }
    if (!dst.exists()) {
        val s = if (size >= 0) size else sizeOf(src)
        if (src.renameTo(dst)) { w.done += s; return }
    }
    if (dst.exists() && !dst.isDirectory) throw IOException("${dst.path} is a file")
    if (!dst.isDirectory && !dst.mkdirs()) throw IOException("Couldn't make ${dst.path}")
    for (c in src.listFiles() ?: throw IOException("Couldn't read ${src.path}")) moveItem(c, File(dst, c.name), w, job)
    dst.setLastModified(src.lastModified())
    if (!src.delete()) throw IOException("Couldn't remove ${src.path}")
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun Commander(access: Boolean, refresh: Int, resumed: Int, requestAccess: () -> Unit, onSettings: () -> Unit, tabBar: @Composable () -> Unit) {
    val ctx = LocalContext.current
    val pick = LocalPick.current
    val config = LocalConfiguration.current
    val pl = config.locales[0].language == "pl"
    fun t(en: String, plText: String) = if (pl) plText else en
    fun nItems(n: Int) = if (pl) "$n elem." else "$n item${if (n == 1) "" else "s"}"
    // Side by side on tablets and in landscape; one above the other on a phone held upright.
    val wide = config.screenWidthDp >= 600 || config.screenWidthDp > config.screenHeightDp

    val panels = remember { listOf(Panel(0), Panel(1)) }
    var activeId by rememberSaveable { mutableIntStateOf(0) }
    val act = panels[activeId]
    val other = panels[1 - activeId]
    var naming by remember { mutableStateOf<Pair<String, File?>?>(null) }  // dialog title, file to rename (null: new folder)
    var confirm by remember { mutableStateOf<Confirm?>(null) }
    var menu by remember { mutableStateOf(false) }

    for (p in panels) key(p.id) {
        LaunchedEffect(p.path, p.tick, p.sort, p.desc, refresh, access, FileOps.finished) {
            if (!access) return@LaunchedEffect
            if (!File(p.path).isDirectory) { p.go(File(p.path)); return@LaunchedEffect }
            p.data = withContext(Dispatchers.IO) { listPanel(File(p.path), p.sort, p.desc) }
        }
    }
    // Back in the app: a panel lists again only if its folder changed meanwhile (its date moves when something in
    // it is added, removed or renamed).
    LaunchedEffect(resumed) {
        if (!access) return@LaunchedEffect
        for (p in panels) {
            val d = p.data?.takeIf { it.path == p.path } ?: continue
            if (withContext(Dispatchers.IO) { File(d.path).lastModified() } != d.listing.stamp) p.tick++
        }
    }

    fun reload() { for (p in panels) { if (!p.dir.isDirectory) p.go(p.dir); p.tick++ } }
    fun scan(files: List<File>) = mediaScan(ctx, files)
    fun chosen(p: Panel) = p.data?.listing?.files.orEmpty().filter { it.absolutePath in p.selected }
    // Copy, move and delete run in FileOps.scope with their state in FileOps, so turning the phone or switching dark
    // mode doesn't cancel them; when one ends, FileOps.finished makes whichever screen is showing list again.
    val app = ctx.applicationContext

    fun transfer(move: Boolean, from: Panel, to: Panel) {
        val list = chosen(from)
        val target = to.dir
        if (list.isEmpty()) return
        if (move && from.path == to.path) return toast(ctx, t("Both panels show the same folder", "Oba panele pokazują ten sam folder"))
        val w = Work(if (move) t("Moving", "Przenoszenie") else t("Copying", "Kopiowanie"), list.size)
        val where = place(target, pl)
        FileOps.work = w
        from.selected = emptySet()
        w.job = FileOps.scope.launch {
            var failed = 0
            val touched = mutableListOf<File>()
            var always: Choice? = null
            try {
                val sizes = withContext(Dispatchers.IO) { list.map { sizeOf(it) } }
                w.total = sizes.sum()
                for ((i, src) in list.withIndex()) {
                    w.index = i + 1; w.name = src.name
                    if (target.absolutePath == src.absolutePath || target.absolutePath.startsWith(src.absolutePath + "/")) { failed++; w.done += sizes[i]; continue }  // into itself
                    var dst = File(target, src.name)
                    if (dst.absolutePath == src.absolutePath) dst = freeName(target, src.name)  // copy within the same folder
                    else if (dst.exists()) {
                        // A file where a folder is (or the other way round) can't be replaced or merged: keep both.
                        val c = if (dst.isDirectory != src.isDirectory) Choice.Both else always ?: run {
                            val answer = CompletableDeferred<Pair<Choice, Boolean>>()
                            FileOps.conflict = Conflict(src.name, where, src.isDirectory, answer)
                            val (ch, all) = answer.await()
                            FileOps.conflict = null
                            if (all) always = ch
                            ch
                        }
                        when (c) {
                            Choice.Skip -> { w.done += sizes[i]; continue }
                            Choice.Both -> dst = freeName(target, src.name)
                            Choice.Replace -> {}
                        }
                    }
                    val ok = withContext(Dispatchers.IO) {
                        val job = coroutineContext.job
                        try {
                            if (move) moveItem(src, dst, w, job, sizes[i]) else copyItem(src, dst, w, job)
                            true
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            false
                        }
                    }
                    if (ok) { touched += dst; if (move) touched += src } else failed++
                }
            } finally {
                FileOps.conflict = null
                FileOps.work = null
                FileOps.finished++
                mediaScan(app, touched)
                if (failed > 0) toast(app, t("$failed of ${list.size} failed", "Nie udało się: $failed z ${list.size}"))
            }
        }
    }

    fun delete(p: Panel, list: List<File>) {
        val w = Work(t("Deleting", "Usuwanie"), list.size)
        FileOps.work = w
        p.selected = emptySet()
        w.job = FileOps.scope.launch {
            var failed = 0
            try {
                for ((i, f) in list.withIndex()) {
                    w.index = i + 1; w.name = f.name
                    if (!withContext(Dispatchers.IO) { f.deleteRecursively() }) failed++
                }
            } finally {
                FileOps.work = null
                FileOps.finished++
                mediaScan(app, list)
                if (failed > 0) toast(app, t("Couldn't delete $failed of ${list.size}", "Nie udało się usunąć: $failed z ${list.size}"))
            }
        }
    }

    fun askTransfer(move: Boolean) {
        val list = chosen(act)
        if (list.isEmpty()) return
        val what = if (list.size == 1) "\"${list[0].name}\"" else nItems(list.size)
        confirm = Confirm(
            if (move) t("Move $what?", "Przenieść $what?") else t("Copy $what?", "Skopiować $what?"),
            t("To ", "Do: ") + place(other.dir, pl),
            if (move) t("Move", "Przenieś") else t("Copy", "Kopiuj"),
        ) { transfer(move, act, other) }
    }

    fun askDelete() {
        val list = chosen(act)
        if (list.isEmpty()) return
        if (!SRSettings.bool("files_confirm_delete", true)) return delete(act, list)
        confirm = Confirm(
            if (list.size == 1) t("Delete \"${list[0].name}\"?", "Usunąć \"${list[0].name}\"?") else t("Delete ${nItems(list.size)}?", "Usunąć ${nItems(list.size)}?"),
            t("Deleted files can't be recovered.", "Usuniętych plików nie da się przywrócić."),
            t("Delete", "Usuń"),
        ) { delete(act, list) }
    }

    BackHandler(act.selected.isNotEmpty() || !act.atRoot) {
        if (act.selected.isNotEmpty()) act.selected = emptySet() else act.up()
    }

    naming?.let { (title, target) ->
        var name by remember(target) { mutableStateOf(target?.name ?: "") }
        AlertDialog(
            onDismissRequest = { naming = null },
            title = { Text(title) },
            text = { OutlinedTextField(name, { name = it }, singleLine = true, label = { Text(t("Name", "Nazwa")) }) },
            confirmButton = {
                TextButton(enabled = name.isNotBlank() && '/' !in name, onClick = {
                    naming = null
                    val n = name.trim()
                    val dir = target?.parentFile ?: act.dir
                    val dst = File(dir, n)
                    val ok = when {
                        target != null && n == target.name -> true
                        // Only the case changes: storage ignores case, so go through another name. Not when a
                        // different file has that name (storage that minds case): it would be overwritten.
                        target != null && n.equals(target.name, true) && (!dst.exists() || sameFile(target, dst)) -> renameCase(target, dst)
                        dst.exists() -> false
                        target == null -> dst.mkdirs()
                        else -> target.renameTo(dst)
                    }
                    if (!ok) toast(ctx, if (dst.exists()) t("That name is taken", "Ta nazwa jest zajęta") else t("Couldn't do that here", "Nie da się tego tu zrobić"))
                    act.selected = emptySet()
                    reload()
                    scan(listOfNotNull(dst, target))
                }) { Text("OK") }
            },
            dismissButton = { TextButton(onClick = { naming = null }) { Text(t("Cancel", "Anuluj")) } },
        )
    }
    confirm?.let { c ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text(c.title) }, text = { Text(c.text) },
            confirmButton = { TextButton(onClick = { confirm = null; c.run() }) { Text(c.button) } },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text(t("Cancel", "Anuluj")) } },
        )
    }
    FileOps.conflict?.let { c ->
        var all by remember(c) { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { c.answer.complete(Choice.Skip to false) },
            title = { Text(t("Already there", "Już istnieje")) },
            text = {
                Column {
                    Text(t("\"${c.name}\" is already in ${c.where}.", "\"${c.name}\" już jest w: ${c.where}."))
                    if (c.folder) Text(t("Replace puts the folders together; files with the same name are replaced.",
                        "Zastąp łączy foldery; pliki o tej samej nazwie są zastępowane."),
                        Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall)
                    Row(Modifier.padding(top = 8.dp).clip(MaterialTheme.shapes.small).clickable { all = !all }, verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(all, { all = it })
                        Text(t("Do the same for the rest", "To samo dla pozostałych"))
                    }
                }
            },
            dismissButton = { TextButton(onClick = { c.answer.complete(Choice.Skip to all) }) { Text(t("Skip", "Pomiń")) } },
            confirmButton = {
                Row {
                    TextButton(onClick = { c.answer.complete(Choice.Both to all) }) { Text(t("Keep both", "Zachowaj oba")) }
                    TextButton(onClick = { c.answer.complete(Choice.Replace to all) }) { Text(t("Replace", "Zastąp")) }
                }
            },
        )
    }
    val w = FileOps.work
    if (w != null && FileOps.conflict == null) {
        var snap by remember(w) { mutableStateOf(w.snap()) }
        LaunchedEffect(w) { while (true) { snap = w.snap(); delay(150) } }
        AlertDialog(
            onDismissRequest = {},
            title = { Text(w.title) },
            text = {
                Column {
                    Text("${snap.index} / ${w.count}: ${snap.name}", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val bar = Modifier.fillMaxWidth().padding(vertical = 12.dp)
                    if (snap.total > 0) {
                        LinearProgressIndicator({ (snap.done.toFloat() / snap.total).coerceIn(0f, 1f) }, bar)
                        Text("${Formatter.formatShortFileSize(ctx, snap.done)} / ${Formatter.formatShortFileSize(ctx, snap.total)}",
                            style = MaterialTheme.typography.bodySmall)
                    } else LinearProgressIndicator(bar)
                }
            },
            confirmButton = { TextButton(onClick = { w.job?.cancel() }) { Text(t("Stop", "Zatrzymaj")) } },
        )
    }

    // Which way copy and move go: from the active panel to the other one.
    val arrow = if (wide) (if (activeId == 0) "→" else "←") else (if (activeId == 0) "↓" else "↑")
    val sel = act.selected.size
    Scaffold(
        bottomBar = {
            Column {
                if (access) Surface(tonalElevation = 3.dp) {
                    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                        BarAction(Icons.Default.ContentCopy, "${t("Copy", "Kopiuj")} $arrow", sel > 0) { askTransfer(false) }
                        BarAction(Icons.AutoMirrored.Filled.DriveFileMove, "${t("Move", "Przenieś")} $arrow", sel > 0) { askTransfer(true) }
                        BarAction(Icons.Default.DriveFileRenameOutline, t("Rename", "Nazwa"), sel == 1) {
                            naming = t("Rename", "Zmień nazwę") to chosen(act).firstOrNull()
                        }
                        BarAction(Icons.Default.CreateNewFolder, t("Folder", "Folder")) { naming = t("New folder", "Nowy folder") to null }
                        BarAction(Icons.Default.Delete, t("Delete", "Usuń"), sel > 0) { askDelete() }
                        Box(Modifier.weight(1f)) {
                            Row(Modifier.fillMaxWidth()) { BarAction(Icons.Default.MoreVert, t("More", "Więcej")) { menu = true } }
                            DropdownMenu(menu, { menu = false }) {
                                DropdownMenuItem({ Text(t("Swap panels", "Zamień panele")) }, onClick = {
                                    menu = false
                                    val a = panels[0].dir
                                    panels[0].go(panels[1].dir); panels[1].go(a)
                                })
                                DropdownMenuItem({ Text(t("Same folder in the other panel", "Ten sam folder w drugim panelu")) }, onClick = {
                                    menu = false; other.go(act.dir)
                                })
                                val files = act.data?.listing?.files.orEmpty()
                                val allSelected = files.isNotEmpty() && sel == files.size
                                DropdownMenuItem({ Text(if (allSelected) t("Select none", "Odznacz wszystko") else t("Select all", "Zaznacz wszystko")) }, onClick = {
                                    menu = false
                                    act.selected = if (allSelected) emptySet() else files.map { it.absolutePath }.toSet()
                                })
                                DropdownMenuItem({ Text(t("Refresh", "Odśwież")) }, onClick = { menu = false; reload() })
                                DropdownMenuItem({ Text(t("Settings", "Ustawienia")) }, onClick = { menu = false; onSettings() })
                            }
                        }
                    }
                }
                tabBar()
            }
        },
    ) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            if (!access) {
                AccessCard(requestAccess)
                return@Box
            }
            val line = MaterialTheme.colorScheme.outlineVariant
            val open = { f: File -> openFile(ctx, f, pick) }
            if (wide) Row(Modifier.fillMaxSize()) {
                PanelView(panels[0], activeId == 0, pl, { activeId = 0 }, open, Modifier.weight(1f).fillMaxHeight())
                Box(Modifier.width(1.dp).fillMaxHeight().background(line))
                PanelView(panels[1], activeId == 1, pl, { activeId = 1 }, open, Modifier.weight(1f).fillMaxHeight())
            } else Column(Modifier.fillMaxSize()) {
                PanelView(panels[0], activeId == 0, pl, { activeId = 0 }, open, Modifier.weight(1f).fillMaxWidth())
                Box(Modifier.height(1.dp).fillMaxWidth().background(line))
                PanelView(panels[1], activeId == 1, pl, { activeId = 1 }, open, Modifier.weight(1f).fillMaxWidth())
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PanelView(p: Panel, active: Boolean, pl: Boolean, onActivate: () -> Unit, onOpen: (File) -> Unit, modifier: Modifier) {
    val ctx = LocalContext.current
    fun t(en: String, plText: String) = if (pl) plText else en
    val activate by rememberUpdatedState(onActivate)
    val dateFormat = remember { DateFormat.getDateFormat(ctx) }
    val timeFormat = remember { DateFormat.getTimeFormat(ctx) }
    val data = p.data?.takeIf { it.path == p.path }
    val list = data?.listing?.files
    val state = remember(p.path) { LazyListState() }
    var sortMenu by remember { mutableStateOf(false) }

    // Back up out of a folder: show the folder we came from.
    LaunchedEffect(data) {
        val from = p.cameFrom ?: return@LaunchedEffect
        val i = list?.indexOfFirst { it.name == from } ?: -1
        if (i >= 0) state.scrollToItem((i + 1 - 2).coerceAtLeast(0))
        p.cameFrom = null
    }

    // Any touch in the panel makes it the active one (without taking the touch away from the rows).
    Column(modifier.pointerInput(Unit) {
        awaitEachGesture { awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial); activate() }
    }) {
        val head = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant
        val onHead = if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant
        Row(Modifier.fillMaxWidth().background(head).padding(start = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(place(p.dir, pl), Modifier.weight(1f).horizontalScroll(remember(p.path) { ScrollState(Int.MAX_VALUE) }),
                color = onHead, style = MaterialTheme.typography.labelLarge, maxLines = 1, softWrap = false)
            Box {
                IconButton(onClick = { sortMenu = true }, modifier = Modifier.size(36.dp)) { Icon(Icons.AutoMirrored.Filled.Sort, t("Sort", "Sortuj"), tint = onHead) }
                DropdownMenu(sortMenu, { sortMenu = false }) {
                    for ((key, label) in listOf("name" to t("Name", "Nazwa"), "size" to t("Size", "Rozmiar"), "date" to t("Date", "Data"))) {
                        val mark = if (p.sort == key) (if (p.desc) " ↓" else " ↑") else ""
                        DropdownMenuItem({ Text(label + mark, fontWeight = if (p.sort == key) FontWeight.Bold else null) },
                            onClick = { sortMenu = false; p.sortBy(key) })
                    }
                }
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (data != null && list != null) LazyColumn(Modifier.fillMaxSize(), state = state) {
                if (!p.atRoot) item(key = "..") {
                    Row(Modifier.fillMaxWidth().clickable { p.up() }.padding(horizontal = 8.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(36.dp), contentAlignment = Alignment.Center) {
                            Icon(Icons.Default.ArrowUpward, null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Spacer(Modifier.width(6.dp))
                        Text("..", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Bold)
                    }
                }
                if (list.isEmpty()) item(key = "empty") {
                    Text(t("Empty folder", "Pusty folder"), Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall)
                }
                items(list, key = { it.absolutePath }) { f ->
                    val info = data.listing.info.getValue(f.absolutePath)
                    val isSel = f.absolutePath in p.selected
                    Row(
                        Modifier.fillMaxWidth()
                            .background(if (isSel) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
                            .combinedClickable(
                                onClick = {
                                    when {
                                        p.selected.isNotEmpty() -> p.toggle(f)
                                        info.dir -> p.go(f)
                                        else -> onOpen(f)
                                    }
                                },
                                onLongClick = { p.toggle(f) },
                            )
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        // The icon works as a checkbox.
                        Box(Modifier.size(36.dp).clip(CircleShape).clickable { p.toggle(f) }, contentAlignment = Alignment.Center) {
                            Icon(if (isSel) Icons.Default.CheckCircle else info.icon, if (isSel) t("Selected", "Zaznaczony") else null, Modifier.size(22.dp),
                                tint = if (isSel || info.dir) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Spacer(Modifier.width(6.dp))
                        Column(Modifier.weight(1f)) {
                            Text(f.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium,
                                fontWeight = if (info.dir) FontWeight.Medium else null)
                            Row {
                                val small = MaterialTheme.typography.bodySmall
                                val dim = MaterialTheme.colorScheme.onSurfaceVariant
                                Text(if (info.dir) (if (pl) "${info.items} elem." else "${info.items} item${if (info.items == 1) "" else "s"}")
                                    else Formatter.formatShortFileSize(ctx, info.size), Modifier.weight(1f), style = small, color = dim, maxLines = 1)
                                Text("${dateFormat.format(info.modified)} ${timeFormat.format(info.modified)}", style = small, color = dim, maxLines = 1)
                            }
                        }
                    }
                }
            }
        }
        // "12 items · 2 selected, 4.2 MB · 20 GB free"
        if (data != null) {
            val chosen = data.listing.files.filter { it.absolutePath in p.selected }
            val parts = buildList {
                val n = data.listing.files.size
                add(if (pl) "$n elem." else "$n item${if (n == 1) "" else "s"}")
                if (chosen.isNotEmpty()) {
                    val bytes = chosen.sumOf { data.listing.info[it.absolutePath]?.size ?: 0L }
                    add(t("${chosen.size} selected", "zaznaczono ${chosen.size}") +
                        (if (bytes > 0) ", " + Formatter.formatShortFileSize(ctx, bytes) else ""))
                }
                add(t("${Formatter.formatShortFileSize(ctx, data.free)} free", "wolne ${Formatter.formatShortFileSize(ctx, data.free)}"))
            }
            Text(parts.joinToString(" · "), Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerLow)
                .padding(horizontal = 10.dp, vertical = 2.dp),
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
                overflow = TextOverflow.Ellipsis)
        }
    }
}
