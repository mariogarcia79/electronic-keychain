package io.github.mariogarcia79.oledlink.domain.cloud

import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.PublicKey
import java.security.SecureRandom
import java.security.interfaces.ECPublicKey
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** base64url without padding (docs/CRYPTO.md). */
object B64u {
    private val enc = Base64.getUrlEncoder().withoutPadding()
    private val dec = Base64.getUrlDecoder()
    private val RE = Regex("^[A-Za-z0-9_-]*$")
    fun encode(b: ByteArray): String = enc.encodeToString(b)
    fun decode(s: String): ByteArray {
        require(RE.matches(s)) { "invalid base64url" }
        return dec.decode(s)
    }
}

object Ids {
    private val random = SecureRandom()
    val ID = Regex("^[A-Za-z0-9_-]{22}$")
    val SECRET = Regex("^[A-Za-z0-9_-]{43}$")
    fun random(bytes: Int): String = B64u.encode(ByteArray(bytes).also { random.nextBytes(it) })
    fun id() = random(16)
    fun secret() = random(32)
}

/** EC P-256 public keys in SPKI DER (b64u). */
object PublicKeys {
    fun parse(spkiB64u: String): PublicKey {
        val key = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(B64u.decode(spkiB64u)))
        val ec = key as? ECPublicKey ?: throw GeneralSecurityException("not an EC key")
        if (ec.params.curve.field.fieldSize != 256) throw GeneralSecurityException("not P-256")
        return key
    }
}

object Fingerprint {
    /** Same as in the panel: SHA-256 of the key, 32 hex digits in groups of 4. */
    fun of(spkiB64u: String): String {
        val h = MessageDigest.getInstance("SHA-256").digest(B64u.decode(spkiB64u))
        return h.take(16).joinToString("") { String.format("%02X", it) }.chunked(4).joinToString(" ")
    }
}

object Hkdf {
    fun sha256(ikm: ByteArray, salt: ByteArray, info: ByteArray, length: Int): ByteArray {
        val prk = hmac(if (salt.isEmpty()) ByteArray(32) else salt, ikm)
        val out = ByteArray(length)
        var t = ByteArray(0)
        var pos = 0
        var counter = 1
        while (pos < length) {
            t = hmac(prk, t + info + byteArrayOf(counter.toByte()))
            val n = minOf(t.size, length - pos)
            System.arraycopy(t, 0, out, pos, n)
            pos += n
            counter++
        }
        return out
    }

    fun hmac(key: ByteArray, data: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(key, "HmacSHA256")); doFinal(data) }
}

enum class Role(val wire: String) { INVITER("inviter"), INVITEE("invitee") }

class CoupleKeys(val enc: ByteArray, val mac: ByteArray) {
    fun wipe() { enc.fill(0); mac.fill(0) }
}

/** Couple key derivation and link confirmation (docs/CRYPTO.md). */
object CoupleCrypto {
    fun derive(z: ByteArray, secret: ByteArray, inviteId: String, inviterDhPub: String, inviteeDhPub: String): CoupleKeys {
        val info = "ojos-couple-v1\n$inviteId\n$inviterDhPub\n$inviteeDhPub".toByteArray(Charsets.UTF_8)
        val okm = Hkdf.sha256(z, secret, info, 64)
        return CoupleKeys(okm.copyOfRange(0, 32), okm.copyOfRange(32, 64)).also { okm.fill(0) }
    }

    fun tag(mac: ByteArray, role: Role, inviteId: String): String =
        B64u.encode(Hkdf.hmac(mac, "ojos-confirm-v1\n${role.wire}\n$inviteId".toByteArray(Charsets.UTF_8)))

    fun code(mac: ByteArray): String {
        val h = Hkdf.hmac(mac, "ojos-code-v1".toByteArray(Charsets.UTF_8))
        val v = ((h[0].toLong() and 0xFF) shl 24) or ((h[1].toLong() and 0xFF) shl 16) or
            ((h[2].toLong() and 0xFF) shl 8) or (h[3].toLong() and 0xFF)
        return String.format("%06d", v % 1_000_000)
    }

    fun sameTag(a: String, b: String): Boolean = MessageDigest.isEqual(a.toByteArray(), b.toByteArray())
}

/** Authenticated encryption of gifts. On Android the key lives in the keystore. */
interface Aead {
    /** Returns (12-byte nonce, ciphertext + tag). */
    fun encrypt(aad: ByteArray, plaintext: ByteArray): Pair<ByteArray, ByteArray>
    fun decrypt(nonce: ByteArray, aad: ByteArray, ciphertext: ByteArray): ByteArray
}

class JcaAead(key: ByteArray) : Aead {
    private val key = SecretKeySpec(key.copyOf(), "AES")
    private val random = SecureRandom()

    override fun encrypt(aad: ByteArray, plaintext: ByteArray): Pair<ByteArray, ByteArray> {
        val nonce = ByteArray(12).also { random.nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, nonce))
        c.updateAAD(aad)
        return nonce to c.doFinal(plaintext)
    }

    override fun decrypt(nonce: ByteArray, aad: ByteArray, ciphertext: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, nonce))
        c.updateAAD(aad)
        return c.doFinal(ciphertext)
    }
}

class GiftException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Gift envelope: 0x01 || nonce || AES-256-GCM(content). */
object GiftEnvelope {
    private const val VERSION: Byte = 1
    private const val NONCE = 12
    private const val TAG = 16

    fun aad(coupleId: String, giftId: String, senderId: String) =
        "ojos-gift-v1\n$coupleId\n$giftId\n$senderId".toByteArray(Charsets.UTF_8)

    fun seal(aead: Aead, aad: ByteArray, plaintext: ByteArray): ByteArray {
        val (nonce, ct) = aead.encrypt(aad, plaintext)
        require(nonce.size == NONCE)
        return byteArrayOf(VERSION) + nonce + ct
    }

    fun open(aead: Aead, aad: ByteArray, envelope: ByteArray): ByteArray {
        if (envelope.size < 1 + NONCE + TAG || envelope[0] != VERSION) throw GiftException("invalid envelope")
        return try {
            aead.decrypt(envelope.copyOfRange(1, 1 + NONCE), aad, envelope.copyOfRange(1 + NONCE, envelope.size))
        } catch (e: GeneralSecurityException) {
            throw GiftException("the envelope cannot be opened (different key or tampered data)", e)
        }
    }
}
