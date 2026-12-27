package com.example.keyboard

/** Texto em edição dentro do próprio teclado, com cursor. Lógica pura. */
class TextEditBuffer(initial: String) {
    private val sb = StringBuilder(initial)
    var cursor = initial.length
        set(value) {
            var v = value.coerceIn(0, sb.length)
            // nunca no meio de um emoji
            if (v > 0 && v < sb.length && sb[v].isLowSurrogate()) v--
            field = v
        }

    val text get() = sb.toString()

    fun insert(s: String) {
        sb.insert(cursor, s)
        cursor += s.length
    }

    fun backspace() {
        val n = Graphemes.lastClusterLength(sb.substring(0, cursor)).coerceAtMost(cursor)
        if (n == 0) return
        val start = cursor - n
        sb.delete(start, cursor)
        cursor = start
    }

    fun accent() {
        if (cursor == 0) return
        val next = AccentCycle.next(sb[cursor - 1]) ?: return
        sb.setCharAt(cursor - 1, next)
    }

    fun before(): Char? = if (cursor == 0) null else sb[cursor - 1]
}
