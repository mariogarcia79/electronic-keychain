package io.github.mariogarcia79.oledlink.adapter.outbound.protocol

import io.github.mariogarcia79.oledlink.domain.model.MonoBitmap
import io.github.mariogarcia79.oledlink.domain.imaging.ContentComposer
import io.github.mariogarcia79.oledlink.domain.model.DeviceError
import io.github.mariogarcia79.oledlink.domain.model.DeviceException
import io.github.mariogarcia79.oledlink.domain.model.DisplayContent
import io.github.mariogarcia79.oledlink.domain.model.GrayImage
import io.github.mariogarcia79.oledlink.domain.model.ImageOptions
import io.github.mariogarcia79.oledlink.domain.model.ItemKind
import io.github.mariogarcia79.oledlink.domain.model.KeychainSettings
import io.github.mariogarcia79.oledlink.domain.model.LinkKind
import io.github.mariogarcia79.oledlink.domain.model.Show
import io.github.mariogarcia79.oledlink.domain.eyes.Mood
import io.github.mariogarcia79.oledlink.domain.model.SourceFrame
import io.github.mariogarcia79.oledlink.domain.model.SourceMedia
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Tests the app against the real firmware core (CommandHandler + Protocol) built for the PC.
 * Build it first with `make -C firmware/host`; if the binary does not exist, the test is skipped.
 */
class FirmwareSimulatorTest {
    private var process: Process? = null
    private lateinit var client: OledLinkClient
    private lateinit var transport: ByteTransport
    private val composer = ContentComposer()

    @Before
    fun startSimulator() {
        val path = System.getenv("OJOS_SIM") ?: "../firmware/host/ojos_sim"
        val binary = File(path)
        Assume.assumeTrue("Simulator not built: $path", binary.canExecute())
        val p = ProcessBuilder(binary.absolutePath, CAPACITY.toString()).start()
        process = p
        transport = ProcessTransport(p)
        client = OledLinkClient(transport, LinkKind.USB)
    }

    @After
    fun stopSimulator() {
        process?.destroy()
    }

    private fun image(seed: Int) = GrayImage(160, 90, FloatArray(160 * 90) { ((it * 31 + seed * 17) % 256).toFloat() })

    @Test
    fun fullLifecycleAgainstFirmwareCore() = runBlocking {
        val info = client.hello()
        assertEquals(3, info.protocolVersion)
        assertEquals("ojos-sim 2.0.0", info.firmwareVersion)
        assertEquals(0xCAFE1234L, info.deviceId)
        assertEquals(0x12400459L, info.coupleId)

        val still = composer.composeImage(SourceMedia(listOf(SourceFrame(image(1), 0))), "Photo ñ", ImageOptions())
        val anim = composer.composeImage(
            SourceMedia(List(30) { SourceFrame(image(it), 40 + it) }),
            "Animation é",
            ImageOptions(),
        )
        val scroll = composer.composeScrollingText(GrayImage(900, 64, FloatArray(900 * 64) { 255f }), "Texto", 60, false)

        val progress = mutableListOf<Float>()
        val stillId = client.upload(still) { progress += it }
        val animId = client.upload(anim)
        val scrollId = client.upload(scroll)
        assertEquals(1f, progress.last())

        val items = client.listMemes()
        assertEquals(listOf(stillId, animId, scrollId), items.map { it.id })
        assertEquals(listOf(ItemKind.STATIC, ItemKind.ANIMATION, ItemKind.SCROLL), items.map { it.kind })
        assertEquals("Photo ñ", items[0].name)
        assertEquals("Animation é", items[1].name)
        assertEquals(30, items[1].frameCount)
        assertEquals(anim.sizeBytes.toLong(), items[1].sizeBytes)
        assertEquals(904, items[2].width)

        // Thumbnail: the first frame of the animation, after the delays
        val frame0 = client.read(animId, 30 * 2L, 1024)
        assertTrue(frame0.contentEquals(anim.frames[0].bytes))
        val tail = client.read(stillId, 1000, 1024)
        assertEquals(24, tail.size)

        val settings = KeychainSettings(Show.MEME, animId, 30, 200, 8, 3, 1, 2, rotated180 = true)
        client.saveSettings(settings)
        assertEquals(settings, client.settings())

        val status = client.status()
        assertEquals(false, status.together)
        assertEquals(3600L, status.secondsApart)
        assertEquals(3950, status.batteryMv)
        assertEquals(-90, status.partnerRssi)
        client.testMood(1, 5)
        assertEquals(Mood.HAPPY, client.status().mood)
        assertEquals(false, client.status().awake)
        client.wake()
        assertEquals(true, client.status().awake)
        client.unpair()
        client.enterUpdateMode()

        client.delete(stillId)
        assertEquals(listOf(animId, scrollId), client.listMemes().map { it.id })

        val missing = runCatching { client.delete(999) }.exceptionOrNull()
        assertEquals(DeviceError.NOT_FOUND, (missing as DeviceException).error)

        client.delete(animId)
        client.delete(scrollId)
        assertEquals(0, client.listMemes().size)
    }

    @Test
    fun deviceRefusesUploadsThatDoNotFit() = runBlocking {
        val big = DisplayContent(
            name = "grande",
            kind = ItemKind.ANIMATION,
            frames = List(120) { io.github.mariogarcia79.oledlink.domain.model.MonoBitmap(128, 64) },
            delaysMs = List(120) { 50 },
        )
        var stored = 0
        val error = runCatching { repeat(20) { client.upload(big); stored++ } }.exceptionOrNull()
        assertEquals(DeviceError.NO_SPACE, (error as DeviceException).error)
        assertTrue("Some should fit before it fills up", stored in 1..8)
        assertEquals(stored, client.listMemes().size)
    }

    @Test
    fun outOfRangeSettingsAreClamped() = runBlocking {
        client.saveSettings(KeychainSettings(intervalSeconds = 0, brightness = 999, motion = 50, eyeStyle = 7))
        val cfg = client.settings()
        assertEquals(2, cfg.intervalSeconds)
        assertEquals(255, cfg.brightness)
        assertEquals(10, cfg.motion)
        assertEquals(3, cfg.eyeStyle)

        // The dizzy animation is one more section, saved on the keychain like the happy and sad ones
        client.saveSettings(KeychainSettings(dizzyAnimation = 2))
        assertEquals(2, client.settings().dizzyAnimation)
        client.testMood(3, 4)                                   // try the dizziness from the app
    }

    /**
     * Over Bluetooth a frame or its response can get lost. The client retries instead of dropping the connection,
     * and the firmware accepts repeated blocks and a repeated commit without storing the item twice.
     */
    @Test
    fun uploadSurvivesLostRequestsAndLostResponses() = runBlocking {
        val lossy = LossyTransport(transport)
        val c = OledLinkClient(lossy, LinkKind.BLUETOOTH, requestTimeoutMs = 300, commitTimeoutMs = 600)
        lossy.dropRequest(Wire.CMD_DATA, nth = 2)        // the keychain never sees the 2nd block
        lossy.dropResponse(Wire.CMD_DATA, nth = 4)       // the 4th block arrives but its answer is lost
        lossy.dropResponse(Wire.CMD_COMMIT, nth = 1)     // saved, but the phone does not find out
        lossy.dropResponse(Wire.CMD_STATUS, nth = 1)

        val anim = composer.composeImage(SourceMedia(List(30) { SourceFrame(image(it), 40) }), "Lossy", ImageOptions())
        val id = c.upload(anim)
        val items = c.listMemes()
        assertEquals(1, items.size)
        assertEquals(id, items[0].id)
        assertEquals(anim.sizeBytes.toLong(), items[0].sizeBytes)
        c.status()
        assertTrue(lossy.dropped >= 4)
    }

    @Test
    fun deleteWhoseAnswerIsLostStillSucceeds() = runBlocking {
        val lossy = LossyTransport(transport)
        val c = OledLinkClient(lossy, LinkKind.BLUETOOTH, requestTimeoutMs = 300, commitTimeoutMs = 600)
        val id = c.upload(composer.composeImage(SourceMedia(listOf(SourceFrame(image(3), 0))), "Borrar", ImageOptions()))
        lossy.dropResponse(Wire.CMD_DELETE, nth = 1)
        c.delete(id)
        assertTrue(c.listMemes().none { it.id == id })
    }

    /** Drops chosen request frames before they reach the keychain, or chosen response frames on the way back. */
    private class LossyTransport(private val inner: ByteTransport) : ByteTransport {
        private val dropReq = HashMap<Int, Int>()
        private val dropResp = HashMap<Int, Int>()
        private val seenReq = HashMap<Int, Int>()
        private val seenResp = HashMap<Int, Int>()
        private var incoming = ByteArray(0)
        private var ready = ByteArray(0)
        var dropped = 0

        fun dropRequest(cmd: Int, nth: Int) { dropReq[cmd] = nth }
        fun dropResponse(cmd: Int, nth: Int) { dropResp[cmd or Wire.RESPONSE_FLAG] = nth }

        override suspend fun write(data: ByteArray) {
            val cmd = data[2].toInt() and 0xFF
            val count = (seenReq[cmd] ?: 0) + 1
            seenReq[cmd] = count
            if (dropReq[cmd] == count) { dropped++; return }
            inner.write(data)
        }

        override suspend fun read(buffer: ByteArray, timeoutMs: Int): Int {
            if (ready.isEmpty()) {
                val tmp = ByteArray(4096)
                val n = inner.read(tmp, timeoutMs)
                if (n <= 0) return n
                incoming += tmp.copyOf(n)
                splitFrames()
                if (ready.isEmpty()) return 0
            }
            val n = minOf(buffer.size, ready.size)
            ready.copyInto(buffer, 0, 0, n)
            ready = ready.copyOfRange(n, ready.size)
            return n
        }

        /** Moves whole frames from [incoming] to [ready], leaving out the ones to drop. */
        private fun splitFrames() {
            while (incoming.size >= 6) {
                val len = (incoming[4].toInt() and 0xFF) or ((incoming[5].toInt() and 0xFF) shl 8)
                val total = len + Wire.OVERHEAD
                if (incoming.size < total) return
                val frame = incoming.copyOf(total)
                incoming = incoming.copyOfRange(total, incoming.size)
                val cmd = frame[2].toInt() and 0xFF
                val count = (seenResp[cmd] ?: 0) + 1
                seenResp[cmd] = count
                if (dropResp[cmd] == count) { dropped++; continue }
                ready += frame
            }
        }

        override fun close() = inner.close()
    }

    /** ByteTransport over a process's standard input/output. */
    private class ProcessTransport(private val process: Process) : ByteTransport {
        private val queue = LinkedBlockingQueue<ByteArray>()
        private var pending: ByteArray = ByteArray(0)

        init {
            Thread {
                val input = process.inputStream
                val buf = ByteArray(4096)
                while (true) {
                    val n = try { input.read(buf) } catch (_: Exception) { -1 }
                    if (n < 0) break
                    queue.put(buf.copyOf(n))
                }
            }.apply { isDaemon = true }.start()
        }

        override suspend fun write(data: ByteArray) {
            process.outputStream.write(data)
            process.outputStream.flush()
        }

        override suspend fun read(buffer: ByteArray, timeoutMs: Int): Int {
            if (pending.isEmpty()) pending = queue.poll(timeoutMs.toLong(), TimeUnit.MILLISECONDS) ?: return 0
            val n = minOf(buffer.size, pending.size)
            pending.copyInto(buffer, 0, 0, n)
            pending = pending.copyOfRange(n, pending.size)
            return n
        }

        override fun close() {
            process.destroy()
        }
    }

    private companion object {
        const val CAPACITY = 1024 * 1024
    }

    @Test
    fun verticalTextIsStoredAndItsTopServesAsThumbnail() = runBlocking {
        val rows = 200
        val bytes = ByteArray(16 * rows) { i -> if ((i / 16) % 2 == 0) 0xFF.toByte() else 0 }
        val text = DisplayContent("txt:Carta larga", ItemKind.VSCROLL, listOf(MonoBitmap(128, rows, bytes)), scrollSpeed = 30)
        val id = client.upload(text)
        val item = client.listMemes().single { it.id == id }
        assertEquals(ItemKind.VSCROLL, item.kind)
        assertEquals(rows, item.height)
        assertEquals(bytes.size.toLong(), item.sizeBytes)
        val top = client.read(id, 0, 1024)
        assertTrue(top.contentEquals(bytes.copyOf(1024)))
    }

    @Test
    fun showsGiftOnlyIfItExists() = runBlocking {
        val still = composer.composeImage(SourceMedia(listOf(SourceFrame(image(1), 0))), "Regalo", ImageOptions())
        val id = client.upload(still)
        client.showGift(id)
        assertTrue(client.status().awake)
        try {
            client.showGift(9999)
            throw AssertionError("should fail")
        } catch (e: DeviceException) {
            assertEquals(DeviceError.NOT_FOUND, e.error)
        }
    }
}
