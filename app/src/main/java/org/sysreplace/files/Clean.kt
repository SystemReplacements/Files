package org.sysreplace.files

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.runtime.saveable.rememberSaveable
import org.sysreplace.common.PrefChoice
import org.sysreplace.common.PrefSwitch
import org.sysreplace.common.Release
import org.sysreplace.common.SRActivity
import org.sysreplace.common.SettingsScreen
import org.sysreplace.common.SettingsSection
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Android
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Cached
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.FolderDelete
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.HourglassEmpty
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import android.media.MediaScannerConnection
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.sysreplace.common.SRAppTheme
import org.sysreplace.shizuku.Shell
import org.sysreplace.shizuku.ShizukuBanner


class CleanerModel(app: Application) : AndroidViewModel(app) {
    val cleaner = Cleaner(app)
    var groups by mutableStateOf<List<Group>?>(null)
    var scanning by mutableStateOf(false)
    /** Whether the last scan had Shizuku: one without it misses app caches, Android/data and obb. */
    var scannedWithShell = false
    var progress by mutableStateOf("")
    var cleaning by mutableStateOf(false)
    var message by mutableStateOf<String?>(null)
    var storage by mutableStateOf(cleaner.storage())
    val selected = mutableStateMapOf<String, Boolean>()
    /** Actions ticked for the Clean button. */
    val ticked = mutableStateMapOf<Kind, Boolean>()

    fun scan() {
        if (scanning) return
        scanning = true
        scannedWithShell = Shell.ready
        viewModelScope.launch {
            if (Shell.ready && (!cleaner.hasFiles() || !cleaner.hasUsage())) cleaner.grantWithShizuku()
            progress = "Checking apps…"
            val apps = withContext(Dispatchers.IO) { cleaner.appGroups() }
            progress = "Looking for leftovers…"
            // Package query and folder sizes: too slow for the main thread.
            val left = withContext(Dispatchers.IO) { cleaner.leftovers() }
            progress = "Scanning files…"
            val files = withContext(Dispatchers.IO) { cleaner.scanFiles { n -> progress = "Scanning files… $n" } }
            val all = buildList { add(apps[0]); add(left); addAll(files); addAll(apps.drop(1)) }
            selected.clear()
            all.forEach { g -> if (g.kind.selectable && cacheUsable(g)) g.items.forEach { if (it.preselect) selected[it.id] = true } }
            // Actions with files picked for removal start ticked; the rest wait for the user.
            ticked.clear()
            all.forEach { g -> if (g.kind.selectable && cacheUsable(g) && g.items.any { selected[it.id] == true }) ticked[g.kind] = true }
            groups = all
            storage = cleaner.storage()
            scanning = false
        }
    }

    /** Other apps' caches can only be cleared with Shizuku. */
    fun cacheUsable(g: Group) = g.kind != Kind.Cache || Shell.ready

    fun isSelected(i: Item) = selected[i.id] == true
    fun toggle(i: Item) {
        val on = !isSelected(i)
        // App caches can only be cleared together, so they are selected together.
        if (i.kind == Kind.Cache) groups.orEmpty().firstOrNull { it.kind == Kind.Cache }?.let { setAll(it, on) } else selected[i.id] = on
        if (on) ticked[i.kind] = true   // picking files ticks their action
    }
    fun setAll(g: Group, on: Boolean) { g.items.forEach { selected[it.id] = on }; if (on) ticked[g.kind] = true }

    fun selectedItems(): List<Item> = groups.orEmpty().filter { it.kind.selectable && cacheUsable(it) }
        .flatMap { it.items }.filter { isSelected(it) }

    fun isTicked(k: Kind) = ticked[k] == true
    /** What the Clean button removes: the selected items of the ticked actions. A file listed under two ticked
     *  actions counts once (only after filtering, so an unticked action can't hide it); the non-duplicate entry
     *  wins, since a duplicate may be held back to protect its kept copy. */
    fun toClean(): List<Item> = selectedItems().filter { isTicked(it.kind) }
        .sortedBy { it.kind == Kind.Duplicates }.distinctBy { it.path ?: it.id }

    fun clean() {
        val items = toClean()
        if (items.isEmpty() || cleaning) return
        cleaning = true
        viewModelScope.launch {
            val (freed, failed) = withContext(Dispatchers.IO) { cleaner.clean(items) }
            message = "Freed ${fmt(freed)}" + if (failed > 0) " · $failed item${if (failed == 1) "" else "s"} could not be removed" else ""
            cleaning = false
            duCache.clear()
            scan()
        }
    }

    // ------------------------------------------------------------------ Disk usage tab
    /** The folder shown in the Disk usage tab. */
    var duDir by mutableStateOf(cleaner.root.path)
    /** Folders already measured, so going back up is instant. */
    val duCache = mutableStateMapOf<String, Usage>()
    var duBusy by mutableStateOf(false)
    var duCounted by mutableStateOf(0)
    var duMessage by mutableStateOf<String?>(null)
    private var duJob: Job? = null

    fun openDir(path: String) { duDir = path; duMessage = null; measure() }

    fun measure(again: Boolean = false) {
        val dir = duDir
        if (again) duCache.clear() else if (dir in duCache) { duJob?.cancel(); duBusy = false; return }
        duJob?.cancel()
        duBusy = true
        duCounted = 0
        duJob = viewModelScope.launch {
            val job = coroutineContext[Job]!!
            val u = withContext(Dispatchers.IO) { DiskUsage.measure(File(dir), { job.isActive }) { n -> duCounted = n } }
            duCache[dir] = u
            duBusy = false
        }
    }

    fun delete(e: Entry) {
        viewModelScope.launch {
            val ok = withContext(Dispatchers.IO) { File(e.path).delete() }
            if (ok) {
                MediaScannerConnection.scanFile(getApplication(), arrayOf(e.path), null, null)
                duCache.keys.toList().forEach { k -> duCache[k]?.let { duCache[k] = DiskUsage.without(it, e) } }
                storage = cleaner.storage()
                duMessage = "Deleted ${e.name} · freed ${fmt(e.size)}"
            } else duMessage = "Couldn't delete ${e.name}"
        }
    }
}

/** What each action is called in the list. */
private fun actionName(k: Kind) = when (k) {
    Kind.Cache -> "Clear app cache"
    Kind.Leftovers -> "Remove leftovers of removed apps"
    Kind.Trash -> "Empty the trash"
    Kind.Temp -> "Delete temporary files"
    Kind.EmptyFolders -> "Remove empty folders"
    Kind.Apks -> "Delete installer files (APK)"
    Kind.Duplicates -> "Delete duplicate files"
    Kind.Large -> "Delete large files"
    else -> k.title
}

@OptIn(ExperimentalMaterial3Api::class)
/** Cleaner's two screens as Files tabs: [disk] false is Clean (junk to delete), true is Disk usage. */
@Composable
internal fun CleanScreen(disk: Boolean, onSettings: () -> Unit, onShowFolder: (String) -> Unit, tabBar: @Composable () -> Unit,
                         vm: CleanerModel = viewModel()) {
    val tab = if (disk) 1 else 0
    var open by remember { mutableStateOf<Kind?>(null) }
    var chosen by rememberSaveable { mutableStateOf<Kind?>(null) }
    var confirm by remember { mutableStateOf(false) }
    val shell by Shell.state.collectAsState()
    val ctx = LocalContext.current
    var hasFiles by remember { mutableStateOf(vm.cleaner.hasFiles()) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(Unit) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            Shell.refresh()
            val had = hasFiles
            hasFiles = vm.cleaner.hasFiles()
            if (vm.groups == null || (hasFiles && !had)) vm.scan()
        }
    }
    // Shizuku allowed (or started) after a scan: grant the accesses through it and scan again, so its actions work.
    LaunchedEffect(shell, vm.scanning) {
        if (shell == org.sysreplace.shizuku.ShellState.Ready && !vm.scanning && vm.groups != null && !vm.scannedWithShell) vm.scan()
        if (!vm.scanning) hasFiles = vm.cleaner.hasFiles()
    }
    val legacyPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { hasFiles = vm.cleaner.hasFiles() }
    BackHandler(tab == 0 && (open != null || chosen != null)) { if (open != null) open = null else chosen = null }
    val group = open?.let { k -> vm.groups?.firstOrNull { it.kind == k } }
    val actions = vm.groups.orEmpty().filter { it.kind.selectable }
    val askFiles: () -> Unit = {
        when {
            shell == org.sysreplace.shizuku.ShellState.Ready -> vm.viewModelScope.launch { vm.cleaner.grantWithShizuku(); hasFiles = vm.cleaner.hasFiles(); vm.scan() }
            Build.VERSION.SDK_INT >= 30 -> openSettings(ctx, Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${ctx.packageName}")),
                Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            else -> legacyPerm.launch(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
    }

    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    title = { Text(group?.let { actionName(it.kind) } ?: if (disk) "Disk usage" else "Clean") },
                    navigationIcon = { if (group != null) IconButton(onClick = { open = null }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                    actions = {
                        if (group == null && tab == 0) IconButton(onClick = { vm.scan() }, enabled = !vm.scanning) { Icon(Icons.Default.Refresh, "Scan again") }
                        if (group == null && tab == 1) IconButton(onClick = { vm.measure(again = true) }, enabled = hasFiles && !vm.duBusy) { Icon(Icons.Default.Refresh, "Count again") }
                        if (group == null) IconButton(onClick = onSettings) { Icon(Icons.Outlined.Settings, "Settings") }
                    },
                )
            }
        },
        bottomBar = { if (group == null) tabBar() },
        floatingActionButton = {
            // Always there; grey until something ticked has items selected.
            if (group == null && tab == 0) {
                val items = vm.toClean()
                val enabled = items.isNotEmpty() && !vm.cleaning && !vm.scanning
                ExtendedFloatingActionButton(
                    onClick = { if (enabled) confirm = true },
                    icon = { Icon(Icons.Default.CleaningServices, null) },
                    text = { Text(when { vm.cleaning -> "Cleaning…"; items.isEmpty() -> "Clean"; else -> "Clean ${fmt(items.sumOf { it.size })}" }) },
                    containerColor = if (enabled) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHighest,
                    contentColor = if (enabled) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
                    elevation = if (enabled) FloatingActionButtonDefaults.elevation() else FloatingActionButtonDefaults.elevation(0.dp, 0.dp, 0.dp, 0.dp),
                )
            }
        },
    ) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            if (group != null) GroupScreen(vm, group)
            else if (tab == 1) DiskTab(vm, hasFiles, askFiles, onShowFolder)
            else LazyColumn(contentPadding = PaddingValues(bottom = 96.dp)) {
                item { StorageLine(vm.storage) }
                if (vm.scanning) item {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text(vm.progress, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 4.dp))
                    }
                }
                if (!hasFiles) item { Need("Allow file access", "Files needs access to your files to find what to clean.", askFiles) }
                vm.message?.let { m -> item { Text(m, Modifier.padding(horizontal = 16.dp, vertical = 8.dp), color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold) } }
                val kinds = if (actions.isEmpty()) Kind.entries.filter { it.selectable }.map { Group(it, emptyList()) } else actions
                items(kinds, key = { it.kind.name }) { g ->
                    ActionRow(vm, g, selected = chosen == g.kind, onClick = { chosen = if (chosen == g.kind) null else g.kind },
                        onShowAll = { open = g.kind })
                }
            }
        }
    }

    if (confirm) {
        val sel = vm.toClean()
        val kinds = sel.map { it.kind }.distinct()
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Clean ${fmt(sel.sumOf { it.size })}?") },
            text = {
                Column {
                    kinds.forEach { k ->
                        val n = sel.count { it.kind == k }
                        Text("${actionName(k)}: $n item${if (n == 1) "" else "s"}", style = MaterialTheme.typography.bodyMedium)
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(if (kinds == listOf(Kind.Cache)) "Apps rebuild their cache when needed." else "Deleted files can't be recovered.", fontWeight = FontWeight.Bold)
                }
            },
            confirmButton = { TextButton(onClick = { confirm = false; vm.clean() }) { Text("Clean") } },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } },
        )
    }
}

/** One action: its checkbox ticks it for the Clean button; tapping it shows what will be deleted. */
@Composable
private fun ActionRow(vm: CleanerModel, g: Group, selected: Boolean, onClick: () -> Unit, onShowAll: () -> Unit) {
    val usable = vm.cacheUsable(g)
    val sel = g.items.filter { vm.isSelected(it) }
    val total = g.items.sumOf { it.size }
    val bg = if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent
    Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp).clip(RoundedCornerShape(16.dp)).background(bg)) {
        Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(start = 0.dp, end = 12.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically) {
            val canTick = usable && g.items.isNotEmpty()
            Checkbox(checked = canTick && vm.isTicked(g.kind), enabled = canTick, onCheckedChange = { vm.ticked[g.kind] = it })
            Icon(icon(g.kind), null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(actionName(g.kind), style = MaterialTheme.typography.bodyLarge)
                Text(when {
                    vm.groups == null -> if (vm.scanning) "Scanning…" else "Not scanned yet"
                    !usable -> g.note ?: "Needs Shizuku"
                    g.items.isEmpty() -> g.note ?: "Nothing to clean"
                    else -> "${g.items.size} item${if (g.items.size == 1) "" else "s"}"
                }, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (total > 0) Text(fmt(total), style = MaterialTheme.typography.labelLarge)
        }
        if (selected) Column(Modifier.fillMaxWidth().padding(start = 84.dp, end = 12.dp, bottom = 12.dp)) {
            Text(g.kind.desc, style = MaterialTheme.typography.bodyMedium)
            if (usable && g.items.isNotEmpty()) {
                Text(if (g.kind == Kind.Cache) "Will clear the cache of:" else "Will delete:",
                    style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 10.dp, bottom = 2.dp))
                if (sel.isEmpty()) Text("Nothing selected. Tap \"Choose files\" to pick what to delete.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                sel.take(5).forEach { item ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(item.path ?: item.title, Modifier.weight(1f).padding(vertical = 1.dp), style = MaterialTheme.typography.bodySmall,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (item.size > 0) Text(fmt(item.size), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(start = 8.dp))
                    }
                }
                if (sel.size > 5) Text("and ${sel.size - 5} more", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (g.kind != Kind.Cache) OutlinedButton(onClick = onShowAll, modifier = Modifier.padding(top = 10.dp)) { Text("Choose files") }
            }
        }
    }
}

private fun icon(k: Kind): ImageVector = when (k) {
    Kind.Cache -> Icons.Default.Cached
    Kind.Leftovers -> Icons.Default.FolderDelete
    Kind.Trash -> Icons.Default.DeleteSweep
    Kind.Temp -> Icons.Default.Description
    Kind.EmptyFolders -> Icons.Default.FolderOpen
    Kind.Apks -> Icons.Default.Android
    Kind.Duplicates -> Icons.Default.ContentCopy
    Kind.Large -> Icons.AutoMirrored.Filled.InsertDriveFile
    Kind.Unused -> Icons.Default.HourglassEmpty
    Kind.BigApps -> Icons.Default.Apps
}

@Composable
private fun StorageLine(s: Pair<Long, Long>) {
    val (total, free) = s
    Column(Modifier.fillMaxWidth().padding(16.dp)) {
        Text("${fmt(free)} free of ${fmt(total)}", style = MaterialTheme.typography.titleMedium)
        LinearProgressIndicator(progress = { if (total > 0) (total - free).toFloat() / total else 0f },
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
    }
}

@Composable
private fun Need(title: String, text: String, onClick: () -> Unit) {
    Card(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, fontWeight = FontWeight.Bold)
                Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            OutlinedButton(onClick = onClick) { Text("Allow") }
        }
    }
}

@Composable
private fun GroupScreen(vm: CleanerModel, g: Group) {
    val ctx = LocalContext.current
    val usable = g.kind.selectable && vm.cacheUsable(g)
    LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            Column(Modifier.padding(16.dp)) {
                Text(g.kind.desc, color = MaterialTheme.colorScheme.onSurfaceVariant)
                g.note?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 6.dp)) }
                if (usable) Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { vm.setAll(g, true) }) { Text("Select all") }
                    OutlinedButton(onClick = { vm.setAll(g, false) }) { Text("Select none") }
                }
            }
        }
        items(g.items, key = { it.id }) { item ->
            Row(
                Modifier.fillMaxWidth().clickable {
                    when {
                        usable -> vm.toggle(item)
                        g.kind == Kind.Unused -> openSettings(ctx, Intent(Intent.ACTION_DELETE, Uri.parse("package:${item.pkg}")))
                        item.pkg != null -> openSettings(ctx, Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${item.pkg}")))
                    }
                }.padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (g.kind.selectable) Checkbox(checked = usable && vm.isSelected(item), enabled = usable, onCheckedChange = { vm.toggle(item) })
                Column(Modifier.weight(1f).padding(start = if (g.kind.selectable) 0.dp else 12.dp)) {
                    Text(item.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(item.subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                if (item.size > 0) Text(fmt(item.size), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(start = 8.dp))
            }
        }
    }
}

/** Disk usage: the folders inside the chosen folder by size, then the biggest files anywhere in it. */
@Composable
private fun DiskTab(vm: CleanerModel, hasFiles: Boolean, askFiles: () -> Unit, onShowFolder: (String) -> Unit) {
    val root = vm.cleaner.root.path
    val dir = vm.duDir
    LaunchedEffect(dir, hasFiles) { if (hasFiles) vm.measure() }
    BackHandler(dir != root) { vm.openDir(File(dir).parent?.takeIf { it.startsWith(root) } ?: root) }
    var del by remember { mutableStateOf<Entry?>(null) }
    var picked by remember { mutableStateOf<Entry?>(null) }
    val u = vm.duCache[dir]
    LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 16.dp, top = 8.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                if (dir != root) IconButton(onClick = { vm.openDir(File(dir).parent?.takeIf { it.startsWith(root) } ?: root) }) {
                    Icon(Icons.Default.ArrowUpward, "Up one folder")
                } else Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(if (dir == root) "Internal storage" else File(dir).name, style = MaterialTheme.typography.titleMedium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(when {
                        u != null && !vm.duBusy -> "${fmt(u.total)} in ${u.files} file${if (u.files == 1) "" else "s"}"
                        vm.duBusy -> "Counting… ${vm.duCounted} files"
                        else -> if (dir == root) "Tap a folder to look inside" else dir.removePrefix(root)
                    }, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        if (!hasFiles) { item { Need("Allow file access", "Files needs access to your files to find what to clean.", askFiles) }; return@LazyColumn }
        if (vm.duBusy) item { LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) }
        vm.duMessage?.let { m -> item { Text(m, Modifier.padding(horizontal = 16.dp, vertical = 8.dp), color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold) } }
        if (u == null || vm.duBusy) return@LazyColumn
        val folders = u.folders.filter { it.files > 0 }   // empty folders have nothing to find
        if (folders.isNotEmpty()) {
            item { DiskHeader("Folders") }
            items(folders, key = { "d" + it.path }) { f ->
                DiskRow(Icons.Default.Folder, f.name, "${f.files} file${if (f.files == 1) "" else "s"}", f.size,
                    if (u.total > 0) f.size.toFloat() / u.total else 0f, onClick = { vm.openDir(f.path) })
            }
        }
        item { DiskHeader("Biggest files") }
        if (u.biggest.isEmpty()) item {
            Text("No files here.", Modifier.padding(horizontal = 16.dp, vertical = 8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        items(u.biggest, key = { "f" + it.path }) { f ->
            val where = f.path.removePrefix("$dir/").substringBeforeLast('/', "")
            DiskRow(fileIcon(f.name), f.name, if (where.isEmpty()) "In this folder" else where, f.size,
                if (u.total > 0) f.size.toFloat() / u.total else 0f, onClick = { picked = f }, onDelete = { del = f })
        }
        if (u.biggest.size >= DiskUsage.TOP) item {
            Text("Showing the ${DiskUsage.TOP} biggest files.", Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    // A file: open it (Viewer or any app for it), show where it is in Files, or delete it.
    picked?.let { f ->
        val ctx = LocalContext.current
        val inFiles = File(f.path).parent != null
        AlertDialog(
            onDismissRequest = { picked = null },
            title = { Text(f.name) },
            text = { Text("${fmt(f.size)} · ${f.path.removePrefix(root).ifEmpty { "/" }}", style = MaterialTheme.typography.bodyMedium) },
            confirmButton = {
                Row {
                    if (inFiles) TextButton(onClick = { picked = null; File(f.path).parent?.let(onShowFolder) }) { Text("Show in folder") }
                    TextButton(onClick = { picked = null; openFile(ctx, f.path) }) { Text("Open") }
                }
            },
            dismissButton = { TextButton(onClick = { picked = null; del = f }) { Text("Delete", color = MaterialTheme.colorScheme.error) } },
        )
    }
    del?.let { f ->
        AlertDialog(
            onDismissRequest = { del = null },
            title = { Text("Delete ${f.name}?") },
            text = {
                Column {
                    Text("${fmt(f.size)} · ${f.path.removePrefix(root).ifEmpty { "/" }}", style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.height(8.dp))
                    Text("Deleted files can't be recovered.", fontWeight = FontWeight.Bold)
                }
            },
            confirmButton = { TextButton(onClick = { del = null; vm.delete(f) }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { del = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun DiskHeader(text: String) {
    Text(text, Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp),
        style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
}

/** One folder or file, with a bar showing its share of the folder. */
@Composable
private fun DiskRow(icon: ImageVector, title: String, subtitle: String, size: Long, share: Float, onClick: () -> Unit, onDelete: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(start = 16.dp, end = if (onDelete != null) 4.dp else 16.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(24.dp))
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(fmt(size), style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(start = 8.dp))
            }
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Box(Modifier.padding(top = 4.dp).fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).background(MaterialTheme.colorScheme.surfaceVariant)) {
                Box(Modifier.fillMaxWidth(share.coerceIn(0f, 1f)).fillMaxHeight().background(MaterialTheme.colorScheme.primary))
            }
        }
        if (onDelete != null) IconButton(onClick = onDelete) { Icon(Icons.Default.Delete, "Delete") }
    }
}

private fun fileIcon(name: String): ImageVector = when (name.substringAfterLast('.', "").lowercase()) {
    "jpg", "jpeg", "png", "webp", "gif", "heic", "heif", "bmp", "dng" -> Icons.Default.Image
    "mp4", "mkv", "webm", "3gp", "mov", "avi" -> Icons.Default.Movie
    "mp3", "m4a", "aac", "flac", "ogg", "opus", "wav", "amr" -> Icons.Default.MusicNote
    "apk", "apks", "xapk" -> Icons.Default.Android
    else -> Icons.AutoMirrored.Filled.InsertDriveFile
}

/** Opens the file itself: in Viewer (System Replacements) when it can, else in any app for that kind of file. */
private fun openFile(ctx: Context, path: String) {
    val f = File(path)
    val uri = runCatching { androidx.core.content.FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", f) }.getOrNull() ?: return
    val type = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(f.extension.lowercase()) ?: "*/*"
    val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, type).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    runCatching { ctx.startActivity(Intent(view).setPackage("org.sysreplace.viewer")) }
        .recoverCatching { ctx.startActivity(Intent.createChooser(view, f.name)) }
        .onFailure { android.widget.Toast.makeText(ctx, "No app can open this file", android.widget.Toast.LENGTH_SHORT).show() }
}

private fun openSettings(ctx: Context, vararg intents: Intent) {
    for (i in intents) if (runCatching { ctx.startActivity(i) }.isSuccess) return
}
