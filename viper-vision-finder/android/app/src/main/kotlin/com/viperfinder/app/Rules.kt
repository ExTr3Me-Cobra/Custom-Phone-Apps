package com.viperfinder.app

/**
 * What counts as a Viper Vision leftover. Everything here is an exact match for something Viper Vision
 * (or downloading it) really creates: a name that merely mentions Viper Vision never counts.
 * Personal photos and videos must never be offered, so anything not recognised is left alone.
 */
object Rules {
    val PACKAGES = listOf("com.vipervision.app", "com.vipervision.app.debug")

    private const val STORAGE = """/(?:sdcard|storage/emulated/\d+|storage/[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4})"""
    private val PACKAGE = PACKAGES.joinToString("|", "(?:", ")") { Regex.escape(it) }

    private val APP_FOLDER = Regex("$STORAGE/Android/(?:data|media|obb)/$PACKAGE")

    /** ViperVision.apk or ViperVision-AllInOne.apk, with a browser's " (1)" or unfinished-download marks. */
    private val INSTALLER = Regex("""(?:\.pending-\d+-)?ViperVision(?:-AllInOne)?(?:[ _-]?\(\d+\)|-\d+)?\.apk(?:\.(?:crdownload|part|download))?""")

    /** Made by Viper Vision's Settings > Export settings. */
    private val SETTINGS_BACKUP = Regex("""(?:Viper Vision|$PACKAGE)-settings_[\d_-]+\.txt""")

    /** The only kinds of file an app folder may hold and still be deletable: AI models, logs and the like. */
    private val HARMLESS = Regex(
        """(?:.*\.(?:onnx|ort|bin|json|txt|log|zip|apk|part|found|data|tflite|nomedia|db|db-shm|db-wal|db-journal))|\.nomedia""",
        RegexOption.IGNORE_CASE
    )

    /** Where files that could be personal are moved to, out of the folders that Android wipes. */
    const val RESCUE = "Pictures/Rescued from Viper Vision"

    fun isAppFolder(path: String) = clean(path) && APP_FOLDER.matches(path)

    fun isLooseFile(path: String) = clean(path) && Regex("$STORAGE/.+").matches(path) && kind(path) != null

    fun kind(path: String): String? {
        val name = path.substringAfterLast('/')
        return when {
            INSTALLER.matches(name) -> "Downloaded installer"
            SETTINGS_BACKUP.matches(name) -> "Settings backup"
            else -> null
        }
    }

    /** The files in an app folder that stop it from being deleted. */
    fun unrecognised(files: List<String>) = files.filterNot { HARMLESS.matches(it.substringAfterLast('/')) }

    private fun clean(path: String) = path.split('/').none { it == ".." || it == "." } && path.none { it.isISOControl() }
}
