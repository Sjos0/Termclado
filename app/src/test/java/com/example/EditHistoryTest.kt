package com.example

import com.example.keyboard.EditHistory
import com.example.keyboard.Snapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EditHistoryTest {
    private fun s(t: String) = Snapshot(t, t.length, t.length)

    @Test
    fun desfaz_palavra_por_palavra_e_refaz() {
        val h = EditHistory()
        h.record("digitar", true) { s("") }
        h.record("digitar", true) { s("oi ") }
        assertEquals(s("oi "), h.undo(s("oi mundo")))
        assertEquals(s(""), h.undo(s("oi ")))
        assertEquals(s("oi "), h.redo(s("")))
        assertEquals(s("oi mundo"), h.redo(s("oi ")))
        assertNull(h.redo(s("oi mundo")))
    }

    @Test
    fun apagar_seguido_e_um_passo_so() {
        val h = EditHistory()
        h.record("apagar", false) { s("casa") }
        h.record("apagar", false) { s("cas") }
        assertEquals(s("casa"), h.undo(s("ca")))
        assertNull(h.undo(s("casa")))
    }

    @Test
    fun digitar_de_novo_descarta_o_refazer() {
        val h = EditHistory()
        h.record("colar", true) { s("") }
        h.undo(s("texto"))
        assertTrue(h.canRedo)
        h.record("digitar", true) { s("") }
        assertFalse(h.canRedo)
    }

    @Test
    fun troca_minima() {
        val c = EditHistory.change("oi mundo!", "oi!")
        assertEquals("oi!", "oi mundo!".replaceRange(c.start, c.end, c.replacement))
    }

    @Test
    fun troca_nao_corta_emoji() {
        val c = EditHistory.change("a\uD83D\uDE00", "a\uD83D\uDE02")
        assertEquals(1, c.start)
        assertEquals("\uD83D\uDE02", c.replacement)
    }
}
