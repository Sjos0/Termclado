package com.example.keyboard

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import com.example.TapGate
import com.example.keyboard.CandidateView.ToolbarAction

/** Painel no lugar das teclas: ícones redondos das ferramentas que não estão na barra. */
class ToolsPanelView(context: Context, private val bar: CandidateView) : View(context) {

    var onTool: ((ToolbarAction) -> Unit)? = null
    var onToolDrag: ((ToolbarAction, Float, Float, DragPhase) -> Unit)? = null

    private val density = resources.displayMetrics.density
    private val circle = Paint(Paint.ANTI_ALIAS_FLAG)
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private var palette = KeyboardTheme.get(0)

    private var pressed: ToolbarAction? = null
    private var dragging = false
    private var downX = 0f
    private var downY = 0f
    private var openedAt = 0L

    private val items: List<ToolbarAction>
        get() {
            val pinned = bar.getToolbarOrder()
            val free = CandidateView.TOOL_ACTIONS.filter { it !in pinned }.toMutableList()
            val i = free.indexOf(ToolbarAction.UNDO)
            if (bar.redoVisible && i >= 0) free.add(i + 1, ToolbarAction.REDO)
            return free
        }

    /** Trava curta ao abrir, contra o toque fantasma logo depois da grade. */
    fun arm() {
        openedAt = SystemClock.uptimeMillis()
        invalidate()
    }

    fun applyPalette(p: KeyboardTheme.Palette) {
        palette = p
        invalidate()
    }

    private fun name(a: ToolbarAction) = when (a) {
        ToolbarAction.CURSOR -> "Cursor"
        ToolbarAction.CLIPBOARD -> "Colar"
        ToolbarAction.TRANSLATE -> "Traduzir"
        ToolbarAction.SETTINGS -> "Ajustes"
        ToolbarAction.UNDO -> "Desfazer"
        ToolbarAction.REDO -> "Refazer"
        ToolbarAction.THEME -> "Tema"
        ToolbarAction.SHARE -> "Enviar"
        else -> ""
    }

    private fun cellWidth() = width / 4f
    private fun cellHeight() = (height - 28f * density) / 2f

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(palette.background)
        label.color = palette.text
        val radius = 28f * density
        items.forEachIndexed { i, a ->
            val cx = (i % 4 + 0.5f) * cellWidth()
            val cy = (i / 4) * cellHeight() + cellHeight() / 2f - 8f * density
            circle.color = if (a == pressed) palette.pressedKey else palette.key
            canvas.drawCircle(cx, cy, radius, circle)
            bar.iconFor(a)?.let {
                val half = (12f * density).toInt()
                it.setBounds(cx.toInt() - half, cy.toInt() - half, cx.toInt() + half, cy.toInt() + half)
                it.draw(canvas)
            }
            label.textSize = 13f * density
            canvas.drawText(name(a), cx, cy + radius + 18f * density, label)
        }
        label.textSize = 12f * density
        label.alpha = 150
        canvas.drawText("Arraste para a barra (até 4)", width / 2f, height - 10f * density, label)
        label.alpha = 255
    }

    private fun hit(x: Float, y: Float): ToolbarAction? {
        if (y >= cellHeight() * 2 || x < 0 || x >= width || y < 0) return null
        return items.getOrNull((y / cellHeight()).toInt() * 4 + (x / cellWidth()).toInt())
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val now = SystemClock.uptimeMillis()
                downX = event.x
                downY = event.y
                dragging = false
                val h = hit(event.x, event.y)
                pressed = if (h != null && now - openedAt >= OPEN_LOCK_MS && TapGate.shared.accept(now)) h else null
            }
            MotionEvent.ACTION_MOVE -> {
                val a = pressed ?: return true
                val slop = ViewConfiguration.get(context).scaledTouchSlop * 2
                if (!dragging && a != ToolbarAction.REDO && kotlin.math.hypot(event.x - downX, event.y - downY) > slop) dragging = true
                if (dragging) onToolDrag?.invoke(a, event.rawX, event.rawY, DragPhase.MOVE)
            }
            MotionEvent.ACTION_UP -> {
                val a = pressed
                pressed = null
                if (a != null) {
                    if (dragging) onToolDrag?.invoke(a, event.rawX, event.rawY, DragPhase.DROP)
                    else if (hit(event.x, event.y) == a) onTool?.invoke(a)
                }
                dragging = false
            }
            MotionEvent.ACTION_CANCEL -> {
                pressed?.let { if (dragging) onToolDrag?.invoke(it, event.rawX, event.rawY, DragPhase.CANCEL) }
                pressed = null
                dragging = false
            }
        }
        invalidate()
        return true
    }

    private companion object {
        const val OPEN_LOCK_MS = 300L
    }
}
