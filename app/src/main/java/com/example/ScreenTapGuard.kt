package com.example

import android.app.Dialog
import android.os.SystemClock
import android.view.MotionEvent
import android.view.Window

/** Porta própria das janelas do app: não disputa com o [TapGate] dos cliques. */
private val screenGate = TapGate()

/** Aplica o anti toque duplo a tudo na janela (interruptores e botões de diálogo inclusive). */
fun Window.guardTaps() {
    val original = callback ?: return
    callback = object : Window.Callback by original {
        private var swallow = false
        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                swallow = !screenGate.accept(SystemClock.uptimeMillis())
            }
            return swallow || original.dispatchTouchEvent(event)
        }
    }
}

fun <T : Dialog> T.guardTaps(): T = apply { window?.guardTaps() }
