package io.github.mariogarcia79.oledlink.domain.cloud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkAndVersionTest {
    private val id = "AbCdEfGhIjKlMnOpQrStUv"
    private val secret = "x".repeat(43)

    @Test
    fun `creates and parses couple links`() {
        val url = PairLink.build("cdn.stealthdebug.org", id, secret)
        assertEquals("https://cdn.stealthdebug.org/link/$id#$secret", url)
        assertEquals(PairLink(id, secret), PairLink.parse(url, "cdn.stealthdebug.org"))
        assertEquals(PairLink(id, secret), PairLink.parse("ojos://link/$id#$secret", "cdn.stealthdebug.org"))
        assertEquals(PairLink(id, secret), PairLink.parse("  Mira: $url  ", "cdn.stealthdebug.org"))
    }

    @Test
    fun `rejects links from another domain, without secret or with odd identifiers`() {
        val h = "cdn.stealthdebug.org"
        assertNull(PairLink.parse("https://evil.example/link/$id#$secret", h))
        assertNull(PairLink.parse("https://cdn.stealthdebug.org.evil.example/link/$id#$secret", h))
        assertNull(PairLink.parse("http://cdn.stealthdebug.org/link/$id#$secret", h))
        assertNull(PairLink.parse("https://cdn.stealthdebug.org/link/$id", h))
        assertNull(PairLink.parse("https://cdn.stealthdebug.org/link/../../x#$secret", h))
        assertNull(PairLink.parse("hola", h))
    }

    @Test
    fun `compara versiones X Y Z`() {
        assertTrue(Versions.compare("2.1.0", "2.0.9") > 0)
        assertTrue(Versions.compare("2.0.10", "2.0.9") > 0)
        assertEquals(0, Versions.compare("2.1.0", "2.1.0"))
        assertTrue(Versions.compare("1.9.9", "2.0.0") < 0)
        assertTrue(Versions.compare("basura", "2.0.0") < 0)
    }

    @Test
    fun `key fingerprint matches the panel`() {
        val f = Fingerprint.of(Vectors.json("couple.json")["inviterDhPub"] as String)
        assertTrue(Regex("^[0-9A-F]{4}( [0-9A-F]{4}){7}$").matches(f))
    }
}
