package io.github.mariogarcia79.oledlink.domain.model

/** Screen geometry and limits the firmware understands. */
object DisplayGeometry {
    const val WIDTH = 128
    const val HEIGHT = 64
    const val MAX_FRAMES = 120
    const val MAX_SCROLL_WIDTH = 2048
    /** Vertical text: at most this many rows (the keychain keeps it in the same 16 KB buffer as a scrolling line). */
    const val MAX_VSCROLL_HEIGHT = 1024
    const val MAX_NAME_BYTES = 24
    const val MIN_FRAME_DELAY_MS = 20
    const val MAX_FRAME_DELAY_MS = 65_535

    // Vertical text (firmware ItemFormat.h, same formula): it shows the top for a moment, moves up, leaves a
    // blank gap after the end and the beginning comes in again from below until it is back at the top.
    const val VSCROLL_HOLD_MS = 1_500L
    const val VSCROLL_GAP = 32

    fun vscrollCycleMs(height: Int, speed: Int): Long = VSCROLL_HOLD_MS + (height + VSCROLL_GAP) * 1000L / speed.coerceAtLeast(1)

    /** Content row on the top row of the screen [t] ms after the item started (rows >= height are the gap). */
    fun vscrollOffset(t: Long, height: Int, speed: Int): Int {
        val s = speed.coerceAtLeast(1)
        val p = Math.floorMod(t, vscrollCycleMs(height, s))
        if (p < VSCROLL_HOLD_MS) return 0
        return (((p - VSCROLL_HOLD_MS) * s / 1000L) % (height + VSCROLL_GAP)).toInt()
    }
}

enum class ItemKind(val code: Int) {
    STATIC(0),
    ANIMATION(1),
    SCROLL(2),
    /** Text broken into lines, taller than the screen, moving up (keychain protocol 3). */
    VSCROLL(3),
    ;

    companion object {
        fun fromCode(code: Int): ItemKind = entries.firstOrNull { it.code == code } ?: STATIC
    }
}

/** Content ready to send: one or more 1-bit bitmaps. */
data class DisplayContent(
    val name: String,
    val kind: ItemKind,
    val frames: List<MonoBitmap>,
    val delaysMs: List<Int> = emptyList(),
    val scrollSpeed: Int = 0,
) {
    init {
        require(frames.isNotEmpty()) { "No frames" }
        require(frames.all { it.width == frames[0].width && it.height == frames[0].height }) {
            "All frames must have the same size"
        }
        when (kind) {
            ItemKind.STATIC -> require(frames.size == 1)
            ItemKind.ANIMATION -> require(delaysMs.size == frames.size)
            ItemKind.SCROLL -> require(frames.size == 1 && scrollSpeed > 0)
            ItemKind.VSCROLL -> require(
                frames.size == 1 && scrollSpeed > 0 && frames[0].width == DisplayGeometry.WIDTH &&
                    frames[0].height in DisplayGeometry.HEIGHT + 1..DisplayGeometry.MAX_VSCROLL_HEIGHT,
            )
        }
    }

    val width: Int get() = frames[0].width
    val height: Int get() = frames[0].height

    /** Bytes it will take on the keychain (not counting the header). */
    val sizeBytes: Int
        get() = frames.sumOf { it.bytes.size } + if (kind == ItemKind.ANIMATION) delaysMs.size * 2 else 0
}

/** Meme stored on the keychain. */
data class DisplayItem(
    val id: Int,
    val name: String,
    val kind: ItemKind,
    val width: Int,
    val height: Int,
    val frameCount: Int,
    val sizeBytes: Long,
)
