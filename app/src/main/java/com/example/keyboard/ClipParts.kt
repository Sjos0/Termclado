package com.example.keyboard

/** Separa links, e-mails e telefones de um texto copiado. */
object ClipParts {
    private val link = Regex("""(?:https?://|www\.)[^\s<>"]+""", RegexOption.IGNORE_CASE)
    private val email = Regex("""[A-Za-z0-9._%+-]+@[A-Za-z0-9-]+(?:\.[A-Za-z0-9-]+)+""")
    private val phone = Regex("""(?<![\w.,/-])(?:\+\d{1,3}[ -]?)?(?:\(\d{2,3}\)[ -]?)?\d{4,5}[ -]?\d{4}(?![\w/-]|[.,]\d)|(?<![\w.,/-])(?:\+55[ -]?)?\d{2}[ -]9\d{4}[ -]?\d{4}(?![\w/-]|[.,]\d)""")
    private const val MAX = 3

    fun extract(text: String): List<String> {
        if (text.length > 5_000) return emptyList()
        var rest = text
        val found = ArrayList<Pair<Int, String>>()
        for (regex in listOf(link, email, phone)) {
            for (m in regex.findAll(rest)) {
                val value = m.value.trimEnd('.', ',', ';', ':', '!', '?', ')')
                found.add(m.range.first to value)
            }
            // apaga o que já saiu, para o telefone não ser achado dentro de um link
            rest = regex.replace(rest) { " ".repeat(it.value.length) }
        }
        return found.sortedBy { it.first }.map { it.second }
            .filter { it != text.trim() }.distinct().take(MAX)
    }
}
