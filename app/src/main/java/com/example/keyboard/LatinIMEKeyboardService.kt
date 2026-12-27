package com.example.keyboard

import com.example.TapGate
import com.example.onTap

import com.example.UpdateNotifier
import android.inputmethodservice.InputMethodService
import android.text.InputType
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.LinearLayout
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
// import androidx.core.content.ContextCompat
import android.widget.Toast
import android.view.Gravity
import android.graphics.Color
import android.widget.TextView
import android.widget.FrameLayout
import android.os.Looper
import android.os.Handler
import android.content.pm.PackageManager
import android.Manifest
import android.os.Build
import android.os.Bundle
import android.util.Size
import android.view.inputmethod.InlineSuggestion
import android.view.inputmethod.InlineSuggestionsRequest
import android.view.inputmethod.InlineSuggestionsResponse
import android.widget.inline.InlinePresentationSpec
import androidx.annotation.RequiresApi
import android.content.ClipDescription
import androidx.core.view.inputmethod.InputContentInfoCompat
import androidx.core.view.inputmethod.InputConnectionCompat

class LatinIMEKeyboardService : InputMethodService(), KeyboardView.OnKeyboardActionListener {

    private data class AutoCorrectionRecord(
        val original: String,
        val corrected: String
    )

    private lateinit var prefs: KeyboardPreferences
    private var voiceHelper: VoiceInputHelper? = null
    private var transcribing = false
    private val voiceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var recordingOverlay: FrameLayout? = null
    private lateinit var contentFrame: FrameLayout
    private lateinit var toolsPanel: ToolsPanelView
    private lateinit var dragGhost: android.widget.ImageView
    private lateinit var emojiPanel: EmojiPanelView
    private var panelMode: PanelMode = PanelMode.KEYBOARD

    private enum class PanelMode { KEYBOARD, MORE, EMOJI, CURSOR, CLIPBOARD }

    private val history = EditHistory()
    private lateinit var clipStore: ClipStore
    private lateinit var clipPanel: ClipboardPanelView
    private lateinit var editorBar: LinearLayout
    private lateinit var editorText: android.widget.TextView
    private var editor: TextEditBuffer? = null
    private var editingId = 0L
    private var pillClip: Clip? = null
    private var shotThumb: android.graphics.Bitmap? = null
    private val clipListener = android.content.ClipboardManager.OnPrimaryClipChangedListener { captureClip() }
    private lateinit var cursorPanel: CursorPanelView

    private var amplitudeView: TextView? = null
    private var statusLabel: TextView? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private val amplitudeRunnable = object : Runnable {
        override fun run() {
            val amp = voiceHelper?.amplitude() ?: 0f
            amplitudeView?.let { v ->
                val scale = 1f + amp * 0.55f
                v.scaleX = scale
                v.scaleY = scale
                val alpha = (0.45f + amp * 0.55f).coerceIn(0.4f, 1f)
                v.alpha = alpha
            }
            if (voiceHelper?.isRecording == true) {
                mainHandler.postDelayed(this, 80L)
            }
        }
    }
    private lateinit var keyboardView: KeyboardView
    private lateinit var candidateView: CandidateView

    private val composingWord = StringBuilder()
    // #44: sugestão de autopreenchimento do sistema (API 30+), usada ao tocar na pílula
    private var pendingAutofill: InlineSuggestion? = null
    private val userDict get() = LearningStore.dictionary(this)
    private val personalBigrams get() = LearningStore.bigrams(this)
    // Seleção atual informada pelo editor (-1 = desconhecida), para o backspace apagar o intervalo
    private var selStart = -1
    private var selEnd = -1
    private var previousWord: String = ""
    private var lastAutoCorrection: AutoCorrectionRecord? = null

    private var lastShiftPressTime = 0L

    override fun onCreate() {
        super.onCreate()
        EmojiSuggestions.init(this)
        prefs = KeyboardPreferences(this)
        NativeEngine.init(this)
        clipStore = ClipStore(this)
        clipboard().addPrimaryClipChangedListener(clipListener)
    }

    override fun onCreateInputView(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(android.graphics.Color.parseColor("#263238"))
        }

        candidateView = CandidateView(this).apply {
            setToolbarOrder(CandidateView.parseOrder(prefs.toolbarOrder))
            onSuggestionClickListener = { chosen ->
                commitSuggestion(chosen)
            }
            onToolbarOrderChanged = { order ->
                prefs.toolbarOrder = CandidateView.serializeOrder(order)
            }
            onGridClick = { toggleMorePanel() }
            onToolDrag = { a, x, y, phase -> handleToolDrag(a, x, y, phase, fromBar = true) }
            onScreenshotClick = { if (pillClip != null) pastePill() else insertScreenshot() }
            onPillDismiss = { dismissPill() }
            onAutofillClick = { fillWithAutofill() }
            onToolbarActionClickListener = { action -> runTool(action) }
        }

        keyboardView = KeyboardView(this).apply {
            listener = this@LatinIMEKeyboardService
            vibrateEnabled = prefs.vibrateOnPress
        }

        toolsPanel = ToolsPanelView(this, candidateView).apply {
            visibility = android.view.View.GONE
            onTool = { runTool(it) }
            onToolDrag = { a, x, y, phase -> handleToolDrag(a, x, y, phase, fromBar = false) }
        }

        emojiPanel = EmojiPanelView(this).apply {
            visibility = android.view.View.GONE
            onEmoji = { emoji ->
                commitComposingText()
                remember("emoji")
                currentInputConnection?.commitText(emoji, 1)
            }
            onBack = { showKeyboardPanel() }
            onDelete = { onBackspace() }
        }

        cursorPanel = CursorPanelView(this).apply {
            visibility = android.view.View.GONE
            onKey = { onCursorKey(it) }
        }

        clipPanel = ClipboardPanelView(this).apply {
            visibility = android.view.View.GONE
            imagesDir = clipStore.images
            onPaste = { pasteClip(it) }
            onPastePart = { pasteText(it) }
            onPin = { clipStore.togglePin(it); refreshClips() }
            onDelete = { clipStore.delete(it); refreshClips() }
            onEdit = { startEditing(it) }
            onToggle = {
                prefs.clipHistoryOn = !prefs.clipHistoryOn
                if (!prefs.clipHistoryOn) clipStore.clearUnpinned()
                refreshClips()
            }
        }

        contentFrame = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }
        // Altura mínima razoável para o teclado
        val density = resources.displayMetrics.density
        val kbH = (240 * density).toInt()
        keyboardView.layoutParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            kbH
        )
        toolsPanel.layoutParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            kbH
        )
        emojiPanel.layoutParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            kbH
        )
        contentFrame.addView(keyboardView)
        contentFrame.addView(toolsPanel)
        contentFrame.addView(emojiPanel)
        cursorPanel.layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, kbH)
        contentFrame.addView(cursorPanel)

        clipPanel.layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, kbH)
        contentFrame.addView(clipPanel)
        buildEditorBar()

        root.addView(candidateView)
        root.addView(editorBar)
        root.addView(contentFrame)

        // Camada por cima de tudo, só para o ícone que acompanha o dedo no arraste
        dragGhost = android.widget.ImageView(this).apply { visibility = View.GONE }
        val screen = FrameLayout(this)
        screen.addView(root)
        val ghostSize = (40 * density).toInt()
        screen.addView(dragGhost, FrameLayout.LayoutParams(ghostSize, ghostSize))

        applyCurrentTheme()
        return screen
    }

    override fun onStartInput(attribute: EditorInfo?, restarting: Boolean) {
        super.onStartInput(attribute, restarting)
        attribute?.contentMimeTypes = arrayOf("image/png", "image/jpeg", "image/gif", "image/webp")
        composingWord.setLength(0)
        previousWord = ""
        selStart = -1
        selEnd = -1
        lastDirectChar = null
        if (!restarting) history.clear()
        refreshRedo()
        clearAutofill()
        lastAutoCorrection = null
        // Campo novo: a barra mostra as previsões iniciais, sem resto da palavra anterior
        updateCandidates()
    }

    override fun onUpdateSelection(
        oldSelStart: Int,
        oldSelEnd: Int,
        newSelStart: Int,
        newSelEnd: Int,
        candidatesStart: Int,
        candidatesEnd: Int,
    ) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        selStart = newSelStart
        selEnd = newSelEnd
        refreshAccentKey()
        if (composingWord.isEmpty()) return
        val ic = currentInputConnection ?: return
        val before = ic.getTextBeforeCursor(composingWord.length, 0)?.toString().orEmpty()
        val movedAway = newSelStart != newSelEnd ||
            ComposingRules.compositionElsewhere(candidatesEnd, newSelEnd) ||
            !ComposingRules.stillAtCursor(before, composingWord.toString())
        if (movedAway) {
            // O usuário foi para outro ponto do texto: encerra a palavra no lugar onde ela está
            composingWord.setLength(0)
            lastAutoCorrection = null
            ic.finishComposingText()
            updateCandidates()
        }
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        UpdateNotifier.maybeCheck(this, voiceScope)
        keyboardView.vibrateEnabled = prefs.vibrateOnPress
        applyCurrentTheme()
        if (editor != null) stopEditing(save = false)
        if (panelMode != PanelMode.KEYBOARD) showKeyboardPanel()
        captureClip()

        if (info != null) {
            updateEnterActionLabel(info)
            checkAutoCapitalization(info)
        }
        refreshScreenshot()
        updateCandidates()
    }

    private fun updateEnterActionLabel(info: EditorInfo) {
        val action = info.imeOptions and (EditorInfo.IME_MASK_ACTION or EditorInfo.IME_FLAG_NO_ENTER_ACTION.inv())

        keyboardView.actionType = when (action) {
            EditorInfo.IME_ACTION_SEARCH -> KeyboardView.ACTION_TYPE_SEARCH
            EditorInfo.IME_ACTION_SEND -> KeyboardView.ACTION_TYPE_SEND
            EditorInfo.IME_ACTION_GO -> KeyboardView.ACTION_TYPE_GO
            EditorInfo.IME_ACTION_DONE -> KeyboardView.ACTION_TYPE_DONE
            else -> KeyboardView.ACTION_TYPE_ENTER
        }
    }

    private fun checkAutoCapitalization(info: EditorInfo? = currentInputEditorInfo) {
        if (isDirectInput()) {
            if (keyboardView.shiftState == KeyboardView.SHIFT_ON) keyboardView.shiftState = KeyboardView.SHIFT_OFF
            return
        }
        if (!prefs.autoCapitalization || keyboardView.shiftState == KeyboardView.SHIFT_LOCKED) {
            return
        }

        val ic = currentInputConnection ?: return
        val textBefore = ic.getTextBeforeCursor(2, 0)?.toString() ?: ""

        // Autocapitalização no início do texto ou após '.', '?', '!' seguido de espaço ou quebra de linha
        val shouldCapitalize = when {
            textBefore.isEmpty() -> true
            textBefore.endsWith("\n") -> true
            textBefore.length >= 2 && (textBefore[0] == '.' || textBefore[0] == '?' || textBefore[0] == '!') && textBefore[1] == ' ' -> true
            else -> false
        }

        // Campo vazio abre com o shift ligado de UMA letra (seta preenchida), como no Gboard
        keyboardView.shiftState = if (shouldCapitalize) KeyboardView.SHIFT_ON else KeyboardView.SHIFT_OFF
    }

    override fun onKey(code: Int, text: String?) {
        if (::candidateView.isInitialized) candidateView.setToolsOpen(false)
        editor?.let { typeInEditor(it, code, text); return }
        val ic = currentInputConnection ?: return
        lastAutoCorrection = null // Qualquer digitação descarta a janela de desfazer autocorreção

        // Terminal (Termux): sem composição; cada caractere vai direto e o backspace é a tecla DEL
        if (isDirectInput()) {
            if (code == KeyboardView.CODE_SPACE) {
                ic.commitText(" ", 1)
                lastDirectChar = null
                refreshAccentKey()
            } else if (text != null) {
                val typed = if (keyboardView.shiftState != KeyboardView.SHIFT_OFF) text.uppercase() else text.lowercase()
                ic.commitText(typed, 1)
                lastDirectChar = typed.lastOrNull()
                refreshAccentKey()
                if (keyboardView.shiftState == KeyboardView.SHIFT_ON) keyboardView.shiftState = KeyboardView.SHIFT_OFF
            }
            return
        }

        // uma palavra é um passo: começa na primeira letra; espaço e pontuação vão junto
        remember("digitar", composingWord.isEmpty() && Character.isLetter(code))

        if (code == KeyboardView.CODE_SPACE) {
            handleSpace()
            return
        }

        if (text != null) {
            val charToInsert = if (keyboardView.shiftState != KeyboardView.SHIFT_OFF) {
                text.uppercase()
            } else {
                text.lowercase()
            }

            if (Character.isLetter(code)) {
                if (composingWord.isEmpty()) accentedByHand = false
                composingWord.append(charToInsert)
                ic.setComposingText(composingWord.toString(), 1)
                updateCandidates()
            } else {
                commitComposingText()
                ic.commitText(charToInsert, 1)
                updateCandidates()
            }

            // Se o shift estiver apenas temporariamente ativo, desativa após digitar a letra
            if (keyboardView.shiftState == KeyboardView.SHIFT_ON) {
                keyboardView.shiftState = KeyboardView.SHIFT_OFF
            }
        }
    }

    /** Última letra digitada no terminal, onde não dá para ler o texto antes do cursor. */
    private var lastDirectChar: Char? = null
    /** O usuário acentuou a palavra à mão: a autocorreção não mexe nela. */
    private var accentedByHand = false

    private fun charBeforeCursor(): Char? = when {
        isDirectInput() -> lastDirectChar
        composingWord.isNotEmpty() -> composingWord.last()
        selStart >= 0 && selEnd >= 0 && selEnd != selStart -> null
        else -> currentInputConnection?.getTextBeforeCursor(1, 0)?.lastOrNull()
    }

    private fun refreshAccentKey() {
        if (::keyboardView.isInitialized) {
            keyboardView.accentPreview = charBeforeCursor()?.let { AccentCycle.next(it) }?.toString()
        }
    }

    override fun onAccentKey() {
        editor?.let { it.accent(); renderEditor(); return }
        val ic = currentInputConnection ?: return
        val next = charBeforeCursor()?.let { AccentCycle.next(it) } ?: return
        lastAutoCorrection = null
        remember("acento", false)
        if (isDirectInput()) {
            sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL)
            ic.commitText(next.toString(), 1)
            lastDirectChar = next
        } else if (composingWord.isNotEmpty()) {
            composingWord.setCharAt(composingWord.length - 1, next)
            accentedByHand = true
            ic.setComposingText(composingWord.toString(), 1)
            updateCandidates()
        } else {
            ic.beginBatchEdit()
            ic.deleteSurroundingText(1, 0)
            ic.commitText(next.toString(), 1)
            ic.endBatchEdit()
        }
        refreshAccentKey()
    }

    override fun onEmojiKey() {
        if (editor != null) return
        commitComposingText()
        showEmojiPanel()
    }

    private fun handleSpace() {
        val ic = currentInputConnection ?: return
        val typed = composingWord.toString()

        if (typed.isNotEmpty()) {
            var wordToCommit = typed

            // Correção automática conservadora
            if (prefs.autoCorrection && !accentedByHand) {
                val correction = NativeEngine.getAutoCorrection(previousWord, typed)
                if (correction != null && !correction.equals(typed, ignoreCase = true)) {
                    wordToCommit = correction
                    // Registra para permitir desfazer com Backspace imediato
                    lastAutoCorrection = AutoCorrectionRecord(original = typed, corrected = correction)
                }
            }

            ic.commitText("$wordToCommit ", 1)
            recordBigram(previousWord, wordToCommit)
            previousWord = wordToCommit
            composingWord.setLength(0)
        } else {
            ic.commitText(" ", 1)
        }

        checkAutoCapitalization()
        updateCandidates()
    }

    override fun onBackspace() {
        editor?.let { it.backspace(); renderEditor(); return }
        val ic = currentInputConnection ?: return
        if (isDirectInput()) {
            composingWord.setLength(0)
            lastDirectChar = null
            refreshAccentKey()
            sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL)
            return
        }

        remember("apagar", false)

        // REQUISITO: "Backspace logo após uma correção desfaz essa correção."
        if (lastAutoCorrection != null) {
            val record = lastAutoCorrection!!
            lastAutoCorrection = null

            // Apagar a palavra corrigida e o espaço inserido
            val deleteCount = record.corrected.length + 1
            ic.deleteSurroundingText(deleteCount, 0)

            // Restaurar exatamente o que o usuário havia digitado originalmente
            composingWord.setLength(0)
            composingWord.append(record.original)
            ic.setComposingText(composingWord.toString(), 1)
            updateCandidates()
            return
        }

        // Seleção ativa: o backspace apaga o intervalo inteiro e deixa o cursor no início dele
        if (selStart >= 0 && selEnd >= 0 && selEnd != selStart) {
            composingWord.setLength(0)
            ic.commitText("", 1)
            selStart = minOf(selStart, selEnd)
            selEnd = selStart
            updateCandidates()
            return
        }

        if (composingWord.isNotEmpty()) {
            composingWord.deleteCharAt(composingWord.length - 1)
            if (composingWord.isNotEmpty()) {
                ic.setComposingText(composingWord.toString(), 1)
            } else {
                // Limpa composição sem commit vazio (evita efeitos colaterais no editor)
                ic.setComposingText("", 0)
                ic.finishComposingText()
            }
            updateCandidates()
        } else {
            // Só InputConnection — NUNCA KEYCODE_DEL: em vários apps o DEL com campo
            // vazio (ou o último caractere) faz o sistema fechar o teclado.
            // Apaga o último caractere visível inteiro (emoji = 2 code units; ZWJ/modificadores juntos)
            val before = ic.getTextBeforeCursor(32, 0)?.toString().orEmpty()
            val n = Graphemes.lastClusterLength(before)
            if (n > 0) ic.deleteSurroundingText(n, 0)
            // Se já está vazio, não faz nada e mantém o IME visível.
        }

        checkAutoCapitalization()
    }

    override fun onShift() {
        val now = System.currentTimeMillis()
        keyboardView.shiftState = when (keyboardView.shiftState) {
            KeyboardView.SHIFT_OFF -> KeyboardView.SHIFT_ON
            KeyboardView.SHIFT_ON -> {
                if (now - lastShiftPressTime < 350) {
                    KeyboardView.SHIFT_LOCKED // Duplo clique ativa Caps Lock
                } else {
                    KeyboardView.SHIFT_OFF
                }
            }
            KeyboardView.SHIFT_LOCKED -> KeyboardView.SHIFT_OFF
            else -> KeyboardView.SHIFT_OFF
        }
        lastShiftPressTime = now
    }

    override fun onActionKey() {
        editor?.let { it.insert("\n"); renderEditor(); return }
        val ic = currentInputConnection ?: return
        commitComposingText()
        if (isDirectInput()) {
            sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER)
            return
        }

        val info = currentInputEditorInfo
        val action = info?.imeOptions?.and(EditorInfo.IME_MASK_ACTION) ?: EditorInfo.IME_ACTION_NONE

        if (action != EditorInfo.IME_ACTION_NONE && action != EditorInfo.IME_ACTION_UNSPECIFIED) {
            ic.performEditorAction(action)
        } else {
            sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER)
        }

        checkAutoCapitalization()
    }

    private fun commitSuggestion(chosen: String) {
        val ic = currentInputConnection ?: return
        lastAutoCorrection = null
        remember("sugestao", composingWord.isEmpty())
        ic.commitText("$chosen ", 1)
        learnChosen(chosen)
        recordBigram(previousWord, chosen)
        previousWord = chosen
        composingWord.setLength(0)

        checkAutoCapitalization()
        updateCandidates()
    }

    @Volatile private var currentShot: ScreenshotSource.Shot? = null

    /** Busca a captura recente fora da thread principal e atualiza a pílula. */
    private fun refreshScreenshot() {
        if (!::candidateView.isInitialized) return
        Thread {
            val shot = ScreenshotSource.latestRecent(this, 24 * 60 * 60L)
                ?.takeIf { it.uri.toString() != prefs.dismissedShot }
            val thumb = shot?.let { ScreenshotSource.thumbnail(this, it) }
            mainHandler.post {
                currentShot = shot
                shotThumb = thumb
                updatePill()
                if (shot != null && shot.uri.toString() != prefs.lastShotSaved && prefs.clipHistoryOn) {
                    prefs.lastShotSaved = shot.uri.toString()
                    saveImage(shot.uri, System.currentTimeMillis())
                }
            }
        }.start()
    }

    /** Envia a captura para o app em foco, se ele aceitar imagens; senão avisa. */
    private fun insertScreenshot() {
        val shot = currentShot ?: return
        // usada: não volta a aparecer
        prefs.dismissedShot = shot.uri.toString()
        currentShot = null
        updatePill()
        val ic = currentInputConnection ?: return
        val info = currentInputEditorInfo ?: return
        // Declara os tipos de imagem no EditorInfo deste campo (sem isso o app não recebe imagens)
        androidx.core.view.inputmethod.EditorInfoCompat.setContentMimeTypes(
            info, arrayOf("image/png", "image/jpeg", "image/gif", "image/webp"))
        val content = InputContentInfoCompat(shot.uri, ClipDescription("Captura de tela", arrayOf("image/png")), null)
        val ok = InputConnectionCompat.commitContent(
            ic, info, content, InputConnectionCompat.INPUT_CONTENT_GRANT_READ_URI_PERMISSION, null
        )
        android.util.Log.i("ScreenshotPill", "commitContent=$ok uri=${shot.uri}")
        if (ok) return
        // Fallback: copia a imagem para a área de transferência e tenta colar no campo
        val cm = getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        cm.setPrimaryClip(android.content.ClipData.newUri(contentResolver, "Captura de tela", shot.uri))
        val pasted = ic.performContextMenuAction(android.R.id.paste)
        android.util.Log.i("ScreenshotPill", "fallback paste=$pasted")
        if (!pasted) Toast.makeText(this, "Imagem copiada: cole no campo", Toast.LENGTH_SHORT).show()
    }

    private fun commitComposingText() {
        val ic = currentInputConnection ?: return
        if (composingWord.isNotEmpty()) {
            val typed = composingWord.toString()
            ic.commitText(typed, 1)
            previousWord = typed
            composingWord.setLength(0)
            // Sem isso, as sugestões da palavra já enviada continuavam na barra (parecia duplicada)
            updateCandidates()
        }
    }

    /** Gate: o preenchimento por sugestão inline só existe a partir do Android 11 (API 30). */
    private val inlineAutofillSupported: Boolean
        get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R

    @RequiresApi(Build.VERSION_CODES.R)
    override fun onCreateInlineSuggestionsRequest(uiExtras: Bundle): InlineSuggestionsRequest? {
        if (!inlineAutofillSupported) return null
        val d = resources.displayMetrics.density
        // Tamanho máximo = pílula da barra (151 x 34 dp); pede só 1 sugestão
        val spec = InlinePresentationSpec.Builder(Size(0, 0), Size((151 * d).toInt(), (34 * d).toInt())).build()
        return InlineSuggestionsRequest.Builder(listOf(spec)).setMaxSuggestionCount(1).build()
    }

    @RequiresApi(Build.VERSION_CODES.R)
    override fun onInlineSuggestionsResponse(response: InlineSuggestionsResponse): Boolean {
        if (!inlineAutofillSupported) return false
        // Nunca lê nem guarda o conteúdo (senha/e-mail): só mantém a referência para aplicar o toque
        pendingAutofill = response.inlineSuggestions.firstOrNull()
        if (::candidateView.isInitialized) {
            candidateView.setAutofillPill(if (pendingAutofill != null) "Preencher automaticamente" else null)
        }
        return true
    }

    private fun clearAutofill() {
        pendingAutofill = null
        if (::candidateView.isInitialized) candidateView.setAutofillPill(null)
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun fillWithAutofill() {
        if (!inlineAutofillSupported) return
        val s = pendingAutofill ?: return
        val d = resources.displayMetrics.density
        s.inflate(this, Size((151 * d).toInt(), (34 * d).toInt()), mainExecutor) { view ->
            // A sugestão do próprio sistema aplica o preenchimento ao receber o clique
            view.performClick()
            clearAutofill()
        }
    }

    private fun updateCandidates() {
        if (!::candidateView.isInitialized) return
        refreshAccentKey()
        if (isDirectInput()) {
            candidateView.setSuggestions(emptyList(), composing = false)
            return
        }
        val prefix = composingWord.toString()
        if (prefix.isNotEmpty()) {
            // Palavra desconhecida digitada aparece primeiro (#43); depois aprendidas, depois o motor (com peso pessoal)
            val native = rankWithPersonal(NativeEngine.getSuggestions(previousWord, prefix), prefix)
            val learned = userDict.suggestionsFor(prefix, 2)
            val unknownTyped = if (prefix.length >= 2 && !NativeEngine.isWord(prefix) &&
                !userDict.contains(prefix) && !isSensitiveField()) prefix else null
            val text = buildList {
                unknownTyped?.let { add(it) }
                for (w in learned) if (w !in this && w !in native) add(w)
                for (w in native) if (w !in this) add(w)
            }.take(3)
            // Como o Gboard: até 2 palavras + até 2 emojis quando a palavra tem emoji correspondente
            val emojis = EmojiSuggestions.forWord(prefix).take(2)
            val list = if (emojis.isEmpty()) text.take(3) else text.take(2) + emojis
            candidateView.setSuggestions(list, composing = true)
        } else {
            // Sem palavra em escrita a barra mostra as ferramentas fixadas
            candidateView.setSuggestions(emptyList(), composing = false)
        }
    }

    /** Reordena o ranking nativo com o peso pessoal, em Kotlin (o Rust não muda). */
    private fun rankWithPersonal(native: List<String>, prefix: String): List<String> {
        val scored = native.mapIndexed { i, w ->
            w to ((native.size - i) * 10_000 + personalBigrams.boost(previousWord, w))
        }.sortedByDescending { it.second }.map { it.first }
        val extras = personalBigrams.topNext(previousWord, 5)
            .filter { it.startsWith(prefix, ignoreCase = true) && it !in scored }
        return (scored + extras).distinct()
    }

    /** Terminal (Termux e similares): campo sem tipo de texto. Não há composição nem apagamento por texto. */
    private fun isDirectInput(): Boolean {
        val info = currentInputEditorInfo ?: return false
        return (info.inputType and InputType.TYPE_MASK_CLASS) == InputType.TYPE_NULL ||
            info.packageName?.startsWith("com.termux") == true
    }

    /** Campo de senha ou e-mail: nada é aprendido nem registrado (REQ-LRN-006 / REQ-AI-006). */
    private fun isSensitiveField(): Boolean {
        val info = currentInputEditorInfo ?: return false
        if (info.inputType and InputType.TYPE_MASK_CLASS != InputType.TYPE_CLASS_TEXT) return false
        return when (info.inputType and InputType.TYPE_MASK_VARIATION) {
            InputType.TYPE_TEXT_VARIATION_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS -> true
            else -> false
        }
    }

    private fun recordBigram(prev: String, next: String) {
        if (prev.isBlank() || next.isBlank() || !next.all { it.isLetter() } || isSensitiveField()) return
        personalBigrams.record(prev.trim(), next.trim())
    }

    /** Só aprende no toque explícito do usuário numa sugestão de palavra (REQ-LRN-003). */
    private fun learnChosen(chosen: String) {
        if (chosen.isNotEmpty() && chosen.all { it.isLetter() } && !isSensitiveField()) userDict.learn(chosen)
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        super.onFinishInputView(finishingInput)
        commitComposingText()
        lastAutoCorrection = null
        clearAutofill()
        // Teclado escondido: cancela a gravação para o microfone não continuar aberto
        if (voiceHelper?.isRecording == true) {
            mainHandler.removeCallbacks(amplitudeRunnable)
            voiceHelper?.cancel()
            hideRecordingOverlay()
        }
    }


    private fun onMicTapped() {
        if (transcribing) return // ainda transcrevendo a gravação anterior
        if (voiceHelper?.isRecording == true) {
            finishRecordingAndTranscribe()
            return
        }
        val key = prefs.groqApiKey
        if (key.isBlank()) {
            Toast.makeText(this, "Configure a chave da API Groq nas configurações do teclado.", Toast.LENGTH_LONG).show()
            try {
                val intent = android.content.Intent(this, com.example.MainActivity::class.java).apply {
                    flags = android.content.Intent.FLAG_ACTIVITY_NEW_TASK
                }
                startActivity(intent)
            } catch (_: Exception) {
            }
            return
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            Toast.makeText(
                this,
                "Permissão de microfone necessária. Abra as configurações do app e conceda o acesso.",
                Toast.LENGTH_LONG
            ).show()
            try {
                val intent = android.content.Intent(this, com.example.MainActivity::class.java).apply {
                    flags = android.content.Intent.FLAG_ACTIVITY_NEW_TASK
                    putExtra("request_mic_permission", true)
                }
                startActivity(intent)
            } catch (_: Exception) {
            }
            return
        }
        startVoiceRecording()
    }

    private fun startVoiceRecording() {
        try {
            if (voiceHelper == null) voiceHelper = VoiceInputHelper(this)
            // Mostra a UI primeiro — se a gravação falhar, o usuário vê e pode cancelar
            showRecordingOverlay()
            voiceHelper!!.start()
            mainHandler.post(amplitudeRunnable)
        } catch (e: Exception) {
            mainHandler.removeCallbacks(amplitudeRunnable)
            voiceHelper?.cancel()
            hideRecordingOverlay()
            Toast.makeText(this, "Não foi possível iniciar o microfone: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun finishRecordingAndTranscribe() {
        // Toque duplo no ■: só a primeira chamada vale, a gravação já foi encerrada
        if (transcribing || voiceHelper?.isRecording != true) return
        mainHandler.removeCallbacks(amplitudeRunnable)
        val file = voiceHelper?.stop()
        statusLabel?.text = "Transcrevendo…"
        amplitudeView?.text = "…"
        if (file == null) {
            hideRecordingOverlay()
            Toast.makeText(this, "Gravação inválida.", Toast.LENGTH_SHORT).show()
            return
        }
        val apiKey = prefs.groqApiKey
        transcribing = true
        voiceScope.launch {
            val result = try {
                GroqSpeechClient.transcribe(apiKey, file)
            } finally {
                transcribing = false
                try {
                    file.delete()
                } catch (_: Exception) {
                }
            }
            hideRecordingOverlay()
            when (result) {
                is GroqSpeechClient.Result.Success -> {
                    commitComposingText()
                    remember("voz")
                    currentInputConnection?.commitText(result.text, 1)
                    Toast.makeText(this@LatinIMEKeyboardService, "Texto inserido", Toast.LENGTH_SHORT).show()
                }
                is GroqSpeechClient.Result.Error -> {
                    Toast.makeText(this@LatinIMEKeyboardService, result.message, Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun showRecordingOverlay() {
        hideRecordingOverlay()
        val density = resources.displayMetrics.density
        // Altura estável: evita View.GONE nas teclas (encolhe a janela do IME e o overlay some).
        val kbH = when {
            contentFrame.height > 0 -> contentFrame.height
            keyboardView.height > 0 -> keyboardView.height
            keyboardView.layoutParams?.height?.let { it > 0 } == true -> keyboardView.layoutParams.height
            else -> (240 * density).toInt()
        }
        contentFrame.minimumHeight = kbH
        contentFrame.layoutParams = (contentFrame.layoutParams as LinearLayout.LayoutParams).apply {
            height = kbH
            weight = 0f
        }
        // INVISIBLE mantém o espaço de layout; overlay cobre por cima
        keyboardView.visibility = View.INVISIBLE
        toolsPanel.visibility = View.GONE
        emojiPanel.visibility = View.GONE
        cursorPanel.visibility = View.GONE
        clipPanel.visibility = View.GONE

        val overlay = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#1B2327"))
            isClickable = true
            isFocusable = true
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        }
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL or Gravity.CENTER_VERTICAL
            setPadding((16 * density).toInt(), (20 * density).toInt(), (16 * density).toInt(), (24 * density).toInt())
        }
        val title = TextView(this).apply {
            text = "Ouvindo… toque no ■ para enviar"
            setTextColor(Color.parseColor("#E2E8F0"))
            textSize = 14f
            gravity = Gravity.CENTER
        }
        statusLabel = title
        val ring = TextView(this).apply {
            text = "🎤"
            textSize = 36f
            gravity = Gravity.CENTER
            setPadding(0, (16 * density).toInt(), 0, (16 * density).toInt())
            setTextColor(Color.parseColor("#50B4CE"))
        }
        amplitudeView = ring
        val stopBtn = TextView(this).apply {
            text = "■"
            textSize = 28f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#3B82F6"))
            setPadding((40 * density).toInt(), (14 * density).toInt(), (40 * density).toInt(), (14 * density).toInt())
            contentDescription = "Parar gravação e enviar"
            onTap { finishRecordingAndTranscribe() }
        }
        val cancel = TextView(this).apply {
            text = "Cancelar"
            textSize = 13f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#94A3B8"))
            setPadding(0, (12 * density).toInt(), 0, 0)
            onTap {
                mainHandler.removeCallbacks(amplitudeRunnable)
                voiceHelper?.cancel()
                hideRecordingOverlay()
            }
        }
        column.addView(title)
        column.addView(ring)
        column.addView(stopBtn)
        column.addView(cancel)
        overlay.addView(
            column,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
                Gravity.CENTER
            )
        )

        contentFrame.addView(
            overlay,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        recordingOverlay = overlay
        contentFrame.requestLayout()
        contentFrame.invalidate()
    }

    private fun hideRecordingOverlay() {
        val overlay = recordingOverlay
        if (overlay != null) {
            try {
                (overlay.parent as? android.view.ViewGroup)?.removeView(overlay)
            } catch (_: Exception) {
            }
        }
        recordingOverlay = null
        amplitudeView = null
        statusLabel = null
        // Restaura altura flexível do contentFrame e o painel ativo
        if (::contentFrame.isInitialized) {
            contentFrame.minimumHeight = 0
            contentFrame.layoutParams = (contentFrame.layoutParams as LinearLayout.LayoutParams).apply {
                height = 0
                weight = 1f
            }
        }
        if (::keyboardView.isInitialized) {
            cursorPanel.visibility = View.GONE
            clipPanel.visibility = View.GONE
            when (panelMode) {
                PanelMode.CLIPBOARD -> {
                    clipPanel.visibility = View.VISIBLE
                    keyboardView.visibility = View.GONE
                }
                PanelMode.CURSOR -> {
                    cursorPanel.visibility = View.VISIBLE
                    keyboardView.visibility = View.GONE
                }
                PanelMode.MORE -> {
                    toolsPanel.visibility = View.VISIBLE
                    keyboardView.visibility = View.GONE
                    emojiPanel.visibility = View.GONE
                }
                PanelMode.EMOJI -> {
                    emojiPanel.visibility = View.VISIBLE
                    keyboardView.visibility = View.GONE
                    toolsPanel.visibility = View.GONE
                }
                else -> {
                    keyboardView.visibility = View.VISIBLE
                    toolsPanel.visibility = View.GONE
                    emojiPanel.visibility = View.GONE
                    panelMode = PanelMode.KEYBOARD
                }
            }
            contentFrame.requestLayout()
        }
    }


    private fun runTool(action: CandidateView.ToolbarAction) {
        when (action) {
            CandidateView.ToolbarAction.MENU -> toggleMorePanel()
            CandidateView.ToolbarAction.CURSOR -> showCursorPanel()
            CandidateView.ToolbarAction.CLIPBOARD -> showClipboardPanel()
            // Tradução ainda não existe: avisa em vez de abrir o app por engano
            CandidateView.ToolbarAction.TRANSLATE -> Toast.makeText(this, "Tradução ainda não disponível", Toast.LENGTH_SHORT).show()
            CandidateView.ToolbarAction.SETTINGS -> openMainActivity()
            CandidateView.ToolbarAction.MIC -> onMicTapped()
            CandidateView.ToolbarAction.UNDO -> performUndo()
            CandidateView.ToolbarAction.REDO -> performUndo(redo = true)
            CandidateView.ToolbarAction.THEME -> cycleTheme()
            CandidateView.ToolbarAction.SHARE -> shareCurrentText()
        }
    }

    /** Arraste: soltar na barra fixa a ferramenta; soltar da barra no painel a devolve. */
    private fun handleToolDrag(
        action: CandidateView.ToolbarAction, rawX: Float, rawY: Float, phase: DragPhase, fromBar: Boolean
    ) {
        if (phase == DragPhase.MOVE) {
            val origin = IntArray(2)
            (dragGhost.parent as View).getLocationOnScreen(origin)
            dragGhost.setImageDrawable(candidateView.iconFor(action)?.constantState?.newDrawable()?.mutate()?.apply {
                setTintList(null)
                setTint(Color.WHITE)
            })
            // o ícone fica acima do dedo para continuar visível
            dragGhost.translationX = rawX - origin[0] - dragGhost.width / 2f
            dragGhost.translationY = (rawY - origin[1] - dragGhost.height * 1.5f).coerceAtLeast(0f)
            dragGhost.visibility = View.VISIBLE
            return
        }
        dragGhost.visibility = View.GONE
        if (phase != DragPhase.DROP) return
        val bar = IntArray(2)
        candidateView.getLocationOnScreen(bar)
        val margin = 16 * resources.displayMetrics.density
        val overBar = rawY <= bar[1] + candidateView.height + margin && rawY >= bar[1] - margin
        val current = candidateView.getToolbarOrder()
        val next = when {
            overBar -> ToolbarLayout.pin(current, action, candidateView.slotAt(rawX - bar[0]))
            fromBar && rawY > bar[1] + candidateView.height -> ToolbarLayout.unpin(current, action)
            else -> current
        }
        if (next != current) {
            candidateView.setToolbarOrder(next)
            prefs.toolbarOrder = CandidateView.serializeOrder(next)
            toolsPanel.invalidate()
        }
    }

    private fun toggleMorePanel() {
        if (editor != null) {
            stopEditing(save = false)
            return
        }
        if (panelMode != PanelMode.KEYBOARD) {
            showKeyboardPanel()
        } else {
            showMorePanel()
        }
    }

    private fun showKeyboardPanel() {
        panelMode = PanelMode.KEYBOARD
        keyboardView.visibility = android.view.View.VISIBLE
        toolsPanel.visibility = android.view.View.GONE
        emojiPanel.visibility = android.view.View.GONE
        candidateView.menuOpen = false
        candidateView.setToolsOpen(false)
        candidateView.bare = false
        cursorPanel.visibility = View.GONE
        clipPanel.visibility = View.GONE
    }

    private fun showMorePanel() {
        clipPanel.visibility = View.GONE
        cursorPanel.visibility = View.GONE
        candidateView.bare = false
        panelMode = PanelMode.MORE
        keyboardView.visibility = android.view.View.GONE
        toolsPanel.visibility = android.view.View.VISIBLE
        emojiPanel.visibility = android.view.View.GONE
        candidateView.menuOpen = true
        candidateView.setToolsOpen(true)
        toolsPanel.arm()
    }

    private fun showEmojiPanel() {
        clipPanel.visibility = View.GONE
        cursorPanel.visibility = View.GONE
        candidateView.bare = false
        panelMode = PanelMode.EMOJI
        emojiPanel.arm()
        candidateView.setToolsOpen(false)
        keyboardView.visibility = android.view.View.GONE
        toolsPanel.visibility = android.view.View.GONE
        emojiPanel.visibility = android.view.View.VISIBLE
        candidateView.menuOpen = true
    }

    private fun applyCurrentTheme() {
        val palette = KeyboardTheme.get(prefs.themeId)
        if (::keyboardView.isInitialized) keyboardView.applyPalette(palette)
        if (::candidateView.isInitialized) candidateView.applyPalette(palette)
        if (::toolsPanel.isInitialized) toolsPanel.applyPalette(palette)
        if (::emojiPanel.isInitialized) emojiPanel.applyPalette(palette)
        if (::cursorPanel.isInitialized) cursorPanel.applyPalette(palette)
        if (::clipPanel.isInitialized) clipPanel.applyPalette(palette)
        if (::contentFrame.isInitialized) {
            // fundo do root já no candidate; contentFrame transparente
        }
    }

    private fun cycleTheme() {
        prefs.themeId = KeyboardTheme.nextId(prefs.themeId)
        val palette = KeyboardTheme.get(prefs.themeId)
        applyCurrentTheme()
        android.widget.Toast.makeText(this, "Tema: ${palette.name}", android.widget.Toast.LENGTH_SHORT).show()
    }

    private fun pasteClipboard() {
        try {
            val clipboard = getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
            val clip = clipboard?.primaryClip
            if (clip != null && clip.itemCount > 0) {
                val pasteText = clip.getItemAt(0).text?.toString()
                if (!pasteText.isNullOrEmpty()) {
                    commitComposingText()
                    remember("colar")
                    currentInputConnection?.commitText(pasteText, 1)
                }
            }
        } catch (_: Exception) {}
    }

    private fun openMainActivity() {
        try {
            val intent = android.content.Intent(this, com.example.MainActivity::class.java).apply {
                flags = android.content.Intent.FLAG_ACTIVITY_NEW_TASK
            }
            startActivity(intent)
        } catch (_: Exception) {}
    }

    private fun shareCurrentText() {
        try {
            val ic = currentInputConnection ?: return
            val selected = ic.getSelectedText(0)?.toString()
            val text = if (!selected.isNullOrEmpty()) {
                selected
            } else {
                val before = ic.getTextBeforeCursor(500, 0)?.toString().orEmpty()
                val after = ic.getTextAfterCursor(500, 0)?.toString().orEmpty()
                (before + after).trim()
            }
            if (text.isEmpty()) {
                android.widget.Toast.makeText(this, "Nada para compartilhar", android.widget.Toast.LENGTH_SHORT).show()
                return
            }
            val intent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(android.content.Intent.EXTRA_TEXT, text)
                flags = android.content.Intent.FLAG_ACTIVITY_NEW_TASK
            }
            startActivity(android.content.Intent.createChooser(intent, "Compartilhar texto").addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
            showKeyboardPanel()
        } catch (e: Exception) {
            android.widget.Toast.makeText(this, "Não foi possível compartilhar", android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    private fun snapshot(): Snapshot? {
        if (isDirectInput()) return null
        val e = currentInputConnection?.getExtractedText(android.view.inputmethod.ExtractedTextRequest(), 0) ?: return null
        val t = e.text?.toString() ?: return null
        // campo parcial ou enorme: sem histórico, para não corromper o texto
        if (e.startOffset != 0 || t.length > 100_000) return null
        return Snapshot(t, e.selectionStart.coerceIn(0, t.length), e.selectionEnd.coerceIn(0, t.length))
    }

    private fun remember(group: String, newStep: Boolean = true) {
        history.record(group, newStep) { snapshot() }
        refreshRedo()
    }

    private fun refreshRedo() {
        if (!::candidateView.isInitialized) return
        candidateView.redoVisible = history.canRedo
        if (::toolsPanel.isInitialized) toolsPanel.invalidate()
    }

    private fun performUndo(redo: Boolean = false) {
        val ic = currentInputConnection ?: return
        if (isDirectInput()) {
            Toast.makeText(this, "Desfazer não funciona no terminal", Toast.LENGTH_SHORT).show()
            return
        }
        ic.finishComposingText()
        composingWord.setLength(0)
        lastAutoCorrection = null
        val current = snapshot()
        val target = current?.let { if (redo) history.redo(it) else history.undo(it) }
        if (current == null || target == null) {
            Toast.makeText(this, if (redo) "Nada para refazer" else "Nada para desfazer", Toast.LENGTH_SHORT).show()
        } else {
            val c = EditHistory.change(current.text, target.text)
            ic.beginBatchEdit()
            ic.setSelection(c.start, c.end)
            ic.commitText(c.replacement, 1)
            ic.setSelection(target.selStart, target.selEnd)
            ic.endBatchEdit()
        }
        refreshRedo()
        updateCandidates()
    }

    private fun onCursorKey(key: CursorPanelView.Key) {
        val ic = currentInputConnection ?: return
        commitComposingText()
        history.breakGroup()
        when (key) {
            CursorPanelView.Key.UP -> moveCursor(KeyEvent.KEYCODE_DPAD_UP)
            CursorPanelView.Key.DOWN -> moveCursor(KeyEvent.KEYCODE_DPAD_DOWN)
            CursorPanelView.Key.LEFT -> moveCursor(KeyEvent.KEYCODE_DPAD_LEFT)
            CursorPanelView.Key.RIGHT -> moveCursor(KeyEvent.KEYCODE_DPAD_RIGHT)
            CursorPanelView.Key.START -> jump(toEnd = false)
            CursorPanelView.Key.END -> jump(toEnd = true)
            CursorPanelView.Key.SELECT -> {
                // desligar recolhe a seleção onde o cursor está
                if (cursorPanel.selecting && selEnd >= 0) ic.setSelection(selEnd, selEnd)
                cursorPanel.selecting = !cursorPanel.selecting
            }
            CursorPanelView.Key.SELECT_ALL -> {
                ic.performContextMenuAction(android.R.id.selectAll)
                cursorPanel.selecting = true
            }
            CursorPanelView.Key.COPY -> {
                ic.performContextMenuAction(android.R.id.copy)
                cursorPanel.selecting = false
            }
            CursorPanelView.Key.CUT -> {
                remember("recortar")
                ic.performContextMenuAction(android.R.id.cut)
                cursorPanel.selecting = false
            }
            CursorPanelView.Key.PASTE -> {
                pasteClipboard()
                cursorPanel.selecting = false
            }
            CursorPanelView.Key.DELETE -> {
                onBackspace()
                cursorPanel.selecting = false
            }
        }
    }

    private fun moveCursor(code: Int) {
        val ic = currentInputConnection ?: return
        val selecting = cursorPanel.selecting
        // na borda do texto a seta levaria o foco para fora do campo
        if (!selecting && !isDirectInput()) {
            val s = snapshot()
            if (s != null && s.selStart == s.selEnd) {
                if (code == KeyEvent.KEYCODE_DPAD_LEFT && s.selEnd == 0) return
                if (code == KeyEvent.KEYCODE_DPAD_RIGHT && s.selEnd == s.text.length) return
            }
        }
        if (!selecting) {
            sendDownUpKeyEvents(code)
            return
        }
        val now = android.os.SystemClock.uptimeMillis()
        fun send(action: Int, key: Int) {
            ic.sendKeyEvent(KeyEvent(now, now, action, key, 0, KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON))
        }
        send(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_SHIFT_LEFT)
        send(KeyEvent.ACTION_DOWN, code)
        send(KeyEvent.ACTION_UP, code)
        send(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_SHIFT_LEFT)
    }

    private fun jump(toEnd: Boolean) {
        val ic = currentInputConnection ?: return
        val s = snapshot()
        if (s == null) {
            sendDownUpKeyEvents(if (toEnd) KeyEvent.KEYCODE_MOVE_END else KeyEvent.KEYCODE_MOVE_HOME)
            return
        }
        val target = if (toEnd) s.text.length else 0
        ic.setSelection(if (cursorPanel.selecting) s.selStart else target, target)
    }

    private fun showCursorPanel() {
        commitComposingText()
        showKeyboardPanel()
        panelMode = PanelMode.CURSOR
        keyboardView.visibility = View.GONE
        cursorPanel.visibility = View.VISIBLE
        cursorPanel.terminal = isDirectInput()
        cursorPanel.selecting = false
        cursorPanel.arm()
        candidateView.menuOpen = true
        candidateView.bare = true
    }

    private fun clipboard() =
        getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager

    /** Guarda a cópia atual, uma única vez. Cópias marcadas como sensíveis ficam de fora. */
    private fun captureClip() {
        if (!prefs.clipHistoryOn) return
        try {
            val data = clipboard().primaryClip ?: return
            if (data.itemCount == 0) return
            if (data.description.extras?.getBoolean("android.content.extra.IS_SENSITIVE") == true) return
            val item = data.getItemAt(0)
            val time = data.description.timestamp.takeIf { it > 0 } ?: System.currentTimeMillis()
            val uri = item.uri
            val seen = "${data.description.timestamp}:${(item.text?.toString() ?: uri?.toString()).hashCode()}"
            if (seen == prefs.lastClipSeen) return
            prefs.lastClipSeen = seen
            if (uri != null && data.description.hasMimeType("image/*")) {
                saveImage(uri, time)
            } else {
                clipStore.add(item.text?.toString() ?: return, time)
                refreshClips()
            }
        } catch (e: Exception) {
            android.util.Log.w("Clipboard", "não foi possível ler a cópia", e)
        }
    }

    /** Copia a imagem para o app, porque a permissão de leitura do original é temporária. */
    private fun saveImage(uri: android.net.Uri, time: Long) {
        Thread {
            val tmp = java.io.File(clipStore.images, "${System.nanoTime()}.tmp")
            val name = try {
                val digest = java.security.MessageDigest.getInstance("SHA-256")
                var total = 0L
                contentResolver.openInputStream(uri)!!.use { input ->
                    tmp.outputStream().use { out ->
                        val buf = ByteArray(16 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            total += n
                            require(total <= 10_000_000) { "imagem grande demais" }
                            digest.update(buf, 0, n)
                            out.write(buf, 0, n)
                        }
                    }
                }
                val ext = if (contentResolver.getType(uri) == "image/jpeg") "jpg" else "png"
                digest.digest().take(12).joinToString("") { "%02x".format(it) } + "." + ext
            } catch (e: Exception) {
                tmp.delete()
                null
            }
            mainHandler.post {
                if (name != null && tmp.renameTo(java.io.File(clipStore.images, name))) {
                    clipStore.add("Imagem", time, name)
                    refreshClips()
                }
            }
        }.start()
    }

    private fun refreshClips() {
        if (::clipPanel.isInitialized) clipPanel.show(clipStore.list(), prefs.clipHistoryOn)
        updatePill()
    }

    private fun pillKey(c: Clip) = "${c.id}:${c.time}"

    /** A cópia mais recente ainda não usada tem prioridade sobre a captura de tela. */
    private fun updatePill() {
        if (!::candidateView.isInitialized) return
        val latest = if (prefs.clipHistoryOn) clipStore.list().maxByOrNull { it.time } else null
        pillClip = latest?.takeIf { it.image == null && pillKey(it) != prefs.clipPillDone }
        val clip = pillClip
        if (clip != null) {
            val flat = clip.text.replace('\n', ' ').trim()
            val short = if (flat.length > 16) flat.take(15) + "…" else flat
            candidateView.setScreenshot(short, null)
        } else {
            candidateView.setScreenshot(if (currentShot != null) "Captura de tela" else null, shotThumb)
        }
    }

    private fun pastePill() {
        val clip = pillClip ?: return
        prefs.clipPillDone = pillKey(clip)
        pasteText(clip.text)
        updatePill()
    }

    private fun showClipboardPanel() {
        captureClip()
        commitComposingText()
        showKeyboardPanel()
        panelMode = PanelMode.CLIPBOARD
        keyboardView.visibility = View.GONE
        clipPanel.visibility = View.VISIBLE
        clipPanel.arm()
        refreshClips()
        candidateView.menuOpen = true
        candidateView.bare = true
    }

    /** Cola, volta às letras e ignora o toque repetido. */
    private fun pasteText(value: String) {
        val ic = currentInputConnection ?: return
        TapGate.shared.block(android.os.SystemClock.uptimeMillis())
        commitComposingText()
        remember("colar")
        ic.commitText(value, 1)
        if (panelMode == PanelMode.CLIPBOARD) showKeyboardPanel()
    }

    private fun pasteClip(clip: Clip) {
        val image = clip.image
        if (image == null) {
            prefs.clipPillDone = pillKey(clip)
            pasteText(clip.text)
            updatePill()
            return
        }
        TapGate.shared.block(android.os.SystemClock.uptimeMillis())
        val ic = currentInputConnection ?: return
        val info = currentInputEditorInfo ?: return
        val mime = if (image.endsWith(".jpg")) "image/jpeg" else "image/png"
        val accepts = androidx.core.view.inputmethod.EditorInfoCompat.getContentMimeTypes(info)
            .any { ClipDescription.compareMimeTypes(mime, it) }
        val uri = androidx.core.content.FileProvider.getUriForFile(
            this, "$packageName.fileprovider", java.io.File(clipStore.images, image))
        val ok = accepts && InputConnectionCompat.commitContent(
            ic, info, InputContentInfoCompat(uri, ClipDescription("Imagem", arrayOf(mime)), null),
            InputConnectionCompat.INPUT_CONTENT_GRANT_READ_URI_PERMISSION, null)
        if (ok) showKeyboardPanel()
        else Toast.makeText(this, "Este app não aceita imagem pelo teclado", Toast.LENGTH_SHORT).show()
    }

    private fun buildEditorBar() {
        val d = resources.displayMetrics.density
        editorText = android.widget.TextView(this).apply {
            textSize = 15f
            setTextColor(Color.WHITE)
            maxLines = 4
            movementMethod = android.text.method.ScrollingMovementMethod()
            setPadding((12 * d).toInt(), (8 * d).toInt(), (12 * d).toInt(), (8 * d).toInt())
            // toque no texto posiciona o cursor
            setOnTouchListener { _, e ->
                if (e.actionMasked == android.view.MotionEvent.ACTION_UP) editor?.let { buffer ->
                    val offset = getOffsetForPosition(e.x, e.y)
                    buffer.cursor = if (offset > buffer.cursor) offset - 1 else offset
                    renderEditor()
                }
                true
            }
        }
        fun button(label: String, click: () -> Unit) = android.widget.TextView(this).apply {
            text = label
            textSize = 15f
            setTextColor(Color.WHITE)
            gravity = android.view.Gravity.CENTER
            onTap { click() }
        }
        val actions = LinearLayout(this).apply {
            addView(button("Cancelar") { stopEditing(save = false) }, LinearLayout.LayoutParams(0, (40 * d).toInt(), 1f))
            addView(button("Salvar") { stopEditing(save = true) }, LinearLayout.LayoutParams(0, (40 * d).toInt(), 1f))
        }
        editorBar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            addView(editorText)
            addView(actions)
        }
    }

    private fun startEditing(id: Long) {
        val clip = clipStore.find(id) ?: return
        showKeyboardPanel()
        editingId = id
        editor = TextEditBuffer(clip.text)
        editorBar.visibility = View.VISIBLE
        candidateView.menuOpen = true
        candidateView.bare = true
        renderEditor()
    }

    private fun stopEditing(save: Boolean) {
        val buffer = editor ?: return
        if (save && !clipStore.edit(editingId, buffer.text)) {
            Toast.makeText(this, "O texto não pode ficar vazio", Toast.LENGTH_SHORT).show()
            return
        }
        editor = null
        editorBar.visibility = View.GONE
        showClipboardPanel()
    }

    private fun renderEditor() {
        val buffer = editor ?: return
        editorText.text = buffer.text.substring(0, buffer.cursor) + "|" + buffer.text.substring(buffer.cursor)
        keyboardView.accentPreview = buffer.before()?.let { AccentCycle.next(it) }?.toString()
    }

    private fun typeInEditor(buffer: TextEditBuffer, code: Int, text: String?) {
        if (code == KeyboardView.CODE_SPACE) {
            buffer.insert(" ")
        } else if (text != null) {
            buffer.insert(if (keyboardView.shiftState != KeyboardView.SHIFT_OFF) text.uppercase() else text.lowercase())
            if (keyboardView.shiftState == KeyboardView.SHIFT_ON) keyboardView.shiftState = KeyboardView.SHIFT_OFF
        }
        renderEditor()
    }

    private fun dismissPill() {
        if (pendingAutofill != null) {
            clearAutofill()
        } else {
            val clip = pillClip
            if (clip != null) {
                prefs.clipPillDone = pillKey(clip)
            } else {
                currentShot?.let { prefs.dismissedShot = it.uri.toString() }
                currentShot = null
            }
            updatePill()
        }
    }

    override fun onDestroy() {
        clipboard().removePrimaryClipChangedListener(clipListener)
        mainHandler.removeCallbacks(amplitudeRunnable)
        voiceHelper?.cancel()
        hideRecordingOverlay()
        voiceScope.cancel()
        super.onDestroy()
    }

}
