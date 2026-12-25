package com.viperfinder.app

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Environment
import java.io.File
import java.nio.file.Files

/**
 * Finds leftovers with an ordinary app's own access, for Android 8 to 10. They have no Wireless
 * debugging, but still let an app with the storage permission reach other apps' folders. App data is
 * deleted by Android's uninstall screen, which MainActivity opens.
 */
class DirectFinder(private val context: Context) {

    fun find(): List<Leftover> {
        val cards = context.getExternalFilesDirs(null).filterNotNull().map { File(it.path.substringBefore("/Android/")) }
        val storages = (listOf(Environment.getExternalStorageDirectory()) + cards).distinct()
        val folders = storages.flatMap { root ->
            Rules.PACKAGES.flatMap { name -> listOf("data", "media", "obb").map { File(root, "Android/$it/$name") } }
        }
        val files = storages.flatMap(::filesIn).filter { Rules.isLooseFile(it.path) }
        val paths = (folders + files).mapNotNull(::examine)
        return Rules.PACKAGES.mapNotNull(::appRecord).map { it.lockedBy(paths) } + paths
    }

    fun appRecord(packageName: String): Leftover.App? {
        val info = try {
            context.packageManager.getPackageInfo(packageName, PackageManager.MATCH_UNINSTALLED_PACKAGES)
        } catch (_: PackageManager.NameNotFoundException) {
            return null
        }
        val app = info.applicationInfo ?: return null
        val users = when {
            app.sourceDir?.let { File(it).exists() } != true -> emptyList() // Only its data was kept.
            app.flags and ApplicationInfo.FLAG_INSTALLED != 0 -> listOf(Leftover.User(0, true))
            else -> listOf(Leftover.User(Leftover.User.OTHER, true))
        }
        return Leftover.App(packageName, version(info), users)
    }

    /** Returns null once it's really gone, or why not. */
    fun delete(item: Leftover.Path): String? {
        val file = File(item.path)
        // Looked at again right before deleting, in case something was put there since the scan.
        val now = examine(file) ?: return "It's no longer there, or no longer looks like Viper Vision's."
        if (!now.deletable) return now.warning
        file.walkBottomUp().forEach { it.delete() }
        return if (file.exists()) "Android didn't allow it. Files on an SD card can be deleted in the phone's own Files app." else null
    }

    /** Moves the files that block [item] to Pictures. Returns null once they're all there, or what went wrong. */
    fun rescue(item: Leftover.Path): String? {
        val target = File(Environment.getExternalStorageDirectory(), Rules.RESCUE).apply { mkdirs() }
        examine(File(item.path))?.blockers?.map(::File)?.forEachIndexed { index, file ->
            if (!file.isFile || isLink(file)) return@forEachIndexed
            val to = File(target, file.name).takeUnless { it.exists() } ?: File(target, "${System.currentTimeMillis()}-$index-${file.name}")
            runCatching {
                file.copyTo(to) // Fails rather than overwrite.
                if (to.length() == file.length()) file.delete()
            }
        }
        val left = examine(File(item.path))?.blockers.orEmpty()
        return if (left.isEmpty()) null else "Couldn't move ${left.size} file(s), such as ${left.first().substringAfterLast('/')}. Nothing was deleted."
    }

    /** [file] as a leftover, or null if it isn't exactly one. */
    private fun examine(file: File): Leftover.Path? {
        if (isLink(file)) return null
        if (Rules.isAppFolder(file.path)) {
            if (!file.isDirectory) return null
            val all = filesIn(file)
            // Links and unreadable folders always block: what's behind them isn't known.
            val (plain, odd) = all.partition { it.isFile && !isLink(it) }
            return Leftover.Path(file.path, plain.sumOf { it.length() } / 1024, odd.map { it.path } + Rules.unrecognised(plain.map { it.path }))
        }
        return if (Rules.isLooseFile(file.path) && file.isFile) Leftover.Path(file.path, file.length() / 1024) else null
    }

    /** Every file under [folder]. Links and unreadable folders are returned as if they were files, not entered. */
    private fun filesIn(folder: File): List<File> {
        val inside = folder.listFiles() ?: return listOf(folder)
        return inside.flatMap { if (it.isDirectory && !isLink(it)) filesIn(it) else listOf(it) }
    }

    private fun isLink(file: File) = Files.isSymbolicLink(file.toPath())

    @Suppress("DEPRECATION") // The replacement needs Android 9.
    private fun version(info: PackageInfo) = info.versionCode.takeIf { it > 0 }?.toString().orEmpty()
}
