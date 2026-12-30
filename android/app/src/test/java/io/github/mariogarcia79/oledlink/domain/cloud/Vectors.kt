package io.github.mariogarcia79.oledlink.domain.cloud

import java.io.File

/** Vectors shared with the server (test-vectors folder at the repository root). */
object Vectors {
    fun bytes(name: String): ByteArray {
        Vectors::class.java.getResourceAsStream("/test-vectors/$name")?.use { return it.readBytes() }
        for (base in listOf(System.getenv("OJOS_VECTORS"), "../test-vectors", "../../test-vectors", "test-vectors")) {
            if (base == null) continue
            val f = File(base, name)
            if (f.isFile) return f.readBytes()
        }
        error("test-vectors/$name not found")
    }

    fun text(name: String) = String(bytes(name), Charsets.UTF_8)

    @Suppress("UNCHECKED_CAST")
    fun json(name: String) = Json.parse(text(name)) as Map<String, Any?>

    fun hex(s: String) = ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }
}
