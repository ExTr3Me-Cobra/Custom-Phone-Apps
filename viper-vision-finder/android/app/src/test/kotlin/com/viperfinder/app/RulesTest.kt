package com.viperfinder.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RulesTest {
    private fun offered(path: String) = Rules.isAppFolder(path) || Rules.isLooseFile(path)

    @Test fun findsWhatViperVisionLeaves() = listOf(
        "/sdcard/Android/data/com.vipervision.app",
        "/storage/emulated/0/Android/media/com.vipervision.app",
        "/storage/1A2B-3C4D/Android/obb/com.vipervision.app.debug",
        "/sdcard/Download/ViperVision.apk",
        "/sdcard/Download/ViperVision (1).apk",
        "/sdcard/Download/ViperVision-1.apk",
        "/sdcard/Download/ViperVision-AllInOne.apk",
        "/sdcard/Download/ViperVision-AllInOne (12).apk",
        "/sdcard/Download/ViperVision.apk.crdownload",
        "/sdcard/Download/.pending-1798170756-ViperVision.apk",
        "/sdcard/Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Documents/ViperVision.apk",
        "/sdcard/Documents/com.vipervision.app-settings_20261225_101112.txt",
        "/sdcard/Download/Viper Vision-settings_2026-12-25.txt",
    ).forEach { assertTrue(it, offered(it)) }

    @Test fun neverOffersAnythingElse() = listOf(
        // Photos and videos, whatever they're called and wherever they are
        "/sdcard/Pictures/Viper Vision", "/sdcard/Movies/Viper Vision", "/sdcard/DCIM/Viper Vision", "/sdcard/DCIM", "/sdcard/DCIM/Camera",
        "/sdcard/Pictures/Viper Vision/a.jpg", "/sdcard/Pictures/Viper Vision/ViperVision.jpg", "/sdcard/DCIM/Camera/ViperVision.mp4",
        "/sdcard/Pictures/Viper Vision/ViperVision_to_Samsung_1798170756662.jpg", "/sdcard/ViperVision.apk.jpg", "/sdcard/Download/ViperVision.heic",
        // Similar names
        "/sdcard/Viper Vision", "/sdcard/Documents/Viper Vision notes.txt", "/sdcard/Music/Viper Vision.mp3", "/sdcard/Download/Dodge ViperVision.apk",
        "/sdcard/Download/ViperVision 2 wallpapers.zip", "/sdcard/Download/MyViperVision.apk", "/sdcard/Download/ViperFinder.apk", "/sdcard/Download/ViperVisionPlus.apk",
        "/sdcard/Documents/org.fossify.gallery-settings_20261225_101112.txt", "/sdcard/Documents/other-settings_1.txt",
        // Other apps, and folders above or inside the app's own
        "/sdcard/Android/data/com.vipervision.application", "/sdcard/Android/data/com.other.vipervision", "/sdcard/Android/data/comXvipervision.app",
        "/sdcard/Android/data", "/sdcard/Android", "/sdcard", "/sdcard/", "/", "", "/storage/emulated/0", "/sdcard/Android/data/com.vipervision.app/",
        "/sdcard/DCIM/Android/data/com.vipervision.app", "/data/data/com.vipervision.app",
        // Trick paths
        "/sdcard/Android/data/com.vipervision.app/../../../DCIM", "/sdcard/DCIM/../ViperVision.apk", "/sdcard/DCIM\n/sdcard/ViperVision.apk", "/etc/ViperVision.apk",
    ).forEach { assertFalse(it, offered(it)) }

    @Test fun anythingUnknownBlocksAnAppFolder() {
        val harmless = listOf("/f/files/model.onnx", "/f/files/u2netp.ort", "/f/.nomedia", "/f/log.1.txt")
        assertEquals(emptyList<String>(), Rules.unrecognised(harmless))
        val personal = listOf("jpg", "JPEG", "png", "heic", "heif", "dng", "raw", "webp", "gif", "avif", "jxl", "mp4", "mov", "3gp", "mkv", "orig", "pdf", "0", "xyz")
            .map { "/f/cache/IMG_1.$it" } + "/f/cache/IMG_1" + "/f/photo.onnx.jpg"
        assertEquals(personal, Rules.unrecognised(harmless + personal))
    }
}
