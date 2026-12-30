package io.github.mariogarcia79.oledlink.adapter.outbound.media

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import io.github.mariogarcia79.oledlink.adapter.outbound.media.gif.GifDecoder
import io.github.mariogarcia79.oledlink.domain.imaging.ImageOps
import io.github.mariogarcia79.oledlink.domain.model.GrayImage
import io.github.mariogarcia79.oledlink.domain.model.MediaError
import io.github.mariogarcia79.oledlink.domain.model.MediaException
import io.github.mariogarcia79.oledlink.domain.model.MediaSource
import io.github.mariogarcia79.oledlink.domain.model.SourceFrame
import io.github.mariogarcia79.oledlink.domain.model.SourceMedia
import io.github.mariogarcia79.oledlink.domain.port.outbound.MediaDecoder
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer

/**
 * Reads images with the system decoders (JPG, PNG, WebP, HEIC if the phone supports it)
 * and GIFs with [GifDecoder] to get every frame and its timing.
 */
class AndroidMediaDecoder(
    private val resolver: ContentResolver,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) : MediaDecoder {
    override suspend fun decode(source: MediaSource, maxWorkingSize: Int): SourceMedia =
        withContext(dispatcher) {
            val bytes = readAll(Uri.parse(source.uri))
            if (GifDecoder.isGif(bytes)) decodeGif(bytes, maxWorkingSize) else decodeStill(bytes, maxWorkingSize)
        }

    private fun readAll(uri: Uri): ByteArray =
        try {
            val input = resolver.openInputStream(uri) ?: throw MediaException(MediaError.UNREADABLE)
            input.use { stream ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(64 * 1024)
                var n = stream.read(buf)
                while (n >= 0) {
                    out.write(buf, 0, n)
                    if (out.size() > MAX_FILE_BYTES) throw MediaException(MediaError.TOO_LARGE)
                    n = stream.read(buf)
                }
                out.toByteArray()
            }
        } catch (e: IOException) {
            throw MediaException(MediaError.UNREADABLE, cause = e)
        } catch (e: SecurityException) {
            throw MediaException(MediaError.UNREADABLE, cause = e)
        }

    private fun decodeStill(bytes: ByteArray, maxSize: Int): SourceMedia {
        val bitmap = try {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
                // Software so the pixels can be read; ImageDecoder already applies the EXIF orientation.
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val w = info.size.width
                val h = info.size.height
                if (w > maxSize || h > maxSize) {
                    val (tw, th) = ImageOps.fitInside(w, h, maxSize, maxSize)
                    decoder.setTargetSize(tw, th)
                }
            }
        } catch (e: IOException) {
            throw MediaException(MediaError.UNSUPPORTED, cause = e)
        } catch (e: IllegalArgumentException) {
            throw MediaException(MediaError.UNSUPPORTED, cause = e)
        }
        val gray = toGray(bitmap)
        bitmap.recycle()
        return SourceMedia(listOf(SourceFrame(gray, 0)))
    }

    private fun decodeGif(bytes: ByteArray, maxSize: Int): SourceMedia {
        val frames = ArrayList<SourceFrame>()
        try {
            GifDecoder.decode(bytes) { argb, w, h, delayMs ->
                var gray = ImageOps.fromArgb(argb, w, h)
                if (w > maxSize || h > maxSize) {
                    val (tw, th) = ImageOps.fitInside(w, h, maxSize, maxSize)
                    gray = ImageOps.resample(gray, tw, th)
                }
                frames += SourceFrame(gray, delayMs)
                frames.size < MAX_GIF_FRAMES
            }
        } catch (e: GifDecoder.GifFormatException) {
            if (frames.isEmpty()) throw MediaException(MediaError.UNSUPPORTED, cause = e)
            // GIF damaged at the end: the frames that could be read are used.
        }
        if (frames.isEmpty()) throw MediaException(MediaError.EMPTY)
        return SourceMedia(frames)
    }

    private fun toGray(bitmap: Bitmap): GrayImage {
        val argbBitmap = if (bitmap.config == Bitmap.Config.ARGB_8888) bitmap else bitmap.copy(Bitmap.Config.ARGB_8888, false)
        val pixels = IntArray(argbBitmap.width * argbBitmap.height)
        argbBitmap.getPixels(pixels, 0, argbBitmap.width, 0, 0, argbBitmap.width, argbBitmap.height)
        val gray = ImageOps.fromArgb(pixels, argbBitmap.width, argbBitmap.height)
        if (argbBitmap !== bitmap) argbBitmap.recycle()
        return gray
    }

    private companion object {
        const val MAX_FILE_BYTES = 40 * 1024 * 1024
        const val MAX_GIF_FRAMES = 480
    }
}
