package io.github.mariogarcia79.oledlink.domain.cloud

import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test

class ReleaseVerifierTest {
    private val key = Vectors.text("release/test-release-public.b64u").trim()
    private val rel = Json.obj(Vectors.text("release/test-firmware.zip.release.json"))
    private val signed = SignedRelease(rel.str("manifest"), rel.str("signature"))
    private val data = Vectors.bytes("release/test-firmware.zip")

    @Test
    fun `accepts a release signed with the admin tool`() {
        val m = ReleaseVerifier(key).verify(signed)
        assertEquals(ReleaseKind.FIRMWARE, m.kind)
        assertEquals("2.0.9", m.version)
        assertEquals(20009L, m.versionCode)
        ReleaseVerifier(key).checkFile(m, data)
    }

    @Test
    fun `rejects changed manifests, another key, changed files or no configured key`() {
        fun rejects(block: () -> Unit) {
            try {
                block()
                fail("should be rejected")
            } catch (_: SecurityException) {
            }
        }
        rejects { ReleaseVerifier(key).verify(signed.copy(manifest = signed.manifest.replace("2.0.9", "9.9.9"))) }
        rejects { ReleaseVerifier(Vectors.json("couple.json")["inviterDhPub"] as String).verify(signed) }
        rejects { ReleaseVerifier("").verify(signed) }
        val m = ReleaseVerifier(key).verify(signed)
        rejects { ReleaseVerifier(key).checkFile(m, data.copyOf().also { it[3] = 0 }) }
        rejects { ReleaseVerifier(key).checkFile(m, data + byteArrayOf(1)) }
    }
}

class AdminGiftTest {
    private val key = Vectors.text("release/test-release-public.b64u").trim()
    private val v = Vectors.json("admin-gift.json")
    private fun s(k: String) = v[k] as String
    private val envelope = B64u.decode(s("envelope"))

    @Test
    fun `opens a test gift signed in the admin panel`() {
        val content = GiftCodec.decode(ReleaseVerifier(key).openAdminGift(s("giftId"), s("toUserId"), envelope))
        assertEquals("Prueba", content.name)
        org.junit.Assert.assertArrayEquals(Vectors.hex(s("bitmapHex")), content.frames[0].bytes)
    }

    @Test
    fun `rejects it for another gift, another person, changed content or without a key`() {
        fun rejects(block: () -> Unit) {
            try {
                block()
                fail("should be rejected")
            } catch (_: SecurityException) {
            }
        }
        rejects { ReleaseVerifier(key).openAdminGift("AAAAAAAAAAAAAAAAAAAAAA", s("toUserId"), envelope) }
        rejects { ReleaseVerifier(key).openAdminGift(s("giftId"), "AAAAAAAAAAAAAAAAAAAAAA", envelope) }
        rejects { ReleaseVerifier(key).openAdminGift(s("giftId"), s("toUserId"), envelope.copyOf().also { it[it.size - 1] = 1 }) }
        rejects { ReleaseVerifier(key).openAdminGift(s("giftId"), s("toUserId"), envelope.copyOf(10)) }
        rejects { ReleaseVerifier("").openAdminGift(s("giftId"), s("toUserId"), envelope) }
    }
}
