package io.github.mariogarcia79.oledlink.adapter.outbound.prefs

import io.github.mariogarcia79.oledlink.domain.model.FirmwarePackage
import io.github.mariogarcia79.oledlink.domain.port.outbound.FirmwareRescue
import java.io.File

/**
 * The rescue copy in the app's private folder (no backup). It is written to a temporary file and renamed, so a
 * crash while saving never leaves a half copy that could be sent to the keychain (the loader would reject it by
 * its CRC anyway).
 */
class FileFirmwareRescue(dir: File) : FirmwareRescue {
    private val file = File(dir, "rescue-firmware.bin")
    private val nameFile = File(dir, "rescue-firmware.name")

    @Synchronized
    override fun save(firmware: FirmwarePackage) {
        val tmp = File(file.path + ".tmp")
        tmp.writeBytes(firmware.application)
        nameFile.writeText(firmware.name)
        if (!tmp.renameTo(file)) {
            tmp.delete()
            throw java.io.IOException("Cannot keep the rescue copy of the firmware")
        }
    }

    @Synchronized
    override fun load(): FirmwarePackage? {
        if (!file.isFile) return null
        val bytes = runCatching { file.readBytes() }.getOrNull() ?: return null
        if (bytes.isEmpty()) return null
        return FirmwarePackage(runCatching { nameFile.readText() }.getOrDefault("firmware"), bytes)
    }

    @Synchronized
    override fun clear() {
        file.delete()
        nameFile.delete()
    }
}
