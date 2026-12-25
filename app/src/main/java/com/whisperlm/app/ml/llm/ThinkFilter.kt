package com.whisperlm.app.ml.llm

/**
 * Some models think aloud between <think> and </think> before they answer. We ask
 * them not to, but not all of them listen; what they mutter is not for the reader.
 */
class ThinkFilter {
    private val pending = StringBuilder()
    private var inside = false
    private var started = false

    fun push(text: String): String {
        pending.append(text)
        val out = StringBuilder()
        while (true) {
            val marker = if (inside) CLOSE else OPEN
            val at = pending.indexOf(marker)
            if (at >= 0) {
                if (!inside) out.append(pending, 0, at)
                pending.delete(0, at + marker.length)
                inside = !inside
                continue
            }
            // Keep back what may be the first letters of a marker.
            var keep = minOf(marker.length - 1, pending.length)
            while (keep > 0 && !marker.startsWith(pending.substring(pending.length - keep))) keep--
            if (!inside) out.append(pending, 0, pending.length - keep)
            pending.delete(0, pending.length - keep)
            break
        }
        return trimStart(out)
    }

    fun finish(): String {
        val rest = if (inside) StringBuilder() else StringBuilder(pending)
        pending.clear()
        return trimStart(rest)
    }

    /** No answer starts with empty lines. */
    private fun trimStart(text: StringBuilder): String {
        if (started) return text.toString()
        val trimmed = text.trimStart().toString()
        if (trimmed.isNotEmpty()) started = true
        return trimmed
    }

    private companion object {
        const val OPEN = "<think>"
        const val CLOSE = "</think>"
    }
}
