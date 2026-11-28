// SPDX-License-Identifier: AGPL-3.0-only
package npucoder

/** The returned insertion contains exactly one non-blank logical line. */
internal fun nextLine(remaining: String, finished: Boolean): String? {
    var start = 0
    while (start < remaining.length) {
        val newline = remaining.indexOf('\n', start)
        val end = if (newline < 0) remaining.length else newline
        if (remaining.substring(start, end).isNotBlank()) {
            return if (newline >= 0 || finished) remaining.substring(0, end) else null
        }
        if (newline < 0) return null
        start = newline + 1
    }
    return null
}

internal class PredictionText(val initialOffset: Int, val initialStamp: Long) {
    var offset = initialOffset
        private set
    var stamp = initialStamp
        private set
    var generated = ""
        private set
    var consumed = 0
        private set
    var finished = false
        private set
    var valid = true
        private set

    val remaining get() = generated.substring(consumed)
    val unit get() = if (valid) nextLine(remaining, finished) else null

    fun append(delta: String) {
        if (valid && !finished) generated += delta.replace("\r\n", "\n").replace('\r', '\n')
    }

    fun trim(length: Int): Boolean {
        if (!valid || length !in consumed..generated.length ||
            length < generated.length && Character.isLowSurrogate(generated[length])) return false
        generated = generated.substring(0, length)
        return true
    }

    fun finish() { finished = true }
    fun invalidate() { valid = false }

    fun matches(oldStamp: Long, start: Int, oldLength: Int, inserted: String): Boolean =
        valid && stamp == oldStamp && offset == start && oldLength == 0 && inserted.isNotEmpty() &&
            remaining.startsWith(inserted) &&
            (inserted.length == remaining.length || !Character.isLowSurrogate(remaining[inserted.length]))

    fun consume(oldStamp: Long, newStamp: Long, start: Int, oldLength: Int, inserted: String): Boolean {
        if (!matches(oldStamp, start, oldLength, inserted)) {
            invalidate()
            return false
        }
        consumed += inserted.length
        offset += inserted.length
        stamp = newStamp
        return true
    }
}

