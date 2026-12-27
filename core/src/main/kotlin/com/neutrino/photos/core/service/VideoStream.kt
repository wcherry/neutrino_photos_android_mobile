package com.neutrino.photos.core.service

import com.neutrino.photos.core.api.PhotosApi
import com.neutrino.shared.core.crypto.SecretStream
import kotlinx.coroutines.runBlocking
import okhttp3.Response
import java.io.Closeable
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException

/** A video ready to play: a decrypted file on this device, or one decrypted as it arrives. */
sealed interface Video {
    data class Stored(val file: File) : Video
    class Streamed(val stream: VideoStream) : Video
}

/**
 * A video in the seekable format, read from any position without fetching the rest and without
 * writing it to disk. Close it when playing ends: that clears its key.
 */
class VideoStream internal constructor(
    private val api: PhotosApi,
    private val fileId: String,
    private val blob: SecretStream.SeekableBlob,
    private val dek: ByteArray,
    private val onRead: ((MediaContentService.Timing) -> Unit)?,
) : Closeable {
    val length: Long get() = blob.plaintextLength

    /** The chunks last read: a player goes back and forth between a file's index and its start. */
    private val recent = object : LinkedHashMap<Long, ByteArray>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: Map.Entry<Long, ByteArray>) = size > maxOf(1, RECENT_BYTES / blob.chunkSize)
    }

    fun reader(position: Long): Reader = Reader(position)

    override fun close() {
        dek.fill(0)
        synchronized(recent) { recent.clear() }
    }

    /** Reads forward from `position`, blocking. One request serves for as long as it is read in order. */
    inner class Reader internal constructor(private var position: Long) : Closeable {
        private var response: Response? = null
        private var input: InputStream? = null
        private var nextChunk = -1L
        private var bytes = 0L
        private var waited = 0L
        private var opening = 0L

        /** Up to `length` bytes, or -1 at the end. */
        fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            if (position >= blob.plaintextLength) return -1
            val chunk = chunk(position / blob.chunkSize)
            val from = (position % blob.chunkSize).toInt()
            val n = minOf(length, chunk.size - from)
            System.arraycopy(chunk, from, buffer, offset, n)
            position += n
            return n
        }

        private fun chunk(index: Long): ByteArray {
            synchronized(recent) { recent[index] }?.let { return it }
            val started = System.nanoTime()
            if (index != nextChunk) request(index)
            val sealed = ByteArray(blob.sealedLengthOf(index))
            var got = 0
            while (got < sealed.size) {
                val n = input!!.read(sealed, got, sealed.size - got)
                if (n < 0) throw EOFException("The connection ended early.")
                got += n
            }
            nextChunk = index + 1
            val arrived = System.nanoTime()
            val plain = blob.open(index, sealed) ?: throw IOException(MediaException.DecryptionFailed())
            bytes += sealed.size
            waited += arrived - started
            opening += System.nanoTime() - arrived
            synchronized(recent) { recent[index] = plain }
            return plain
        }

        private fun request(index: Long) {
            disconnect()
            val from = blob.offsetOf(index)
            val answer = try {
                runBlocking { api.openBlobRange(fileId, from) }
            } catch (e: InterruptedException) {
                throw InterruptedIOException()
            } catch (e: IOException) {
                throw e
            } catch (e: Exception) {
                throw IOException(e.message, e)
            }
            response = answer
            if (answer.code != 206 || answer.header("Content-Range")?.startsWith("bytes $from-") != true) {
                disconnect()
                throw IOException("The server didn’t send the part of the video that was asked for.")
            }
            input = answer.body?.byteStream() ?: throw IOException("empty body")
        }

        private fun disconnect() {
            nextChunk = -1
            input = null
            response?.close()
            response = null
        }

        override fun close() {
            disconnect()
            if (bytes > 0) onRead?.invoke(MediaContentService.Timing(bytes, waited / 1_000_000, opening / 1_000_000))
            bytes = 0
        }
    }

    private companion object {
        const val RECENT_BYTES = 4 * 1024 * 1024
    }
}
