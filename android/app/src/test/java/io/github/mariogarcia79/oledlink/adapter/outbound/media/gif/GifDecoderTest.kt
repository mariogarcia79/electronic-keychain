package io.github.mariogarcia79.oledlink.adapter.outbound.media.gif

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

/**
 * The expected values (R+G+B sums over black per frame) were computed
 * by decoding the same files with Pillow.
 */
class GifDecoderTest {
    private fun decodeAll(base64: String): List<Pair<Long, Int>> {
        val out = mutableListOf<Pair<Long, Int>>()
        GifDecoder.decode(Base64.getDecoder().decode(base64)) { argb, _, _, delay ->
            var sum = 0L
            for (c in argb) {
                val a = (c ushr 24) and 0xFF
                sum += ((c ushr 16) and 0xFF) * a / 255 + ((c ushr 8) and 0xFF) * a / 255 + (c and 0xFF) * a / 255
            }
            out += sum to delay
            true
        }
        return out
    }

    @Test
    fun decodesOptimizedSubRectangleFrames() {
        val frames = decodeAll(OPTIMIZED)
        assertEquals(listOf(122705L, 125400L, 114515L, 79465L), frames.map { it.first })
        assertEquals(listOf(80, 80, 80, 80), frames.map { it.second })
    }

    @Test
    fun handlesTransparencyAndRestoreToBackground() {
        val frames = decodeAll(TRANSPARENT_DISPOSE_BACKGROUND)
        assertEquals(listOf(304885L, 262630L, 262090L, 261290L, 264125L), frames.map { it.first })
    }

    @Test
    fun stopsWhenSinkReturnsFalse() {
        var seen = 0
        val n = GifDecoder.decode(Base64.getDecoder().decode(OPTIMIZED)) { _, _, _, _ -> ++seen < 2 }
        assertEquals(2, n)
    }

    @Test
    fun rejectsNonGifData() {
        assertTrue(!GifDecoder.isGif(byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 0, 0)))
    }

    private companion object {
        const val OPTIMIZED =
            "R0lGODlhKAAUAIEAAP/IHh5k/wAAAAAAACH/C05FVFNDQVBFMi4wAwEAAAAh+QQECAAAACwAAAAAKAAUAAAIbgAFCBxIsKDBgwgTKlzIUCCAhxAjAmhI0aFEiRUpXsSYkeHGiB0DiBR58CPEjCNTGjT5sGLKlwVZTmz4siZBmRRrwhyIk6bOkTdZ5vxJkqdQn0SDmnT5M+bRoTuVfgypcuXTjgl7Yt3KtavXgwEBACH5BAUIAAMALAAAAgAhABAAgf/IHh5k/wAAAAAAAAh1AAUIHChwgEEACBMiNMiwoUOCBBkqVOiwIkOIAyVOXGixIsaCBzcC6PjwowCNGy0G8PgR5cSKK1lidEmxYUyZEGkmdHiz5MyQKW12NKmTI8OeDYkCfSnUotIBIkfydNpyac2pPnNa3Uny4tOoXZNWhSoyLMOAACH5BAUIAAMALAgAAgAcABAAgf/IHh5k/wAAAAAAAAhpAAUIHChwgEEACBMiNMiwIUGCDBUqbEjx4cCIEhdSZGix4MGMAAJsNNhRAEaFIkeS7HgSYUqVA0q2BABzJcuPLmvafNjyJUyZOEPqjHlzgESdJU0GFVoTqFGJPjc6BclUalGqP6+ChBkQACH5BAUIAAMALBAAAgATABAAgf/IHh5k/wAAAAAAAAhRAAUIHChwgEEACBMiJEjQ4ACFChkOdAgxocSCAwI4PLjwosaNGwF4BElyJMmNEj+edJhyJUqGKl2alNnS5YCLAmKCFHnRoE6LPTlWxEmxIoCAADs="

        const val TRANSPARENT_DISPOSE_BACKGROUND =
            "R0lGODlhQAAwAIEAAAAAAP///8gAAAAAACH/C05FVFNDQVBFMi4wAwEAAAAh+QQJBgAAACwAAAAAQAAwAAAI5AAFCARAsKDBgwgTKlzIEKHAhw0jSpy48CFEihgzNrQoQKPHjwU5dgRJkqLIkiglckzJsuLKljBDvowZcybNkgFyBjh586POnzx7YvxJdKdFoRSLFg2KVKFSpUybGnxK1aZUglSrWkWaNWtUoV2zAth6MyxVgl9jmn0q8yjYtUUPkmUJN67cuTjr/kyYFqXenAz7gvwbYCNen3UnHvYIF6NgxmE1PtbYFeRiynZJTr5q2C3nj5c/u/Qs2nHo0g5Jo1Z8ejXa1q7Hqo4dGPbqzbRfX8zdeTdvhbhz2749vHRx1A8DAgAh+QQJBgAAACwAAAgAQAAgAIEAAAD////IAAAAAAAIuQAFABhIsKDBgwgTKlyYUIBDhhAjSmTosCLEABgzBpjIkWLFhwc1isTYsSTCjyAHjlxpsqVBlABWynRJcyBKmSxr0ryJU6NOlxh59vxpUiRKAUOJclx5dKbSiT2FZnwKtWcAqVQlWs3IM2vErRphemUI1qjYsQjLmv2INqTaqTbZtiX4duNLuXPVKjyLFixEvl6tTjzaNmdHwnN/Ak7ccjHjko4fc4wsWSLiypApY/ZocXNmgZ5NCggIACH5BAkGAAAALAAACgBAABUAgQAAAP///8gAAAAAAAiNAAEIHEiwoEGDARIqDHCwocOHEB8unJgwosWLFilqxMixo0CNID2KhAiy5MiTBUuqRMlSpUmWAkS6XIlSgM2bMSPOfHkSp8+bDXeGZFnw58+PQikSfWj0Z9KKSy829ekyakeFU28qtcoRZFabXLvO/Ao2rMOnDMnmNIt0Z0OyZt1K/bq06kijVjdyFRAQACH5BAkGAAAALAAACgBAABUAgQAAAP///8gAAAAAAAiJAAEIHEiwoMGDCAEEWMgwQMKHECNKbEhxocSLGB9W3JixY8eNID2KhAiy5MiTBUuqRMlSpUmWI12uhOlR5kuaGW2GhCgAJ0GdHAUKGEq0qM+BQIsqXWr0qEKKTKM2dVpQqlWKVAFYlWqT5daoSIEyvPiV6USxGK221JmxZ9anLt/GnCl3LlaRAQEAIfkECQYAAAAsAAAKAEAAHACBAAAA////yAAAAAAACK0AAQgcSLCgwYMIEwoMwLBhgIQCFEqcONGhRYYEBWiMSLGjRwAXQwLYuPGjSYUhLZLUeLIlwpQNV3J0SXMgTJkOa+oMidOiTpoqV8J8+PNkTKFDiRb92DMpxqUdmzp9ChUi0qk+qx6UCRLrRa0ZVxL0+hUsV4NkG2o9+zKt0p9sUZItGpeiV7hiW06tWVfvUJp9a4psGRgs4byG+SJODHgx45OFHzMtKRluZagBAQA7"
    }
}
