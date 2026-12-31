package com.gabrieli2806.iphoneutilities.core

/**
 * Turns what an Android keyboard does to its field into what the iPhone's field needs: some characters deleted,
 * then some typed. A keyboard rewrites the word it is composing over and over; only the difference is sent.
 */
class Composer {
    private var composing = ""

    data class Edit(val delete: Int, val insert: String)

    /** The keyboard shows [text] as the word being written. */
    fun compose(text: String): Edit = change(text).also { composing = text }

    /** The keyboard settled on [text]. */
    fun commit(text: String): Edit = change(text).also { composing = "" }

    /** The word stays as it is. */
    fun finish() { composing = "" }

    private fun change(text: String): Edit {
        var same = composing.commonPrefixWith(text).length
        // Never half an emoji.
        if (same > 0 && text.getOrNull(same - 1)?.isHighSurrogate() == true) same--
        return Edit(composing.codePointCount(same, composing.length), text.substring(same))
    }
}
