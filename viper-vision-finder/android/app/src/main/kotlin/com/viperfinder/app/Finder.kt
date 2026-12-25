package com.viperfinder.app

import java.util.Locale

/** Something Viper Vision left on the phone. */
sealed class Leftover(val title: String, val detail: String, val warning: String? = null, val deletable: Boolean = true) {

    class App(val packageName: String, private val version: String, val users: List<User>, locked: Boolean = false) : Leftover(
        title = if (users.any { it.installed }) "Installed app" else "Hidden app data",
        detail = buildString {
            append(packageName)
            if (version.isNotEmpty()) append(", build $version")
            val on = users.filter { it.installed }
            append(
                when {
                    on.isEmpty() -> "\nKept after uninstalling (AI models and settings). This blocks a new install."
                    on.any { it.id == User.OTHER } -> "\nNot for this user: it's in Secure Folder, a work profile or a second user. Uninstall it there."
                    on.none { it.id == 0 } ->
                        "\nNot for the main user: it's in Secure Folder, a work profile or a second user (user ${on.joinToString { it.id.toString() }})."
                    else -> "\nThe app and all its data (user ${on.joinToString { it.id.toString() }})."
                }
            )
        },
        warning = if (locked) LOCKED else (if (users.any { it.installed }) "This uninstalls the app for every user on the phone. " else "") +
            "It also empties Viper Vision's own recycle bin and its \"Revert to original\" copies of edited photos, " +
            "which Android keeps inside this data. Photos in the phone's gallery aren't touched.",
        deletable = !locked,
    ) {
        /** Android wipes the app's folders together with its data, so files in them that could be personal lock both. */
        fun lockedBy(folders: List<Path>) =
            if (folders.any { !it.deletable && it.path.endsWith("/$packageName") }) App(packageName, version, users, locked = true) else this
    }

    /** [blockers] are files that aren't known to be Viper Vision's: with any of those, it can't be deleted here. */
    class Path(val path: String, kilobytes: Long, val blockers: List<String> = emptyList()) : Leftover(
        title = Rules.kind(path) ?: "App folder",
        detail = "$path\n${"%.1f".format(Locale.US, kilobytes / 1024.0)} MB",
        warning = if (blockers.isEmpty()) null else
            "Viper Finder won't delete this: it holds ${blockers.size} file(s) that could be personal, such as ${blockers.first().substringAfterLast('/')}. Move them to Pictures first.",
        deletable = blockers.isEmpty(),
    )

    companion object {
        const val LOCKED = "Can't be deleted yet: Android would also wipe the app folder below, which holds files that could be personal. Move those to Pictures first."
    }

    data class User(val id: Int, val installed: Boolean) {
        companion object {
            /** Some user other than the main one, when Android doesn't say which. */
            const val OTHER = -1
        }
    }
}

/** Finds and deletes leftovers. [shell] runs a command as Android's shell user and returns its output. */
class Finder(private val shell: (String) -> String) {

    fun find(): List<Leftover> {
        val apps = Rules.PACKAGES.mapNotNull(::appRecord)
        val folders = Rules.PACKAGES.joinToString(" ") { "\$d/Android/data/$it \$d/Android/media/$it \$d/Android/obb/$it" }
        val found = shell(
            "for d in /sdcard /storage/????-????; do for f in $folders; do [ -d \$f ] && echo \$f; done; " +
                "find \$d/ -type f \\( -name '*ViperVision*.apk*' -o -name '*-settings_*.txt' \\) 2>/dev/null; done"
        ).lines().map { it.replace(Regex("/{2,}"), "/") }.distinct()
        val paths = found.mapNotNull(::examine)
        checkConnected() // An empty answer must mean "nothing there", never "the connection died".
        return apps.map { it.lockedBy(paths) } + paths
    }

    /** Deletes [item]. Returns null once it's really gone, or what the phone said if it isn't. */
    fun delete(item: Leftover): String? {
        val said = StringBuilder()
        val stillThere = when (item) {
            is Leftover.App -> {
                require(item.packageName in Rules.PACKAGES)
                if (find().any { it is Leftover.App && it.packageName == item.packageName && !it.deletable }) return Leftover.LOCKED
                said.append(shell("pm uninstall ${item.packageName} 2>&1"))
                if (appRecord(item.packageName) != null) {
                    item.users.forEach { said.append(shell("pm uninstall --user ${it.id} ${item.packageName} 2>&1")) }
                }
                appRecord(item.packageName) != null
            }
            is Leftover.Path -> {
                // Looked at again right before deleting, in case something was put there since the scan.
                val now = examine(item.path)
                checkConnected()
                if (now == null) return "It's no longer there, or no longer looks like Viper Vision's."
                if (!now.deletable) return now.warning
                val path = quote(item.path)
                said.append(shell(if (Rules.isAppFolder(item.path)) "rm -rf $path 2>&1" else "rm -f $path 2>&1"))
                shell("[ -e $path ] && echo there || echo gone").trim() != "gone"
            }
        }
        checkConnected()
        return if (stillThere) said.toString().trim().ifEmpty { "No reason given." } else null
    }

    /** Moves the files that block [item] to Pictures. Returns null once they're all there, or what went wrong. */
    fun rescue(item: Leftover.Path): String? {
        val now = examine(item.path)
        val target = "/sdcard/${Rules.RESCUE}"
        now?.blockers?.forEachIndexed { index, file ->
            val name = file.substringAfterLast('/')
            // Never over another file: the second of two with one name gets a number in front.
            shell("mkdir -p ${quote(target)}; t=${quote("$target/$name")}; [ -e \"\$t\" ] && t=${quote("$target/${System.currentTimeMillis()}-$index-$name")}; [ -e \"\$t\" ] || mv ${quote(file)} \"\$t\" 2>&1")
        }
        val left = examine(item.path)?.blockers.orEmpty()
        checkConnected()
        return if (left.isEmpty()) null else "Couldn't move ${left.size} file(s), such as ${left.first().substringAfterLast('/')}. Nothing was deleted."
    }

    /** [path] as a leftover, or null if it isn't exactly one. */
    private fun examine(path: String): Leftover.Path? {
        val quoted = quote(path)
        if (Rules.isAppFolder(path)) {
            val size = size(quoted) ?: return null
            // "end" shows that the list is complete. Links and other oddities count as files too.
            val files = shell("[ -d $quoted ] && find $quoted ! -type d && echo end").lines().filter { it.isNotEmpty() }
            if (files.lastOrNull() != "end") return Leftover.Path(path, size, listOf("a file that couldn't be read"))
            return Leftover.Path(path, size, Rules.unrecognised(files.dropLast(1)))
        }
        if (!Rules.isLooseFile(path) || shell("[ -f $quoted ] && [ ! -L $quoted ] && echo file").trim() != "file") return null
        return Leftover.Path(path, size(quoted) ?: return null)
    }

    private fun size(quoted: String) = shell("du -sk $quoted 2>/dev/null").substringBefore('\t').trim().toLongOrNull()

    private fun quote(path: String) = "'" + path.replace("'", "'\\''") + "'"

    private fun checkConnected() = check(shell("echo connected").trim() == "connected") { "Lost the connection to Wireless debugging." }

    private fun appRecord(packageName: String): Leftover.App? {
        var inside = false
        var exists = false
        var version = ""
        val users = mutableListOf<Leftover.User>()
        for (line in shell("dumpsys package $packageName").lines()) {
            val header = Regex("""^  Package \[(.+?)]""").find(line)
            if (header != null) {
                inside = header.groupValues[1] == packageName
                exists = exists || inside
                continue
            }
            if (line.isNotEmpty() && !line[0].isWhitespace()) inside = false
            if (!inside) continue
            Regex("""versionCode=(\d+)""").find(line)?.let { version = it.groupValues[1] }
            Regex("""^\s+User (\d+):.*\binstalled=(true|false)""").find(line)?.let {
                val id = it.groupValues[1].toInt()
                users += Leftover.User(id, it.groupValues[2] == "true" && hasCode(packageName, id))
            }
        }
        return if (exists) Leftover.App(packageName, version, users) else null
    }

    /** Android still says "installed=true" for data kept after uninstalling, but then there's no APK. */
    private fun hasCode(packageName: String, user: Int): Boolean {
        val said = shell("pm path --user $user $packageName 2>&1")
        // Refused for some users, such as Secure Folder: then go by what Android says.
        return "package:" in said || "Exception" in said || "permission" in said
    }
}
