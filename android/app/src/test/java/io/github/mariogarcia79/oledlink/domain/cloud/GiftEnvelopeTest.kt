package io.github.mariogarcia79.oledlink.domain.cloud

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test

class GiftEnvelopeTest {
    private val v = Vectors.json("couple.json")
    private fun s(k: String) = v[k] as String
    private val aead = JcaAead(Vectors.hex(s("kEncHex")))
    private val aad = GiftEnvelope.aad(s("coupleId"), s("giftId"), s("senderId"))

    @Test
    fun `opens the envelope sealed by the reference implementation`() {
        assertArrayEquals(Vectors.hex(s("plaintextHex")), GiftEnvelope.open(aead, aad, B64u.decode(s("envelope"))))
    }

    @Test
    fun `seals and opens, with a different nonce each time`() {
        val pt = "hola".toByteArray()
        val a = GiftEnvelope.seal(aead, aad, pt)
        val b = GiftEnvelope.seal(aead, aad, pt)
        assertEquals(1, a[0].toInt())
        assertEquals(1 + 12 + pt.size + 16, a.size)
        assertEquals(false, a.contentEquals(b))
        assertArrayEquals(pt, GiftEnvelope.open(aead, aad, a))
    }

    @Test
    fun `any change to the envelope, gift, couple or sender is detected`() {
        val env = B64u.decode(s("envelope"))
        fun rejects(aadX: ByteArray, envX: ByteArray) {
            try {
                GiftEnvelope.open(aead, aadX, envX)
                fail("should be rejected")
            } catch (_: GiftException) {
            }
        }
        rejects(aad, env.copyOf().also { it[20] = (it[20].toInt() xor 1).toByte() })
        rejects(aad, env.copyOf().also { it[0] = 2 })
        rejects(aad, env.copyOf(20))
        rejects(GiftEnvelope.aad(s("coupleId"), s("giftId"), "AAAAAAAAAAAAAAAAAAAAAA"), env)
        rejects(GiftEnvelope.aad(s("coupleId"), "AAAAAAAAAAAAAAAAAAAAAA", s("senderId")), env)
        rejects(GiftEnvelope.aad("AAAAAAAAAAAAAAAAAAAAAA", s("giftId"), s("senderId")), env)
        try {
            GiftEnvelope.open(JcaAead(ByteArray(32)), aad, env)
            fail("other key")
        } catch (_: GiftException) {
        }
    }
}
