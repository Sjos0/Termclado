package com.example

import com.example.keyboard.AccentCycle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AccentCycleTest {
    @Test
    fun percorre_e_volta_a_letra_simples() {
        var c = 'e'
        val vistos = (1..5).map { c = AccentCycle.next(c)!!; c }.joinToString("")
        assertEquals("éêèëe", vistos)
    }

    @Test
    fun mantem_maiuscula() {
        assertEquals('É', AccentCycle.next('E'))
        assertEquals('Ç', AccentCycle.next('C'))
    }

    @Test
    fun letra_sem_acento_nao_muda() {
        assertNull(AccentCycle.next('t'))
        assertNull(AccentCycle.next('S'))
    }
}
