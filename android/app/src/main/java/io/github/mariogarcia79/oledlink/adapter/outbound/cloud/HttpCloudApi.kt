package io.github.mariogarcia79.oledlink.adapter.outbound.cloud

import io.github.mariogarcia79.oledlink.domain.cloud.Accepted
import io.github.mariogarcia79.oledlink.domain.cloud.AccountStatus
import io.github.mariogarcia79.oledlink.domain.cloud.CloudEvent
import io.github.mariogarcia79.oledlink.domain.cloud.CloudException
import io.github.mariogarcia79.oledlink.domain.cloud.CloudUnavailableException
import io.github.mariogarcia79.oledlink.domain.cloud.CoupleView
import io.github.mariogarcia79.oledlink.domain.cloud.EventPage
import io.github.mariogarcia79.oledlink.domain.cloud.Ids
import io.github.mariogarcia79.oledlink.domain.cloud.Json
import io.github.mariogarcia79.oledlink.domain.cloud.JsonException
import io.github.mariogarcia79.oledlink.domain.cloud.Me
import io.github.mariogarcia79.oledlink.domain.cloud.Partner
import io.github.mariogarcia79.oledlink.domain.cloud.PendingGift
import io.github.mariogarcia79.oledlink.domain.cloud.RegisterResult
import io.github.mariogarcia79.oledlink.domain.cloud.ReleaseKind
import io.github.mariogarcia79.oledlink.domain.cloud.Releases
import io.github.mariogarcia79.oledlink.domain.cloud.Role
import io.github.mariogarcia79.oledlink.domain.cloud.SessionResult
import io.github.mariogarcia79.oledlink.domain.cloud.SignedRelease
import io.github.mariogarcia79.oledlink.domain.cloud.bool
import io.github.mariogarcia79.oledlink.domain.cloud.list
import io.github.mariogarcia79.oledlink.domain.cloud.long
import io.github.mariogarcia79.oledlink.domain.cloud.obj
import io.github.mariogarcia79.oledlink.domain.cloud.objOrNull
import io.github.mariogarcia79.oledlink.domain.cloud.str
import io.github.mariogarcia79.oledlink.domain.cloud.strOrNull
import io.github.mariogarcia79.oledlink.domain.port.outbound.CloudApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL

/**
 * Ojos REST API client with HttpURLConnection (no dependencies). HTTPS only; plain HTTP only for
 * 127.0.0.1 (tests). No redirects, with limited timeouts and response sizes.
 */
class HttpCloudApi(baseUrl: String, private val userAgent: String = "Ojos") : CloudApi {
    private val base = baseUrl.trimEnd('/')
    private val host: String

    init {
        val u = URL(base)
        val local = u.protocol == "http" && (u.host == "127.0.0.1" || u.host == "localhost")
        require(u.protocol == "https" || local) { "The API is only used over HTTPS" }
        host = u.host
    }

    private class Response(val status: Int, val body: ByteArray)

    private suspend fun call(
        method: String,
        path: String,
        token: String? = null,
        json: Map<String, Any?>? = null,
        binary: ByteArray? = null,
        headers: Map<String, String> = emptyMap(),
        maxBytes: Int = 256 * 1024,
        readTimeoutMs: Int = 20_000,
    ): Response = withContext(Dispatchers.IO) {
        val c = try {
            URL(base + path).openConnection() as HttpURLConnection
        } catch (e: IOException) {
            throw CloudUnavailableException(e)
        }
        try {
            c.instanceFollowRedirects = false
            c.connectTimeout = 8_000
            c.readTimeout = readTimeoutMs
            c.useCaches = false
            c.requestMethod = method
            c.setRequestProperty("User-Agent", userAgent)
            c.setRequestProperty("Accept", "application/json, application/octet-stream")
            if (token != null) c.setRequestProperty("Authorization", "Bearer $token")
            headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
            val body = when {
                json != null -> { c.setRequestProperty("Content-Type", "application/json"); Json.stringify(json).toByteArray(Charsets.UTF_8) }
                binary != null -> { c.setRequestProperty("Content-Type", "application/octet-stream"); binary }
                else -> null
            }
            if (body != null) {
                c.doOutput = true
                c.setFixedLengthStreamingMode(body.size)
                c.outputStream.use { it.write(body) }
            }
            val status = c.responseCode
            val stream = if (status >= 400) c.errorStream else c.inputStream
            Response(status, stream?.use { readLimited(it, maxBytes) } ?: ByteArray(0))
        } catch (e: IOException) {
            throw CloudUnavailableException(e)
        } finally {
            c.disconnect()
        }
    }

    private fun readLimited(input: InputStream, max: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            if (out.size() + n > max) throw IOException("respuesta demasiado grande")
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    private fun Response.ok(): Response {
        if (status in 200..299) return this
        val code = try {
            Json.obj(String(body, Charsets.UTF_8)).strOrNull("error")
        } catch (e: JsonException) {
            null
        } ?: "HTTP_$status"
        // Proxy errors (Cloudflare down, 502...) count as the server being unavailable
        if (status >= 500 && code.startsWith("HTTP_")) throw CloudUnavailableException(IOException("HTTP $status"))
        throw CloudException(code, status)
    }

    private fun Response.json(): Map<String, Any?> = try {
        Json.obj(String(ok().body, Charsets.UTF_8))
    } catch (e: JsonException) {
        throw CloudUnavailableException(e)      // not our server
    }

    private fun id(v: String): String { require(Ids.ID.matches(v)) { "invalid identifier" }; return v }

    // ------------------------------------------------------------------------------------------ API

    override suspend fun health(): Boolean {
        // Does the domain exist?
        val resolves = withContext(Dispatchers.IO) { runCatching { InetAddress.getAllByName(host).isNotEmpty() }.getOrDefault(false) }
        if (!resolves) return false
        return try {
            val j = call("GET", "/api/v1/health", readTimeoutMs = 8_000).json()
            j["ok"] == true && j["service"] == "ojos"
        } catch (e: CloudUnavailableException) {
            false
        } catch (e: CloudException) {
            false
        }
    }

    override suspend fun challenge(): String = call("POST", "/api/v1/auth/challenge").json().str("challenge")

    override suspend fun register(name: String, signPub: String, dhPub: String, challenge: String, signature: String): RegisterResult {
        val j = call("POST", "/api/v1/users", json = mapOf(
            "name" to name, "signPub" to signPub, "dhPub" to dhPub, "challenge" to challenge, "signature" to signature,
        )).json()
        return RegisterResult(id(j.str("userId")), j["recovery"] == true)
    }

    override suspend fun session(userId: String, challenge: String, signature: String): SessionResult {
        val j = call("POST", "/api/v1/auth/session", json = mapOf("userId" to userId, "challenge" to challenge, "signature" to signature)).json()
        return SessionResult(j.str("token"), j.long("expiresAt"), id(j.str("userId")))
    }

    override suspend fun me(token: String): Me {
        val j = call("GET", "/api/v1/me", token).json()
        val status = when (j.str("status")) {
            "active" -> AccountStatus.ACTIVE
            "pending" -> AccountStatus.PENDING
            else -> AccountStatus.DISABLED
        }
        return Me(j.str("id"), j.str("name"), status)
    }

    override suspend fun deleteMe(token: String) { call("DELETE", "/api/v1/me", token).ok() }

    override suspend fun createInvite(token: String): String = id(call("POST", "/api/v1/invites", token).json().str("inviteId"))

    private fun partner(j: Map<String, Any?>) = Partner(id(j.str("id")), j.str("name"), j.str("dhPub"))

    override suspend fun acceptInvite(token: String, inviteId: String): Accepted {
        val j = call("POST", "/api/v1/invites/${id(inviteId)}/accept", token).json()
        return Accepted(id(j.str("coupleId")), id(j.str("inviteId")), partner(j.obj("partner")))
    }

    override suspend fun couple(token: String): CoupleView? {
        val r = call("GET", "/api/v1/couple", token)
        if (r.status == 404) return null
        val j = r.json()
        return CoupleView(
            id(j.str("coupleId")), id(j.str("inviteId")),
            if (j.str("role") == "inviter") Role.INVITER else Role.INVITEE,
            j.bool("active"), partner(j.obj("partner")), j.strOrNull("myTag"), j.strOrNull("partnerTag"),
        )
    }

    override suspend fun confirm(token: String, tag: String) { call("POST", "/api/v1/couple/confirm", token, json = mapOf("tag" to tag)).ok() }

    override suspend fun unlink(token: String) { call("DELETE", "/api/v1/couple", token).ok() }

    override suspend fun sendGift(token: String, giftId: String, envelope: ByteArray) {
        call("POST", "/api/v1/gifts", token, binary = envelope, headers = mapOf("X-Gift-Id" to id(giftId))).ok()
    }

    override suspend fun pendingGifts(token: String): List<PendingGift> =
        call("GET", "/api/v1/gifts", token).json().list("gifts").mapNotNull { g ->
            @Suppress("UNCHECKED_CAST")
            val m = g as? Map<String, Any?> ?: return@mapNotNull null
            val from = m.obj("from")
            PendingGift(id(m.str("giftId")), from.str("id"), from.str("name"), m.long("size"), m["admin"] == true)
        }

    override suspend fun downloadGift(token: String, giftId: String): ByteArray =
        call("GET", "/api/v1/gifts/${id(giftId)}", token, maxBytes = 1024 * 1024).ok().body

    override suspend fun giftReceived(token: String, giftId: String) { call("POST", "/api/v1/gifts/${id(giftId)}/received", token).ok() }

    override suspend fun giftResult(token: String, giftId: String, result: String) {
        call("POST", "/api/v1/gifts/${id(giftId)}/result", token, json = mapOf("result" to result)).ok()
    }

    override suspend fun events(token: String, after: Long): EventPage {
        val j = call("GET", "/api/v1/events?after=$after", token).json()
        val events = j.list("events").mapNotNull { e ->
            @Suppress("UNCHECKED_CAST")
            val m = e as? Map<String, Any?> ?: return@mapNotNull null
            CloudEvent(m.long("seq"), m.str("type"), m.objOrNull("data") ?: emptyMap())
        }
        return EventPage(events, j.long("last"))
    }

    override suspend fun ack(token: String, upTo: Long) { call("POST", "/api/v1/events/ack", token, json = mapOf("upTo" to upTo)).ok() }

    override suspend fun latestReleases(token: String): Releases {
        val j = call("GET", "/api/v1/releases/latest", token).json()
        fun rel(k: String) = j.objOrNull(k)?.let { SignedRelease(it.str("manifest"), it.str("signature")) }
        return Releases(rel("firmware"), rel("app"))
    }

    override suspend fun releaseFile(token: String, kind: ReleaseKind, versionCode: Long): ByteArray =
        call("GET", "/api/v1/releases/${kind.wire}/$versionCode/file", token, maxBytes = 80 * 1024 * 1024, readTimeoutMs = 120_000).ok().body
}
