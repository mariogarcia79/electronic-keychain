package io.github.mariogarcia79.oledlink.domain.model

/**
 * Text items on the keychain are marked with a name prefix, so the app can list them in the "Texto" tab.
 * The keychain does not care about names; scrolling items are always text.
 */
object TextItems {
    const val PREFIX = "txt:"

    /** Item name for a text: prefix + as much of the text as fits in the 24-byte name. */
    fun name(text: String): String {
        val sb = StringBuilder(PREFIX)
        for (ch in text) {
            if ((sb.toString() + ch).toByteArray(Charsets.UTF_8).size > DisplayGeometry.MAX_NAME_BYTES) break
            sb.append(ch)
        }
        return sb.toString()
    }

    fun isText(name: String, kind: ItemKind): Boolean = name.startsWith(PREFIX) || kind == ItemKind.SCROLL || kind == ItemKind.VSCROLL

    /** Name to show to people. */
    fun label(name: String): String = name.removePrefix(PREFIX)
}
