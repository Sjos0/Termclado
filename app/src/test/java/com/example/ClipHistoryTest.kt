package com.example

import com.example.keyboard.Clip
import com.example.keyboard.ClipHistory
import com.example.keyboard.ClipHistory.Companion.MAX_ITEMS
import com.example.keyboard.ClipHistory.Companion.TTL_MS
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipHistoryTest {
    private val now = 1_000_000_000L

    @Test
    fun expira_exatamente_em_24h_e_fixado_fica() {
        val h = ClipHistory()
        h.add("some", now, now)
        val fixo = h.add("fica", now, now)!!
        h.togglePin(fixo.id, now)
        assertFalse(h.expire(now + TTL_MS - 1))
        assertTrue(h.expire(now + TTL_MS))
        assertEquals(listOf("fica"), h.ordered().map { it.text })
    }

    @Test
    fun copia_antiga_nao_entra_e_vazia_tambem_nao() {
        val h = ClipHistory()
        assertNull(h.add("velha", now - TTL_MS, now))
        assertNull(h.add("  \n ", now, now))
        assertNull(h.add("x".repeat(ClipHistory.MAX_TEXT + 1), now, now))
        assertTrue(h.ordered().isEmpty())
    }

    @Test
    fun limite_de_100_descarta_o_mais_antigo_nao_fixado() {
        val h = ClipHistory()
        val primeiro = h.add("0", now, now)!!
        h.togglePin(primeiro.id, now)
        for (i in 1..150) h.add("$i", now + i, now + i)
        val textos = h.ordered().map { it.text }
        assertEquals(MAX_ITEMS, textos.size)
        assertEquals("0", textos.first())
        assertEquals("150", textos[1])
        assertFalse("1" in textos)
    }

    @Test
    fun todos_fixados_nao_derrubam_a_copia_nova() {
        val h = ClipHistory()
        for (i in 1..MAX_ITEMS) h.togglePin(h.add("$i", now, now)!!.id, now)
        h.add("nova", now, now)
        assertTrue(h.ordered().any { it.text == "nova" })
        assertEquals(MAX_ITEMS + 1, h.ordered().size)
    }

    @Test
    fun repetida_sobe_sem_duplicar_e_mantem_fixacao() {
        val h = ClipHistory()
        val a = h.add("a", now, now)!!
        h.togglePin(a.id, now)
        h.add("a", now + 5, now + 5)
        assertEquals(listOf(Clip(a.id, "a", now + 5, true)), h.ordered())
    }

    @Test
    fun editar_apagar_e_desligar() {
        val h = ClipHistory()
        val a = h.add("a", now, now)!!
        val b = h.add("b", now, now)!!
        val c = h.add("c", now, now)!!
        assertFalse(h.edit(a.id, "  "))
        assertTrue(h.edit(a.id, "novo"))
        h.delete(setOf(b.id))
        h.togglePin(c.id, now)
        h.clearUnpinned()
        assertEquals(listOf("c"), h.ordered().map { it.text })
    }

    @Test
    fun grava_e_le_qualquer_texto() {
        val h = ClipHistory()
        val textos = listOf("linha1\nlinha2", "tab\there", "barra\\n literal", "fim\\", "ção 😀 🇧🇷", "a\r\nb")
        textos.forEach { h.add(it, now, now) }
        h.add("Imagem", now, now, "abc.png")
        assertEquals(h.ordered(), ClipHistory.parse(h.serialize()).ordered())
    }

    @Test
    fun arquivo_estragado_recupera_o_que_der() {
        val bom = "7\t$now\t0\t\toi\n"
        val h = ClipHistory.parse("lixo\n\t\t\n${bom}x\ty\tz\tw\tv\n$bom" + "8\t1")
        assertEquals(listOf("oi"), h.ordered().map { it.text })
        assertEquals(8L, h.add("novo", now, now)!!.id)
    }

    @Test
    fun operacoes_aleatorias_mantem_as_regras() {
        val r = Random(42)
        var h = ClipHistory()
        var t = now
        repeat(5_000) {
            t += r.nextLong(0, TTL_MS / 200)
            val ids = h.ordered().map { it.id }
            when (r.nextInt(8)) {
                0, 1, 2 -> h.add("t${r.nextInt(400)}", t, t)
                3 -> if (ids.isNotEmpty() && r.nextInt(3) == 0) h.togglePin(ids.random(r), t)
                4 -> if (ids.isNotEmpty()) h.delete(setOf(ids.random(r)))
                5 -> h.expire(t)
                6 -> if (ids.isNotEmpty()) h.edit(ids.random(r), "e$it")
                else -> h = ClipHistory.parse(h.serialize())
            }
            val list = h.ordered()
            assertEquals(list.size, list.map { c -> c.id }.distinct().size)
            assertTrue(list.count { c -> !c.pinned } <= MAX_ITEMS)
            assertEquals(list.sortedByDescending { c -> c.pinned }, list)
        }
    }
}
