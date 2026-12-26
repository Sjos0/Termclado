package com.example.keyboard

/** Regras puras da barra: até [MAX] ferramentas fixadas; as demais ficam no painel. */
object ToolbarLayout {
    const val MAX = 4

    /** Solta [item] na posição [index]. Barra cheia: troca com a ferramenta que estava lá. */
    fun <T> pin(bar: List<T>, item: T, index: Int): List<T> {
        val out = bar.toMutableList()
        when {
            out.remove(item) -> out.add(index.coerceIn(0, out.size), item)
            out.size < MAX -> out.add(index.coerceIn(0, out.size), item)
            else -> out[index.coerceIn(0, MAX - 1)] = item
        }
        return out
    }

    fun <T> unpin(bar: List<T>, item: T): List<T> = bar.filter { it != item }
}
