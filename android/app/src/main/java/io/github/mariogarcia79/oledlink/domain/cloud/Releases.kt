package io.github.mariogarcia79.oledlink.domain.cloud

import java.security.MessageDigest
import java.security.Signature

enum class ReleaseKind(val wire: String) { FIRMWARE("firmware"), APP("app") }

data class SignedRelease(val manifest: String, val signature: String)

data class ReleaseManifest(
    val kind: ReleaseKind,
    val version: String,
    val versionCode: Long,
    val file: String,
    val size: Long,
    val sha256: String,
    val notes: String,
)

class CachedFirmware(val manifest: ReleaseManifest, val data: ByteArray)

/**
 * Checks releases with the public key built into the app. Even if the server were compromised,
 * it could not slip in firmware or an app the administrator has not signed.
 */
class ReleaseVerifier(private val publicKey: String) {
    fun verify(r: SignedRelease): ReleaseManifest {
        if (publicKey.isBlank()) throw SecurityException("the app has no release key")
        val ok = try {
            Signature.getInstance("SHA256withECDSA").run {
                initVerify(PublicKeys.parse(publicKey))
                update(r.manifest.toByteArray(Charsets.UTF_8))
                verify(B64u.decode(r.signature))
            }
        } catch (e: Exception) {
            false
        }
        if (!ok) throw SecurityException("invalid signature")
        return try {
            val m = Json.obj(r.manifest)
            if (m.long("v") != 1L) throw SecurityException("unknown manifest version")
            val kind = ReleaseKind.entries.firstOrNull { it.wire == m.str("kind") } ?: throw SecurityException("tipo desconocido")
            val version = m.str("version")
            if (!Regex("^\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}$").matches(version)) throw SecurityException("invalid version")
            val sha = m.str("sha256")
            if (!Regex("^[0-9a-f]{64}$").matches(sha)) throw SecurityException("invalid hash")
            ReleaseManifest(kind, version, m.long("versionCode"), m.str("file"), m.long("size"), sha, m.strOrNull("notes") ?: "")
        } catch (e: JsonException) {
            throw SecurityException("invalid manifest")
        }
    }

    /**
     * Test gift from the admin panel: 0x02 | signature length u16 BE | DER signature | OJG1 content.
     * The signature (release key) covers the gift id, the recipient and the SHA-256 of the content.
     */
    fun openAdminGift(giftId: String, toUserId: String, envelope: ByteArray): ByteArray {
        if (publicKey.isBlank()) throw SecurityException("the app has no release key")
        if (envelope.size < 3 || envelope[0].toInt() != 2) throw SecurityException("not an admin gift")
        val sigLen = ((envelope[1].toInt() and 0xFF) shl 8) or (envelope[2].toInt() and 0xFF)
        if (sigLen !in 8..80 || envelope.size < 3 + sigLen + 4) throw SecurityException("bad envelope")
        val sig = envelope.copyOfRange(3, 3 + sigLen)
        val content = envelope.copyOfRange(3 + sigLen, envelope.size)
        val hash = MessageDigest.getInstance("SHA-256").digest(content).joinToString("") { String.format("%02x", it) }
        val message = "ojos-admin-gift-v1\n$giftId\n$toUserId\n$hash"
        val ok = try {
            Signature.getInstance("SHA256withECDSA").run {
                initVerify(PublicKeys.parse(publicKey))
                update(message.toByteArray(Charsets.UTF_8))
                verify(sig)
            }
        } catch (e: Exception) {
            false
        }
        if (!ok) throw SecurityException("bad signature")
        return content
    }

    fun checkFile(m: ReleaseManifest, data: ByteArray) {
        if (data.size.toLong() != m.size) throw SecurityException("size differs from the signed one")
        val h = MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { String.format("%02x", it) }
        if (!MessageDigest.isEqual(h.toByteArray(), m.sha256.toByteArray())) throw SecurityException("the file is not the signed one")
    }
}

object Versions {
    /** Compares X.Y.Z versions; a malformed one is lower than any other. */
    fun compare(a: String, b: String): Int {
        val x = parse(a) ?: return if (parse(b) == null) 0 else -1
        val y = parse(b) ?: return 1
        for (i in 0..2) if (x[i] != y[i]) return x[i].compareTo(y[i])
        return 0
    }

    private fun parse(v: String): List<Int>? {
        val m = Regex("^(\\d{1,4})\\.(\\d{1,4})\\.(\\d{1,4})$").find(v.trim()) ?: return null
        return m.groupValues.drop(1).map { it.toInt() }
    }
}

/** Pairing link: https://<host>/link/<inviteId>#<secret>. What follows # never reaches the server. */
data class PairLink(val inviteId: String, val secret: String) {
    companion object {
        private val HTTPS = Regex("https://([A-Za-z0-9.-]+)/link/([A-Za-z0-9_-]{22})#([A-Za-z0-9_-]{43})(?![A-Za-z0-9_-])")
        private val APP = Regex("ojos://link/([A-Za-z0-9_-]{22})#([A-Za-z0-9_-]{43})(?![A-Za-z0-9_-])")

        fun build(host: String, inviteId: String, secret: String) = "https://$host/link/$inviteId#$secret"

        fun parse(text: String, host: String): PairLink? {
            HTTPS.find(text)?.let { m ->
                return if (m.groupValues[1].equals(host, ignoreCase = true)) PairLink(m.groupValues[2], m.groupValues[3]) else null
            }
            APP.find(text)?.let { return PairLink(it.groupValues[1], it.groupValues[2]) }
            return null
        }
    }
}
