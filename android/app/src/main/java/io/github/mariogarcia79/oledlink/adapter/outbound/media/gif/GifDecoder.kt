package io.github.mariogarcia79.oledlink.adapter.outbound.media.gif

/**
 * GIF decoder (87a/89a) in pure Kotlin: global and local palettes, interlacing,
 * transparency and disposal methods 0-3. Delivers each frame already composited
 * over the full canvas, which is what is seen when playing the GIF.
 */
object GifDecoder {
    /** Receives the ARGB canvas, its size and the delay in ms. Returns false to stop. */
    fun interface FrameSink {
        fun onFrame(argb: IntArray, width: Int, height: Int, delayMs: Int): Boolean
    }

    class GifFormatException(message: String) : Exception(message)

    private const val MAX_CANVAS_PIXELS = 4096 * 4096
    private const val DEFAULT_DELAY_MS = 100

    fun isGif(bytes: ByteArray): Boolean =
        bytes.size >= 6 && bytes[0] == 'G'.code.toByte() && bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() && bytes[3] == '8'.code.toByte()

    /** Returns the number of frames delivered. */
    fun decode(bytes: ByteArray, sink: FrameSink): Int {
        if (!isGif(bytes)) throw GifFormatException("Not a GIF")
        val r = Reader(bytes)
        r.skip(6)
        val width = r.u16()
        val height = r.u16()
        val packed = r.u8()
        r.u8() // background index (browsers treat it as transparent)
        r.u8() // pixel aspect ratio
        if (width <= 0 || height <= 0 || width.toLong() * height > MAX_CANVAS_PIXELS) {
            throw GifFormatException("Invalid canvas size: ${width}x$height")
        }
        val globalTable = if (packed and 0x80 != 0) readColorTable(r, 1 shl ((packed and 0x07) + 1)) else null

        val canvas = IntArray(width * height)
        var previous: IntArray? = null
        var delayMs = 0
        var transparentIndex = -1
        var disposal = 0
        var frames = 0

        while (r.hasMore()) {
            when (r.u8()) {
                0x21 -> {
                    val label = r.u8()
                    if (label == 0xF9) {
                        val size = r.u8()
                        val p = r.u8()
                        delayMs = r.u16() * 10
                        val ti = r.u8()
                        r.skip(size - 4)
                        r.skipSubBlocks()
                        disposal = (p ushr 2) and 0x07
                        transparentIndex = if (p and 0x01 != 0) ti else -1
                    } else {
                        r.skipSubBlocks()
                    }
                }
                0x2C -> {
                    val fx = r.u16()
                    val fy = r.u16()
                    val fw = r.u16()
                    val fh = r.u16()
                    val fp = r.u8()
                    val localTable = if (fp and 0x80 != 0) readColorTable(r, 1 shl ((fp and 0x07) + 1)) else null
                    val interlaced = fp and 0x40 != 0
                    val table = localTable ?: globalTable ?: throw GifFormatException("Frame without palette")
                    val minCodeSize = r.u8()
                    val data = r.readSubBlocks()
                    val indices = Lzw.decode(data, minCodeSize, fw * fh)

                    // "Restore to previous" on the first frame has nothing to go back to: it is kept.
                    if (disposal == 3 && frames == 0) disposal = 1
                    if (disposal == 3) previous = canvas.copyOf()
                    drawFrame(canvas, width, height, indices, table, fx, fy, fw, fh, interlaced, transparentIndex)

                    frames++
                    val delay = if (delayMs <= 10) DEFAULT_DELAY_MS else delayMs
                    if (!sink.onFrame(canvas.copyOf(), width, height, delay)) return frames

                    when (disposal) {
                        2 -> clearRect(canvas, width, height, fx, fy, fw, fh)
                        3 -> previous?.copyInto(canvas)
                    }
                    previous = null
                    delayMs = 0
                    transparentIndex = -1
                    disposal = 0
                }
                0x3B -> return frames
                0x00 -> Unit // padding some encoders leave between blocks
                else -> return frames // unknown block: keep what was read
            }
        }
        return frames
    }

    private fun readColorTable(r: Reader, size: Int): IntArray =
        IntArray(size) {
            val red = r.u8()
            val green = r.u8()
            val blue = r.u8()
            (0xFF shl 24) or (red shl 16) or (green shl 8) or blue
        }

    private fun drawFrame(
        canvas: IntArray,
        width: Int,
        height: Int,
        indices: ByteArray,
        table: IntArray,
        fx: Int,
        fy: Int,
        fw: Int,
        fh: Int,
        interlaced: Boolean,
        transparentIndex: Int,
    ) {
        val rows = if (interlaced) interlacedRows(fh) else IntArray(fh) { it }
        for (srcRow in 0 until fh) {
            val y = fy + rows[srcRow]
            if (y !in 0 until height) continue
            for (col in 0 until fw) {
                val x = fx + col
                if (x !in 0 until width) continue
                val index = indices[srcRow * fw + col].toInt() and 0xFF
                if (index == transparentIndex || index >= table.size) continue
                canvas[y * width + x] = table[index]
            }
        }
    }

    /** Destination row of each stored row in an interlaced GIF. */
    private fun interlacedRows(h: Int): IntArray {
        val rows = IntArray(h)
        var i = 0
        for ((start, step) in arrayOf(0 to 8, 4 to 8, 2 to 4, 1 to 2)) {
            var y = start
            while (y < h) {
                rows[i++] = y
                y += step
            }
        }
        return rows
    }

    private fun clearRect(canvas: IntArray, width: Int, height: Int, fx: Int, fy: Int, fw: Int, fh: Int) {
        for (y in fy until minOf(fy + fh, height)) {
            if (y < 0) continue
            for (x in fx until minOf(fx + fw, width)) {
                if (x >= 0) canvas[y * width + x] = 0
            }
        }
    }

    private class Reader(private val data: ByteArray) {
        private var pos = 0

        fun hasMore() = pos < data.size

        fun u8(): Int {
            if (pos >= data.size) throw GifFormatException("GIF truncado")
            return data[pos++].toInt() and 0xFF
        }

        fun u16(): Int = u8() or (u8() shl 8)

        fun skip(n: Int) {
            if (n < 0 || pos + n > data.size) throw GifFormatException("GIF truncado")
            pos += n
        }

        fun skipSubBlocks() {
            while (true) {
                val size = u8()
                if (size == 0) return
                skip(size)
            }
        }

        fun readSubBlocks(): ByteArray {
            val out = java.io.ByteArrayOutputStream()
            while (true) {
                val size = u8()
                if (size == 0) return out.toByteArray()
                if (pos + size > data.size) {
                    // Truncated data: use whatever there is
                    out.write(data, pos, data.size - pos)
                    pos = data.size
                    return out.toByteArray()
                }
                out.write(data, pos, size)
                pos += size
            }
        }
    }
}

/** GIF LZW decompressor (variable-length codes, LSB first). */
internal object Lzw {
    private const val MAX_CODES = 4096

    fun decode(data: ByteArray, minCodeSize: Int, pixelCount: Int): ByteArray {
        if (minCodeSize !in 2..11) throw GifDecoder.GifFormatException("Invalid LZW code size: $minCodeSize")
        val out = ByteArray(pixelCount)
        val clear = 1 shl minCodeSize
        val end = clear + 1
        val prefix = IntArray(MAX_CODES)
        val suffix = ByteArray(MAX_CODES)
        val stack = ByteArray(MAX_CODES + 1)
        for (i in 0 until clear) {
            prefix[i] = -1
            suffix[i] = i.toByte()
        }

        var codeSize = minCodeSize + 1
        var nextCode = end + 1
        var old = -1
        var first = 0
        var bitBuf = 0
        var bitCount = 0
        var pos = 0
        var outPos = 0

        while (outPos < pixelCount) {
            while (bitCount < codeSize) {
                if (pos >= data.size) return out // data exhausted: the rest stays 0
                bitBuf = bitBuf or ((data[pos++].toInt() and 0xFF) shl bitCount)
                bitCount += 8
            }
            val code = bitBuf and ((1 shl codeSize) - 1)
            bitBuf = bitBuf ushr codeSize
            bitCount -= codeSize

            if (code == clear) {
                codeSize = minCodeSize + 1
                nextCode = end + 1
                old = -1
                continue
            }
            if (code == end) break
            if (old == -1) {
                if (code >= clear) return out
                out[outPos++] = suffix[code]
                old = code
                first = code
                continue
            }
            if (code > nextCode) return out

            var sp = 0
            var c = code
            if (code == nextCode) {
                stack[sp++] = first.toByte()
                c = old
            }
            while (c >= clear) {
                if (sp >= MAX_CODES) return out
                stack[sp++] = suffix[c]
                c = prefix[c]
            }
            first = suffix[c].toInt() and 0xFF
            stack[sp++] = first.toByte()

            if (nextCode < MAX_CODES) {
                prefix[nextCode] = old
                suffix[nextCode] = first.toByte()
                nextCode++
                if (nextCode == (1 shl codeSize) && codeSize < 12) codeSize++
            }
            old = code

            while (sp > 0 && outPos < pixelCount) out[outPos++] = stack[--sp]
        }
        return out
    }
}
