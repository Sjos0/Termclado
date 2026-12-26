package com.example.keyboard

/** Estado do campo de texto num ponto do histórico. */
data class Snapshot(val text: String, val selStart: Int, val selEnd: Int)

/** Troca mínima para levar um texto a outro: substitui [start, end) por [replacement]. */
data class TextChange(val start: Int, val end: Int, val replacement: String)

/** Desfazer e refazer por retratos do campo. Lógica pura, sem Android. */
class EditHistory(private val limit: Int = 30) {
    private val undo = ArrayDeque<Snapshot>()
    private val redo = ArrayDeque<Snapshot>()
    private var lastGroup: String? = null

    val canRedo get() = redo.isNotEmpty()

    /**
     * Chamar ANTES de cada edição. Edições seguidas do mesmo [group] viram um passo só,
     * a não ser que [newStep] peça um passo novo. Qualquer edição descarta o refazer.
     */
    fun record(group: String, newStep: Boolean, current: () -> Snapshot?) {
        redo.clear()
        if (!newStep && group == lastGroup) return
        val s = current() ?: return
        lastGroup = group
        if (undo.lastOrNull()?.text == s.text) return
        undo.addLast(s)
        if (undo.size > limit) undo.removeFirst()
    }

    fun undo(current: Snapshot): Snapshot? {
        lastGroup = null
        while (undo.lastOrNull()?.text == current.text) undo.removeLast()
        val s = undo.removeLastOrNull() ?: return null
        redo.addLast(current)
        return s
    }

    fun redo(current: Snapshot): Snapshot? {
        lastGroup = null
        val s = redo.removeLastOrNull() ?: return null
        undo.addLast(current)
        return s
    }

    fun breakGroup() {
        lastGroup = null
    }

    fun clear() {
        undo.clear()
        redo.clear()
        lastGroup = null
    }

    companion object {
        fun change(from: String, to: String): TextChange {
            var p = 0
            while (p < from.length && p < to.length && from[p] == to[p]) p++
            // não cortar um emoji ao meio
            if (p > 0 && from[p - 1].isHighSurrogate()) p--
            var s = 0
            while (s < from.length - p && s < to.length - p && from[from.length - 1 - s] == to[to.length - 1 - s]) s++
            if (s > 0 && from[from.length - s].isLowSurrogate()) s--
            return TextChange(p, from.length - s, to.substring(p, to.length - s))
        }
    }
}
