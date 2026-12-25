package com.viperfinder.app

/** Something Viper Vision left on the phone. */
sealed class Leftover(val title: String, val detail: String, val warning: String? = null) {

    class App(val packageName: String, version: String, val users: List<User>) : Leftover(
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
        warning = if (users.any { it.installed }) "This uninstalls the app for every user on the phone, with its data." else null,
    )

    class Path(val path: String, val kilobytes: Long) : Leftover(
        title = when {
            path.endsWith(".apk", ignoreCase = true) -> "Downloaded installer"
            Regex("/Android/(data|media|obb)/").containsMatchIn(path) -> "App folder"
            isMedia(path) -> "Saved photos or videos"
            else -> "File or folder"
        },
        detail = "$path\n${"%.1f".format(java.util.Locale.US, kilobytes / 1024.0)} MB",
        warning = if (isMedia(path)) "These were saved from Viper Vision and may be the only copies." else null,
    )

    data class User(val id: Int, val installed: Boolean) {
        companion object {
            /** Some user other than the main one, when Android doesn't say which. */
            const val OTHER = -1
        }
    }

    private companion object {
        fun isMedia(path: String) = Regex("/(Pictures|Movies|DCIM)/").containsMatchIn(path)
    }
}

/** Finds and deletes leftovers. [shell] runs a command as Android's shell user and returns its output. */
class Finder(private val shell: (String) -> String) {

    fun find(): List<Leftover> {
        val listed = shell("pm list packages -u").lines()
            .map { it.trim().removePrefix("package:") }
            .filter { Regex("[A-Za-z0-9_.]+").matches(it) && NAME.containsMatchIn(it) }
        val apps = (KNOWN_PACKAGES + listed).distinct().mapNotNull(::appRecord)
        val paths = shell(
            "for d in /sdcard/ /storage/????-????/; do [ -d \$d ] && " +
                "find \$d -iname '*viper*vision*' -prune -exec du -sk {} \\; 2>/dev/null; done"
        ).lines().mapNotNull { line ->
            val (size, raw) = Regex("""^(\d+)\s+(/(?:sdcard|storage)/.+)$""").find(line)?.destructured ?: return@mapNotNull null
            val path = raw.replace(Regex("/{2,}"), "/")
            if (NAME.containsMatchIn(path.substringAfterLast('/'))) Leftover.Path(path, size.toLong()) else null
        }
        // An empty answer must mean "nothing there", never "the connection died".
        check(shell("echo connected").trim() == "connected") { "Lost the connection to Wireless debugging." }
        return apps + paths
    }

    /** Deletes [item]. Returns null once it's really gone, or what the phone said if it isn't. */
    fun delete(item: Leftover): String? {
        val said = StringBuilder()
        val stillThere = when (item) {
            is Leftover.App -> {
                said.append(shell("pm uninstall ${item.packageName} 2>&1"))
                if (appRecord(item.packageName) != null) {
                    item.users.forEach { said.append(shell("pm uninstall --user ${it.id} ${item.packageName} 2>&1")) }
                }
                appRecord(item.packageName) != null
            }
            is Leftover.Path -> {
                val quoted = "'" + item.path.replace("'", "'\\''") + "'"
                said.append(shell("rm -rf $quoted 2>&1"))
                shell("[ -e $quoted ] && echo there || echo gone").trim() != "gone"
            }
        }
        check(shell("echo connected").trim() == "connected") { "Lost the connection to Wireless debugging." }
        return if (stillThere) said.toString().trim().ifEmpty { "No reason given." } else null
    }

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

    companion object {
        val KNOWN_PACKAGES = listOf("com.vipervision.app", "com.vipervision.app.debug")
        val NAME = Regex("viper[ ._-]?vision", RegexOption.IGNORE_CASE)
    }
}
