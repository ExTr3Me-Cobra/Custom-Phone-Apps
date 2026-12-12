package com.labelrescue.mltools.debug

import com.labelrescue.core.ups.UpsSticker
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** UPS sticker reader on archived photos with a proven 1Z (UPS_LIST = ups.list style "path|1Z..."). Writes build/ups-sticker.txt. */
class UpsStickerReadTest {
    @Test fun read() {
        val list = System.getenv("UPS_LIST")?.let(::File)
        assumeTrue(list != null && list.exists() && PhotoKit.modelsPresent())
        val page = PhotoKit.page()
        val out = StringBuilder(); var right = 0; var n = 0
        for (row in list!!.readLines()) {
            val p = row.split("|"); if (p.size < 2) continue
            val f = File(list.parentFile, p[0]); if (!f.exists()) continue
            n++
            val t0 = System.currentTimeMillis()
            val img = PhotoKit.load(f)
            val r = UpsSticker.read(page, img) ?: UpsSticker.read(page, img.rotated90(1).first) ?: UpsSticker.read(page, img.rotated90(3).first)
            val ok = r?.number?.tracking == p[1]
            if (ok) right++
            out.append("${f.name} truth ${p[1]} read ${r?.number?.tracking} ${r?.agreeing}/${r?.reads} ${if (ok) "RIGHT" else if (r == null) "NONE" else "WRONG"} ${(System.currentTimeMillis() - t0) / 1000}s\n")
        }
        out.append("TOTAL $right/$n\n")
        File("build/ups-sticker.txt").writeText(out.toString())
    }
}
