package com.example.keyboard

/** Ciclo de acentos: cada toque leva a letra à próxima variação e, no fim, volta à letra simples. */
object AccentCycle {
    private val cycles = listOf("aáãâàä", "eéêèë", "iíìîï", "oóõôòö", "uúüùû", "cç", "nñ", "sß")

    /** Próxima variação de [c], mantendo maiúscula/minúscula; null se a letra não tem acento. */
    fun next(c: Char): Char? {
        val lower = c.lowercaseChar()
        val cycle = cycles.firstOrNull { lower in it } ?: return null
        val n = cycle[(cycle.indexOf(lower) + 1) % cycle.length]
        // ß não tem maiúscula simples: S maiúsculo fica como está
        if (c.isUpperCase()) return n.uppercaseChar().takeIf { it.isUpperCase() } ?: cycle[0].uppercaseChar().takeIf { it != c }
        return n
    }
}
