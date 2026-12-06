package app.sabbaq.stats

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface

/**
 * «ملخص يومي مع سبّاق» as a 1080×1350 image (audit 33-15): today's accepts, their fares, those taken with the screen
 * locked and the fastest tap, from this phone's own numbers; no rider, address or phone is on it. Drawn off the main
 * thread, written to the share folder (files older than a day are removed), and shared through its own provider.
 */
object ShiftProofCard {
    /** [inviteCode] is written at the foot when the driver chose to add it (Gemini 279 #275), never otherwise. */
    fun render(context: Context, day: app.sabbaq.core.OfferStatsDay, ar: Boolean, inviteCode: String? = null): Bitmap {
        val w = 1080; val h = 1350
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.parseColor("#1F2A37"))
        val title = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 76f; typeface = Typeface.DEFAULT_BOLD; textAlign = Paint.Align.CENTER }
        val big = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#1B8354"); textSize = 120f; typeface = Typeface.DEFAULT_BOLD; textAlign = Paint.Align.CENTER }
        val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 52f; textAlign = Paint.Align.CENTER }
        val small = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#B0B8C1"); textSize = 40f; textAlign = Paint.Align.CENTER }
        val fare = if (day.acceptedFare % 1.0 == 0.0) day.acceptedFare.toLong().toString() else app.sabbaq.core.Platform.fixed(day.acceptedFare, 2)
        c.drawText(if (ar) "يومي مع سبّاق" else "My day with Sabbaq", w / 2f, 220f, title)
        c.drawText(day.date, w / 2f, 300f, small)
        c.drawText(day.acceptedOffers.toString(), w / 2f, 520f, big)
        c.drawText(if (ar) "عرضًا قُبل" else "offers accepted", w / 2f, 600f, line)
        var y = 760f
        if (day.acceptedFare > 0) { c.drawText((if (ar) "مجموع الأجرة: " else "Fares: ") + fare, w / 2f, y, line); y += 90f }
        if (day.lockedAccepts > 0) { c.drawText((if (ar) "والشاشة مقفلة: " else "With the screen locked: ") + day.lockedAccepts, w / 2f, y, line); y += 90f }
        if (day.fastestTapMs > 0) { c.drawText((if (ar) "أسرع قبول: " else "Fastest accept: ") + app.sabbaq.core.Platform.fixed(day.fastestTapMs / 1000.0, 2) + (if (ar) " ثانية" else " s"), w / 2f, y, line) }
        inviteCode?.takeIf { it.isNotBlank() && it.length <= 16 }?.let { code ->
            c.drawText((if (ar) "رمز دعوتي في سبّاق: " else "My Sabbaq invite code: ") + code, w / 2f, h - 200f, line)
        }
        c.drawText(if (ar) "سبّاق — قبول الطلبات تلقائيًا" else "Sabbaq — accepts offers for you", w / 2f, h - 120f, small)
        return bmp
    }

    /** The image file's share link, or null when it could not be written. */
    fun write(context: Context, bmp: Bitmap): android.net.Uri? = runCatching {
        val dir = java.io.File(context.cacheDir, "shift_cards").apply { mkdirs() }
        val old = System.currentTimeMillis() - 24 * 3_600_000L
        dir.listFiles()?.filter { it.lastModified() < old }?.forEach { it.delete() }
        val file = java.io.File(dir, "sabbaq-day-" + System.currentTimeMillis() + ".png")
        file.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        androidx.core.content.FileProvider.getUriForFile(context, context.packageName + ".shares", file)
    }.getOrNull()
}
