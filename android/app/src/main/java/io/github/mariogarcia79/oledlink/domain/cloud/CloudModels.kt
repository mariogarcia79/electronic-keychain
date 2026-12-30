package io.github.mariogarcia79.oledlink.domain.cloud

/** The server answered with an error (server code: UNAUTHORIZED, CONFLICT, ...). */
class CloudException(val code: String, val status: Int) : Exception("$code ($status)")

/** The server cannot be reached (no network, domain missing, server down): the app carries on as always. */
class CloudUnavailableException(cause: Throwable? = null) : Exception("server unavailable", cause)

enum class AccountStatus { PENDING, ACTIVE, DISABLED }

data class Me(val id: String, val name: String, val status: AccountStatus)
data class Partner(val id: String, val name: String, val dhPub: String)
data class RegisterResult(val userId: String, val recovery: Boolean)
data class SessionResult(val token: String, val expiresAt: Long, val userId: String)
data class Accepted(val coupleId: String, val inviteId: String, val partner: Partner)
data class CoupleView(
    val coupleId: String,
    val inviteId: String,
    val role: Role,
    val active: Boolean,
    val partner: Partner,
    val myTag: String?,
    val partnerTag: String?,
)
data class CloudEvent(val seq: Long, val type: String, val data: Map<String, Any?>)
data class EventPage(val events: List<CloudEvent>, val last: Long)
data class PendingGift(val giftId: String, val fromId: String, val fromName: String, val size: Long, val admin: Boolean = false)
data class Releases(val firmware: SignedRelease?, val app: SignedRelease?)

/** Downloaded gift waiting on the phone (encrypted) until the keychain connects. */
data class CachedGift(val giftId: String, val coupleId: String, val senderId: String, val fromName: String, val receivedAt: Long) {
    /** Test gift from the admin panel (signed, not end-to-end encrypted). */
    val isAdmin: Boolean get() = coupleId == ADMIN
    companion object { const val ADMIN = "admin" }
}

sealed interface CoupleState {
    data object None : CoupleState
    data class InviteSent(val link: String) : CoupleState
    /** Linked, waiting for the other person to confirm. */
    data class Linking(val partnerName: String) : CoupleState
    data class Linked(val partnerName: String, val code: String) : CoupleState
    /** The keys did not match: the link was undone for safety. */
    data object Tampered : CoupleState
}

sealed interface CloudState {
    /** No server (or unreachable): the app works as always, without the cloud. */
    data object Off : CloudState
    data object NeedsName : CloudState
    data class Pending(val name: String, val fingerprint: String) : CloudState
    data object Disabled : CloudState
    data class Active(val name: String, val fingerprint: String, val couple: CoupleState) : CloudState
}

data class PendingUpdates(val appVersion: String? = null, val firmwareVersion: String? = null)
