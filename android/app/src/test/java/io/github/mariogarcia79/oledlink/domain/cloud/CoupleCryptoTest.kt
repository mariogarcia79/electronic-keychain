package io.github.mariogarcia79.oledlink.domain.cloud

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import java.security.KeyFactory
import java.security.spec.PKCS8EncodedKeySpec
import javax.crypto.KeyAgreement

/** Couple key derivation matches the Node reference implementation (docs/CRYPTO.md). */
class CoupleCryptoTest {
    private val v = Vectors.json("couple.json")
    private fun s(k: String) = v[k] as String

    private fun ecdh(privB64u: String, peerPubB64u: String): ByteArray {
        val kf = KeyFactory.getInstance("EC")
        val priv = kf.generatePrivate(PKCS8EncodedKeySpec(B64u.decode(privB64u)))
        val ka = KeyAgreement.getInstance("ECDH")
        ka.init(priv)
        ka.doPhase(PublicKeys.parse(peerPubB64u), true)
        return ka.generateSecret()
    }

    @Test
    fun `ECDH gives both people the same secret`() {
        val zA = ecdh(s("inviterDhPriv"), s("inviteeDhPub"))
        val zB = ecdh(s("inviteeDhPriv"), s("inviterDhPub"))
        assertArrayEquals(zA, zB)
        assertArrayEquals(Vectors.hex(s("sharedSecretHex")), zA)
    }

    @Test
    fun `keys, tags and code match the vectors`() {
        val z = Vectors.hex(s("sharedSecretHex"))
        val keys = CoupleCrypto.derive(z, B64u.decode(s("secret")), s("inviteId"), s("inviterDhPub"), s("inviteeDhPub"))
        assertArrayEquals(Vectors.hex(s("kEncHex")), keys.enc)
        assertArrayEquals(Vectors.hex(s("kMacHex")), keys.mac)
        assertEquals(s("tagInviter"), CoupleCrypto.tag(keys.mac, Role.INVITER, s("inviteId")))
        assertEquals(s("tagInvitee"), CoupleCrypto.tag(keys.mac, Role.INVITEE, s("inviteId")))
        assertEquals(s("code"), CoupleCrypto.code(keys.mac))
    }

    @Test
    fun `without the link secret the keys differ (a key-swapping server cannot guess them)`() {
        val z = Vectors.hex(s("sharedSecretHex"))
        val good = CoupleCrypto.derive(z, B64u.decode(s("secret")), s("inviteId"), s("inviterDhPub"), s("inviteeDhPub"))
        val bad = CoupleCrypto.derive(z, ByteArray(32), s("inviteId"), s("inviterDhPub"), s("inviteeDhPub"))
        assertNotEquals(CoupleCrypto.tag(good.mac, Role.INVITER, s("inviteId")), CoupleCrypto.tag(bad.mac, Role.INVITER, s("inviteId")))
    }

    @Test
    fun `HKDF passes RFC 5869 test case 1`() {
        val okm = Hkdf.sha256(
            ikm = Vectors.hex("0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b"),
            salt = Vectors.hex("000102030405060708090a0b0c"),
            info = Vectors.hex("f0f1f2f3f4f5f6f7f8f9"),
            length = 42,
        )
        assertArrayEquals(Vectors.hex("3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865"), okm)
    }

    @Test
    fun `constant-time tag comparison`() {
        assertEquals(true, CoupleCrypto.sameTag("abc", "abc"))
        assertEquals(false, CoupleCrypto.sameTag("abc", "abd"))
        assertEquals(false, CoupleCrypto.sameTag("abc", "abcd"))
    }
}
