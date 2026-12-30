package io.github.mariogarcia79.oledlink.domain.cloud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Test

class JsonTest {
    @Test
    fun `parses objects, arrays, numbers, escaped strings and literals`() {
        val v = Json.parse("""{"a":1,"b":[true,false,null],"c":"h\u00f3la\n\"x\"","d":-2.5,"e":{},"f":12345678901}""") as Map<*, *>
        assertEquals(1L, v["a"])
        assertEquals(listOf(true, false, null), v["b"])
        assertEquals("hóla\n\"x\"", v["c"])
        assertEquals(-2.5, v["d"])
        assertEquals(emptyMap<String, Any?>(), v["e"])
        assertEquals(12345678901L, v["f"])
    }

    @Test
    fun `writes and reads back the same thing`() {
        val m = linkedMapOf("name" to "Ana \"♥\"\u0001", "n" to 3L, "l" to listOf("x", 2L), "z" to null)
        assertEquals(m, Json.parse(Json.stringify(m)))
        assertEquals("""{"a":"b\\c"}""", Json.stringify(mapOf("a" to "b\\c")))
    }

    @Test
    fun `rechaza JSON mal formado o demasiado anidado`() {
        for (bad in listOf("", "{", "{\"a\":}", "[1,]", "tru", "\"unterminated", "{\"a\":1}x", "[".repeat(100) + "]".repeat(100))) {
            try {
                Json.parse(bad)
                fail("should fail: $bad")
            } catch (_: JsonException) {
            }
        }
    }

    @Test
    fun `reading helpers`() {
        val m = Json.obj("""{"s":"x","n":5,"b":true,"o":{"k":"v"}}""")
        assertEquals("x", m.str("s"))
        assertEquals(5L, m.long("n"))
        assertEquals(true, m.bool("b"))
        assertEquals("v", m.obj("o").str("k"))
        assertNull(m.strOrNull("nada"))
    }
}
