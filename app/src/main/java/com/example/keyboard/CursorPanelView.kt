package com.example.keyboard

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import androidx.core.content.ContextCompat
import com.example.R
import com.example.TapGate

/** Painel de edição no lugar das teclas: setas à esquerda, ações de texto à direita. */
class CursorPanelView(context: Context) : View(context) {

    enum class Key(val label: String = "", val icon: Int = 0, val description: String = label) {
        UP(icon = R.drawable.ic_kb_up, description = "Cima"),
        LEFT(icon = R.drawable.ic_kb_left, description = "Esquerda"),
        SELECT(icon = R.drawable.ic_kb_select, description = "Selecionar"),
        RIGHT(icon = R.drawable.ic_kb_right, description = "Direita"),
        DOWN(icon = R.drawable.ic_kb_down, description = "Baixo"),
        START(icon = R.drawable.ic_kb_start, description = "Início do texto"),
        END(icon = R.drawable.ic_kb_end, description = "Fim do texto"),
        SELECT_ALL("Selecionar tudo"), COPY("Copiar"), PASTE("Colar"), CUT("Recortar"),
        DELETE(icon = R.drawable.ic_kb_backspace, description = "Apagar")
    }

    var onKey: ((Key) -> Unit)? = null

    var selecting = false
        set(value) {
            field = value
            invalidate()
        }

    /** No terminal só as setas, colar e apagar funcionam. */
    var terminal = false
        set(value) {
            field = value
            invalidate()
        }

    private val density = resources.displayMetrics.density
    private val rects = LinkedHashMap<Key, RectF>()
    private val icons = Key.values().filter { it.icon != 0 }
        .associateWith { ContextCompat.getDrawable(context, it.icon)!!.mutate() }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private var palette = KeyboardTheme.get(0)
    private var pressed: Key? = null
    private var openedAt = 0L

    fun arm() {
        openedAt = SystemClock.uptimeMillis()
        pressed = null
        invalidate()
    }

    fun applyPalette(p: KeyboardTheme.Palette) {
        palette = p
        invalidate()
    }

    private fun enabled(k: Key) =
        !terminal || k !in setOf(Key.SELECT, Key.SELECT_ALL, Key.COPY, Key.CUT)

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val gap = 6f * density
        val leftWidth = (w - gap * 3) * 2f / 3f
        val rightX = gap * 2 + leftWidth
        rects.clear()
        // linhas da esquerda: cima, meio (mais alta), baixo, início/fim
        val unit = (h - gap * 5) / 4.4f
        var y = gap
        fun row(height: Float, vararg keys: Key) {
            val cell = (leftWidth - gap * (keys.size - 1)) / keys.size
            keys.forEachIndexed { i, k ->
                val x = gap + i * (cell + gap)
                rects[k] = RectF(x, y, x + cell, y + height)
            }
            y += height + gap
        }
        row(unit, Key.UP)
        row(unit * 1.4f, Key.LEFT, Key.SELECT, Key.RIGHT)
        row(unit, Key.DOWN)
        row(unit, Key.START, Key.END)
        val right = listOf(Key.SELECT_ALL, Key.COPY, Key.PASTE, Key.CUT, Key.DELETE)
        val cell = (h - gap * 6) / right.size
        right.forEachIndexed { i, k ->
            val top = gap + i * (cell + gap)
            rects[k] = RectF(rightX, top, w - gap, top + cell)
        }
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(palette.background)
        for ((key, r) in rects) {
            val active = key == Key.SELECT && selecting
            fill.color = when {
                active -> palette.actionKey
                key == pressed -> palette.pressedKey
                else -> palette.key
            }
            canvas.drawRoundRect(r, 10f * density, 10f * density, fill)
            val alpha = if (enabled(key)) 255 else 80
            val icon = icons[key]
            if (icon != null) {
                val half = (13f * density).toInt()
                icon.setTint(palette.text)
                icon.alpha = alpha
                icon.setBounds(r.centerX().toInt() - half, r.centerY().toInt() - half,
                    r.centerX().toInt() + half, r.centerY().toInt() + half)
                icon.draw(canvas)
            } else {
                text.color = palette.text
                text.alpha = alpha
                text.textSize = 14f * density
                canvas.drawText(key.label, r.centerX(), r.centerY() - (text.descent() + text.ascent()) / 2f, text)
            }
        }
    }

    private fun hit(x: Float, y: Float) = rects.entries.firstOrNull { it.value.contains(x, y) }?.key

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val now = SystemClock.uptimeMillis()
                val k = hit(event.x, event.y)
                pressed = if (k != null && enabled(k) && now - openedAt >= 300L && TapGate.shared.accept(now)) k else null
            }
            MotionEvent.ACTION_UP -> {
                val k = pressed
                pressed = null
                if (k != null && hit(event.x, event.y) == k) onKey?.invoke(k)
            }
            MotionEvent.ACTION_CANCEL -> pressed = null
        }
        invalidate()
        return true
    }
}
