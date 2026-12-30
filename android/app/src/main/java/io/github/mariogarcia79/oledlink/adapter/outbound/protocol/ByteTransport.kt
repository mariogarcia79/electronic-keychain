package io.github.mariogarcia79.oledlink.adapter.outbound.protocol

import java.io.Closeable

/**
 * Byte channel below the protocol. USB CDC and Bluetooth implement it; any other
 * transport could reuse the same protocol by implementing this interface.
 */
interface ByteTransport : Closeable {
    /** See KeychainLink.setFast. */
    fun setFast(fast: Boolean) {}

    /** Throws DeviceException(IO) if it cannot write. */
    suspend fun write(data: ByteArray)

    /** Reads up to buffer.size bytes. Returns 0 on timeout and throws DeviceException(IO) if the connection is lost. */
    suspend fun read(buffer: ByteArray, timeoutMs: Int): Int
}
