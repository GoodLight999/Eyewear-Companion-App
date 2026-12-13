package io.github.goodlight999.eyewear.translate

import io.github.goodlight999.eyewear.core.PlamoPrompt
import java.io.File

/**
 * PLaMo 3 Translate（GGUF）で端末内翻訳。
 * 直前の訳を数件プロンプトに含めて、用語や口調をそろえる。
 */
class PlamoTranslator(model: File, threads: Int, private val nCtx: Int = 2048) {
    private var handle: Long = LlamaNative.nativeLoad(model.absolutePath, threads, nCtx)
    private val history = ArrayDeque<PlamoPrompt.Turn>()

    init {
        require(handle != 0L) { "翻訳モデルを読み込めませんでした: ${model.name}" }
    }

    fun translate(
        text: String,
        sourceLang: String,
        targetLang: String,
        form: PlamoPrompt.Form?,
        historyTurns: Int,
        glossary: List<PlamoPrompt.GlossaryEntry>,
        context: String?,
    ): String {
        if (text.isBlank()) return ""
        while (history.size > historyTurns) history.removeFirst()
        val prompt = PlamoPrompt.build(
            text = text,
            targetLang = targetLang,
            sourceLang = sourceLang,
            form = form,
            history = history.toList().takeLast(historyTurns),
            glossary = glossary,
            context = context,
        )
        // 出力は原文のおよそ3倍のトークンを上限にする（暴走対策）
        val maxTokens = (text.length * 3 + 32).coerceIn(64, 768)
        val out = PlamoPrompt.trimOutput(LlamaNative.nativeGenerate(handle, prompt, maxTokens))
        if (out.isNotEmpty() && historyTurns > 0) {
            history.addLast(PlamoPrompt.Turn(text, out))
            while (history.size > historyTurns) history.removeFirst()
        }
        return out
    }

    fun clearHistory() = history.clear()

    @Synchronized fun cancel() = LlamaNative.nativeCancel(handle)

    @Synchronized fun release() {
        LlamaNative.nativeFree(handle)
        handle = 0L
    }
}
