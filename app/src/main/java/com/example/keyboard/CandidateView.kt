package com.example.keyboard

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.text.TextPaint
import android.text.TextUtils
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.DrawableCompat
import com.example.R
import com.example.TapGate

/**
 * Barra superior do teclado, no layout da referência do Gboard:
 *
 *   [grade]   [ sugestões / pílula de captura ]   (mic)
 *
 * - Esquerda (grade): toque abre/fecha a linha de ferramentas; toque longo abre o menu.
 * - Centro: sugestões quando há palavra em digitação; pílula de captura de tela quando há uma recente;
 *   previsões da próxima palavra no resto do tempo.
 * - Direita: microfone num círculo.
 * - Linha de ferramentas (só depois do toque na grade): cursor, área de transferência, tradução, ajustes.
 *
 * A barra NUNCA troca de layout sozinha. Antes, ao terminar uma palavra, os ícones de ajustes e
 * tradução surgiam sob o dedo e abriam o app. Agora eles só existem dentro da linha de ferramentas.
 */
class CandidateView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    enum class ToolbarAction { MENU, CURSOR, CLIPBOARD, TRANSLATE, SETTINGS, MIC, UNDO, THEME, SHARE, REDO }

    var onSuggestionClickListener: ((String) -> Unit)? = null
    var onToolbarActionClickListener: ((ToolbarAction) -> Unit)? = null
    var onToolbarOrderChanged: ((List<ToolbarAction>) -> Unit)? = null
    /** Toque na grade: abre ou fecha o painel de ferramentas. */
    var onGridClick: (() -> Unit)? = null
    var onToolDrag: ((ToolbarAction, Float, Float, DragPhase) -> Unit)? = null
    /** Toque na pílula de captura de tela. */
    var onScreenshotClick: (() -> Unit)? = null

    /** Quando true, a grade desenha X e o toque fecha o painel aberto. */
    var menuOpen: Boolean = false
        set(value) {
            field = value
            invalidate()
        }

    /** Linha de ferramentas aberta (cursor, área de transferência, tradução, ajustes). */
    var toolsOpen: Boolean = false
        private set

    private var suggestions: List<String> = emptyList()
    private var composing = false
    private var screenshotLabel: String? = null
    private var screenshotThumb: Bitmap? = null
    // #44: rótulo da sugestão de autopreenchimento (null = nenhuma)
    private var autofillLabel: String? = null
    var onAutofillClick: (() -> Unit)? = null
    var onPillDismiss: (() -> Unit)? = null

    /** Refazer surge ao lado do Desfazer só quando há o que refazer. */
    var redoVisible = false
        set(value) {
            if (field != value) {
                field = value
                calculateLayout()
                invalidate()
            }
        }

    /** Painel do cursor: a barra fica só com o X e o microfone. */
    var bare = false
        set(value) {
            field = value
            calculateLayout()
            invalidate()
        }

    private val dismissRect = RectF()
    private var showingTools = false
    private var toolsShownMs = 0L

    private fun shownTools(): List<ToolbarAction> {
        val i = toolActions.indexOf(ToolbarAction.UNDO)
        if (!redoVisible || i < 0) return toolActions
        return toolActions.toMutableList().apply { add(i + 1, ToolbarAction.REDO) }
    }

    fun setAutofillPill(label: String?) {
        autofillLabel = label
        calculateLayout()
        invalidate()
    }

    private var toolActions: List<ToolbarAction> = parseOrder(KeyboardPreferences.DEFAULT_TOOLBAR_ORDER)

    // ---- Geometria (dp, medida na referência do Gboard a 2 px/dp) ----
    private val barHeightDp = 43f
    // Os 6 ícones (grade, 4 ferramentas, microfone) ficam igualmente espaçados, como no Gboard:
    // centro da grade a 22,5 dp da esquerda e do microfone a 23,9 dp da direita.
    private val leftCenterDp = 22.5f
    private val rightCenterDp = 23.9f
    private val micDiameterDp = 34f
    private val gridBoxDp = 25f
    private val micBoxDp = 23.5f
    private val toolBoxDp = 24f
    private val pillWidthDp = 151f
    private val pillHeightDp = 34f
    private val dividerHeightDp = 20f
    private val sideSlotDp = 45f

    // ---- Estado de toque ----
    private enum class Hit { NONE, GRID, MIC, PILL, DISMISS, SUGGESTION, TOOL }

    private var pressedHit = Hit.NONE
    private var pressedIndex = -1
    private var downTime = 0L
    private var downX = 0f
    private var downY = 0f
    private var dragging: ToolbarAction? = null
    private var lastSuggestionMs = -SUGGESTION_LOCK_MS

    private val gridRect = RectF()
    private val micRect = RectF()
    private val pillRect = RectF()
    private val suggestionRects = ArrayList<RectF>(3)
    private val toolRects = ArrayList<RectF>(4)

    // ---- Cores (paleta da referência; applyPalette pode sobrescrever) ----
    private var bgColor = Color.parseColor("#263238")
    private var iconTint = Color.parseColor("#C6C9CB")
    private val textColor = Color.parseColor("#D9DBDC")
    private val micBgColor = Color.parseColor("#404A50")
    private val pillBgColor = Color.parseColor("#3B464C")
    private val dividerColor = Color.parseColor("#404A50")
    private val pressColor = Color.parseColor("#404A50")

    private val bgPaint = Paint().apply { color = bgColor }
    private val dividerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = dividerColor; strokeWidth = 1f }
    private val pressPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = pressColor; style = Paint.Style.FILL }
    private val micPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = micBgColor; style = Paint.Style.FILL }
    private val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = pillBgColor; style = Paint.Style.FILL }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = textColor
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
    }
    private val pillTextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
    }
    private val thumbPath = Path()

    private val iconMap: MutableMap<ToolbarAction, Drawable?> = mutableMapOf()
    private var gridIcon: Drawable? = null
    private var closeIcon: Drawable? = null

    init {
        reloadIcons()
    }

    private fun reloadIcons() {
        gridIcon = loadTinted(R.drawable.ic_kb_grid)
        closeIcon = loadTinted(R.drawable.ic_close_24)
        iconMap[ToolbarAction.CURSOR] = loadTinted(R.drawable.ic_kb_cursor)
        iconMap[ToolbarAction.CLIPBOARD] = loadTinted(R.drawable.ic_kb_clipboard)
        iconMap[ToolbarAction.TRANSLATE] = loadTinted(R.drawable.ic_kb_translate)
        iconMap[ToolbarAction.SETTINGS] = loadTinted(R.drawable.ic_kb_settings)
        iconMap[ToolbarAction.MIC] = loadTinted(R.drawable.ic_kb_mic)
        iconMap[ToolbarAction.UNDO] = loadTinted(R.drawable.ic_kb_undo)
        iconMap[ToolbarAction.THEME] = loadTinted(R.drawable.ic_kb_palette)
        iconMap[ToolbarAction.SHARE] = loadTinted(R.drawable.ic_kb_share)
        iconMap[ToolbarAction.REDO] = loadTinted(R.drawable.ic_kb_redo)
    }

    private fun loadTinted(resId: Int): Drawable? {
        val raw = ContextCompat.getDrawable(context, resId) ?: return null
        val d = DrawableCompat.wrap(raw.mutate())
        DrawableCompat.setTint(d, iconTint)
        return d
    }

    // ---- API pública usada pelo serviço ----

    fun setToolbarOrder(order: List<ToolbarAction>) {
        toolActions = order.filter { it in TOOL_ACTIONS }.distinct().take(ToolbarLayout.MAX)
        calculateLayout()
        invalidate()
    }

    fun getToolbarOrder(): List<ToolbarAction> = toolActions

    /** Ícone de uma ferramenta, usado também pelo painel e pelo arraste. */
    fun iconFor(action: ToolbarAction): Drawable? = iconMap[action]

    /** Posição da barra (0..3) mais próxima de [x], em coordenadas desta view. */
    fun slotAt(x: Float): Int =
        (0 until ToolbarLayout.MAX).minByOrNull { kotlin.math.abs(slotCenter(it + 1) - x) } ?: 0

    fun applyPalette(p: KeyboardTheme.Palette) {
        bgColor = p.candidateBg
        bgPaint.color = bgColor
        iconTint = p.candidateIcon
        reloadIcons()
        invalidate()
    }

    /**
     * Sugestões do centro. [composing] = true quando há palavra em digitação (sugestões de completar);
     * false quando não há (previsões da próxima palavra, ou pílula de captura).
     */
    fun setSuggestions(list: List<String>, composing: Boolean = true) {
        suggestions = list.take(4)
        this.composing = composing
        calculateLayout()
        invalidate()
    }

    /** Pílula de captura de tela (null = sem captura recente). A pílula só aparece sem palavra em digitação. */
    fun setScreenshot(label: String?, thumb: Bitmap?) {
        screenshotLabel = label
        screenshotThumb = thumb
        calculateLayout()
        invalidate()
    }

    fun setToolsOpen(open: Boolean) {
        if (toolsOpen == open) return
        toolsOpen = open
        calculateLayout()
        invalidate()
    }

    // ---- Layout ----

    private val density get() = resources.displayMetrics.density

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val height = (barHeightDp * density).toInt()
        setMeasuredDimension(width, height)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        calculateLayout()
    }

    /** Centro x (px) do ícone de índice 0..5: grade, 4 ferramentas, microfone. */
    private fun slotCenter(i: Int): Float {
        val d = density
        val left = leftCenterDp * d
        val right = width - rightCenterDp * d
        return left + i * (right - left) / 5f
    }

    private fun calculateLayout() {
        val d = density
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val step = (slotCenter(5) - slotCenter(0)) / 5f
        gridRect.set(0f, 0f, slotCenter(0) + step / 2f, h)
        val micR = micDiameterDp * d / 2f
        micRect.set(slotCenter(5) - micR, h / 2f - micR, slotCenter(5) + micR, h / 2f + micR)

        val left = sideSlotDp * d
        val right = w - sideSlotDp * d
        suggestionRects.clear()
        toolRects.clear()
        pillRect.setEmpty()

        dismissRect.setEmpty()
        val pill = !toolsOpen && !composing && (autofillLabel != null || screenshotLabel != null)
        val tools = !bare && !pill && (toolsOpen || !composing)
        if (tools && !showingTools) toolsShownMs = SystemClock.uptimeMillis()
        showingTools = tools
        if (bare) return

        if (tools) {
            val shown = shownTools()
            val divisions = maxOf(ToolbarLayout.MAX, shown.size) + 1
            val gap = (slotCenter(5) - slotCenter(0)) / divisions
            for (i in shown.indices) {
                val cx = slotCenter(0) + gap * (i + 1)
                toolRects.add(RectF(cx - gap / 2f, 0f, cx + gap / 2f, h))
            }
            return
        }

        if (pill) {
            val pw = pillWidthDp * d
            val ph = pillHeightDp * d
            pillRect.set(w / 2f - pw / 2f, h / 2f - ph / 2f, w / 2f + pw / 2f, h / 2f + ph / 2f)
            dismissRect.set(pillRect.right + 4f * d, 0f, pillRect.right + 44f * d, h)
            return
        }

        val count = suggestions.size
        if (count > 0) {
            val slot = (right - left) / count
            for (i in 0 until count) {
                suggestionRects.add(RectF(left + i * slot, 0f, left + (i + 1) * slot, h))
            }
        }
    }

    // ---- Desenho ----

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val d = density
        val w = width.toFloat()
        val h = height.toFloat()
        canvas.drawRect(0f, 0f, w, h, bgPaint)

        // Grade (ou X quando um painel está aberto)
        val gridPressed = pressedHit == Hit.GRID
        if (gridPressed) canvas.drawCircle(slotCenter(0), h / 2f, 17f * d, pressPaint)
        drawIconAt(canvas, if (menuOpen) closeIcon else gridIcon, slotCenter(0), h / 2f, gridBoxDp * d)

        // Microfone num círculo
        canvas.drawCircle(micRect.centerX(), micRect.centerY(), micRect.width() / 2f, micPaint)
        if (pressedHit == Hit.MIC) canvas.drawCircle(micRect.centerX(), micRect.centerY(), micRect.width() / 2f, pressPaint)
        drawIconAt(canvas, iconMap[ToolbarAction.MIC], micRect.centerX(), micRect.centerY(), micBoxDp * d)

        if (showingTools) {
            val shown = shownTools()
            for (i in toolRects.indices) {
                val r = toolRects[i]
                if (pressedHit == Hit.TOOL && pressedIndex == i) {
                    canvas.drawCircle(r.centerX(), h / 2f, 17f * d, pressPaint)
                }
                drawIconAt(canvas, iconMap[shown[i]], r.centerX(), h / 2f, toolBoxDp * d)
            }
            return
        }

        if (!composing && pillRect.width() > 0f) {
            drawPill(canvas, d)
            if (pressedHit == Hit.DISMISS) canvas.drawCircle(dismissRect.centerX(), h / 2f, 17f * d, pressPaint)
            drawIconAt(canvas, closeIcon, dismissRect.centerX(), h / 2f, 18f * d)
            return
        }

        textPaint.textSize = 16f * resources.displayMetrics.scaledDensity
        for (i in suggestionRects.indices) {
            val r = suggestionRects[i]
            if (pressedHit == Hit.SUGGESTION && pressedIndex == i) {
                canvas.drawRoundRect(RectF(r.left + 4f * d, 3f * d, r.right - 4f * d, h - 3f * d), 15f * d, 15f * d, pressPaint)
            }
            // Palavra longa: reduz a fonte só desta sugestão até caber no slot (sem cortar nem sobrepor)
            val word = suggestions[i]
            textPaint.textSize = TextFit.fitSize(16f * resources.displayMetrics.scaledDensity,
                10f * resources.displayMetrics.scaledDensity, r.width() - 12f * d) { size ->
                textPaint.textSize = size
                textPaint.measureText(word)
            }
            val y = r.centerY() - (textPaint.descent() + textPaint.ascent()) / 2f
            canvas.drawText(word, r.centerX(), y, textPaint)
            if (i < suggestionRects.size - 1) {
                val x = r.right
                val half = dividerHeightDp * d / 2f
                canvas.drawLine(x, h / 2f - half, x, h / 2f + half, dividerPaint)
            }
        }
    }

    private fun drawPill(canvas: Canvas, d: Float) {
        val r = pillRect
        canvas.drawRoundRect(r, r.height() / 2f, r.height() / 2f, pillPaint)
        if (pressedHit == Hit.PILL) {
            canvas.drawRoundRect(r, r.height() / 2f, r.height() / 2f, pressPaint)
        }
        val thumbSize = 22f * d
        val thumbLeft = r.left + 4f * d
        val thumbTop = r.centerY() - thumbSize / 2f
        val thumb = if (autofillLabel == null) screenshotThumb else null
        if (thumb != null) {
            thumbPath.reset()
            thumbPath.addRoundRect(
                RectF(thumbLeft, thumbTop, thumbLeft + thumbSize, thumbTop + thumbSize),
                4f * d, 4f * d, Path.Direction.CW
            )
            canvas.save()
            canvas.clipPath(thumbPath)
            canvas.drawBitmap(thumb, null, RectF(thumbLeft, thumbTop, thumbLeft + thumbSize, thumbTop + thumbSize), null)
            canvas.restore()
        }
        val label = autofillLabel ?: screenshotLabel ?: return
        pillTextPaint.textSize = 14f * resources.displayMetrics.scaledDensity
        val textLeft = thumbLeft + thumbSize + 6f * d
        val maxW = (r.right - 8f * d) - textLeft
        val fitted = TextUtils.ellipsize(label, pillTextPaint, maxW, TextUtils.TruncateAt.END).toString()
        val y = r.centerY() - (pillTextPaint.descent() + pillTextPaint.ascent()) / 2f
        canvas.drawText(fitted, textLeft, y, pillTextPaint)
    }

    private fun drawIconAt(canvas: Canvas, d: Drawable?, cx: Float, cy: Float, sizePx: Float) {
        val dr = d ?: return
        val half = (sizePx / 2f).toInt()
        val left = (cx - half).toInt()
        val top = (cy - half).toInt()
        dr.setBounds(left, top, left + 2 * half, top + 2 * half)
        dr.draw(canvas)
    }

    // ---- Toque ----

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val x = event.x
        val y = event.y
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downTime = SystemClock.uptimeMillis()
                downX = x
                downY = y
                dragging = null
                var hit = hitTest(x, y)
                // Anti toque duplo: mesma janela global das teclas
                if (hit.first != Hit.NONE && !TapGate.shared.accept(downTime)) hit = Hit.NONE to -1
                // Depois de escolher uma palavra a barra muda sob o dedo: trava extra
                if (hit.first == Hit.SUGGESTION && downTime - lastSuggestionMs < SUGGESTION_LOCK_MS) hit = Hit.NONE to -1
                // Os ícones acabaram de surgir no lugar das sugestões: ignora o toque fantasma
                if (hit.first == Hit.TOOL && downTime - toolsShownMs < SUGGESTION_LOCK_MS) hit = Hit.NONE to -1
                pressedHit = hit.first
                pressedIndex = hit.second
                invalidate()
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                // Arraste começa só com o movimento, sem precisar segurar
                if (dragging == null && pressedHit == Hit.TOOL) {
                    val slop = ViewConfiguration.get(context).scaledTouchSlop * 2
                    if (kotlin.math.hypot(x - downX, y - downY) > slop) dragging = shownTools().getOrNull(pressedIndex)?.takeIf { toolsOpen && it != ToolbarAction.REDO }
                }
                dragging?.let { onToolDrag?.invoke(it, event.rawX, event.rawY, DragPhase.MOVE) }
                return true
            }

            MotionEvent.ACTION_UP -> {
                val drag = dragging
                if (drag != null) {
                    clearPress()
                    onToolDrag?.invoke(drag, event.rawX, event.rawY, DragPhase.DROP)
                    return true
                }
                val hit = hitTest(x, y)
                val fired = hit.first == pressedHit && hit.second == pressedIndex
                val index = pressedIndex
                val pressed = pressedHit
                clearPress()
                if (!fired) return true
                when (pressed) {
                    Hit.GRID -> onGridClick?.invoke()
                    Hit.MIC -> onToolbarActionClickListener?.invoke(ToolbarAction.MIC)
                    Hit.PILL -> if (autofillLabel != null) onAutofillClick?.invoke() else onScreenshotClick?.invoke()
                    Hit.SUGGESTION -> suggestions.getOrNull(index)?.let {
                        lastSuggestionMs = SystemClock.uptimeMillis()
                        onSuggestionClickListener?.invoke(it)
                    }
                    Hit.DISMISS -> onPillDismiss?.invoke()
                    Hit.TOOL -> shownTools().getOrNull(index)?.let { onToolbarActionClickListener?.invoke(it) }
                    Hit.NONE -> {}
                }
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                dragging?.let { onToolDrag?.invoke(it, event.rawX, event.rawY, DragPhase.CANCEL) }
                clearPress()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun clearPress() {
        pressedHit = Hit.NONE
        pressedIndex = -1
        dragging = null
        invalidate()
    }

    /** Diz o que está sob o ponto (x, y): região e índice. Só considera o que está visível. */
    private fun hitTest(x: Float, y: Float): Pair<Hit, Int> {
        if (gridRect.contains(x, y)) return Hit.GRID to -1
        if (x >= micRect.left - 6f * density) return Hit.MIC to -1
        for (i in toolRects.indices) if (toolRects[i].contains(x, y)) return Hit.TOOL to i
        if (dismissRect.contains(x, y)) return Hit.DISMISS to -1
        if (pillRect.width() > 0f && pillRect.contains(x, y)) return Hit.PILL to -1
        for (i in suggestionRects.indices) if (suggestionRects[i].contains(x, y)) return Hit.SUGGESTION to i
        return Hit.NONE to -1
    }

    companion object {
        private const val SUGGESTION_LOCK_MS = 350L
        val TOOL_ACTIONS = listOf(
            ToolbarAction.CURSOR, ToolbarAction.CLIPBOARD, ToolbarAction.TRANSLATE, ToolbarAction.SETTINGS,
            ToolbarAction.UNDO, ToolbarAction.THEME, ToolbarAction.SHARE
        )

        fun parseOrder(raw: String): List<ToolbarAction> {
            val parsed = raw.split(',')
                .mapNotNull { name -> runCatching { ToolbarAction.valueOf(name.trim()) }.getOrNull() }
                .filter { it in TOOL_ACTIONS }
                .distinct()
            return parsed.take(ToolbarLayout.MAX)
        }

        fun serializeOrder(order: List<ToolbarAction>): String =
            order.filter { it in TOOL_ACTIONS }.joinToString(",") { it.name }
    }
}
