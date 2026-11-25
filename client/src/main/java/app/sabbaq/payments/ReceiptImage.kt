package app.sabbaq.payments

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import java.io.ByteArrayOutputStream
import kotlin.math.max

/**
 * The receipt photo the driver picks (Android's photo picker, no storage permission) made into a
 * JPEG the «receipts» bucket accepts: at most 1600 px on its long side, under 1.5 MB. Android 9+
 * decodes it upright (ImageDecoder applies the camera's rotation); a receipt is usually a
 * screenshot from the bank app, which has none.
 */
object ReceiptImage {
    private const val MAX_SIDE = 1600
    const val MAX_BYTES = 1_500_000

    fun jpeg(context: Context, uri: Uri): ByteArray? {
        val bitmap = runCatching { decode(context, uri) }.getOrNull() ?: return null
        // The pixels are let go as soon as the JPEG is made (audit A4-14: a large picture's memory waited for the GC).
        try {
            var quality = 85
            while (quality >= 40) {
                val out = ByteArrayOutputStream()
                if (!bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)) return null
                if (out.size() <= MAX_BYTES) return out.toByteArray()
                quality -= 15
            }
            return null
        } catch (_: OutOfMemoryError) {
            // A phone short of memory says «could not read the photo» instead of closing Sabbaq (audit 03 N-04).
            return null
        } finally {
            bitmap.recycle()
        }
    }

    private fun decode(context: Context, uri: Uri): Bitmap? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            return ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
                val long = max(info.size.width, info.size.height)
                // In Long and at least one pixel: a very long picture made a side of 0, which the decoder refuses.
                if (long > MAX_SIDE) decoder.setTargetSize(scaled(info.size.width, long), scaled(info.size.height, long))
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
        }
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) } ?: return null
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        // Halved while the long side is still past the bound (audit 03 N-04: a 3199-pixel photo stayed whole, about
        // 41 MB, and was scaled after); the result is at most twice the bound before the final scaling.
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / sample > MAX_SIDE * 2) sample *= 2
        val decoded = resolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        } ?: return null
        val long = max(decoded.width, decoded.height)
        val sized = if (long <= MAX_SIDE) decoded else Bitmap.createScaledBitmap(decoded, scaled(decoded.width, long), scaled(decoded.height, long), true)
            .also { if (it !== decoded) decoded.recycle() }
        return upright(resolver, uri, sized)
    }

    /** Android 8: the camera's rotation, which ImageDecoder applies by itself from Android 9 (audit 03 N-04). */
    private fun upright(resolver: android.content.ContentResolver, uri: Uri, bitmap: Bitmap): Bitmap {
        val degrees = runCatching {
            resolver.openInputStream(uri)?.use { input ->
                when (android.media.ExifInterface(input).getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, 0)) {
                    android.media.ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                    android.media.ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                    android.media.ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                    else -> 0f
                }
            }
        }.getOrNull() ?: 0f
        if (degrees == 0f) return bitmap
        val turned = runCatching {
            Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, android.graphics.Matrix().apply { postRotate(degrees) }, true)
        }.getOrNull() ?: return bitmap
        if (turned !== bitmap) bitmap.recycle()
        return turned
    }

    private fun scaled(side: Int, long: Int): Int = (side.toLong() * MAX_SIDE / long).toInt().coerceAtLeast(1)
}
