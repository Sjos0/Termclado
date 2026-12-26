package com.example

import com.example.keyboard.ToolbarLayout
import org.junit.Assert.assertEquals
import org.junit.Test

class ToolbarLayoutTest {
    private val cheia = listOf("a", "b", "c", "d")

    @Test
    fun barra_cheia_troca_a_ferramenta_do_alvo() {
        assertEquals(listOf("a", "x", "c", "d"), ToolbarLayout.pin(cheia, "x", 1))
    }

    @Test
    fun barra_com_vaga_insere() {
        assertEquals(listOf("a", "x", "b"), ToolbarLayout.pin(listOf("a", "b"), "x", 1))
        assertEquals(listOf("x"), ToolbarLayout.pin(emptyList<String>(), "x", 3))
    }

    @Test
    fun reordena_sem_duplicar() {
        assertEquals(listOf("d", "a", "b", "c"), ToolbarLayout.pin(cheia, "d", 0))
    }

    @Test
    fun remove_da_barra() {
        assertEquals(listOf("a", "c", "d"), ToolbarLayout.unpin(cheia, "b"))
    }
}
