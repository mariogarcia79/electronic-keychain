package io.github.mariogarcia79.oledlink.application

import kotlinx.coroutines.launch
import io.github.mariogarcia79.oledlink.domain.port.outbound.FirmwareRescue
import io.github.mariogarcia79.oledlink.domain.model.Show
import io.github.mariogarcia79.oledlink.domain.eyes.Mood
import io.github.mariogarcia79.oledlink.domain.model.Apart
import io.github.mariogarcia79.oledlink.domain.model.DeviceError
import io.github.mariogarcia79.oledlink.domain.model.DeviceException
import io.github.mariogarcia79.oledlink.domain.model.DisplayContent
import io.github.mariogarcia79.oledlink.domain.model.DisplayItem
import io.github.mariogarcia79.oledlink.domain.model.FirmwarePackage
import io.github.mariogarcia79.oledlink.domain.model.FoundKeychain
import io.github.mariogarcia79.oledlink.domain.model.ItemKind
import io.github.mariogarcia79.oledlink.domain.model.KeychainIdentity
import io.github.mariogarcia79.oledlink.domain.model.KeychainSettings
import io.github.mariogarcia79.oledlink.domain.model.KeychainStatus
import io.github.mariogarcia79.oledlink.domain.model.LinkKind
import io.github.mariogarcia79.oledlink.domain.model.LinkState
import io.github.mariogarcia79.oledlink.domain.model.MonoBitmap
import io.github.mariogarcia79.oledlink.domain.model.OwnedKeychain
import io.github.mariogarcia79.oledlink.domain.model.ThemeMode
import io.github.mariogarcia79.oledlink.domain.model.UpdateProgress
import io.github.mariogarcia79.oledlink.domain.model.UpdateStage
import io.github.mariogarcia79.oledlink.domain.port.outbound.AppPreferences
import io.github.mariogarcia79.oledlink.domain.port.outbound.BluetoothLinks
import io.github.mariogarcia79.oledlink.domain.port.outbound.FirmwareUpdater
import io.github.mariogarcia79.oledlink.domain.port.outbound.KeychainLink
import io.github.mariogarcia79.oledlink.domain.port.outbound.UsbLinks
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.newSingleThreadContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KeychainServiceTest {
    private class FakeLink(override val kind: LinkKind, var status: KeychainStatus) : KeychainLink {
        var settings = KeychainSettings()
        val memes = ArrayList<DisplayItem>()
        val calls = ArrayList<String>()
        var closed = false
        var full = false
        var cutDuringUpload = false
        val order = ArrayList<String>()
        val fast = ArrayList<Boolean>()
        override fun setFast(fast: Boolean) { this.fast += fast }
        var lowBattery = false
        override suspend fun hello(): KeychainIdentity { order += "hello"; return KeychainIdentity(3, "2.5.0", 0xABCDL, 0x12400459L, 2_000_000, 8192, 64) }
        override suspend fun listMemes(): List<DisplayItem> { order += "list"; return ArrayList(memes) }
        override suspend fun upload(content: DisplayContent, onProgress: (Float) -> Unit): Int {
            if (full) throw DeviceException(DeviceError.NO_SPACE)
            if (cutDuringUpload) { onProgress(0.4f); throw DeviceException(DeviceError.IO, "Desconectado") }
            order += "upload"
            onProgress(0.5f); onProgress(1f)
            memes += DisplayItem(memes.size + 1, content.name, content.kind, 128, 64, content.frames.size, content.sizeBytes.toLong())
            return memes.size
        }
        override suspend fun delete(itemId: Int) { memes.removeAll { it.id == itemId } }
        override suspend fun read(itemId: Int, offset: Long, length: Int) = ByteArray(length) { 0x55 }
        override suspend fun status() = if (closed) throw DeviceException(DeviceError.IO) else status
        override suspend fun settings(): KeychainSettings { order += "settings"; return settings }
        override suspend fun saveSettings(settings: KeychainSettings) { order += "save"; this.settings = settings }
        override suspend fun testMood(mood: Int, seconds: Int) { calls += "mood$mood" }
        override suspend fun unpair() { calls += "unpair" }
        override suspend fun enterUpdateMode() {
            if (lowBattery) throw DeviceException(DeviceError.LOW_BATTERY)
            calls += "dfu"
        }
        override suspend fun wake() { calls += "wake" }
        override suspend fun showGift(itemId: Int) { calls += "gift:$itemId" }
        override fun close() { closed = true }
    }

    private class Prefs : AppPreferences {
        override var owned: OwnedKeychain? = null
        override var theme = ThemeMode.SYSTEM
        override var accent = 0
        override var apart = Apart(false, null)
    }

    private fun status(together: Boolean, apart: Long?) =
        KeychainStatus(if (together) Mood.HAPPY else Mood.SAD, together, false, false, false, true, true, true, apart, 3900, 75, -70, 100)

    private val thread = newSingleThreadContext("test")
    private val scope = CoroutineScope(SupervisorJob() + thread)
    private val usbAttached = MutableStateFlow(false)
    private val btOn = MutableStateFlow(true)
    private var bleLink = FakeLink(LinkKind.BLUETOOTH, status(false, 120))
    private val usbLink = FakeLink(LinkKind.USB, status(true, 0))
    private val prefs = Prefs()
    private val updates = ArrayList<String>()
    private var now = 1_000_000_000L
    private val forgotten = ArrayList<String>()

    private val usb = object : UsbLinks {
        override val attached = usbAttached
        override fun refresh() = Unit
        override suspend fun open(): KeychainLink = usbLink
    }
    private val ble = object : BluetoothLinks {
        override val enabled = btOn
        override val found = MutableStateFlow(listOf(FoundKeychain("AA:BB:CC:DD:EE:01", 0xABCDL, 0x12400459L, "Ojos-ABCD", -50)))
        override fun readiness() = null
        override fun startScan() = Unit
        override fun stopScan() = Unit
        override suspend fun pair(address: String) { updates += "pair $address" }
        override suspend fun open(address: String): KeychainLink {
            if (inLoader) throw DeviceException(DeviceError.TIMEOUT, "no app")   // only the loader answers
            bleLink.closed = false
            return bleLink
        }
        override fun forget(address: String) { forgotten += address }
    }
    private var bootloaderGoneTimes = 0
    private var cutUpdates = 0          // updates that lose the connection half-way
    @Volatile private var inLoader = false
    private val updater = object : FirmwareUpdater {
        override suspend fun update(appAddress: String?, firmware: FirmwarePackage, onProgress: (UpdateProgress) -> Unit) {
            if (bootloaderGoneTimes-- > 0) throw DeviceException(DeviceError.NOT_IN_UPDATE_MODE)
            inLoader = true                                  // the loader starts overwriting the old firmware
            onProgress(UpdateProgress(UpdateStage.SENDING, 0.5f))
            if (cutUpdates-- > 0) {
                updates += "cut $appAddress"
                throw DeviceException(DeviceError.UPDATE_FAILED, "Desconectado")
            }
            updates += "update $appAddress ${firmware.application.size}"
            inLoader = false                                 // new firmware verified and running
        }
    }
    private val rescue = object : FirmwareRescue {
        var saved: FirmwarePackage? = null
        override fun save(firmware: FirmwarePackage) { saved = firmware }
        override fun load() = saved
        override fun clear() { saved = null }
    }
    private val service = KeychainService(scope, usb, ble, updater, prefs, rescue, { now },
        KeychainService.Timing(statusEveryMs = 20, retryMs = 20, idleCheckMs = 10, afterDfuMs = 1, afterUpdateMs = 1, reconnectMs = 2_000, scanMs = 500))

    @After
    fun tearDown() {
        scope.cancel()
        thread.close()
    }

    private suspend fun awaitState(check: (LinkState) -> Boolean): LinkState = withTimeout(3_000) {
        while (!check(service.link.value)) delay(5)
        service.link.value
    }

    private fun onThread(block: suspend () -> Unit) = runBlocking { withContext(thread) { block() } }

    @Test
    fun uploadedContentIsShownOnTheScreenRightAway() = onThread {
        prefs.owned = OwnedKeychain("AA:BB:CC:DD:EE:01", 0xABCDL, "Ojos")
        service.start()
        awaitState { it is LinkState.Ready }
        bleLink.settings = KeychainSettings(show = Show.CAROUSEL, memeId = 0, brightness = 40)
        service.uploadMeme(DisplayContent("txt:Hola", ItemKind.STATIC, listOf(MonoBitmap(128, 64))))
        val id = bleLink.memes.last().id
        assertEquals(Show.MEME, bleLink.settings.show)
        assertEquals(id, bleLink.settings.memeId)
        assertEquals(40, bleLink.settings.brightness)                 // the other settings are kept
        val ready = service.link.value as LinkState.Ready
        assertEquals(Show.MEME, ready.snapshot.settings.show)
        assertEquals(id, ready.snapshot.settings.memeId)
    }

    @Test
    fun afterAnUploadTheScreenChangesLast() = onThread {
        // The keychain is busy for a moment answering LIST and HELLO; asked after the change, they stalled the fade
        prefs.owned = OwnedKeychain("AA:BB:CC:DD:EE:01", 0xABCDL, "Ojos")
        service.start()
        awaitState { it is LinkState.Ready }
        bleLink.order.clear()
        service.uploadMeme(DisplayContent("txt:Hola", ItemKind.STATIC, listOf(MonoBitmap(128, 64))))
        val after = bleLink.order.dropWhile { it != "upload" }
        assertEquals("save", after.last())
        assertTrue(after.indexOf("list") in 1 until after.lastIndex)
        assertTrue(after.indexOf("hello") in 1 until after.lastIndex)
    }

    @Test
    fun theFastConnectionIsOnlyAskedForWhileSending() = onThread {
        // Bluetooth with short intervals costs battery on both sides: only while transferring
        prefs.owned = OwnedKeychain("AA:BB:CC:DD:EE:01", 0xABCDL, "Ojos")
        service.start()
        awaitState { it is LinkState.Ready }
        assertEquals(false, bleLink.fast.last())                 // relaxed once connected
        bleLink.fast.clear()
        service.uploadMeme(DisplayContent("txt:Hola", ItemKind.STATIC, listOf(MonoBitmap(128, 64))))
        assertEquals(listOf(true, false), bleLink.fast)
        bleLink.cutDuringUpload = true
        try { service.uploadMeme(DisplayContent("x", ItemKind.STATIC, listOf(MonoBitmap(128, 64)))) } catch (_: DeviceException) {}
        assertEquals(false, bleLink.fast.last())                 // back to normal even if it fails
    }

    @Test
    fun deliversGiftAndShowsItWithTheAnimation() = onThread {
        prefs.owned = OwnedKeychain("AA:BB:CC:DD:EE:01", 0xABCDL, "Ojos")
        service.start()
        awaitState { it is LinkState.Ready }
        val gift = DisplayContent("Regalo", ItemKind.STATIC, listOf(MonoBitmap(128, 64)))
        assertTrue(service.deliverGift(gift))
        assertEquals("Regalo", bleLink.memes.last().name)
        assertTrue(bleLink.calls.contains("gift:${bleLink.memes.last().id}"))
        val ready = service.link.value as LinkState.Ready
        assertEquals(bleLink.memes.size, ready.snapshot.memes.size)
    }

    @Test
    fun giftThatDoesNotFitReturnsFalse() = onThread {
        prefs.owned = OwnedKeychain("AA:BB:CC:DD:EE:01", 0xABCDL, "Ojos")
        service.start()
        awaitState { it is LinkState.Ready }
        bleLink.full = true
        assertEquals(false, service.deliverGift(DisplayContent("Grande", ItemKind.STATIC, listOf(MonoBitmap(128, 64)))))
        assertTrue(bleLink.calls.none { it.startsWith("gift:") })
    }

    @Test
    fun withoutKeychainAsksToPair() = onThread {
        service.start()
        awaitState { it == LinkState.NotPaired }
    }

    @Test
    fun pairsThenConnectsOverBluetoothAndTracksTimeApart() = onThread {
        service.start()
        service.pair(ble.found.value[0])
        assertEquals(OwnedKeychain("AA:BB:CC:DD:EE:01", 0xABCDL, "Ojos-ABCD"), prefs.owned)
        val ready = awaitState { it is LinkState.Ready } as LinkState.Ready
        assertEquals(LinkKind.BLUETOOTH, ready.snapshot.kind)
        assertEquals(Apart(false, now - 120_000), service.apart.value)
        assertEquals(service.apart.value, prefs.apart)

        // They meet
        bleLink.status = status(true, 0)
        withTimeout(2_000) { while (!service.apart.value.together) delay(5) }
        assertNull(prefs.apart.sinceEpochMs)
    }

    @Test
    fun prefersUsbAndFallsBackToBluetooth() = onThread {
        prefs.owned = OwnedKeychain("AA:BB:CC:DD:EE:01", 0xABCDL, "Ojos")
        usbAttached.value = true
        service.start()
        awaitState { it is LinkState.Ready && it.snapshot.kind == LinkKind.USB }
        usbAttached.value = false
        awaitState { it is LinkState.Ready && it.snapshot.kind == LinkKind.BLUETOOTH }
        btOn.value = false
        awaitState { it == LinkState.BluetoothOff }
    }

    @Test
    fun memesSettingsAndThumbnails() = onThread {
        prefs.owned = OwnedKeychain("AA:BB:CC:DD:EE:01", 0xABCDL, "Ojos")
        service.start()
        awaitState { it is LinkState.Ready }
        val content = DisplayContent("gato", ItemKind.STATIC, listOf(MonoBitmap(128, 64)))
        service.uploadMeme(content)
        val ready = service.link.value as LinkState.Ready
        assertEquals(listOf("gato"), ready.snapshot.memes.map { it.name })
        assertNull(service.upload.value)
        val thumb = service.thumbnail(ready.snapshot.memes[0])!!
        assertEquals(0x55.toByte(), thumb.bytes[0])

        service.saveSettings(KeychainSettings(eyeStyle = 2, motion = 99))
        assertEquals(10, bleLink.settings.motion)
        assertEquals(2, (service.link.value as LinkState.Ready).snapshot.settings.eyeStyle)
        service.testMood(1)
        service.deleteMeme(1)
        assertTrue((service.link.value as LinkState.Ready).snapshot.memes.isEmpty())
        assertEquals(listOf("mood1"), bleLink.calls)
    }

    @Test
    fun interruptedUpdateIsResumedUntilTheKeychainHasFirmwareAgain() = onThread {
        prefs.owned = OwnedKeychain("AA:BB:CC:DD:EE:01", 0xABCDL, "Ojos")
        cutUpdates = 3                                       // the first try and two recoveries are cut
        val seen = java.util.Collections.synchronizedList(ArrayList<LinkState>())
        val watcher = scope.launch { service.link.collect { seen += it } }
        service.start()
        awaitState { it is LinkState.Ready }
        val fw = FirmwarePackage("ojos.zip", ByteArray(4096))
        try {
            service.updateFirmware(fw)
            throw AssertionError("should fail")
        } catch (e: DeviceException) {
            assertEquals(DeviceError.UPDATE_FAILED, e.error)
        }
        assertTrue(rescue.saved === fw)                      // kept on the phone until the keychain is whole again
        // On its own, the service finds the keychain waiting in the loader and installs the firmware again
        awaitState { it is LinkState.Ready && rescue.saved == null }
        watcher.cancel()
        assertTrue(seen.any { it is LinkState.Updating && it.recovering })
        assertEquals("update AA:BB:CC:DD:EE:01 4096", updates.last())
        assertEquals(null, rescue.saved)
    }

    @Test
    fun updateRefusedForLowBatteryLeavesEverythingAsItWas() = onThread {
        prefs.owned = OwnedKeychain("AA:BB:CC:DD:EE:01", 0xABCDL, "Ojos")
        service.start()
        awaitState { it is LinkState.Ready }
        bleLink.lowBattery = true
        try {
            service.updateFirmware(FirmwarePackage("ojos.zip", ByteArray(4096)))
            throw AssertionError("should fail")
        } catch (e: DeviceException) {
            assertEquals(DeviceError.LOW_BATTERY, e.error)
        }
        assertTrue(updates.isEmpty())
        assertEquals(null, rescue.saved)
        awaitState { it is LinkState.Ready }
    }

    @Test
    fun verticalTextGetsAThumbnailFromItsTop() = onThread {
        prefs.owned = OwnedKeychain("AA:BB:CC:DD:EE:01", 0xABCDL, "Ojos")
        service.start()
        awaitState { it is LinkState.Ready }
        val item = DisplayItem(9, "txt:Carta", ItemKind.VSCROLL, 128, 200, 1, 16L * 200)
        val thumb = service.thumbnail(item)
        assertTrue(thumb != null && thumb.width == 128 && thumb.height == 64)
    }

    @Test
    fun cutUploadChangesNothingOnTheScreen() = onThread {
        prefs.owned = OwnedKeychain("AA:BB:CC:DD:EE:01", 0xABCDL, "Ojos")
        service.start()
        awaitState { it is LinkState.Ready }
        bleLink.settings = KeychainSettings(show = Show.EYES)
        bleLink.cutDuringUpload = true
        try {
            service.uploadMeme(DisplayContent("txt:Hola", ItemKind.STATIC, listOf(MonoBitmap(128, 64))))
            throw AssertionError("should fail")
        } catch (e: DeviceException) {
            assertEquals(DeviceError.IO, e.error)
        }
        assertEquals(Show.EYES, bleLink.settings.show)
        assertTrue(bleLink.memes.isEmpty())
        assertEquals(null, service.upload.value)
    }

    @Test
    fun firmwareUpdateGoesThroughBootloaderAndReconnects() = onThread {
        prefs.owned = OwnedKeychain("AA:BB:CC:DD:EE:01", 0xABCDL, "Ojos")
        service.start()
        awaitState { it is LinkState.Ready }
        service.updateFirmware(FirmwarePackage("ojos.zip", ByteArray(4096)))
        assertEquals(listOf("dfu"), bleLink.calls)
        assertEquals(listOf("update AA:BB:CC:DD:EE:01 4096"), updates)
        awaitState { it is LinkState.Ready }
        assertEquals(null, rescue.saved)
    }

    @Test
    fun firmwareUpdateAsksAgainIfBootloaderRestartedIntoOldFirmware() = onThread {
        prefs.owned = OwnedKeychain("AA:BB:CC:DD:EE:01", 0xABCDL, "Ojos")
        bootloaderGoneTimes = 1
        service.start()
        awaitState { it is LinkState.Ready }
        service.updateFirmware(FirmwarePackage("ojos.zip", ByteArray(4096)))
        assertEquals(listOf("dfu", "dfu"), bleLink.calls)
        assertEquals(listOf("update AA:BB:CC:DD:EE:01 4096"), updates)
        awaitState { it is LinkState.Ready }
    }

    @Test
    fun repairBluetoothOverUsbForgetsAndPairsAgain() = onThread {
        prefs.owned = OwnedKeychain("AA:BB:CC:DD:EE:01", 0xABCDL, "Ojos")
        usbAttached.value = true
        service.start()
        awaitState { it is LinkState.Ready && it.snapshot.kind == LinkKind.USB }
        service.repairBluetooth()
        assertEquals(listOf("unpair"), usbLink.calls)
        assertEquals(listOf("AA:BB:CC:DD:EE:01"), forgotten)
        assertEquals(listOf("pair AA:BB:CC:DD:EE:01"), updates)
        assertEquals(OwnedKeychain("AA:BB:CC:DD:EE:01", 0xABCDL, "Ojos-ABCD"), prefs.owned)
    }

    @Test
    fun repairBluetoothNeedsUsb() = onThread {
        prefs.owned = OwnedKeychain("AA:BB:CC:DD:EE:01", 0xABCDL, "Ojos")
        service.start()
        awaitState { it is LinkState.Ready }
        val e = runCatching { service.repairBluetooth() }.exceptionOrNull()
        assertTrue(e is DeviceException)
        assertTrue(bleLink.calls.isEmpty())
    }

    @Test
    fun unpairForgetsBothSides() = onThread {
        prefs.owned = OwnedKeychain("AA:BB:CC:DD:EE:01", 0xABCDL, "Ojos")
        service.start()
        awaitState { it is LinkState.Ready }
        service.unpair()
        assertEquals(listOf("unpair"), bleLink.calls)
        assertEquals(listOf("AA:BB:CC:DD:EE:01"), forgotten)
        assertNull(prefs.owned)
        awaitState { it == LinkState.NotPaired }
    }
}
