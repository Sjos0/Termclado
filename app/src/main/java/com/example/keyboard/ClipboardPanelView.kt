package com.example.keyboard

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.example.R
import com.example.onTap
import java.io.File

/** Histórico de cópias no lugar das teclas: duas caixas por linha, sem buracos. */
class ClipboardPanelView(context: Context) : FrameLayout(context) {

    var onPaste: ((Clip) -> Unit)? = null
    var onPastePart: ((String) -> Unit)? = null
    var onPin: ((Long) -> Unit)? = null
    var onEdit: ((Long) -> Unit)? = null
    var onDelete: ((Set<Long>) -> Unit)? = null
    var onToggle: (() -> Unit)? = null
    var imagesDir: File? = null

    private val density = resources.displayMetrics.density
    private fun dp(v: Int) = (v * density).toInt()
    private var palette = KeyboardTheme.get(0)
    private var clips: List<Clip> = emptyList()
    private var enabledHistory = true
    private var openedAt = 0L
    private var menuFor: Long? = null
    private var selecting = false
    private val selected = LinkedHashSet<Long>()

    fun arm() {
        openedAt = SystemClock.uptimeMillis()
        menuFor = null
        selecting = false
        selected.clear()
        render()
    }

    fun show(list: List<Clip>, historyOn: Boolean) {
        clips = list
        enabledHistory = historyOn
        selected.retainAll(list.map { it.id }.toSet())
        render()
    }

    fun applyPalette(p: KeyboardTheme.Palette) {
        palette = p
        render()
    }

    private fun ready() = SystemClock.uptimeMillis() - openedAt >= OPEN_LOCK_MS

    private fun box(color: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = 10f * density
    }

    private fun label(value: String, size: Float = 14f) = TextView(context).apply {
        text = value
        textSize = size
        setTextColor(palette.text)
    }

    private fun button(value: String, tagName: String, click: () -> Unit) = label(value).apply {
        tag = tagName
        gravity = Gravity.CENTER
        background = box(palette.key)
        setPadding(dp(12), 0, dp(12), 0)
        onTap { if (ready()) click() }
    }

    private fun render() {
        removeAllViews()
        setBackgroundColor(palette.background)
        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(6), dp(4), dp(6), dp(4))
        }
        addView(column, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        column.addView(header(), LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(34)))

        val rows = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        cells().chunked(2).forEach { pair ->
            val row = LinearLayout(context).apply { minimumHeight = dp(64) }
            pair.forEachIndexed { i, cell ->
                // um item sozinho na linha ocupa a largura toda
                val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
                if (i > 0) lp.leftMargin = dp(6)
                row.addView(cell, lp)
            }
            val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lp.topMargin = dp(6)
            rows.addView(row, lp)
        }
        if (clips.isEmpty()) {
            rows.addView(label(if (enabledHistory) "O que você copiar aparece aqui por 24 horas" else "Histórico desligado").apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(48), 0, 0)
            })
        }
        column.addView(ScrollView(context).apply { addView(rows) },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        menuFor?.let { id -> clips.firstOrNull { it.id == id }?.let { addView(menu(it)) } }
    }

    private fun header() = LinearLayout(context).apply {
        fun add(v: View, weight: Float) {
            val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, weight)
            lp.marginEnd = dp(4)
            addView(v, lp)
        }
        if (selecting) {
            add(button("Cancelar", "cancel") { selecting = false; selected.clear(); render() }, 1f)
            add(button("Apagar (${selected.size})", "deleteSelected") {
                val ids = selected.toSet()
                selecting = false
                selected.clear()
                if (ids.isNotEmpty()) onDelete?.invoke(ids) else render()
            }, 1f)
        } else {
            add(label("Área de transferência").apply { gravity = Gravity.CENTER_VERTICAL }, 2f)
            add(button(if (enabledHistory) "Desligar" else "Ativar", "toggle") { onToggle?.invoke() }, 1f)
        }
    }

    private fun cells(): List<View> = clips.flatMap { clip ->
        val parts = if (selecting || clip.image != null) emptyList() else ClipParts.extract(clip.text)
        listOf(card(clip)) + parts.map { part(it) }
    }

    private fun content(value: String) = label(value).apply {
        maxLines = 3
        ellipsize = TextUtils.TruncateAt.END
    }

    private fun card(clip: Clip): View = FrameLayout(context).apply {
        tag = "clip:${clip.id}"
        background = box(if (clip.id in selected) palette.actionKey else palette.key)
        val file = clip.image?.let { File(imagesDir, it) }
        if (file != null) {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, bounds)
            val options = BitmapFactory.Options().apply { inSampleSize = maxOf(1, bounds.outWidth / 300) }
            addView(ImageView(context).apply {
                setImageBitmap(BitmapFactory.decodeFile(file.path, options))
                scaleType = ImageView.ScaleType.CENTER_CROP
                contentDescription = "Imagem copiada"
            }, LayoutParams(LayoutParams.MATCH_PARENT, dp(80)))
        } else {
            addView(content((if (clip.pinned) "📌 " else "") + clip.text.take(300)).apply {
                setPadding(dp(10), dp(8), dp(30), dp(8))
            })
        }
        onTap {
            if (!ready()) return@onTap
            if (selecting) {
                if (!selected.remove(clip.id)) selected.add(clip.id)
                render()
            } else {
                onPaste?.invoke(clip)
            }
        }
        if (!selecting) {
            val dots = ImageView(context).apply {
                tag = "menu:${clip.id}"
                setImageResource(R.drawable.ic_kb_more)
                setColorFilter(palette.text)
                contentDescription = "Opções"
                setPadding(dp(8), dp(8), dp(8), dp(8))
                onTap { if (ready()) { menuFor = clip.id; render() } }
            }
            addView(dots, LayoutParams(dp(36), dp(36), Gravity.TOP or Gravity.END))
        }
    }

    private fun part(value: String): View = content(value).apply {
        tag = "part:$value"
        background = box(palette.specialKey)
        setPadding(dp(10), dp(8), dp(10), dp(8))
        onTap { if (ready()) onPastePart?.invoke(value) }
    }

    private fun menu(clip: Clip): View = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(palette.background)
        isClickable = true
        setPadding(dp(8), dp(6), dp(8), dp(6))
        fun add(value: String, tagName: String, click: () -> Unit) {
            val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
            lp.topMargin = dp(4)
            addView(button(value, tagName) { menuFor = null; click() }, lp)
        }
        add(if (clip.pinned) "Desafixar" else "Fixar", "pin") { onPin?.invoke(clip.id) }
        if (clip.image == null) add("Editar", "edit") { onEdit?.invoke(clip.id) }
        add("Apagar", "delete") { onDelete?.invoke(setOf(clip.id)) }
        add("Selecionar", "select") { selecting = true; selected.add(clip.id); render() }
        add("Cancelar", "close") { render() }
    }

    private companion object {
        const val OPEN_LOCK_MS = 300L
    }
}
