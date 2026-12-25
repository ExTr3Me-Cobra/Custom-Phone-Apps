package com.viperfinder.app

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Environment
import java.io.File

/**
 * Finds leftovers with an ordinary app's own access, for Android 8 to 10. They have no Wireless
 * debugging, but still let an app with the storage permission reach other apps' folders. App data is
 * deleted by Android's uninstall screen, which MainActivity opens.
 */
class DirectFinder(private val context: Context) {

    fun find(): List<Leftover> {
        val listed = context.packageManager.getInstalledPackages(PackageManager.MATCH_UNINSTALLED_PACKAGES).map { it.packageName }
        val apps = (Finder.KNOWN_PACKAGES + listed.filter { Finder.NAME.containsMatchIn(it) }).distinct().mapNotNull(::appRecord)
        val cards = context.getExternalFilesDirs(null).filterNotNull().map { File(it.path.substringBefore("/Android/")) }
        val files = (listOf(Environment.getExternalStorageDirectory()) + cards).distinct().flatMap(::matches)
        return apps + files.map { file -> Leftover.Path(file.path, file.walkTopDown().filter { it.isFile }.sumOf { it.length() } / 1024) }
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
        file.deleteRecursively()
        return if (file.exists()) "Android didn't allow it. Files on an SD card can be deleted in the phone's own Files app." else null
    }

    private fun matches(folder: File): List<File> = folder.listFiles().orEmpty().flatMap {
        when {
            Finder.NAME.containsMatchIn(it.name) -> listOf(it)
            it.isDirectory -> matches(it)
            else -> emptyList()
        }
    }

    @Suppress("DEPRECATION") // The replacement needs Android 9.
    private fun version(info: PackageInfo) = info.versionCode.takeIf { it > 0 }?.toString().orEmpty()
}
