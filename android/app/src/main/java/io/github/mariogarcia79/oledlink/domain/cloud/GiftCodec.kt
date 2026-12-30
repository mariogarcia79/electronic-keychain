package io.github.mariogarcia79.oledlink.domain.cloud

import io.github.mariogarcia79.oledlink.domain.model.DisplayGeometry
import io.github.mariogarcia79.oledlink.domain.model.DisplayContent
import io.github.mariogarcia79.oledlink.domain.model.ItemKind
import io.github.mariogarcia79.oledlink.domain.model.MonoBitmap

/**
 * Gift content (what goes inside the envelope): a meme already prepared for the keychain.
 * "OJG1" | kind u8 | width u16 | height u16 | frames u16 | speed u16 | name (u8 + UTF-8) | delays u16 | bitmaps
 * (little endian, as on the keychain). Everything is validated when reading it.
 */
object GiftCodec {
    private val MAGIC = "OJG1".toByteArray(Charsets.US_ASCII)
    private const val MAX_NAME = 24
    private const val MAX_FRAMES = 120
    private const val MAX_SCROLL_WIDTH = 2048

    fun encode(c: DisplayContent): ByteArray {
        var name = c.name.toByteArray(Charsets.UTF_8)
        if (name.size > MAX_NAME) name = c.name.take(MAX_NAME).toByteArray(Charsets.UTF_8).let { if (it.size > MAX_NAME) it.copyOf(MAX_NAME) else it }
        val out = java.io.ByteArrayOutputStream()
        fun u8(v: Int) = out.write(v and 0xFF)
        fun u16(v: Int) { u8(v); u8(v shr 8) }
        out.write(MAGIC)
        u8(c.kind.code); u16(c.width); u16(c.height); u16(c.frames.size); u16(c.scrollSpeed)
        u8(name.size); out.write(name)
        if (c.kind == ItemKind.ANIMATION) c.delaysMs.forEach { u16(it.coerceIn(0, 65535)) }
        c.frames.forEach { out.write(it.bytes) }
        return out.toByteArray()
    }

    fun decode(b: ByteArray): DisplayContent {
        var p = 0
        fun need(n: Int) { if (p + n > b.size) throw GiftException("truncated gift") }
        fun u8(): Int { need(1); return b[p++].toInt() and 0xFF }
        fun u16(): Int = u8() or (u8() shl 8)
        need(4)
        if (!b.copyOfRange(0, 4).contentEquals(MAGIC)) throw GiftException("not a gift")
        p = 4
        val kindCode = u8()
        val kind = ItemKind.entries.firstOrNull { it.code == kindCode } ?: throw GiftException("unknown kind")
        val w = u16(); val h = u16(); val frames = u16(); val speed = u16()
        val okSize = w % 8 == 0 && when (kind) {
            ItemKind.STATIC -> h == 64 && w == 128 && frames == 1
            ItemKind.ANIMATION -> h == 64 && w == 128 && frames in 1..MAX_FRAMES
            ItemKind.SCROLL -> h == 64 && w in 8..MAX_SCROLL_WIDTH && frames == 1 && speed > 0
            ItemKind.VSCROLL -> w == 128 && h in 65..DisplayGeometry.MAX_VSCROLL_HEIGHT && frames == 1 && speed > 0
        }
        if (!okSize) throw GiftException("invalid size")
        val nameLen = u8()
        if (nameLen > MAX_NAME) throw GiftException("name too long")
        need(nameLen)
        val name = String(b, p, nameLen, Charsets.UTF_8); p += nameLen
        val delays = if (kind == ItemKind.ANIMATION) List(frames) { u16() } else emptyList()
        val frameBytes = w / 8 * h
        if (b.size - p != frameBytes * frames) throw GiftException("invalid length")
        val bitmaps = List(frames) { i -> MonoBitmap(w, h, b.copyOfRange(p + i * frameBytes, p + (i + 1) * frameBytes)) }
        return try {
            DisplayContent(name, kind, bitmaps, delays, if (kind == ItemKind.SCROLL || kind == ItemKind.VSCROLL) speed else 0)
        } catch (e: IllegalArgumentException) {
            throw GiftException("invalid content", e)
        }
    }
}
