package com.mendelev.mpos.scanner

/** One HID keyboard report, committed by a terminator. Never look up a truncated or timed-out frame. */
internal class SkuScanFrame {
    private val text = StringBuilder()
    private var last = 0L
    private var invalid = false

    val hasInput: Boolean get() = text.isNotEmpty() || invalid

    fun push(character: Int, at: Long, end: Boolean): String? {
        if (at - last > 350 && text.isNotEmpty()) invalid = true
        last = at
        if (end) {
            val result = text.toString().takeIf { !invalid && it.isNotBlank() }
            clear()
            return result
        }
        if (character != 0) {
            if (character !in 32..0x10ffff || Character.isISOControl(character) ||
                text.length + Character.charCount(character) > 80) invalid = true
            else if (!invalid) text.appendCodePoint(character)
        }
        return null
    }

    fun expire() {
        invalid = true
        text.clear()
    }

    fun clear() {
        text.clear()
        invalid = false
        last = 0L
    }
}
