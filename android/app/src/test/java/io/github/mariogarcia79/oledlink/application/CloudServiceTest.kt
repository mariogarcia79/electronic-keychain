package io.github.mariogarcia79.oledlink.application

import io.github.mariogarcia79.oledlink.domain.cloud.CloudState
import io.github.mariogarcia79.oledlink.domain.cloud.CloudUnavailableException
import io.github.mariogarcia79.oledlink.domain.port.outbound.CloudApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Without a server the app works as before: the cloud stays off and nothing fails. */
class CloudServiceTest {
    private val deadApi: CloudApi = DeadApi()

    private fun service(api: CloudApi = deadApi, prefs: MemoryPrefs = MemoryPrefs()) = CloudService(
        CoroutineScope(Dispatchers.Default), api, SoftwareIdentity(), MemoryCoupleKeys(), prefs, MemoryCache(), RecordingNotifier(),
        releaseKey = "", host = "cdn.stealthdebug.org", appVersionCode = { 9L },
    )

    @Test
    fun `without a server the cloud stays off and refresh does not throw`() = runBlocking {
        val s = service()
        assertEquals(CloudState.Off, s.refresh())
        assertEquals(CloudState.Off, s.state.value)
        assertEquals(0, s.deliverGifts(FakeKeychainGifts()))
        assertEquals(null, s.firmwareFor("2.0.8"))
    }

    @Test
    fun `without a server the account data is kept for when it comes back`() = runBlocking {
        val prefs = MemoryPrefs().apply { userId = "AAAAAAAAAAAAAAAAAAAAAA"; name = "Ana"; coupleId = "BBBBBBBBBBBBBBBBBBBBBB" }
        service(prefs = prefs).refresh()
        assertEquals("AAAAAAAAAAAAAAAAAAAAAA", prefs.userId)
        assertEquals("BBBBBBBBBBBBBBBBBBBBBB", prefs.coupleId)
    }

    @Test
    fun `cloud actions without a server fail with a clear error`() = runBlocking {
        val s = service()
        s.refresh()
        val r = runCatching { s.register("Ana") }
        assertTrue(r.exceptionOrNull() is CloudUnavailableException)
    }
}

/** API that reaches nowhere: every call fails as if there were no network. */
class DeadApi : CloudApi {
    private fun dead(): Nothing = throw CloudUnavailableException(java.io.IOException("no network"))
    override suspend fun health() = dead()
    override suspend fun challenge() = dead()
    override suspend fun register(name: String, signPub: String, dhPub: String, challenge: String, signature: String) = dead()
    override suspend fun session(userId: String, challenge: String, signature: String) = dead()
    override suspend fun me(token: String) = dead()
    override suspend fun deleteMe(token: String) = dead()
    override suspend fun createInvite(token: String) = dead()
    override suspend fun acceptInvite(token: String, inviteId: String) = dead()
    override suspend fun couple(token: String) = dead()
    override suspend fun confirm(token: String, tag: String) = dead()
    override suspend fun unlink(token: String) = dead()
    override suspend fun sendGift(token: String, giftId: String, envelope: ByteArray) = dead()
    override suspend fun pendingGifts(token: String) = dead()
    override suspend fun downloadGift(token: String, giftId: String) = dead()
    override suspend fun giftReceived(token: String, giftId: String) = dead()
    override suspend fun giftResult(token: String, giftId: String, result: String) = dead()
    override suspend fun events(token: String, after: Long) = dead()
    override suspend fun ack(token: String, upTo: Long) = dead()
    override suspend fun latestReleases(token: String) = dead()
    override suspend fun releaseFile(token: String, kind: io.github.mariogarcia79.oledlink.domain.cloud.ReleaseKind, versionCode: Long) = dead()
}
