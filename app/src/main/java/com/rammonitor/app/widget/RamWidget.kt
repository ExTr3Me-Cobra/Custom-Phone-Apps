package com.rammonitor.app.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.widget.RemoteViews
import com.rammonitor.app.MonitorService
import com.rammonitor.app.R
import com.rammonitor.app.data.Mem
import com.rammonitor.app.ui.MainActivity

/** Home screen widget: a circle that fills up with the share of RAM in use. Tapping opens the app. */
class RamWidget : AppWidgetProvider() {
    override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) {
        updateAll(ctx)
        MonitorService.start(ctx)
    }

    companion object {
        fun updateAll(ctx: Context) {
            val mgr = AppWidgetManager.getInstance(ctx)
            val ids = mgr.getAppWidgetIds(ComponentName(ctx, RamWidget::class.java))
            if (ids.isEmpty()) return
            val t = Mem.totals(ctx)
            val views = RemoteViews(ctx.packageName, R.layout.widget_ram)
            views.setImageViewBitmap(R.id.circle, draw(t.pct, t.usedKb / 1048576f, t.totalKb / 1048576f))
            views.setOnClickPendingIntent(
                R.id.circle,
                PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            )
            mgr.updateAppWidget(ids, views)
        }

        fun levelColor(pct: Int): Int = when {
            pct >= 85 -> 0xFFE5484D.toInt()
            pct >= 70 -> 0xFFF5A524.toInt()
            else -> 0xFF30A46C.toInt()
        }

        fun draw(pct: Int, usedGb: Float, totalGb: Float): Bitmap {
            val size = 320
            val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            val r = size / 2f - 8
            val cx = size / 2f
            val p = Paint(Paint.ANTI_ALIAS_FLAG)

            // Dark background disc.
            p.color = 0xE61B1D22.toInt()
            c.drawCircle(cx, cx, r, p)

            // The fill rises from the bottom.
            val circle = Path().apply { addCircle(cx, cx, r, Path.Direction.CW) }
            c.save()
            c.clipPath(circle)
            p.color = levelColor(pct)
            val top = cx + r - 2 * r * pct.coerceIn(0, 100) / 100f
            c.drawRect(0f, top, size.toFloat(), size.toFloat(), p)
            c.restore()

            // Ring.
            p.style = Paint.Style.STROKE
            p.strokeWidth = 8f
            p.color = 0xFFFFFFFF.toInt()
            c.drawCircle(cx, cx, r, p)

            // Text with a soft shadow so it reads on both the fill and the background.
            p.style = Paint.Style.FILL
            p.textAlign = Paint.Align.CENTER
            p.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            p.setShadowLayer(6f, 0f, 2f, 0xAA000000.toInt())
            p.textSize = 96f
            c.drawText("$pct%", cx, cx + 18, p)
            p.typeface = Typeface.DEFAULT
            p.textSize = 34f
            c.drawText(String.format("%.1f / %.0f GB", usedGb, totalGb), cx, cx + 70, p)
            p.textSize = 30f
            c.drawText("RAM", cx, cx - 76, p)
            return bmp
        }
    }
}
