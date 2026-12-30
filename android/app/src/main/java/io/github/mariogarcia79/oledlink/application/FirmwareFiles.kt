package io.github.mariogarcia79.oledlink.application

import io.github.mariogarcia79.oledlink.domain.model.FirmwarePackage
import java.io.ByteArrayInputStream
import java.util.zip.ZipInputStream

/**
 * Reads the firmware chosen by the user: the update .zip (from adafruit-nrfutil or exported by the Arduino IDE),
 * the .uf2 or the application .bin. Throws IllegalArgumentException if it does not understand it.
 */
object FirmwareFiles {
    /** Application start address with SoftDevice S140 7.x. */
    const val APP_START = 0x27000L
    private const val MAX_APP = 0xED000 - 0x27000   // up to the bootloader
    private const val UF2_MAGIC0 = 0x0A324655L
    private const val UF2_MAGIC1 = 0x9E5D5157L
    private const val UF2_FAMILY_NRF52840 = 0xADA52840L

    fun parse(name: String, data: ByteArray): FirmwarePackage {
        val app = when {
            isZip(data) -> fromZip(data)
            isUf2(data) -> fromUf2(data)
            name.endsWith(".bin", ignoreCase = true) -> data
            else -> throw IllegalArgumentException("Elige el .zip, .uf2 o .bin del firmware")
        }
        require(app.size in 1024..MAX_APP) { "El firmware no tiene un tamaño válido (${app.size} bytes)" }
        // An nRF52 application starts with the vector table: the stack pointer in RAM (0x2000xxxx)
        val sp = (app[0].toLong() and 0xFF) or ((app[1].toLong() and 0xFF) shl 8) or
            ((app[2].toLong() and 0xFF) shl 16) or ((app[3].toLong() and 0xFF) shl 24)
        require(sp in 0x20000000L..0x20040000L) { "No parece un firmware para el llavero" }
        return FirmwarePackage(name, app)
    }

    private fun isZip(d: ByteArray) = d.size > 4 && d[0] == 'P'.code.toByte() && d[1] == 'K'.code.toByte()

    private fun isUf2(d: ByteArray) = d.size >= 512 && u32(d, 0) == UF2_MAGIC0 && u32(d, 4) == UF2_MAGIC1

    private fun fromZip(data: ByteArray): ByteArray {
        val files = HashMap<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(data)).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                if (!e.isDirectory) files[e.name] = zip.readBytes()
            }
        }
        val manifest = files["manifest.json"]?.toString(Charsets.UTF_8)
            ?: throw IllegalArgumentException("El .zip no tiene manifest.json")
        val app = Regex("\"application\"\\s*:\\s*\\{[^}]*\"bin_file\"\\s*:\\s*\"([^\"]+)\"").find(manifest)
            ?: throw IllegalArgumentException("El .zip no trae una aplicación")
        return files[app.groupValues[1]] ?: throw IllegalArgumentException("Falta ${app.groupValues[1]} en el .zip")
    }

    private fun fromUf2(data: ByteArray): ByteArray {
        val blocks = ArrayList<Pair<Long, ByteArray>>()
        var off = 0
        while (off + 512 <= data.size) {
            if (u32(data, off) == UF2_MAGIC0 && u32(data, off + 4) == UF2_MAGIC1) {
                val flags = u32(data, off + 8)
                val addr = u32(data, off + 12)
                val size = u32(data, off + 16).toInt()
                val family = u32(data, off + 28)
                val familyOk = flags and 0x2000L == 0L || family == UF2_FAMILY_NRF52840
                if (flags and 1L == 0L && familyOk && size in 1..476) {
                    blocks += addr to data.copyOfRange(off + 32, off + 32 + size)
                }
            }
            off += 512
        }
        require(blocks.isNotEmpty()) { "El .uf2 está vacío" }
        val start = blocks.minOf { it.first }
        require(start == APP_START) { "El .uf2 no es una aplicación (empieza en 0x%X)".format(start) }
        val end = blocks.maxOf { it.first + it.second.size }
        val out = ByteArray((end - start).toInt()) { 0xFF.toByte() }
        for ((addr, bytes) in blocks) bytes.copyInto(out, (addr - start).toInt())
        return out
    }

    private fun u32(d: ByteArray, o: Int): Long =
        (d[o].toLong() and 0xFF) or ((d[o + 1].toLong() and 0xFF) shl 8) or
            ((d[o + 2].toLong() and 0xFF) shl 16) or ((d[o + 3].toLong() and 0xFF) shl 24)
}
