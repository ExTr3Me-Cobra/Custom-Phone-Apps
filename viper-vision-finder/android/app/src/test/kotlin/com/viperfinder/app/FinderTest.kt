package com.viperfinder.app

import java.io.File
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Runs the real shell commands on a pretend phone storage in a temporary folder. */
class FinderTest {
    private val disk = File.createTempFile("phone", "").apply { delete(); mkdirs() }
    private var record = true
    private var path = ""
    private var refuse = false
    private var online = true
    private val ran = mutableListOf<String>()

    @After fun cleanUp() { disk.deleteRecursively() }

    private fun shell(command: String): String {
        ran += command
        return when {
            !online -> ""
            command.startsWith("dumpsys package com.vipervision.app.debug") -> "Unable to find package\n"
            command.startsWith("dumpsys") -> if (!record) "Unable to find package\n" else
                "Packages:\n  Package [com.vipervision.app] (ab):\n    versionCode=159 minSdk=26\n    User 0: ceDataInode=0 installed=true hidden=false\n"
            command.startsWith("pm path") -> path
            command.startsWith("pm uninstall") -> if (refuse) "Failure [X]\n" else { record = false; "Success\n" }
            else -> {
                val process = ProcessBuilder("sh", "-c", command.replace("/sdcard", "$disk/sdcard").replace("/storage/", "$disk/storage/")).start()
                val out = process.inputStream.bufferedReader().readText()
                process.waitFor(10, TimeUnit.SECONDS)
                out.replace("$disk", "")
            }
        }
    }

    private fun put(vararg paths: String) = paths.forEach { File(disk, it).apply { parentFile!!.mkdirs(); writeText("x") } }
    private fun has(path: String) = File(disk, path).exists()
    private val finder = Finder(::shell)
    private fun files() = finder.find().filterIsInstance<Leftover.Path>()

    @Test fun listsOnlyLeftovers() {
        put(
            "sdcard/Android/data/com.vipervision.app/files/m.onnx", "sdcard/Download/ViperVision (1).apk", "storage/1A2B-3C4D/ViperVision.apk",
            "sdcard/Pictures/Viper Vision/a.jpg", "sdcard/DCIM/Camera/ViperVision.jpg", "sdcard/Documents/Viper Vision notes.txt",
            "sdcard/Android/data/com.other/ViperVision/a.txt", "sdcard/ViperVision.apk/holiday.jpg", "sdcard/Download/Dad's ViperVision.apk",
        )
        assertEquals("Hidden app data", finder.find()[0].title)
        assertEquals(
            setOf("/sdcard/Android/data/com.vipervision.app", "/sdcard/Download/ViperVision (1).apk", "/storage/1A2B-3C4D/ViperVision.apk"),
            files().map { it.path }.toSet()
        )
    }

    @Test fun deletingEverythingLeavesTheRest() {
        put("sdcard/Android/data/com.vipervision.app/files/m.onnx", "sdcard/Download/ViperVision.apk", "sdcard/DCIM/Camera/a.jpg", "sdcard/Pictures/Viper Vision/a.jpg", "sdcard/Android/data/com.other/a")
        files().forEach { assertNull(finder.delete(it)) }
        assertEquals(emptyList<Any>(), files())
        assertEquals(setOf("a.jpg", "a"), disk.walk().filter { it.isFile }.map { it.name }.toSet())
        assertTrue(has("sdcard/DCIM/Camera/a.jpg") && has("sdcard/Pictures/Viper Vision/a.jpg") && has("sdcard/Android/data/com.other/a"))
    }

    @Test fun refusesAnAppFolderWithAPhoto() {
        put("sdcard/Android/data/com.vipervision.app/cache/IMG_1.jpg")
        val folder = files().single()
        assertFalse(folder.deletable)
        assertFalse(finder.find()[0].deletable)
        assertTrue(finder.delete(folder)!!.contains("IMG_1.jpg"))
        assertTrue(has("sdcard/Android/data/com.vipervision.app/cache/IMG_1.jpg"))
    }

    @Test fun aPhotoInTheAppFolderLocksTheAppData() {
        put("sdcard/Android/media/com.vipervision.app/files/m.onnx")
        val app = finder.find()[0]
        assertTrue(app.deletable)
        put("sdcard/Android/media/com.vipervision.app/IMG_3.jpg")
        assertEquals(Leftover.LOCKED, finder.delete(app))
        assertFalse(ran.any { it.startsWith("pm uninstall") })
    }

    @Test fun movesPhotosOutWithoutOverwriting() {
        val app = "sdcard/Android/media/com.vipervision.app"
        put("$app/a/IMG 1.jpg", "$app/b/IMG 1.jpg", "$app/Dad's.jpg", "$app/m.onnx", "sdcard/${Rules.RESCUE}/Dad's.jpg")
        assertNull(finder.rescue(files().single()))
        assertEquals(4, File(disk, "sdcard/${Rules.RESCUE}").listFiles()!!.size)
        assertTrue(finder.find().all { it.deletable })
        assertTrue(has("$app/m.onnx"))
    }

    @Test fun refusesAPhotoAddedAfterTheScan() {
        put("sdcard/Android/data/com.vipervision.app/files/m.onnx")
        val folder = files().single()
        assertTrue(folder.deletable)
        put("sdcard/Android/data/com.vipervision.app/IMG_2.HEIC")
        assertTrue(finder.delete(folder) != null)
        assertTrue(has("sdcard/Android/data/com.vipervision.app/IMG_2.HEIC"))
    }

    @Test fun refusesPathsThatWereNeverLeftovers() {
        put("sdcard/DCIM/Camera/a.jpg")
        listOf("/sdcard/DCIM", "/sdcard/DCIM/Camera/a.jpg", "/sdcard").forEach { assertTrue(finder.delete(Leftover.Path(it, 1)) != null) }
        assertTrue(has("sdcard/DCIM/Camera/a.jpg"))
        assertFalse(ran.any { it.startsWith("rm ") })
    }

    @Test fun tellsInstalledFromKeptData() {
        path = "package:/data/app/base.apk\n"
        assertEquals("Installed app", finder.find()[0].title)
    }

    @Test fun warnsAboutTheRecycleBin() = assertTrue(finder.find()[0].warning!!.contains("recycle bin"))

    @Test fun deletesAppRecord() = assertNull(finder.delete(finder.find()[0]))

    @Test fun reportsRefusalAfterTryingEachUser() {
        refuse = true
        assertEquals("Failure [X]\nFailure [X]", finder.delete(finder.find()[0]))
        assertTrue("pm uninstall --user 0 com.vipervision.app 2>&1" in ran)
    }

    @Test fun lostConnectionIsNotNothingFound() {
        online = false
        assertThrows(IllegalStateException::class.java) { finder.find() }
    }
}
