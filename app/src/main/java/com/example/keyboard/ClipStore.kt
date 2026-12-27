package com.example.keyboard

import android.content.Context
import android.util.AtomicFile
import java.io.File

/** Grava o histórico no armazenamento privado do app (fora do backup). */
class ClipStore(context: Context, private val clock: () -> Long = System::currentTimeMillis) {
    private val dir = File(context.filesDir, "clipboard").apply { mkdirs() }
    val images = File(dir, "img").apply { mkdirs() }
    private val file = AtomicFile(File(dir, "history.tsv"))
    private val history = ClipHistory.parse(
        try { file.readFully().toString(Charsets.UTF_8) } catch (_: Exception) { "" }
    )

    fun list(): List<Clip> {
        if (history.expire(clock())) save()
        return history.ordered()
    }

    fun find(id: Long) = history.find(id)

    fun add(text: String, time: Long, image: String? = null): Clip? =
        history.add(text, time, clock(), image).also { save() }

    fun togglePin(id: Long) { history.togglePin(id, clock()); save() }
    fun delete(ids: Set<Long>) { history.delete(ids); save() }
    fun edit(id: Long, text: String) = history.edit(id, text).also { save() }
    fun clearUnpinned() { history.clearUnpinned(); save() }

    private fun save() {
        try {
            val out = file.startWrite()
            try {
                out.write(history.serialize().toByteArray(Charsets.UTF_8))
                file.finishWrite(out)
            } catch (e: Exception) {
                file.failWrite(out)
            }
        } catch (e: Exception) {
            android.util.Log.w("ClipStore", "não foi possível gravar", e)
        }
        // imagens que saíram do histórico não ficam no aparelho
        val used = history.ordered().mapNotNull { it.image }.toSet()
        images.listFiles()?.forEach { if (it.name !in used && !it.name.endsWith(".tmp")) it.delete() }
    }
}
