package com.example

import android.content.Context
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import androidx.test.core.app.ApplicationProvider
import com.example.keyboard.Clip
import com.example.keyboard.ClipStore
import com.example.keyboard.ClipboardPanelView
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ClipboardPanelTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    /** O relógio simulado recomeça a cada teste, mas a trava global não: cada um parte mais à frente. */
    @Before
    fun isolar() {
        horas += 1
        ShadowSystemClock.advanceBy(java.time.Duration.ofHours(horas))
    }

    private companion object {
        var horas = 0L
    }

    private fun avancar(ms: Long) = ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(ms))

    private fun View.all(): List<View> =
        listOf(this) + ((this as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { g.getChildAt(it).all() } } ?: emptyList())

    private fun View.tap(tag: String) {
        avancar(100)
        all().first { it.tag == tag }.performClick()
    }

    private fun panel(vararg texts: String) = ClipboardPanelView(context).also { p ->
        p.arm()
        p.show(texts.mapIndexed { i, t -> Clip(i + 1L, t, 0) }, true)
        avancar(400)
    }

    @Test
    fun duas_por_linha_e_a_sozinha_ocupa_tudo() {
        val p = panel("a", "b", "c")
        val linhas = p.all().filter { it.tag == "clip:1" || it.tag == "clip:3" }.map { it.parent as ViewGroup }
        assertEquals(2, linhas[0].childCount)
        assertEquals(1, linhas[1].childCount)
    }

    @Test
    fun toque_duplo_cola_uma_vez_so() {
        val p = panel("a")
        val colados = ArrayList<String>()
        p.onPaste = { colados.add(it.text) }
        p.tap("clip:1")
        avancar(30)
        p.all().first { it.tag == "clip:1" }.performClick()
        assertEquals(listOf("a"), colados)
    }

    @Test
    fun toque_logo_ao_abrir_e_ignorado() {
        val p = ClipboardPanelView(context)
        var colou: Clip? = null
        p.onPaste = { colou = it }
        p.arm()
        p.show(listOf(Clip(1, "a", 0)), true)
        p.tap("clip:1")
        assertNull(colou)
    }

    @Test
    fun menu_fixa_e_selecao_apaga_varios() {
        val p = panel("a", "b", "c")
        var fixado = 0L
        var apagados = emptySet<Long>()
        p.onPin = { fixado = it }
        p.onDelete = { apagados = it }
        p.tap("menu:2")
        p.tap("pin")
        assertEquals(2L, fixado)
        p.tap("menu:1")
        p.tap("select")
        p.tap("clip:3")
        p.tap("deleteSelected")
        assertEquals(setOf(1L, 3L), apagados)
    }

    @Test
    fun trecho_cola_so_a_parte() {
        val p = panel("fale com ana@exemplo.com hoje")
        var colado = ""
        p.onPastePart = { colado = it }
        p.tap("part:ana@exemplo.com")
        assertEquals("ana@exemplo.com", colado)
    }

    @Test
    fun historico_persiste_expira_e_apaga_imagem_orfa() {
        var agora = 1_000_000_000L
        val a = ClipStore(context) { agora }
        File(a.images, "x.png").writeText("x")
        a.add("Imagem", agora, "x.png")
        a.add("texto", agora)
        assertEquals(2, ClipStore(context) { agora }.list().size)
        agora += 25 * 60 * 60 * 1000L
        assertTrue(ClipStore(context) { agora }.list().isEmpty())
        assertTrue(!File(a.images, "x.png").exists())
    }
}
