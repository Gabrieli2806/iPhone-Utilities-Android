package com.gabrieli2806.iphoneutilities.core

/** Keys of the iPhone's keyboard, as HID usages: the US layout, which iOS gives an external keyboard at first. */
object Keys {
    const val ENTER = 0x28
    const val ESCAPE = 0x29
    const val BACKSPACE = 0x2A
    const val TAB = 0x2B
    const val DELETE = 0x4C
    const val RIGHT = 0x4F
    const val LEFT = 0x50
    const val DOWN = 0x51
    const val UP = 0x52
    const val SHIFT = 0xE1
    const val COMMAND = 0xE3

    private const val PLAIN = "1234567890\n\u001b\b\t -=[]\\\u0000;'`,./"
    private const val SHIFTED = "!@#$%^&*()\u0000\u0000\u0000\u0000\u0000_+{}|\u0000:\"~<>?"

    /** The keys that write [c], or null when that keyboard cannot. */
    fun of(c: Char): List<Int>? {
        if (c in 'a'..'z') return listOf(0x04 + (c - 'a'))
        if (c in 'A'..'Z') return listOf(SHIFT, 0x04 + (c - 'A'))
        if (c == '\u0000') return null
        PLAIN.indexOf(c).let { if (it >= 0) return listOf(0x1E + it) }
        return SHIFTED.indexOf(c).let { if (it >= 0) listOf(SHIFT, 0x1E + it) else null }
    }
}

/** Where a drag begins, for iOS to take it as its own gesture; "none" away from the edges. */
fun edgeAt(x: Float, y: Float) = when {
    y >= 0.985f -> "bottom"
    y <= 0.01f -> "top"
    x <= 0.015f -> "left"
    x >= 0.985f -> "right"
    else -> "none"
}

/** What puts a text into the focused field: strokes where there are keys, pasting where there are not. */
sealed interface Typed {
    data class Strokes(val keys: List<List<Int>>) : Typed
    data class Paste(val text: String) : Typed

    companion object {
        fun of(text: String): Typed? {
            if (text.isEmpty()) return null
            val keys = text.map(Keys::of)
            // A long one is pasted as well: a stroke takes a twentieth of a second.
            return if (text.length <= 40 && keys.all { it != null }) Strokes(keys.filterNotNull()) else Paste(text)
        }
    }
}

/** The identifier in a pairing file's name, or null: iTunes and Apple Devices name it after the iPhone. */
fun udidOfPairingFile(name: String): String? = Regex("""^([0-9A-Fa-f]{8}-[0-9A-Fa-f]{16}|[0-9a-f]{40})(?: \(\d+\))?\.plist$""").find(name.trim())?.groupValues?.get(1)

/** The folder above in the documents of an app or in the media folder; [home] is the highest one iOS opens. */
fun folderAbove(folder: String, home: String) = if (folder == home) home else folder.substringBeforeLast('/', "").ifEmpty { "/" }
