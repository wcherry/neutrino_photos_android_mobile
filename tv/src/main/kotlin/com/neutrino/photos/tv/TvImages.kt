package com.neutrino.photos.tv

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.neutrino.photos.core.model.MediaItem
import com.neutrino.photos.core.service.MediaContentService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/** Decoded pictures in memory: the grid's covers, and the few full-screen photos around the one showing. */
class TvImages(private val content: MediaContentService) {
    private class Pictures(bytes: Int) : LruCache<String, ImageBitmap>(bytes) {
        override fun sizeOf(key: String, value: ImageBitmap) = value.width * value.height * 4
    }

    private val covers = Pictures(64 * 1024 * 1024)
    private val photos = Pictures(56 * 1024 * 1024)

    fun cover(item: MediaItem): ImageBitmap? = covers.get(item.fileId)
    fun photo(item: MediaItem): ImageBitmap? = photos.get(item.fileId)

    /** The cover, from memory, disk or the server; null when there is none or it can't be had now. */
    suspend fun loadCover(item: MediaItem): ImageBitmap? {
        cover(item)?.let { return it }
        return try {
            val file = content.thumbnail(item) ?: return null
            withContext(Dispatchers.IO) { decode(file, COVER_EDGE, fill = true) }.also { covers.put(item.fileId, it) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }

    /** The photo at the size of the screen. [fetch] answers its decrypted file. */
    suspend fun loadPhoto(item: MediaItem, fetch: suspend (MediaItem) -> File): ImageBitmap {
        photo(item)?.let { return it }
        val file = fetch(item)
        return withContext(Dispatchers.IO) { decode(file, SCREEN_EDGE, fill = false) }.also { photos.put(item.fileId, it) }
    }

    fun clear() {
        covers.evictAll()
        photos.evictAll()
    }

    /**
     * Never much larger than it will be drawn: a 48 MP original at full size is 190 MB. With [fill]
     * the short side reaches [edge], for a cell that crops; otherwise the long side stops at it.
     */
    private fun decode(file: File, edge: Int, fill: Boolean): ImageBitmap {
        val bitmap = if (android.os.Build.VERSION.SDK_INT >= 28) {
            android.graphics.ImageDecoder.decodeBitmap(android.graphics.ImageDecoder.createSource(file)) { decoder, info, _ ->
                val (w, h) = info.size.width to info.size.height
                val from = if (fill) minOf(w, h) else maxOf(w, h)
                if (from > edge) decoder.setTargetSize(maxOf(1, (w.toLong() * edge / from).toInt()), maxOf(1, (h.toLong() * edge / from).toInt()))
            }
        } else {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, bounds)
            val from = if (fill) minOf(bounds.outWidth, bounds.outHeight) else maxOf(bounds.outWidth, bounds.outHeight)
            var sample = 1
            while (from / (sample * 2) >= edge) sample *= 2
            val decoded: Bitmap? = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
            decoded ?: throw IOException("This photo’s format can’t be shown on this TV.")
        }
        return bitmap.asImageBitmap()
    }

    private companion object {
        /** A cell is about 135 dp, 270 px on a TV. */
        const val COVER_EDGE = 270
        /** TVs draw apps at 1080p, the 4K ones too. */
        const val SCREEN_EDGE = 1920
    }
}
