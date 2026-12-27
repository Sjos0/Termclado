package com.example.keyboard

/** Item do histórico de cópias. [image] é o nome do arquivo da imagem, quando houver. */
data class Clip(
    val id: Long,
    val text: String,
    val time: Long,
    val pinned: Boolean = false,
    val image: String? = null
)

/** Regras do histórico: 24 h, até 100 itens, fixados não expiram. Lógica pura. */
class ClipHistory(initial: List<Clip> = emptyList()) {
    private val items = initial.toMutableList()
    private var nextId = (items.maxOfOrNull { it.id } ?: 0L) + 1

    /** Fixados primeiro; dentro de cada grupo, o mais recente primeiro. */
    fun ordered(): List<Clip> =
        items.sortedWith(compareByDescending<Clip> { it.pinned }.thenByDescending { it.time }.thenByDescending { it.id })

    fun find(id: Long) = items.firstOrNull { it.id == id }

    /** Guarda uma cópia. Repetida só volta ao topo, mantendo a fixação. */
    fun add(text: String, time: Long, now: Long, image: String? = null): Clip? {
        if (image == null && (text.isBlank() || text.length > MAX_TEXT)) return null
        val old = items.firstOrNull { if (image != null) it.image == image else it.image == null && it.text == text }
        if (old == null && now - time >= TTL_MS) return null
        if (old != null) items.remove(old)
        val clip = Clip(
            id = old?.id ?: nextId++, text = text, time = maxOf(time, old?.time ?: time),
            pinned = old?.pinned ?: false, image = image
        )
        items.add(clip)
        expire(now)
        trim(keep = clip.id)
        return clip
    }

    fun expire(now: Long): Boolean = items.removeAll { !it.pinned && now - it.time >= TTL_MS }

    private fun trim(keep: Long) {
        while (items.size > MAX_ITEMS) {
            val victim = items.filter { !it.pinned && it.id != keep }.minByOrNull { it.time } ?: return
            items.remove(victim)
        }
    }

    fun togglePin(id: Long, now: Long) {
        val i = items.indexOfFirst { it.id == id }
        if (i < 0) return
        val c = items[i]
        // ao desafixar, o item ganha mais 24 h em vez de sumir na hora
        items[i] = c.copy(pinned = !c.pinned, time = if (c.pinned) now else c.time)
    }

    fun delete(ids: Set<Long>) {
        items.removeAll { it.id in ids }
    }

    fun edit(id: Long, text: String): Boolean {
        val i = items.indexOfFirst { it.id == id }
        if (i < 0 || items[i].image != null || text.isBlank() || text.length > MAX_TEXT) return false
        items[i] = items[i].copy(text = text)
        return true
    }

    fun clearUnpinned() {
        items.removeAll { !it.pinned }
    }

    /** Uma linha por item: id, hora, fixado, imagem e texto escapado, separados por tabulação. */
    fun serialize(): String = items.joinToString("") {
        "${it.id}\t${it.time}\t${if (it.pinned) 1 else 0}\t${it.image.orEmpty()}\t${escape(it.text)}\n"
    }

    companion object {
        const val TTL_MS = 24 * 60 * 60 * 1000L
        const val MAX_ITEMS = 100
        const val MAX_TEXT = 100_000

        /** Linhas estragadas são ignoradas; o resto é recuperado. */
        fun parse(data: String): ClipHistory = ClipHistory(data.split('\n').mapNotNull { line ->
            val p = line.split('\t')
            if (p.size != 5) return@mapNotNull null
            val id = p[0].toLongOrNull() ?: return@mapNotNull null
            val time = p[1].toLongOrNull() ?: return@mapNotNull null
            Clip(id, unescape(p[4]), time, p[2] == "1", p[3].ifEmpty { null })
        }.distinctBy { it.id })

        private fun escape(s: String) =
            s.replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n").replace("\r", "\\r")

        private fun unescape(s: String): String {
            val out = StringBuilder(s.length)
            var i = 0
            while (i < s.length) {
                if (s[i] == '\\' && i + 1 < s.length) {
                    out.append(when (s[i + 1]) { 't' -> '\t'; 'n' -> '\n'; 'r' -> '\r'; else -> s[i + 1] })
                    i += 2
                } else {
                    out.append(s[i++])
                }
            }
            return out.toString()
        }
    }
}
