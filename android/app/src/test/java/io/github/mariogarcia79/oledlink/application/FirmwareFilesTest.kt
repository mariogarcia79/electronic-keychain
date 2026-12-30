package io.github.mariogarcia79.oledlink.application

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FirmwareFilesTest {
    private fun res(name: String) = javaClass.getResourceAsStream("/$name")!!.readBytes()

    @Test
    fun zipAndUf2GiveTheSameApplication() {
        val fromZip = FirmwareFiles.parse("ojos2_ota.zip", res("ojos2_ota.zip")).application
        val fromUf2 = FirmwareFiles.parse("ojos2.uf2", res("ojos2.uf2")).application
        // UF2 comes in 256-byte blocks: it may carry a little padding at the end
        assertArrayEquals(fromZip, fromUf2.copyOf(fromZip.size))
        assertTrue(fromUf2.size - fromZip.size < 256)
    }

    @Test
    fun rejectsOtherFiles() {
        val r = runCatching { FirmwareFiles.parse("foto.png", ByteArray(4000) { 1 }) }
        assertTrue(r.exceptionOrNull() is IllegalArgumentException)
    }
}
