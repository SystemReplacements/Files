package org.sysreplace.files

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.text.format.DateFormat
import android.text.format.Formatter
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Android
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.DriveFileMove
import androidx.compose.material.icons.filled.DriveFileRenameOutline
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.VerticalSplit
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.BottomAppBar
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.sysreplace.common.PrefChoice
import org.sysreplace.common.PrefSwitch
import org.sysreplace.common.Release
import org.sysreplace.common.SRActivity
import org.sysreplace.common.SRAppTheme
import org.sysreplace.common.SRSettings
import org.sysreplace.common.SettingsScreen
import org.sysreplace.common.SettingsSection
import org.sysreplace.common.tr
import java.io.File

class MainActivity : SRActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Picking.mime = if (intent?.action == Intent.ACTION_GET_CONTENT) intent.type ?: "*/*" else null
        if (savedInstanceState == null) OpenDir.path = folderOf(intent)
        if (Picking.mime != null && savedInstanceState == null)
            toast(this, if (Picking.mime!!.startsWith("image/")) "Tap a picture to choose it" else "Tap a file to choose it")
        setContent { SRAppTheme { FilesApp() } }
    }
}

/** Set while another app asked for a file (GET_CONTENT): tapping a file returns it instead of opening it. */
internal object Picking { var mime: String? = null }

/** A folder another app asked to show (VIEW of a folder), opened once in the Files tab. */
internal object OpenDir { var path: String? = null }

/** The folder in a VIEW request: a file:// path, or a storage document (content://com.android.externalstorage.documents/…). */
private fun folderOf(i: Intent?): String? {
    if (i?.action != Intent.ACTION_VIEW) return null
    val u = i.data ?: return null
    val path = when (u.scheme) {
        "file" -> u.path
        "content" -> {
            if (u.authority != "com.android.externalstorage.documents") return null
            val id = runCatching { android.provider.DocumentsContract.getDocumentId(u) }.getOrNull()
                ?: runCatching { android.provider.DocumentsContract.getTreeDocumentId(u) }.getOrNull() ?: return null
            if (!id.startsWith("primary:")) return null
            File(ROOT, id.removePrefix("primary:")).path
        }
        else -> null
    } ?: return null
    return path.takeIf { File(it).isDirectory }
}

private fun matches(f: File, want: String): Boolean {
    if (want == "*/*" || want.isBlank()) return true
    val m = mime(f)
    return if (want.endsWith("/*")) m.startsWith(want.dropLast(1)) else m == want
}

/** Empty until the first public release; entries start from then on. */
private val CHANGELOG = emptyList<Release>()

internal val ROOT: File = Environment.getExternalStorageDirectory()

/** Shortcuts shown in the top folder. */
private val PLACES = listOf("Download", "DCIM", "Pictures", "Documents", "Music", "Movies")

internal fun hasAccess(ctx: Context) =
    if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
    else ContextCompat.checkSelfPermission(ctx, Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

internal fun toast(ctx: Context, msg: String) = Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()

internal fun mime(f: File) = MimeTypeMap.getSingleton().getMimeTypeFromExtension(f.extension.lowercase()) ?: "*/*"

internal fun uriOf(ctx: Context, f: File): Uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f)

/** Opens [f] in the app the user picks for its type. */
internal fun openFile(ctx: Context, f: File) {
    Picking.mime?.let { want ->
        val act = ctx as? android.app.Activity ?: return@let
        if (!matches(f, want)) { toast(ctx, if (want.startsWith("image/")) "Choose a picture" else "This kind of file can't be chosen here"); return }
        val uri = uriOf(ctx, f)
        val result = Intent().setDataAndType(uri, mime(f)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        result.clipData = android.content.ClipData.newRawUri(f.name, uri)
        act.setResult(android.app.Activity.RESULT_OK, result)
        act.finish()
        return
    }
    // Write access too, so an editor (like Viewer's text editor) can save back into the same file.
    val i = Intent(Intent.ACTION_VIEW).setDataAndType(uriOf(ctx, f), mime(f))
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or (if (f.canWrite()) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0))
    if (runCatching { ctx.startActivity(i) }.isFailure) toast(ctx, "No app can open this file")
}

internal fun iconOf(f: File, dir: Boolean = f.isDirectory): ImageVector {
    if (dir) return Icons.Default.Folder
    val m = mime(f)
    return when {
        m.startsWith("image/") -> Icons.Default.Image
        m.startsWith("video/") -> Icons.Default.Movie
        m.startsWith("audio/") -> Icons.Default.MusicNote
        f.extension.equals("apk", true) -> Icons.Default.Android
        f.extension.lowercase() in setOf("zip", "rar", "7z", "tar", "gz", "xz") -> Icons.Default.FolderZip
        else -> Icons.Default.Description
    }
}

/** What a row shows, read from storage once per listing (each read is a slow call on shared storage). */
internal class RowInfo(val dir: Boolean, val modified: Long, val size: Long, val items: Int, val icon: ImageVector)

internal class Listing(val files: List<File>, val info: Map<String, RowInfo>)

/** The folder's contents, filtered and sorted as the settings say, with what each row shows. */
private fun listDir(dir: File, query: String): Listing {
    val hidden = SRSettings.bool("files_hidden", false)
    val all = (dir.listFiles() ?: emptyArray()).filter { hidden || !it.name.startsWith(".") }
        .filter { query.isBlank() || it.name.contains(query, true) }
    val info = HashMap<String, RowInfo>(all.size * 2)
    for (f in all) {
        val d = f.isDirectory
        info[f.absolutePath] = RowInfo(d, f.lastModified(), if (d) 0 else f.length(), if (d) f.list()?.size ?: 0 else 0, iconOf(f, d))
    }
    fun i(f: File) = info.getValue(f.absolutePath)
    val order: Comparator<File> = when (SRSettings.string("files_sort", "name")) {
        "date" -> compareByDescending { i(it).modified }
        "size" -> compareByDescending { i(it).size }
        else -> compareBy { it.name.lowercase() }
    }
    val sorted = if (SRSettings.bool("files_folders_first", true)) all.sortedWith(compareBy<File> { !i(it).dir }.then(order))
    else all.sortedWith(order)
    return Listing(sorted, info)
}

/** A name in [dir] that's free: "photo.jpg", then "photo (1).jpg", ... */
internal fun freeName(dir: File, name: String): File {
    var f = File(dir, name)
    var i = 1
    val base = name.substringBeforeLast('.').takeIf { name.contains('.') && !name.startsWith(".") } ?: name
    val ext = if (base == name) "" else "." + name.substringAfterLast('.')
    while (f.exists()) f = File(dir, "$base (${i++})$ext")
    return f
}

/** Files waiting to be pasted. */
private data class Clip(val paths: List<String>, val move: Boolean)

private data class Ask(val title: String, val text: String, val button: String, val run: suspend () -> Unit)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
private fun FilesApp() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var access by remember { mutableStateOf(hasAccess(ctx)) }
    var path by rememberSaveable { mutableStateOf(ROOT.absolutePath) }
    val dir = File(path)
    var tick by remember { mutableIntStateOf(0) }
    var selected by remember { mutableStateOf(setOf<String>()) }
    var clip by remember { mutableStateOf<Clip?>(null) }
    var searching by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var settings by rememberSaveable { mutableStateOf(false) }
    var naming by remember { mutableStateOf<Pair<String, File?>?>(null) }  // dialog title, file to rename (null: new folder)
    var ask by remember { mutableStateOf<Ask?>(null) }
    var working by remember { mutableStateOf<String?>(null) }

    @Suppress("DEPRECATION") val owner = androidx.compose.ui.platform.LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) { access = hasAccess(ctx); tick++ } }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    val askLegacy = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { access = hasAccess(ctx) }

    if (settings) {
        SettingsScreen("Files", CHANGELOG, onBack = { settings = false; tick++ }) {
            SettingsSection("Files", "Sorting, hidden files, deleting") {
                PrefChoice("files_sort", "name", "Sort by", listOf("name" to "Name", "date" to "Date modified", "size" to "Size"))
                PrefSwitch("files_folders_first", true, "Folders first")
                PrefSwitch("files_hidden", false, "Show hidden files", "Files and folders whose name starts with a dot")
                PrefSwitch("files_confirm_delete", true, "Ask before deleting")
            }
        }
        return
    }

    // 0: the folder view below, 1: the two-panel Commander (Commander.kt).
    var tab by rememberSaveable { mutableIntStateOf(SRSettings.string("files_tab", "0").toIntOrNull() ?: 0) }
    fun pickTab(t: Int) { tab = t; SRSettings.set("files_tab", "$t") }
    LaunchedEffect(Unit) { OpenDir.path?.let { path = it; tab = 0 }; OpenDir.path = null }
    fun requestAccess() {
        if (Build.VERSION.SDK_INT >= 30) {
            runCatching {
                ctx.startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${ctx.packageName}")))
            }.onFailure { ctx.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
        } else askLegacy.launch(arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE))
    }
    if (tab == 1) {
        Commander(access, tick, ::requestAccess, onSettings = { settings = true }, tabBar = { TabBar(1, ::pickTab) })
        return
    }

    val listing by produceState<Listing?>(null, path, tick, query, access) {
        value = if (!access) Listing(emptyList(), emptyMap()) else withContext(Dispatchers.IO) { listDir(dir, query) }
    }
    val entries = listing?.files
    val selecting = selected.isNotEmpty()
    val chosen = entries.orEmpty().filter { it.absolutePath in selected }

    fun go(f: File) { path = f.absolutePath; selected = emptySet(); query = ""; searching = false }
    fun changed(vararg files: File) {
        MediaScannerConnection.scanFile(ctx, files.map { it.absolutePath }.toTypedArray(), null, null)
        tick++
    }
    fun open(f: File) {
        if (f.isDirectory) return go(f)
        openFile(ctx, f)
    }
    fun share(files: List<File>) {
        val uris = ArrayList(files.map { uriOf(ctx, it) })
        val i = if (uris.size == 1) Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0]).setType(mime(files[0]))
        else Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris).setType("*/*")
        ctx.startActivity(Intent.createChooser(i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null))
    }
    fun delete(files: List<File>) {
        selected = emptySet()
        scope.launch {
            working = "Deleting…"
            val ok = withContext(Dispatchers.IO) { files.count { it.deleteRecursively() } }
            working = null
            if (ok < files.size) toast(ctx, "Couldn't delete ${files.size - ok} of ${files.size}")
            changed(*files.toTypedArray())
        }
    }
    fun paste(c: Clip) {
        clip = null
        scope.launch {
            var failed = 0
            val made = mutableListOf<File>()
            c.paths.map(::File).forEachIndexed { i, src ->
                working = "${if (c.move) "Moving" else "Copying"} ${i + 1} of ${c.paths.size}: ${src.name}"
                val ok = withContext(Dispatchers.IO) {
                    runCatching {
                        if (dir.absolutePath == src.absolutePath || dir.absolutePath.startsWith(src.absolutePath + "/"))
                            error("Can't put a folder inside itself")
                        if (c.move && src.parentFile?.absolutePath == dir.absolutePath) return@runCatching
                        val dst = freeName(dir, src.name)
                        if (!(c.move && src.renameTo(dst))) {
                            src.copyRecursively(dst)
                            if (c.move) src.deleteRecursively()
                        }
                        made += dst
                        if (c.move) made += src
                    }.isSuccess
                }
                if (!ok) failed++
            }
            working = null
            if (failed > 0) toast(ctx, "$failed item${if (failed == 1) "" else "s"} failed")
            changed(*made.toTypedArray())
        }
    }

    BackHandler(selecting || searching || path != ROOT.absolutePath) {
        when {
            selecting -> selected = emptySet()
            searching -> { searching = false; query = "" }
            else -> dir.parentFile?.let(::go)
        }
    }

    naming?.let { (title, target) ->
        var name by remember(target) { mutableStateOf(target?.name ?: "") }
        AlertDialog(
            onDismissRequest = { naming = null },
            title = { Text(title) },
            text = { OutlinedTextField(name, { name = it }, singleLine = true, label = { Text("Name") }) },
            confirmButton = {
                TextButton(enabled = name.isNotBlank() && '/' !in name, onClick = {
                    naming = null; selected = emptySet()
                    val dst = File(target?.parentFile ?: dir, name.trim())
                    val ok = when {
                        dst.exists() -> false
                        target == null -> dst.mkdirs()
                        else -> target.renameTo(dst)
                    }
                    if (!ok) toast(ctx, if (dst.exists()) "That name is taken" else "Couldn't do that here")
                    changed(*listOfNotNull(dst, target).toTypedArray())
                }) { Text("OK") }
            },
            dismissButton = { TextButton(onClick = { naming = null }) { Text("Cancel") } },
        )
    }
    ask?.let { a ->
        AlertDialog(
            onDismissRequest = { ask = null },
            title = { Text(a.title) }, text = { Text(a.text) },
            confirmButton = { TextButton(onClick = { ask = null; scope.launch { a.run() } }) { Text(a.button) } },
            dismissButton = { TextButton(onClick = { ask = null }) { Text("Cancel") } },
        )
    }

    Scaffold(
        topBar = {
            Column {
                when {
                    selecting -> TopAppBar(
                        title = { Text("${selected.size} selected") },
                        navigationIcon = { IconButton(onClick = { selected = emptySet() }) { Icon(Icons.Default.Close, "Cancel selection") } },
                    )
                    searching -> TopAppBar(
                        title = {
                            TextField(query, { query = it }, placeholder = { Text("Search in ${dir.name.ifEmpty { "this folder" }}") },
                                singleLine = true, modifier = Modifier.fillMaxWidth(),
                                colors = TextFieldDefaults.colors(focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent))
                        },
                        navigationIcon = { IconButton(onClick = { searching = false; query = "" }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Close search") } },
                    )
                    else -> TopAppBar(
                        title = { Text(if (path == ROOT.absolutePath) "Files" else dir.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        navigationIcon = {
                            if (path != ROOT.absolutePath) IconButton(onClick = { dir.parentFile?.let(::go) }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Up") }
                        },
                        actions = {
                            IconButton(onClick = { searching = true }) { Icon(Icons.Default.Search, "Search") }
                            IconButton(onClick = { settings = true }) { Icon(Icons.Outlined.Settings, "Settings") }
                        },
                    )
                }
                if (access) Crumbs(dir, ::go)
                working?.let {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text(it, Modifier.padding(horizontal = 16.dp, vertical = 4.dp), style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        bottomBar = {
            val c = clip
            when {
                selecting -> BottomAppBar {
                    BarAction(Icons.Default.SelectAll, "All") { selected = entries.orEmpty().map { it.absolutePath }.toSet() }
                    BarAction(Icons.Default.ContentCopy, "Copy") { clip = Clip(selected.toList(), move = false); selected = emptySet() }
                    BarAction(Icons.Default.DriveFileMove, "Move") { clip = Clip(selected.toList(), move = true); selected = emptySet() }
                    BarAction(Icons.Default.DriveFileRenameOutline, "Rename", chosen.size == 1) { naming = "Rename" to chosen.first() }
                    BarAction(Icons.Default.Share, "Share", chosen.isNotEmpty() && chosen.none { it.isDirectory }) { share(chosen) }
                    BarAction(Icons.Default.Delete, "Delete") {
                        val list = chosen
                        if (SRSettings.bool("files_confirm_delete", true)) ask = Ask(
                            if (list.size == 1) "Delete ${list[0].name}?" else "Delete ${list.size} items?",
                            "Deleted files can't be recovered.", "Delete") { delete(list) }
                        else delete(list)
                    }
                }
                c != null -> BottomAppBar {
                    Text("${c.paths.size} item${if (c.paths.size == 1) "" else "s"} to ${if (c.move) "move" else "copy"}",
                        Modifier.weight(1f).padding(start = 16.dp))
                    TextButton(onClick = { clip = null }) { Text("Cancel") }
                    Button(onClick = { paste(c) }, modifier = Modifier.padding(end = 12.dp)) { Text(if (c.move) "Move here" else "Paste here") }
                }
                else -> TabBar(0, ::pickTab)
            }
        },
        floatingActionButton = {
            if (access && !selecting && clip == null) FloatingActionButton(onClick = { naming = "New folder" to null }) {
                Icon(Icons.Default.CreateNewFolder, "New folder")
            }
        },
    ) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            if (!access) {
                AccessCard(::requestAccess)
                return@Box
            }
            val list = entries ?: return@Box
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 88.dp)) {
                if (path == ROOT.absolutePath && !searching && !selecting) item {
                    Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PLACES.map { File(ROOT, it) }.filter { it.isDirectory }.forEach { f ->
                            AssistChip(onClick = { go(f) }, label = { Text(f.name) }, leadingIcon = { Icon(Icons.Default.Folder, null, Modifier.size(18.dp)) })
                        }
                    }
                }
                if (list.isEmpty()) item {
                    Text(if (query.isBlank()) "This folder is empty." else "No matches.", Modifier.padding(24.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                items(list, key = { it.absolutePath }) { f ->
                    val isSel = f.absolutePath in selected
                    fun toggle() { selected = if (isSel) selected - f.absolutePath else selected + f.absolutePath }
                    Row(
                        Modifier.fillMaxWidth()
                            .background(if (isSel) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
                            .combinedClickable(onClick = { if (selecting) toggle() else open(f) }, onLongClick = { if (clip == null) toggle() })
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (selecting) Checkbox(isSel, { toggle() }, Modifier.padding(end = 4.dp))
                        val info = listing?.info?.get(f.absolutePath)
                        Box(Modifier.size(40.dp).clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.primaryContainer),
                            contentAlignment = Alignment.Center) {
                            Icon(info?.icon ?: Icons.Default.Description, null, tint = MaterialTheme.colorScheme.onPrimaryContainer)
                        }
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(f.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (info != null) Text(subtitle(ctx, info), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}

private fun subtitle(ctx: Context, i: RowInfo): String {
    val date = DateFormat.getMediumDateFormat(ctx).format(i.modified)
    return if (i.dir) "$date · ${i.items} item${if (i.items == 1) "" else "s"}"
    else "$date · ${Formatter.formatShortFileSize(ctx, i.size)}"
}

/** Asks for "All files access", without which neither tab can show anything. */
@Composable
internal fun AccessCard(onAllow: () -> Unit) {
    Card(Modifier.fillMaxWidth().padding(16.dp)) {
        Column(Modifier.padding(16.dp)) {
            Text("Allow access to your files", fontWeight = FontWeight.Bold)
            Text("Files needs \"All files access\" to show and change what's on your phone's storage. Nothing leaves the phone.",
                Modifier.padding(vertical = 8.dp))
            Button(onClick = onAllow) { Text("Allow") }
        }
    }
}

/** Switches between the folder view and Commander. */
@Composable
internal fun TabBar(tab: Int, onTab: (Int) -> Unit) {
    NavigationBar {
        NavigationBarItem(tab == 0, { onTab(0) }, { Icon(Icons.Default.Folder, null) }, label = { Text(tr("Files", "Pliki")) })
        NavigationBarItem(tab == 1, { onTab(1) }, { Icon(Icons.Default.VerticalSplit, null) }, label = { Text(tr("Commander", "Dwa panele")) })
    }
}

/** "Files › DCIM › Camera": tap a part to go there. */
@Composable
private fun Crumbs(dir: File, go: (File) -> Unit) {
    val parts = generateSequence(dir) { it.parentFile }.takeWhile { it.absolutePath.startsWith(ROOT.absolutePath) }.toList().reversed()
    if (parts.size <= 1) return
    Row(Modifier.horizontalScroll(rememberScrollState(Int.MAX_VALUE)).padding(horizontal = 12.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically) {
        parts.forEachIndexed { i, p ->
            if (i > 0) Icon(Icons.Default.ChevronRight, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(if (i == 0) "Storage" else p.name, Modifier.clip(RoundedCornerShape(6.dp)).clickable { go(p) }.padding(horizontal = 6.dp, vertical = 4.dp),
                style = MaterialTheme.typography.labelLarge,
                color = if (i == parts.lastIndex) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** One labelled button of the bar at the bottom. */
@Composable
internal fun RowScope.BarAction(icon: ImageVector, label: String, enabled: Boolean = true, onClick: () -> Unit) {
    val c = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
    Column(Modifier.weight(1f).clickable(enabled = enabled, onClick = onClick).padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(icon, null, tint = c)
        Text(label, style = MaterialTheme.typography.labelMedium, color = c, maxLines = 1)
    }
}
