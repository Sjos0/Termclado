package com.example

import com.example.keyboard.ClipParts
import com.example.keyboard.TextEditBuffer
import org.junit.Assert.assertEquals
import org.junit.Test

class ClipPartsTest {
    @Test
    fun acha_link_email_e_telefone_na_ordem() {
        assertEquals(
            listOf("(11) 98765-4321", "ana@exemplo.com.br", "https://github.com/Sjos0"),
            ClipParts.extract("Liga (11) 98765-4321, escreve ana@exemplo.com.br ou veja https://github.com/Sjos0.")
        )
        assertEquals(listOf("+55 11 98765-4321"), ClipParts.extract("zap: +55 11 98765-4321"))
    }

    @Test
    fun nao_inventa_trechos() {
        for (t in listOf("dia 2026-12-27", "custa 1.234.567,89", "versão 1.12.0", "cpf 123.456.789-09", "só texto")) {
            assertEquals(t, emptyList<String>(), ClipParts.extract(t))
        }
    }

    @Test
    fun texto_que_ja_e_so_o_trecho_nao_repete() {
        assertEquals(emptyList<String>(), ClipParts.extract("https://exemplo.com/11987654321"))
    }

    @Test
    fun editor_insere_no_cursor_e_nao_corta_emoji() {
        val b = TextEditBuffer("oi 😀")
        b.cursor = 4
        assertEquals(3, b.cursor)
        b.insert("e")
        b.accent()
        assertEquals("oi é😀", b.text)
        b.cursor = b.text.length
        b.backspace()
        assertEquals("oi é", b.text)
        b.cursor = 0
        b.backspace()
        assertEquals("oi é", b.text)
    }
}
