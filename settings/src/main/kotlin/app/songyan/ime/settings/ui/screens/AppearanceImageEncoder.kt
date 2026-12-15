package app.songyan.ime.settings.ui.screens

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import app.songyan.ime.appearance.BackgroundImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.util.Base64
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Decodes a user-picked image [Uri] off the main thread, downscales it to a keyboard-friendly
 * resolution, and encodes it as a canonical `data:image/jpeg;base64,...` URL accepted by
 * [BackgroundImage.inspect].
 */
internal object AppearanceImageEncoder {
    private const val MAX_SIDE_PX = 1080
    private const val TARGET_MAX_BYTES = 450_000
    private val QUALITIES = intArrayOf(84, 72, 58, 44)

    suspend fun encodeUri(
        context: Context,
        uri: Uri,
    ): String? =
        withContext(Dispatchers.IO) {
            runCatching {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@withContext null

                var sample = 1
                val maxRaw = max(bounds.outWidth, bounds.outHeight)
                while (maxRaw / (sample * 2) >= MAX_SIDE_PX) {
                    sample *= 2
                }
                val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
                val decoded =
                    context.contentResolver.openInputStream(uri)?.use {
                        BitmapFactory.decodeStream(it, null, decodeOpts)
                    } ?: return@withContext null

                val scaled = scaleDownIfNeeded(decoded)
                try {
                    encodeBitmap(scaled)
                } finally {
                    if (scaled !== decoded) scaled.recycle()
                    decoded.recycle()
                }
            }.getOrNull()
        }

    private fun scaleDownIfNeeded(bitmap: Bitmap): Bitmap {
        val maxSide = max(bitmap.width, bitmap.height)
        if (maxSide <= MAX_SIDE_PX) return bitmap
        val ratio = MAX_SIDE_PX.toFloat() / maxSide
        val w = (bitmap.width * ratio).roundToInt().coerceAtLeast(1)
        val h = (bitmap.height * ratio).roundToInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bitmap, w, h, true)
    }

    private fun encodeBitmap(bitmap: Bitmap): String? {
        for (quality in QUALITIES) {
            val out = ByteArrayOutputStream()
            if (!bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)) continue
            val bytes = out.toByteArray()
            if (bytes.size > TARGET_MAX_BYTES && quality != QUALITIES.last()) continue
            val dataUrl = "data:image/jpeg;base64," + Base64.getEncoder().encodeToString(bytes)
            if (BackgroundImage.inspect(dataUrl) is BackgroundImage.Result.Ok) return dataUrl
        }
        return null
    }
}
