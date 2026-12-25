package com.viperfinder.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class FinderTest {
    private var record: String? = "installed=true" // What Android says even for kept data.
    private var path = ""
    private var refuse = false
    private var online = true
    private val ran = mutableListOf<String>()

    private fun shell(command: String): String {
        ran += command
        return when {
            !online -> ""
            command == "echo connected" -> "connected\n"
            command == "pm list packages -u" -> "package:com.other\npackage:com.vipervision.app\n"
            command == "dumpsys package com.vipervision.app" && record != null ->
                "Packages:\n  Package [com.vipervision.app] (ab):\n    versionCode=159 minSdk=26\n    User 0: ceDataInode=0 $record hidden=false\n"
            command.startsWith("dumpsys") -> "Unable to find package\n"
            command.startsWith("pm path") -> path
            command.startsWith("for d in") -> "9\t/sdcard//Download/ViperVision (1).apk\n2048\t/sdcard/Pictures/Viper Vision\n1\t/sdcard/Dad's Viper Vision.txt\n"
            command.startsWith("pm uninstall") -> if (refuse) "Failure [X]\n" else { record = null; "Success\n" }
            command.startsWith("[ -e") -> "gone\n"
            else -> ""
        }
    }

    private val finder = Finder(::shell)

    @Test fun findsHiddenDataAndFiles() {
        val found = finder.find()
        assertEquals(listOf("Hidden app data", "Downloaded installer", "Saved photos or videos", "File or folder"), found.map { it.title })
        assertEquals("/sdcard/Download/ViperVision (1).apk", (found[1] as Leftover.Path).path)
        assertTrue(found[2].warning != null)
    }

    @Test fun tellsInstalledFromKeptData() {
        path = "package:/data/app/base.apk\n"
        assertEquals("Installed app", finder.find()[0].title)
    }

    @Test fun deletesAppRecord() = assertNull(finder.delete(finder.find()[0]))

    @Test fun reportsRefusalAfterTryingEachUser() {
        refuse = true
        assertEquals("Failure [X]\nFailure [X]", finder.delete(finder.find()[0]))
        assertTrue("pm uninstall --user 0 com.vipervision.app 2>&1" in ran)
    }

    @Test fun quotesPaths() {
        assertNull(finder.delete(finder.find()[3]))
        assertTrue("rm -rf '/sdcard/Dad'\\''s Viper Vision.txt' 2>&1" in ran)
    }

    @Test fun lostConnectionIsNotNothingFound() {
        online = false
        assertThrows(IllegalStateException::class.java) { finder.find() }
    }
}
