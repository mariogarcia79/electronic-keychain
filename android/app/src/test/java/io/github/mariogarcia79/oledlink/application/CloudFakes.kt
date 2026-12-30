package io.github.mariogarcia79.oledlink.application

import io.github.mariogarcia79.oledlink.domain.cloud.Aead
import io.github.mariogarcia79.oledlink.domain.cloud.B64u
import io.github.mariogarcia79.oledlink.domain.cloud.CachedGift
import io.github.mariogarcia79.oledlink.domain.cloud.JcaAead
import io.github.mariogarcia79.oledlink.domain.cloud.PublicKeys
import io.github.mariogarcia79.oledlink.domain.cloud.ReleaseKind
import io.github.mariogarcia79.oledlink.domain.cloud.SignedRelease
import io.github.mariogarcia79.oledlink.domain.model.DisplayContent
import io.github.mariogarcia79.oledlink.domain.port.outbound.CloudPrefs
import io.github.mariogarcia79.oledlink.domain.port.outbound.CoupleKeyStore
import io.github.mariogarcia79.oledlink.domain.port.outbound.IdentityKeys
import io.github.mariogarcia79.oledlink.domain.port.outbound.KeychainGifts
import io.github.mariogarcia79.oledlink.domain.port.outbound.LocalCache
import io.github.mariogarcia79.oledlink.domain.port.outbound.Notifier
import java.io.File
import java.nio.file.Files
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import javax.crypto.KeyAgreement

/** In-memory implementations of the cloud ports for tests (on Android they use the keystore). */
class SoftwareIdentity : IdentityKeys {
    private var sign: KeyPair? = null
    private var dh: KeyPair? = null
    private fun gen() = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
    override fun exists() = sign != null
    override fun create() { sign = gen(); dh = gen() }
    override fun delete() { sign = null; dh = null }
    override val signPub: String get() = B64u.encode(sign!!.public.encoded)
    override val dhPub: String get() = B64u.encode(dh!!.public.encoded)
    override fun sign(data: ByteArray): ByteArray =
        Signature.getInstance("SHA256withECDSA").run { initSign(sign!!.private); update(data); sign() }
    override fun agree(peerDhPub: String): ByteArray =
        KeyAgreement.getInstance("ECDH").run { init(dh!!.private); doPhase(PublicKeys.parse(peerDhPub), true); generateSecret() }
}

class MemoryCoupleKeys : CoupleKeyStore {
    private val keys = HashMap<String, ByteArray>()
    override fun save(coupleId: String, key: ByteArray) { keys.clear(); keys[coupleId] = key.copyOf() }
    override fun aead(coupleId: String): Aead? = keys[coupleId]?.let { JcaAead(it) }
    override fun clear() = keys.clear()
}

class MemoryPrefs : CloudPrefs {
    override var userId: String? = null
    override var name: String? = null
    override var token: String? = null
    override var tokenExpiresAt: Long = 0
    override var eventCursor: Long = 0
    override var pendingInviteId: String? = null
    override var pendingSecret: String? = null
    override var coupleId: String? = null
    override var partnerId: String? = null
    override var partnerName: String? = null
    override var expectedPartnerTag: String? = null
    override var safetyCode: String? = null
    override var coupleConfirmed: Boolean = false
    override var lastFirmwareVersion: String? = null
    override var pendingResults: String = ""
}

class MemoryCache : LocalCache {
    private val dir: File = Files.createTempDirectory("ojos-cache").toFile()
    private val gifts = LinkedHashMap<String, Pair<CachedGift, ByteArray>>()
    private val releases = HashMap<ReleaseKind, SignedRelease>()
    override fun putGift(gift: CachedGift, envelope: ByteArray) { gifts[gift.giftId] = gift to envelope.copyOf() }
    override fun gifts(): List<CachedGift> = gifts.values.map { it.first }
    override fun giftData(giftId: String): ByteArray? = gifts[giftId]?.second
    override fun deleteGift(giftId: String) { gifts.remove(giftId) }
    override fun putRelease(kind: ReleaseKind, release: SignedRelease, data: ByteArray) {
        releases[kind] = release
        File(dir, kind.name).writeBytes(data)
    }
    override fun release(kind: ReleaseKind): SignedRelease? = releases[kind]
    override fun releaseFile(kind: ReleaseKind): File? = File(dir, kind.name).takeIf { releases.containsKey(kind) && it.isFile }
    override fun deleteRelease(kind: ReleaseKind) { releases.remove(kind); File(dir, kind.name).delete() }
}

class RecordingNotifier : Notifier {
    val log = ArrayList<String>()
    override fun giftReceived(from: String) { log += "regalo:$from" }
    override fun giftResult(result: String, partner: String) { log += "resultado:$result" }
    override fun updateReady(kind: ReleaseKind, version: String) { log += "actualizacion:${kind.name.lowercase()}:$version" }
    override fun coupleUnlinked(reason: String) { log += "separados:$reason" }
    override fun accountApproved() { log += "aprobada" }
}

class FakeKeychainGifts(var full: Boolean = false) : KeychainGifts {
    val received = ArrayList<DisplayContent>()
    override suspend fun deliverGift(content: DisplayContent): Boolean {
        if (full) return false
        received += content
        return true
    }
}
