package io.github.mariogarcia79.oledlink.adapter.outbound.cloud

import io.github.mariogarcia79.oledlink.application.CloudService
import io.github.mariogarcia79.oledlink.application.FakeKeychainGifts
import io.github.mariogarcia79.oledlink.application.MemoryCache
import io.github.mariogarcia79.oledlink.application.MemoryCoupleKeys
import io.github.mariogarcia79.oledlink.application.MemoryPrefs
import io.github.mariogarcia79.oledlink.application.RecordingNotifier
import io.github.mariogarcia79.oledlink.application.SoftwareIdentity
import io.github.mariogarcia79.oledlink.domain.cloud.CloudState
import io.github.mariogarcia79.oledlink.domain.cloud.CoupleState
import io.github.mariogarcia79.oledlink.domain.cloud.Vectors
import io.github.mariogarcia79.oledlink.domain.model.DisplayContent
import io.github.mariogarcia79.oledlink.domain.model.ItemKind
import io.github.mariogarcia79.oledlink.domain.model.MonoBitmap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Before
import org.junit.Test
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader

/**
 * The app (real cloud service + HTTP client) against the real Node server.
 * Needs `npm run build` in server/; if it is not built or there is no node, the test is skipped.
 */
class CloudEndToEndTest {
    private var proc: Process? = null
    private var port = 0
    private val releaseKey = Vectors.text("release/test-release-public.b64u").trim()

    @Before
    fun start() {
        val harness = listOf(System.getenv("OJOS_E2E"), "../tools/e2e/server.js", "../../tools/e2e/server.js").firstOrNull { it != null && File(it).isFile }
        Assume.assumeTrue("No tools/e2e/server.js", harness != null)
        val p = runCatching { ProcessBuilder("node", harness).redirectError(ProcessBuilder.Redirect.INHERIT).start() }.getOrNull()
        Assume.assumeTrue("No node", p != null)
        proc = p
        val line = BufferedReader(InputStreamReader(p!!.inputStream)).readLine()
        Assume.assumeTrue("The server did not start (npm run build?): $line", line != null && line.startsWith("PORT "))
        port = line!!.removePrefix("PORT ").trim().toInt()
    }

    @After
    fun stop() { proc?.destroy() }

    private fun command(cmd: String) {
        proc!!.outputStream.write("$cmd\n".toByteArray())
        proc!!.outputStream.flush()
        Thread.sleep(300)
    }

    inner class Phone {
        val prefs = MemoryPrefs()
        val notes = RecordingNotifier()
        val cache = MemoryCache()
        val cloud = CloudService(
            CoroutineScope(Dispatchers.Default), HttpCloudApi("http://127.0.0.1:$port"), SoftwareIdentity(), MemoryCoupleKeys(),
            prefs, cache, notes, releaseKey = releaseKey, host = "cdn.stealthdebug.org", appVersionCode = { 9L },
        )
    }

    private fun gift(name: String) = DisplayContent(name, ItemKind.STATIC, listOf(MonoBitmap(128, 64, ByteArray(1024) { (it % 7).toByte() })))

    private fun active(p: Phone) = p.cloud.state.value as CloudState.Active

    @Test
    fun `sign-up, link, gifts both ways, no space and firmware update`() = runBlocking {
        val ana = Phone()
        val beto = Phone()
        assertEquals(CloudState.NeedsName, ana.cloud.refresh())
        ana.cloud.register("Ana")
        beto.cloud.refresh()
        beto.cloud.register("Beto")
        // The test server approves accounts automatically
        assertTrue(ana.cloud.refresh() is CloudState.Active)
        assertTrue(beto.cloud.refresh() is CloudState.Active)

        val link = ana.cloud.inviteLink()
        assertTrue(link.startsWith("https://cdn.stealthdebug.org/link/"))
        beto.cloud.acceptLink(link)
        ana.cloud.refresh()
        beto.cloud.refresh()
        val a = active(ana).couple as CoupleState.Linked
        val b = active(beto).couple as CoupleState.Linked
        assertEquals("Beto", a.partnerName)
        assertEquals("Ana", b.partnerName)
        assertEquals(a.code, b.code)

        // Gift that fits: delivered and Ana gets the notice
        ana.cloud.sendGift(gift("For you"))
        beto.cloud.refresh()
        assertEquals(1, beto.cloud.inbox.value)
        assertTrue(beto.notes.log.contains("regalo:Ana"))
        val ok = FakeKeychainGifts()
        assertEquals(1, beto.cloud.deliverGifts(ok))
        assertEquals("For you", ok.received.single().name)
        assertArrayEquals(gift("x").frames[0].bytes, ok.received.single().frames[0].bytes)
        assertEquals(0, beto.cloud.inbox.value)
        ana.cloud.refresh()
        assertTrue(ana.notes.log.contains("resultado:delivered"))

        // Gift that does not fit: dropped and Ana is told
        ana.cloud.sendGift(gift("Otro"))
        beto.cloud.refresh()
        assertEquals(0, beto.cloud.deliverGifts(FakeKeychainGifts(full = true)))
        assertEquals(0, beto.cloud.inbox.value)
        ana.cloud.refresh()
        assertTrue(ana.notes.log.contains("resultado:no_space"))

        // Firmware release: downloaded, verified and waiting for the keychain
        command("publish")
        beto.cloud.refresh()
        assertTrue(beto.notes.log.contains("actualizacion:firmware:2.0.9"))
        val fw = beto.cloud.firmwareFor("2.0.8")
        assertNotNull(fw)
        assertArrayEquals(Vectors.bytes("release/test-firmware.zip"), fw!!.data)
        assertNull(beto.cloud.firmwareFor("2.1.0"))
        beto.cloud.firmwareInstalled()
        assertNull(beto.cloud.firmwareFor("2.0.8"))
    }

    @Test
    fun `admin test gift arrives without a couple and reaches the keychain`() = runBlocking {
        val ana = Phone()
        ana.cloud.refresh(); ana.cloud.register("Ana"); ana.cloud.refresh()
        command("admingift ${ana.prefs.userId}")
        ana.cloud.refresh()
        assertEquals(1, ana.cloud.inbox.value)
        assertTrue(ana.notes.log.contains("regalo:Ojos"))
        val keychain = FakeKeychainGifts()
        assertEquals(1, ana.cloud.deliverGifts(keychain))
        assertEquals("Prueba", keychain.received.single().name)
    }

    @Test
    fun `if the keys do not match (server swapping them), the link is undone`() = runBlocking {
        val ana = Phone()
        val beto = Phone()
        ana.cloud.refresh(); ana.cloud.register("Ana"); ana.cloud.refresh()
        beto.cloud.refresh(); beto.cloud.register("Beto"); beto.cloud.refresh()
        val link = ana.cloud.inviteLink()
        // Beto receives the link with another secret: as if someone in the middle had changed a key
        val forged = link.substringBefore('#') + "#" + "A".repeat(43)
        beto.cloud.acceptLink(forged)
        ana.cloud.refresh()
        beto.cloud.refresh()
        assertEquals(CoupleState.Tampered, active(ana).couple)
        ana.cloud.refresh()
        beto.cloud.refresh()
        assertTrue(active(beto).couple is CoupleState.None || active(beto).couple == CoupleState.Tampered)
        assertTrue(runCatching { ana.cloud.sendGift(gift("x")) }.isFailure)
    }

    @Test
    fun `without a server (closed port) the cloud stays off`() = runBlocking {
        val p = CloudService(
            CoroutineScope(Dispatchers.Default), HttpCloudApi("http://127.0.0.1:9"), SoftwareIdentity(), MemoryCoupleKeys(),
            MemoryPrefs(), MemoryCache(), RecordingNotifier(), releaseKey = releaseKey, host = "cdn.stealthdebug.org", appVersionCode = { 9L },
        )
        assertEquals(CloudState.Off, p.refresh())
    }
}
