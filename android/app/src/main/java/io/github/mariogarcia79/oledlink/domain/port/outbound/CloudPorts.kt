package io.github.mariogarcia79.oledlink.domain.port.outbound

import io.github.mariogarcia79.oledlink.domain.cloud.Accepted
import io.github.mariogarcia79.oledlink.domain.cloud.Aead
import io.github.mariogarcia79.oledlink.domain.cloud.CachedGift
import io.github.mariogarcia79.oledlink.domain.cloud.CoupleView
import io.github.mariogarcia79.oledlink.domain.cloud.EventPage
import io.github.mariogarcia79.oledlink.domain.cloud.Me
import io.github.mariogarcia79.oledlink.domain.cloud.PendingGift
import io.github.mariogarcia79.oledlink.domain.cloud.RegisterResult
import io.github.mariogarcia79.oledlink.domain.cloud.ReleaseKind
import io.github.mariogarcia79.oledlink.domain.cloud.Releases
import io.github.mariogarcia79.oledlink.domain.cloud.SessionResult
import io.github.mariogarcia79.oledlink.domain.cloud.SignedRelease
import io.github.mariogarcia79.oledlink.domain.model.DisplayContent
import java.io.File

/*
 * Cloud ports (cdn.stealthdebug.org). Everything is optional: if the server does not exist, the app carries on.
 */

/** Server REST API. Throws CloudUnavailableException if unreachable and CloudException if it answers with an error. */
interface CloudApi {
    /** Does the domain exist and does the Ojos server answer? */
    suspend fun health(): Boolean
    suspend fun challenge(): String
    suspend fun register(name: String, signPub: String, dhPub: String, challenge: String, signature: String): RegisterResult
    suspend fun session(userId: String, challenge: String, signature: String): SessionResult
    suspend fun me(token: String): Me
    suspend fun deleteMe(token: String)
    suspend fun createInvite(token: String): String
    suspend fun acceptInvite(token: String, inviteId: String): Accepted
    /** null if there is no couple. */
    suspend fun couple(token: String): CoupleView?
    suspend fun confirm(token: String, tag: String)
    suspend fun unlink(token: String)
    suspend fun sendGift(token: String, giftId: String, envelope: ByteArray)
    suspend fun pendingGifts(token: String): List<PendingGift>
    suspend fun downloadGift(token: String, giftId: String): ByteArray
    suspend fun giftReceived(token: String, giftId: String)
    suspend fun giftResult(token: String, giftId: String, result: String)
    suspend fun events(token: String, after: Long): EventPage
    suspend fun ack(token: String, upTo: Long)
    suspend fun latestReleases(token: String): Releases
    suspend fun releaseFile(token: String, kind: ReleaseKind, versionCode: Long): ByteArray
}

/** Phone identity keys (on Android, in the keystore; they cannot be extracted). */
interface IdentityKeys {
    fun exists(): Boolean
    fun create()
    fun delete()
    val signPub: String
    val dhPub: String
    /** ECDSA P-256/SHA-256 signature in DER. */
    fun sign(data: ByteArray): ByteArray
    /** ECDH with the partner's dh key: x coordinate of the shared secret. */
    fun agree(peerDhPub: String): ByteArray
}

/** The couple's gift key. */
interface CoupleKeyStore {
    fun save(coupleId: String, key: ByteArray)
    fun aead(coupleId: String): Aead?
    fun clear()
}

/** Account state stored on the phone. */
interface CloudPrefs {
    var userId: String?
    var name: String?
    var token: String?
    var tokenExpiresAt: Long
    var eventCursor: Long
    var pendingInviteId: String?
    var pendingSecret: String?
    var coupleId: String?
    var partnerId: String?
    var partnerName: String?
    var expectedPartnerTag: String?
    var safetyCode: String?
    var coupleConfirmed: Boolean
    var lastFirmwareVersion: String?
    /** Gift results still to report to the server: "id:result;id:result". */
    var pendingResults: String
}

/** Local copies until they reach the keychain (or get installed): then they are deleted. */
interface LocalCache {
    fun putGift(gift: CachedGift, envelope: ByteArray)
    fun gifts(): List<CachedGift>
    fun giftData(giftId: String): ByteArray?
    fun deleteGift(giftId: String)
    fun putRelease(kind: ReleaseKind, release: SignedRelease, data: ByteArray)
    fun release(kind: ReleaseKind): SignedRelease?
    fun releaseFile(kind: ReleaseKind): File?
    fun deleteRelease(kind: ReleaseKind)
}

/** Notices to the user (Android notifications). */
interface Notifier {
    fun giftReceived(from: String)
    fun giftResult(result: String, partner: String)
    fun updateReady(kind: ReleaseKind, version: String)
    fun coupleUnlinked(reason: String)
    fun accountApproved()
}

/** The keychain as seen from the cloud: receiving a gift. */
interface KeychainGifts {
    /** Uploads the gift and shows it with the animation. false if it does not fit. Throws DeviceException if the link drops. */
    suspend fun deliverGift(content: DisplayContent): Boolean
}
