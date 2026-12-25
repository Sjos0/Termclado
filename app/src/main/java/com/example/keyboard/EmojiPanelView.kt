package com.example.keyboard

import android.content.Context
import android.graphics.Color
import android.graphics.Paint
import android.os.SystemClock
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.GridView
import android.widget.LinearLayout
import android.widget.TextView
import com.example.TapGate
import com.example.onTap

/**
 * Painel com o conjunto completo de emojis (assets/emoji_all.tsv), por categoria.
 * Toque simples insere. A grade reaproveita as células, então milhares de emojis não pesam.
 */
class EmojiPanelView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : LinearLayout(context, attrs) {

    var onEmoji: ((String) -> Unit)? = null
    var onBack: (() -> Unit)? = null
    var onDelete: (() -> Unit)? = null

    private val density = resources.displayMetrics.density
    private fun dp(v: Int) = (v * density).toInt()

    /** Só entram os emojis que a fonte do aparelho sabe desenhar. */
    private val categories: List<Pair<String, List<String>>> by lazy {
        val paint = Paint()
        context.assets.open("emoji_all.tsv").bufferedReader().readLines().map { line ->
            val (icon, list) = line.split('\t')
            icon to list.split(' ').filter { paint.hasGlyph(it) }
        }
    }
    private var items: List<String> = emptyList()
    private var built = false
    private var openedAt = 0L
    private val tabs = ArrayList<TextView>()

    private val adapter = object : BaseAdapter() {
        override fun getCount() = items.size
        override fun getItem(position: Int) = items[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val cell = convertView as? TextView ?: TextView(context).apply {
                textSize = 26f
                gravity = Gravity.CENTER
                setTextColor(Color.WHITE)
                layoutParams = android.widget.AbsListView.LayoutParams(LayoutParams.MATCH_PARENT, dp(46))
            }
            cell.text = items[position]
            return cell
        }
    }

    private val grid = GridView(context).apply {
        numColumns = 8
        adapter = this@EmojiPanelView.adapter
        setOnItemClickListener { _, _, position, _ ->
            if (ready() && TapGate.shared.accept(SystemClock.uptimeMillis())) onEmoji?.invoke(items[position])
        }
    }

    init {
        orientation = VERTICAL
        setBackgroundColor(Color.parseColor("#263238"))
    }

    /** Trava curta ao abrir: o toque fantasma na tecla de emoji não insere um emoji sem querer. */
    fun arm() {
        openedAt = SystemClock.uptimeMillis()
        build()
    }

    private fun ready() = SystemClock.uptimeMillis() - openedAt >= OPEN_LOCK_MS

    private fun button(label: String, description: String, click: () -> Unit) = TextView(context).apply {
        text = label
        contentDescription = description
        setTextColor(Color.parseColor("#D9DBDC"))
        textSize = 16f
        gravity = Gravity.CENTER
        layoutParams = LayoutParams(0, LayoutParams.MATCH_PARENT, 1f)
        onTap { if (ready()) click() }
    }

    private fun build() {
        if (built) return
        built = true
        val bar = LinearLayout(context).apply { layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(40)) }
        bar.addView(button("ABC", "Voltar às letras") { onBack?.invoke() })
        categories.forEachIndexed { i, (icon, _) ->
            val tab = button(icon, "Categoria $icon") { select(i) }
            tabs.add(tab)
            bar.addView(tab)
        }
        bar.addView(button("⌫", "Apagar") { onDelete?.invoke() })
        addView(grid, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        addView(bar)
        select(0)
    }

    private fun select(index: Int) {
        items = categories[index].second
        adapter.notifyDataSetChanged()
        grid.setSelection(0)
        tabs.forEachIndexed { i, t -> t.alpha = if (i == index) 1f else 0.45f }
    }

    fun applyPalette(p: KeyboardTheme.Palette) {
        setBackgroundColor(p.background)
    }

    private companion object {
        const val OPEN_LOCK_MS = 300L
    }
}
