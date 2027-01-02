package org.sysreplace.files

import android.app.AppOpsManager
import android.app.usage.StorageStatsManager
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.os.Process
import android.os.StatFs
import android.os.storage.StorageManager
import org.sysreplace.common.SRSettings
import org.sysreplace.shizuku.Shell
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest

enum class Kind(val title: String, val desc: String, val selectable: Boolean = true) {
    Cache("App cache", "Temporary data apps rebuild when needed. Safe to clear. Android only allows clearing every app's cache together."),
    Leftovers("Leftovers of removed apps", "Folders in Android/data, media and obb whose app is gone."),
    Trash("Trash", "Photos and videos you deleted, still waiting 30 days in the trash."),
    Temp("Temporary files", "Thumbnails caches, .tmp and .log files."),
    EmptyFolders("Empty folders", "Folders with nothing inside."),
    Apks("Installer files (APK)", "Already installed ones are selected."),
    Duplicates("Duplicate files", "Extra copies of the same file. The oldest copy is kept and never listed."),
    Large("Large files", "Big files, size set in Settings. Check before deleting."),
    Unused("Apps not used for 30 days", "Tap an app to uninstall it.", selectable = false),
    BigApps("Biggest apps", "App + data size. Tap to open app info.", selectable = false),
}

/** One thing that can be cleaned (or, for app lists, looked at). [id] is unique across all kinds: the same file
 *  listed under two kinds has two ids, so ticking it in one list doesn't show it ticked in the other. */
data class Item(
    val id: String,
    val kind: Kind,
    val title: String,
    val subtitle: String,
    val size: Long,
    val path: String? = null,
    val pkg: String? = null,
    /** Lives in Android/data, media or obb: deleted through Shizuku. */
    val shell: Boolean = false,
    val preselect: Boolean = true,
    /** For a duplicate: the copy that is kept. */
    val keep: String? = null,
)

data class Group(val kind: Kind, val items: List<Item>, val note: String? = null)

class Cleaner(private val ctx: Context) {
    private val pm = ctx.packageManager
    val root: File = Environment.getExternalStorageDirectory()
    private val androidDir get() = "/storage/emulated/${Shell.userId}/Android"

    fun storage(): Pair<Long, Long> = StatFs(Environment.getDataDirectory().path).let { it.totalBytes to it.availableBytes }

    fun hasFiles(): Boolean =
        if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
        else ctx.checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

    fun hasUsage(): Boolean {
        val ops = ctx.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        @Suppress("DEPRECATION")
        val mode = if (Build.VERSION.SDK_INT >= 29) ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.packageName)
        else ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.packageName)
        return mode == AppOpsManager.MODE_ALLOWED
    }

    /** Grants both special accesses through Shizuku, so the user doesn't need two trips to Settings. */
    suspend fun grantWithShizuku() {
        val p = ctx.packageName
        if (Build.VERSION.SDK_INT >= 30) Shell.run("appops set $p MANAGE_EXTERNAL_STORAGE allow")
        Shell.run("appops set $p GET_USAGE_STATS allow")
    }

    fun label(pkg: String) = runCatching { pm.getApplicationInfo(pkg, 0).loadLabel(pm).toString() }.getOrDefault(pkg)

    private fun installedApps(): List<ApplicationInfo> =
        if (Build.VERSION.SDK_INT >= 33) pm.getInstalledApplications(PackageManager.ApplicationInfoFlags.of(0))
        else @Suppress("DEPRECATION") pm.getInstalledApplications(0)

    private fun knownPackages(): Set<String> {
        val flags = PackageManager.MATCH_UNINSTALLED_PACKAGES
        val list = if (Build.VERSION.SDK_INT >= 33) pm.getInstalledPackages(PackageManager.PackageInfoFlags.of(flags.toLong()))
        else @Suppress("DEPRECATION") pm.getInstalledPackages(flags)
        return list.map { it.packageName }.toSet()
    }

    // ---------------------------------------------------------------------------------- apps

    private data class AppSize(val pkg: String, val label: String, val app: Long, val data: Long, val cache: Long)

    private fun appSizes(): List<AppSize> {
        if (!hasUsage()) return emptyList()
        val ssm = ctx.getSystemService(Context.STORAGE_STATS_SERVICE) as StorageStatsManager
        return installedApps().mapNotNull { ai ->
            runCatching {
                val s = ssm.queryStatsForPackage(StorageManager.UUID_DEFAULT, ai.packageName, Process.myUserHandle())
                AppSize(ai.packageName, ai.loadLabel(pm).toString(), s.appBytes, s.dataBytes, s.cacheBytes)
            }.getOrNull()
        }
    }

    fun appGroups(): List<Group> {
        if (!hasUsage()) {
            val note = "Allow Usage access to see this."
            return listOf(Group(Kind.Cache, emptyList(), note), Group(Kind.Unused, emptyList(), note), Group(Kind.BigApps, emptyList(), note))
        }
        val sizes = appSizes()
        val cache = sizes.filter { it.cache > 64 * 1024 }.sortedByDescending { it.cache }.map {
            Item("cache:${it.pkg}", Kind.Cache, it.label, it.pkg, it.cache, pkg = it.pkg)
        }
        val big = sizes.sortedByDescending { it.app + it.data }.take(30).map {
            Item("big:${it.pkg}", Kind.BigApps, it.label, "App ${fmt(it.app)} · data ${fmt(it.data)}", it.app + it.data, pkg = it.pkg, preselect = false)
        }
        val usm = ctx.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
        val now = System.currentTimeMillis()
        val month = 30L * 24 * 3600 * 1000
        val used = usm.queryAndAggregateUsageStats(now - 4 * month, now)
        val byPkg = sizes.associateBy { it.pkg }
        val unused = installedApps().filter { ai ->
            ai.flags and ApplicationInfo.FLAG_SYSTEM == 0 && ai.packageName != ctx.packageName &&
                pm.getLaunchIntentForPackage(ai.packageName) != null &&
                runCatching { pm.getPackageInfo(ai.packageName, 0).firstInstallTime < now - month }.getOrDefault(false) &&
                (used[ai.packageName]?.lastTimeUsed ?: 0L) < now - month
        }.map { ai ->
            val last = used[ai.packageName]?.lastTimeUsed ?: 0L
            val s = byPkg[ai.packageName]
            Item("unused:${ai.packageName}", Kind.Unused, ai.loadLabel(pm).toString(),
                if (last > 0) "Last used ${(now - last) / (24 * 3600 * 1000)} days ago" else "Not used in the last 4 months",
                (s?.app ?: 0) + (s?.data ?: 0), pkg = ai.packageName, preselect = false)
        }.sortedByDescending { it.size }
        val cacheNote = if (!Shell.ready) "Clearing other apps' cache needs Shizuku." else null
        return listOf(Group(Kind.Cache, cache, cacheNote), Group(Kind.Unused, unused), Group(Kind.BigApps, big))
    }

    // ---------------------------------------------------------------------------------- leftovers

    suspend fun leftovers(): Group {
        val known = knownPackages()
        val items = mutableListOf<Item>()
        if (Shell.ready) {
            for (type in listOf("data", "media", "obb")) {
                val names = Shell.out("timeout 30 ls -1 $androidDir/$type 2>/dev/null")?.lines().orEmpty()
                    .map { it.trim() }.filter { isPackageName(it) && it !in known }
                for (n in names) {
                    val path = "$androidDir/$type/$n"
                    val kb = Shell.out("timeout 60 du -sk ${Shell.q(path)} 2>/dev/null | cut -f1")?.trim()?.toLongOrNull() ?: 0
                    items += Item("left:$path", Kind.Leftovers, n, "Android/$type", kb * 1024, path = path, shell = true)
                }
            }
            return Group(Kind.Leftovers, items)
        }
        // Without Shizuku only Android/media can be read.
        if (hasFiles()) File(root, "Android/media").listFiles().orEmpty().filter { it.isDirectory && isPackageName(it.name) && it.name !in known }.forEach {
            items += Item("left:${it.path}", Kind.Leftovers, it.name, "Android/media", dirSize(it), path = it.path)
        }
        return Group(Kind.Leftovers, items, "Connect Shizuku to also check Android/data and obb.")
    }

    private fun isPackageName(s: String) = s.count { it == '.' } >= 1 && !s.startsWith(".") && s.all { it.isLetterOrDigit() || it == '.' || it == '_' }

    private fun dirSize(f: File): Long = f.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    // ---------------------------------------------------------------------------------- files

    /** One walk over shared storage (Android/data and obb excluded), sorting files into groups. */
    fun scanFiles(progress: (Int) -> Unit): List<Group> {
        if (!hasFiles()) return listOf(Kind.Trash, Kind.Temp, Kind.EmptyFolders, Kind.Apks, Kind.Duplicates, Kind.Large)
            .map { Group(it, emptyList(), "Allow All files access to scan storage.") }
        val trash = mutableListOf<Item>(); val temp = mutableListOf<Item>(); val empty = mutableListOf<Item>()
        val apks = mutableListOf<Item>(); val large = mutableListOf<Item>()
        val bySize = HashMap<Long, MutableList<File>>()
        val skip = setOf("$root/Android/data", "$root/Android/obb")
        val keepEmpty = setOf("Alarms", "Android", "Audiobooks", "DCIM", "Documents", "Download", "Movies", "Music",
            "Notifications", "Pictures", "Podcasts", "Recordings", "Ringtones").map { "$root/$it" }.toSet()
        var count = 0
        val largeBytes = (SRSettings.string("cleaner_large", "100").toLongOrNull() ?: 100L) * 1024 * 1024
        val findDupes = SRSettings.bool("cleaner_dupes", true)
        val tempExts = if (SRSettings.bool("cleaner_logs", true)) setOf("tmp", "temp", "log") else setOf("tmp", "temp")

        /** Returns true when the folder (or anything under it) holds a file. [hidden]: inside a dot folder. */
        fun walk(dir: File, depth: Int, hidden: Boolean): Boolean {
            if (dir.path in skip || depth > 40) return true
            val children = dir.listFiles() ?: return true
            var hasFile = false
            for (c in children) {
                // One call for type and size (isDirectory() and length() are a slow call each on shared
                // storage); links aren't followed, so a link can't send the walk round in circles.
                val attrs = runCatching {
                    java.nio.file.Files.readAttributes(c.toPath(), java.nio.file.attribute.BasicFileAttributes::class.java, java.nio.file.LinkOption.NOFOLLOW_LINKS)
                }.getOrNull() ?: continue
                if (attrs.isSymbolicLink) continue
                if (attrs.isDirectory) {
                    if (walk(c, depth + 1, hidden || c.name.startsWith("."))) hasFile = true
                    continue
                }
                hasFile = true
                if (++count % 500 == 0) progress(count)
                val name = c.name
                val ext = name.substringAfterLast('.', "").lowercase()
                val size = attrs.size()
                var isTemp = false
                when {
                    name.startsWith(".trashed-") -> trash += fileItem(c, Kind.Trash, name.removePrefix(".trashed-").substringAfter('-'), size = size)
                    // Hidden files (.nomedia, .database_uuid) belong to Android's media scanner: it would just recreate them.
                    name.startsWith(".") -> Unit
                    c.parentFile?.name == ".thumbnails" || ext in tempExts || name == "Thumbs.db" -> {
                        temp += fileItem(c, Kind.Temp, size = size); isTemp = true
                    }
                    ext == "apk" -> apks += apkItem(c)
                }
                if (size >= largeBytes) large += fileItem(c, Kind.Large, preselect = false, size = size)
                // Trashed, hidden and temporary files aren't real copies the user keeps: leaving them out means the
                // kept copy is never one that is about to go anyway.
                if (findDupes && size >= 1024 * 1024 && !hidden && !name.startsWith(".") && !isTemp) bySize.getOrPut(size) { mutableListOf() } += c
            }
            // Hidden empty folders are skipped too: apps recreate them right away.
            if (!hasFile && depth > 0 && dir.path !in keepEmpty && !dir.name.startsWith(".")) {
                empty += Item("${Kind.EmptyFolders.name}:${dir.path}", Kind.EmptyFolders, dir.name, rel(dir.parentFile), 0, path = dir.path)
            }
            return hasFile
        }
        walk(root, 0, false)
        progress(count)
        return listOf(
            Group(Kind.Trash, trash), Group(Kind.Temp, temp), Group(Kind.EmptyFolders, empty),
            Group(Kind.Apks, apks.sortedByDescending { it.size }), Group(Kind.Duplicates, duplicates(bySize)),
            Group(Kind.Large, large.sortedByDescending { it.size }),
        )
    }

    private fun rel(f: File?) = f?.path?.removePrefix(root.path)?.ifEmpty { "/" } ?: ""

    private fun fileItem(f: File, kind: Kind, title: String = f.name, preselect: Boolean = true, size: Long = f.length()) =
        Item("${kind.name}:${f.path}", kind, title, rel(f.parentFile), size, path = f.path, preselect = preselect)

    private fun apkItem(f: File): Item {
        val info = runCatching { pm.getPackageArchiveInfo(f.path, 0) }.getOrNull()
        @Suppress("DEPRECATION")
        val have = info?.let { a -> runCatching { pm.getPackageInfo(a.packageName, 0).versionCode }.getOrNull() }
        @Suppress("DEPRECATION")
        val installed = info != null && have != null && have >= info.versionCode
        val what = when {
            info == null -> "Broken or partial download"
            installed -> "Already installed · ${info.packageName}"
            have != null -> "Newer than the installed version · ${info.packageName}"
            else -> "Not installed · ${info.packageName}"
        }
        return Item("${Kind.Apks.name}:${f.path}", Kind.Apks, f.name, what, f.length(), path = f.path, preselect = installed || info == null)
    }

    private fun duplicates(bySize: Map<Long, List<File>>): List<Item> {
        val out = mutableListOf<Item>()
        for ((_, files) in bySize) {
            if (files.size < 2) continue
            // A quick look at the start of each file first: most same-size files already differ there,
            // so only real candidates are read in full.
            val candidates = files.groupBy { fingerprint(it, quick = true) }.filter { (fp, same) -> fp != null && same.size >= 2 }.values.flatten()
            if (candidates.size < 2) continue
            candidates.groupBy { fingerprint(it) }.forEach { (fp, same) ->
                if (fp == null || same.size < 2) return@forEach
                val sorted = same.sortedBy { it.lastModified() }
                val keep = sorted.first()
                sorted.drop(1).forEach { out += Item("${Kind.Duplicates.name}:${it.path}", Kind.Duplicates, it.name, "${rel(it.parentFile)} · copy of ${rel(keep)}", it.length(), path = it.path, preselect = false, keep = keep.path) }
            }
        }
        return out.sortedByDescending { it.size }
    }

    /** Hash of the whole file when small, else of its first and last 1 MB (size is already equal); [quick]: first 64 KB. */
    private fun fingerprint(f: File, quick: Boolean = false): String? = runCatching {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(64 * 1024)
        RandomAccessFile(f, "r").use { raf ->
            val len = raf.length()
            fun read(from: Long, count: Long) {
                raf.seek(from); var left = count
                while (left > 0) { val n = raf.read(buf, 0, minOf(buf.size.toLong(), left).toInt()); if (n <= 0) break; md.update(buf, 0, n); left -= n }
            }
            when {
                quick -> read(0, minOf(len, 64L * 1024))
                len <= 32L * 1024 * 1024 -> read(0, len)
                else -> { read(0, 1L shl 20); read(len - (1L shl 20), 1L shl 20) }
            }
        }
        md.digest().joinToString("") { "%02x".format(it) }
    }.getOrNull()

    // ---------------------------------------------------------------------------------- cleaning

    // One folder name that starts with a letter or digit, so "." and ".." (or any other dot name) can't get through.
    private val shellPath = Regex("^/storage/emulated/\\d+/Android/(data|media|obb)/[A-Za-z0-9][A-Za-z0-9._]*$")

    /** Deletes [items]. Returns bytes freed and how many failed. */
    suspend fun clean(items: List<Item>): Pair<Long, Int> {
        var freed = 0L
        var failed = 0
        val deleted = mutableListOf<String>()
        val caches = items.filter { it.kind == Kind.Cache }
        if (caches.isNotEmpty()) {
            // Asks Android to free this much cache space: it clears every app's cache. (`pm clear --cache-only`
            // exists for single apps but can hang on Android 14, so it is not used.)
            if (Shell.run("timeout 120 pm trim-caches 999999999999").code == 0) freed += caches.sumOf { it.size } else failed += caches.size
            ctx.cacheDir.deleteRecursively()
        }
        // A duplicate stays when the copy it was matched to goes in this same clean (as a large file, an APK,
        // inside a leftover folder...): otherwise both copies would be lost.
        val going = items.filter { it.kind != Kind.Cache && it.kind != Kind.Duplicates }.mapNotNull { it.path }.toHashSet()
        val goingDirs = items.filter { it.kind == Kind.Leftovers }.mapNotNull { it.path }
        fun goes(p: String) = p in going || goingDirs.any { p.startsWith("$it/") }
        val work = items.filter { it.kind != Kind.Duplicates || it.keep == null || !goes(it.keep) }
        // Deepest paths first, so emptied parent folders can go too.
        for (it in work.filter { it.kind != Kind.Cache && it.path != null }.sortedByDescending { it.path!!.count { c -> c == '/' } }) {
            val path = it.path!!
            val ok = if (it.shell) {
                shellPath.matches(path) && Shell.run("timeout 300 rm -rf ${Shell.q(path)}").code == 0
            } else {
                val f = File(path)
                when {
                    !path.startsWith(root.path + "/") -> false
                    it.kind == Kind.EmptyFolders -> f.delete() // fails, as it should, if something appeared inside
                    it.kind == Kind.Leftovers -> f.deleteRecursively()
                    else -> f.delete()
                }
            }
            if (ok) { freed += it.size; if (!it.shell) deleted += path } else failed++
        }
        if (deleted.isNotEmpty()) MediaScannerConnection.scanFile(ctx, deleted.toTypedArray(), null, null)
        return freed to failed
    }
}

fun fmt(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val units = listOf("KB", "MB", "GB", "TB")
    var v = bytes / 1024.0
    var i = 0
    while (v >= 1024 && i < units.size - 1) { v /= 1024; i++ }
    return if (v >= 100) "%.0f %s".format(v, units[i]) else "%.1f %s".format(v, units[i])
}
