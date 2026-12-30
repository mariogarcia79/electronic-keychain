package io.github.mariogarcia79.oledlink.application

import io.github.mariogarcia79.oledlink.domain.cloud.AccountStatus
import io.github.mariogarcia79.oledlink.domain.cloud.B64u
import io.github.mariogarcia79.oledlink.domain.cloud.CachedFirmware
import io.github.mariogarcia79.oledlink.domain.cloud.CachedGift
import io.github.mariogarcia79.oledlink.domain.cloud.CloudEvent
import io.github.mariogarcia79.oledlink.domain.cloud.CloudException
import io.github.mariogarcia79.oledlink.domain.cloud.CloudState
import io.github.mariogarcia79.oledlink.domain.cloud.CloudUnavailableException
import io.github.mariogarcia79.oledlink.domain.cloud.CoupleCrypto
import io.github.mariogarcia79.oledlink.domain.cloud.CoupleState
import io.github.mariogarcia79.oledlink.domain.cloud.Fingerprint
import io.github.mariogarcia79.oledlink.domain.cloud.GiftCodec
import io.github.mariogarcia79.oledlink.domain.cloud.GiftEnvelope
import io.github.mariogarcia79.oledlink.domain.cloud.GiftException
import io.github.mariogarcia79.oledlink.domain.cloud.Ids
import io.github.mariogarcia79.oledlink.domain.cloud.PairLink
import io.github.mariogarcia79.oledlink.domain.cloud.PendingUpdates
import io.github.mariogarcia79.oledlink.domain.cloud.ReleaseKind
import io.github.mariogarcia79.oledlink.domain.cloud.ReleaseManifest
import io.github.mariogarcia79.oledlink.domain.cloud.ReleaseVerifier
import io.github.mariogarcia79.oledlink.domain.cloud.Role
import io.github.mariogarcia79.oledlink.domain.cloud.Versions
import io.github.mariogarcia79.oledlink.domain.cloud.objOrNull
import io.github.mariogarcia79.oledlink.domain.cloud.strOrNull
import io.github.mariogarcia79.oledlink.domain.model.DisplayContent
import io.github.mariogarcia79.oledlink.domain.port.inbound.CloudUseCase
import io.github.mariogarcia79.oledlink.domain.port.outbound.CloudApi
import io.github.mariogarcia79.oledlink.domain.port.outbound.CloudPrefs
import io.github.mariogarcia79.oledlink.domain.port.outbound.CoupleKeyStore
import io.github.mariogarcia79.oledlink.domain.port.outbound.IdentityKeys
import io.github.mariogarcia79.oledlink.domain.port.outbound.KeychainGifts
import io.github.mariogarcia79.oledlink.domain.port.outbound.LocalCache
import io.github.mariogarcia79.oledlink.domain.port.outbound.Notifier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File

/**
 * Optional cloud: password-less account (phone keys), couple with a shared key derived when linking, end-to-end
 * encrypted gifts, notices by periodic polling and signed updates.
 * If the server does not exist or does not answer, the state is Off and the rest of the app works as always.
 */
class CloudService(
    @Suppress("unused") private val scope: CoroutineScope,
    private val api: CloudApi,
    private val identity: IdentityKeys,
    private val coupleKeys: CoupleKeyStore,
    private val prefs: CloudPrefs,
    private val cache: LocalCache,
    private val notifier: Notifier,
    releaseKey: String,
    private val host: String,
    private val appVersionCode: () -> Long,
    private val clock: () -> Long = System::currentTimeMillis,
) : CloudUseCase {

    private val verifier = ReleaseVerifier(releaseKey)
    private val mutex = Mutex()
    @Volatile private var available = false
    @Volatile private var tampered = false

    private val _state = MutableStateFlow<CloudState>(CloudState.Off)
    override val state: StateFlow<CloudState> = _state.asStateFlow()
    private val _inbox = MutableStateFlow(cache.gifts().size)
    override val inbox: StateFlow<Int> = _inbox.asStateFlow()
    private val _updates = MutableStateFlow(PendingUpdates())
    override val updates: StateFlow<PendingUpdates> = _updates.asStateFlow()

    init {
        publishUpdates()
    }

    // ------------------------------------------------------------------------------------------ estado general

    override suspend fun refresh(): CloudState = mutex.withLock {
        try {
            doRefresh()
        } catch (e: CancellationException) {
            throw e
        } catch (e: CloudUnavailableException) {
            available = false
            _state.value = CloudState.Off
        } catch (e: Exception) {
            // A server error must not break the app: retried on the next poll
        }
        _state.value
    }

    private suspend fun doRefresh() {
        available = try { api.health() } catch (e: CloudUnavailableException) { false }
        if (!available) {
            _state.value = CloudState.Off
            return
        }
        val uid = prefs.userId
        if (uid == null || !identity.exists()) {
            _state.value = CloudState.NeedsName
            return
        }
        val me = try {
            authed { api.me(it) }
        } catch (e: CloudException) {
            when (e.code) {
                "UNAUTHORIZED" -> { forgetAccount(); _state.value = CloudState.NeedsName; return }
                "FORBIDDEN" -> { _state.value = CloudState.Disabled; return }
                else -> throw e
            }
        }
        prefs.name = me.name
        when (me.status) {
            AccountStatus.PENDING -> { _state.value = CloudState.Pending(me.name, Fingerprint.of(identity.signPub)); return }
            AccountStatus.DISABLED -> { _state.value = CloudState.Disabled; return }
            AccountStatus.ACTIVE -> Unit
        }
        authed { token ->
            flushResults(token)
            syncCouple(token)
            pollEvents(token)
            fetchPendingGifts(token)
            checkReleases(token)
        }
        publishState()
    }

    private fun publishState() {
        val name = prefs.name ?: ""
        val couple = when {
            prefs.coupleId != null && prefs.coupleConfirmed -> CoupleState.Linked(prefs.partnerName ?: "", prefs.safetyCode ?: "")
            prefs.coupleId != null -> CoupleState.Linking(prefs.partnerName ?: "")
            tampered -> CoupleState.Tampered
            prefs.pendingInviteId != null && prefs.pendingSecret != null ->
                CoupleState.InviteSent(PairLink.build(host, prefs.pendingInviteId!!, prefs.pendingSecret!!))
            else -> CoupleState.None
        }
        _state.value = CloudState.Active(name, Fingerprint.of(identity.signPub), couple)
        _inbox.value = cache.gifts().size
    }

    private suspend fun requireAvailable() {
        if (!available) available = api.health()
        if (!available) throw CloudUnavailableException()
    }

    // ------------------------------------------------------------------------------------------ session

    private suspend fun token(): String {
        val t = prefs.token
        if (t != null && prefs.tokenExpiresAt - clock() > 60_000) return t
        val uid = prefs.userId ?: throw CloudException("UNAUTHORIZED", 401)
        val ch = api.challenge()
        val sig = identity.sign("ojos-auth-v1\n$host\n$ch\n$uid".toByteArray(Charsets.UTF_8))
        val s = api.session(uid, ch, B64u.encode(sig))
        if (s.userId != uid) {
            // Recovered account: the server says which one is the usual one
            prefs.userId = s.userId
            prefs.eventCursor = 0
        }
        prefs.token = s.token
        prefs.tokenExpiresAt = s.expiresAt
        return s.token
    }

    /** With a session; if the token is no longer valid (revoked), a new one is requested once. */
    private suspend fun <T> authed(block: suspend (String) -> T): T = try {
        block(token())
    } catch (e: CloudException) {
        if (e.code != "UNAUTHORIZED" || prefs.token == null) throw e
        prefs.token = null
        block(token())
    }

    private fun forgetAccount() {
        clearCouple()
        prefs.userId = null
        prefs.token = null
        prefs.tokenExpiresAt = 0
        prefs.eventCursor = 0
        prefs.pendingInviteId = null
        prefs.pendingSecret = null
        identity.delete()
    }

    override suspend fun register(name: String) = mutex.withLock {
        requireAvailable()
        val clean = name.trim()
        require(clean.isNotEmpty()) { "Escribe un nombre" }
        if (!identity.exists() || prefs.userId != null) {
            forgetAccount()
            identity.create()
        }
        val ch = api.challenge()
        val msg = "ojos-register-v1\n$host\n$ch\n$clean\n${identity.signPub}\n${identity.dhPub}"
        val r = api.register(clean, identity.signPub, identity.dhPub, ch, B64u.encode(identity.sign(msg.toByteArray(Charsets.UTF_8))))
        prefs.userId = r.userId
        prefs.name = clean
        prefs.token = null
        doRefresh()
    }

    override suspend fun deleteAccount() = mutex.withLock {
        requireAvailable()
        try {
            authed { api.deleteMe(it) }
        } catch (e: CloudException) {
            if (e.code != "UNAUTHORIZED") throw e
        }
        forgetAccount()
        cache.gifts().forEach { cache.deleteGift(it.giftId) }
        _state.value = CloudState.NeedsName
        _inbox.value = 0
    }

    // ------------------------------------------------------------------------------------------ pareja

    override suspend fun inviteLink(): String = mutex.withLock {
        requireAvailable()
        if (prefs.coupleId != null) throw IllegalStateException("Ya tienes pareja")
        val inviteId = authed { api.createInvite(it) }
        val secret = Ids.secret()
        prefs.pendingInviteId = inviteId
        prefs.pendingSecret = secret
        tampered = false
        publishState()
        PairLink.build(host, inviteId, secret)
    }

    override suspend fun acceptLink(text: String) = mutex.withLock {
        requireAvailable()
        val link = PairLink.parse(text, host) ?: throw IllegalArgumentException("Ese enlace no es de Ojos")
        if (prefs.coupleId != null) throw IllegalStateException("Ya tienes pareja")
        prefs.pendingInviteId = link.inviteId
        prefs.pendingSecret = link.secret
        tampered = false
        try {
            authed { api.acceptInvite(it, link.inviteId) }
        } catch (e: Exception) {
            prefs.pendingInviteId = null
            prefs.pendingSecret = null
            throw e
        }
        authed { syncCouple(it) }
        publishState()
    }

    override suspend fun unlink() = mutex.withLock {
        requireAvailable()
        try {
            authed { api.unlink(it) }
        } catch (e: CloudException) {
            if (e.code != "NOT_FOUND") throw e
        }
        clearCouple()
        prefs.pendingInviteId = null
        prefs.pendingSecret = null
        tampered = false
        publishState()
    }

    private fun clearCouple() {
        coupleKeys.clear()
        prefs.coupleId = null
        prefs.partnerId = null
        prefs.partnerName = null
        prefs.expectedPartnerTag = null
        prefs.safetyCode = null
        prefs.coupleConfirmed = false
        // Without the key they can no longer be opened (admin gifts do not need it)
        cache.gifts().filter { !it.isAdmin }.forEach { cache.deleteGift(it.giftId) }
        _inbox.value = 0
    }

    /** Derives the shared key the first time, confirms the link and checks the other person's tag. */
    private suspend fun syncCouple(token: String) {
        val c = api.couple(token)
        if (c == null) {
            if (prefs.coupleId != null) clearCouple()
            return
        }
        if (prefs.coupleId != c.coupleId) {
            val secret = if (prefs.pendingInviteId == c.inviteId) prefs.pendingSecret else null
            if (secret == null) {
                // Without the link secret there is no safe way to get the key: the couple must link again
                api.unlink(token)
                clearCouple()
                return
            }
            val inviter = c.role == Role.INVITER
            val z = identity.agree(c.partner.dhPub)
            val keys = CoupleCrypto.derive(
                z, B64u.decode(secret), c.inviteId,
                if (inviter) identity.dhPub else c.partner.dhPub,
                if (inviter) c.partner.dhPub else identity.dhPub,
            )
            z.fill(0)
            coupleKeys.save(c.coupleId, keys.enc)
            val myTag = CoupleCrypto.tag(keys.mac, c.role, c.inviteId)
            prefs.expectedPartnerTag = CoupleCrypto.tag(keys.mac, if (inviter) Role.INVITEE else Role.INVITER, c.inviteId)
            prefs.safetyCode = CoupleCrypto.code(keys.mac)
            keys.wipe()
            prefs.coupleId = c.coupleId
            prefs.partnerId = c.partner.id
            prefs.partnerName = c.partner.name
            prefs.coupleConfirmed = false
            prefs.pendingInviteId = null
            prefs.pendingSecret = null
            tampered = false
            if (c.myTag == null) api.confirm(token, myTag)
        }
        prefs.partnerName = c.partner.name
        val partnerTag = c.partnerTag
        if (!prefs.coupleConfirmed && partnerTag != null) {
            val expected = prefs.expectedPartnerTag
            if (expected != null && CoupleCrypto.sameTag(partnerTag, expected)) {
                prefs.coupleConfirmed = true
            } else {
                // Someone changed a key on the way: out
                tampered = true
                try { api.unlink(token) } catch (e: CloudException) { if (e.code != "NOT_FOUND") throw e }
                clearCouple()
            }
        }
    }

    // ------------------------------------------------------------------------------------------ avisos

    private suspend fun pollEvents(token: String) {
        var after = prefs.eventCursor
        for (page in 0 until 5) {
            val p = api.events(token, after)
            for (ev in p.events) handle(token, ev)
            after = p.last
            if (p.events.size < 100) break
        }
        if (after > prefs.eventCursor) {
            api.ack(token, after)
            prefs.eventCursor = after
        }
    }

    private suspend fun handle(token: String, ev: CloudEvent) {
        when (ev.type) {
            "gift_received" -> {
                val from = ev.data.objOrNull("from")
                val giftId = ev.data.strOrNull("giftId") ?: return
                if (ev.data["admin"] == true) {
                    fetchAdminGift(token, giftId, from?.strOrNull("name") ?: "Ojos")
                    return
                }
                fetchGift(token, giftId, from?.strOrNull("id") ?: prefs.partnerId ?: return, from?.strOrNull("name") ?: prefs.partnerName ?: "")
            }
            "gift_result" -> {
                val result = ev.data.strOrNull("result") ?: return
                notifier.giftResult(result, prefs.partnerName ?: "")
            }
            "couple_linked", "couple_updated" -> syncCouple(token)
            "couple_unlinked" -> {
                // An old notice cannot undo a new couple
                val id = ev.data.strOrNull("coupleId")
                if (id != null && prefs.coupleId != null && id != prefs.coupleId) return
                if (prefs.coupleId != null) clearCouple()
                notifier.coupleUnlinked(ev.data.strOrNull("reason") ?: "")
            }
            "account_approved" -> notifier.accountApproved()
        }
    }

    // ------------------------------------------------------------------------------------------ regalos

    override suspend fun sendGift(content: DisplayContent) = mutex.withLock {
        requireAvailable()
        val coupleId = prefs.coupleId
        val me = prefs.userId
        if (coupleId == null || me == null || !prefs.coupleConfirmed) throw IllegalStateException("Primero enlaza con tu pareja")
        val aead = coupleKeys.aead(coupleId) ?: throw IllegalStateException("Falta la clave de la pareja: vuelve a enlazar")
        val giftId = Ids.id()
        val envelope = GiftEnvelope.seal(aead, GiftEnvelope.aad(coupleId, giftId, me), GiftCodec.encode(content))
        authed { api.sendGift(it, giftId, envelope) }
    }

    private suspend fun fetchGift(token: String, giftId: String, fromId: String, fromName: String) {
        if (cache.giftData(giftId) != null) return
        val coupleId = prefs.coupleId ?: return
        if (!prefs.coupleConfirmed) return
        val envelope = try {
            api.downloadGift(token, giftId)
        } catch (e: CloudException) {
            if (e.code == "NOT_FOUND") return else throw e
        }
        cache.putGift(CachedGift(giftId, coupleId, fromId, fromName, clock()), envelope)
        // It is on the phone now: the server deletes its copy
        api.giftReceived(token, giftId)
        _inbox.value = cache.gifts().size
        notifier.giftReceived(fromName)
    }

    /** In case a notice got lost. */
    private suspend fun fetchPendingGifts(token: String) {
        for (g in api.pendingGifts(token)) {
            if (g.admin) fetchAdminGift(token, g.giftId, g.fromName)
            else if (prefs.coupleId != null && prefs.coupleConfirmed) fetchGift(token, g.giftId, g.fromId, g.fromName)
        }
    }

    /** Admin test gift: kept only if the release-key signature is valid. */
    private suspend fun fetchAdminGift(token: String, giftId: String, fromName: String) {
        if (cache.giftData(giftId) != null) return
        val me = prefs.userId ?: return
        val envelope = try {
            api.downloadGift(token, giftId)
        } catch (e: CloudException) {
            if (e.code == "NOT_FOUND") return else throw e
        }
        api.giftReceived(token, giftId)
        try {
            verifier.openAdminGift(giftId, me, envelope)
        } catch (e: SecurityException) {
            return      // forged or broken: dropped
        }
        cache.putGift(CachedGift(giftId, CachedGift.ADMIN, CachedGift.ADMIN, fromName, clock()), envelope)
        _inbox.value = cache.gifts().size
        notifier.giftReceived(fromName)
    }

    override suspend fun deliverGifts(keychain: KeychainGifts): Int = mutex.withLock {
        var delivered = 0
        for (g in cache.gifts()) {
            val data = cache.giftData(g.giftId) ?: continue
            val content = try {
                if (g.isAdmin) {
                    GiftCodec.decode(verifier.openAdminGift(g.giftId, prefs.userId ?: "", data))
                } else {
                    val aead = coupleKeys.aead(g.coupleId) ?: throw GiftException("no key")
                    GiftCodec.decode(GiftEnvelope.open(aead, GiftEnvelope.aad(g.coupleId, g.giftId, g.senderId), data))
                }
            } catch (e: SecurityException) {
                cache.deleteGift(g.giftId)
                continue
            } catch (e: GiftException) {
                cache.deleteGift(g.giftId)     // unreadable or tampered: dropped
                continue
            }
            val ok = keychain.deliverGift(content)   // if the connection drops, the gift stays stored
            queueResult(g.giftId, if (ok) "delivered" else "no_space")
            cache.deleteGift(g.giftId)               // it is on the keychain now (or did not fit): off the phone
            if (ok) delivered++
        }
        _inbox.value = cache.gifts().size
        if (prefs.pendingResults.isNotEmpty()) {
            try {
                requireAvailable()
                authed { flushResults(it) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // will be reported on the next poll
            }
        }
        delivered
    }

    private fun queueResult(giftId: String, result: String) {
        prefs.pendingResults = (prefs.pendingResults.split(';').filter { it.isNotBlank() } + "$giftId:$result").joinToString(";")
    }

    private suspend fun flushResults(token: String) {
        val left = ArrayList<String>()
        for (entry in prefs.pendingResults.split(';').filter { it.isNotBlank() }) {
            val (id, result) = entry.split(':', limit = 2).let { it[0] to it.getOrElse(1) { "" } }
            try {
                api.giftResult(token, id, result)
            } catch (e: CloudException) {
                // NOT_FOUND / BAD_REQUEST: it no longer exists; forget it
            } catch (e: CloudUnavailableException) {
                left += entry
            }
        }
        prefs.pendingResults = left.joinToString(";")
    }

    // ------------------------------------------------------------------------------------------ actualizaciones

    private suspend fun checkReleases(token: String) {
        val latest = api.latestReleases(token)
        for ((kind, signed) in listOf(ReleaseKind.APP to latest.app, ReleaseKind.FIRMWARE to latest.firmware)) {
            if (signed == null) continue
            val m = try { verifier.verify(signed) } catch (e: SecurityException) { continue }
            if (m.kind != kind || !isNewer(m)) continue
            val cached = cache.release(kind)?.let { runCatching { verifier.verify(it) }.getOrNull() }
            if (cached != null && cached.versionCode >= m.versionCode && cache.releaseFile(kind) != null) continue
            val data = api.releaseFile(token, kind, m.versionCode)
            try { verifier.checkFile(m, data) } catch (e: SecurityException) { continue }
            cache.putRelease(kind, signed, data)
            notifier.updateReady(kind, m.version)
        }
        publishUpdates()
    }

    private fun isNewer(m: ReleaseManifest): Boolean = when (m.kind) {
        ReleaseKind.APP -> m.versionCode > appVersionCode()
        ReleaseKind.FIRMWARE -> prefs.lastFirmwareVersion?.let { Versions.compare(m.version, it) > 0 } ?: true
    }

    /** What is stored on the phone, checked again (signature, size and hash) before using it. */
    private fun cachedRelease(kind: ReleaseKind): Pair<ReleaseManifest, File>? {
        val signed = cache.release(kind) ?: return null
        val file = cache.releaseFile(kind)
        val m = try {
            verifier.verify(signed).also { if (file == null || it.kind != kind) throw SecurityException("incompleto") }
        } catch (e: SecurityException) {
            cache.deleteRelease(kind)
            return null
        }
        if (!isNewer(m)) {
            cache.deleteRelease(kind)
            return null
        }
        return m to file!!
    }

    private fun publishUpdates() {
        val app = runCatching { cachedRelease(ReleaseKind.APP) }.getOrNull()
        val fw = runCatching { cachedRelease(ReleaseKind.FIRMWARE) }.getOrNull()
        _updates.value = PendingUpdates(app?.first?.version, fw?.first?.version)
    }

    override fun firmwareFor(currentVersion: String): CachedFirmware? {
        prefs.lastFirmwareVersion = currentVersion
        val (m, file) = cachedRelease(ReleaseKind.FIRMWARE) ?: run { publishUpdates(); return null }
        val data = file.readBytes()
        return try {
            verifier.checkFile(m, data)
            CachedFirmware(m, data)
        } catch (e: SecurityException) {
            cache.deleteRelease(ReleaseKind.FIRMWARE)
            publishUpdates()
            null
        }
    }

    override fun firmwareInstalled() {
        cache.release(ReleaseKind.FIRMWARE)?.let { runCatching { verifier.verify(it) }.getOrNull() }?.let { prefs.lastFirmwareVersion = it.version }
        cache.deleteRelease(ReleaseKind.FIRMWARE)
        publishUpdates()
    }

    override fun apkToInstall(): File? {
        val (m, file) = cachedRelease(ReleaseKind.APP) ?: run { publishUpdates(); return null }
        return try {
            verifier.checkFile(m, file.readBytes())
            file
        } catch (e: SecurityException) {
            cache.deleteRelease(ReleaseKind.APP)
            publishUpdates()
            null
        }
    }
}
