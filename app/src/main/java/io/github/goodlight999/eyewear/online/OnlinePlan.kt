package io.github.goodlight999.eyewear.online

import io.github.goodlight999.eyewear.ApiKeys
import io.github.goodlight999.eyewear.Settings
import io.github.goodlight999.eyewear.TranslateEngine
import io.github.goodlight999.eyewear.VoiceMode
import io.github.goodlight999.eyewear.core.Languages
import io.github.goodlight999.eyewear.core.PlamoPrompt
import io.github.goodlight999.eyewear.core.online.GateParams
import io.github.goodlight999.eyewear.core.online.GeminiLiveProtocol
import io.github.goodlight999.eyewear.core.online.LiveConfig
import io.github.goodlight999.eyewear.core.online.LiveProtocol
import io.github.goodlight999.eyewear.core.online.OnlineProvider
import io.github.goodlight999.eyewear.core.online.OnlineTier
import io.github.goodlight999.eyewear.core.online.OpenAiTranslateProtocol

/** 設定から決めた、オンライン翻訳の繋ぎ方。 */
class OnlinePlan(
    val provider: OnlineProvider,
    val tier: OnlineTier,
    val protocol: LiveProtocol,
    val cfg: LiveConfig,
    val params: GateParams,
) {
    val label: String get() = "${if (provider == OnlineProvider.GEMINI) "Gemini" else "OpenAI"}・${if (tier == OnlineTier.FREE) "無料枠" else "有料枠"}"

    companion object {
        /** 使えないとき（キーがないなど）は理由を返す。 */
        fun from(s: Settings): Result<OnlinePlan> {
            val tier = if (s.translateEngine == TranslateEngine.ONLINE_FREE) OnlineTier.FREE else OnlineTier.PAID
            val provider = if (tier == OnlineTier.FREE) OnlineProvider.GEMINI else s.paidProvider
            val keyName = when {
                provider == OnlineProvider.OPENAI -> ApiKeys.OPENAI
                tier == OnlineTier.FREE -> ApiKeys.GEMINI_FREE
                else -> ApiKeys.GEMINI_PAID
            }
            val key = s.apiKey(keyName)
                ?: return Result.failure(IllegalStateException("${keyLabel(keyName)}が入っていません（設定の「翻訳」から入れてください）"))
            if (provider == OnlineProvider.OPENAI && OpenAiTranslateProtocol.openAiLang(s.targetLang) !in OpenAiTranslateProtocol.OUTPUT_LANGS) {
                return Result.failure(
                    IllegalStateException("OpenAI は「${Languages.byPlamo(s.targetLang).label}」へは訳せません（訳せるのは13言語）。訳す先か翻訳のしかたを変えてください"),
                )
            }
            val protocol: LiveProtocol = when (provider) {
                OnlineProvider.GEMINI -> GeminiLiveProtocol(key)
                OnlineProvider.OPENAI -> OpenAiTranslateProtocol(key)
            }
            val cfg = LiveConfig(
                targetLang = s.targetLang,
                // 「訳す先の言語で話された声は訳さない」を入れていれば、Gemini は日本語の声に黙る
                echoTargetLanguage = !s.skipOwnLanguage,
                voiceName = voiceName(s.voiceMode),
                instructions = if (provider == OnlineProvider.GEMINI) instructions(s) else null,
                sourceTranscript = provider == OnlineProvider.GEMINI || s.openAiSourceTranscript,
            )
            val params = GateParams(
                // OpenAI には話し終わりを知らせる手段がないので、話し終わりのあとも長めに送り、最後の言葉の訳を出させる
                tailMs = if (provider == OnlineProvider.OPENAI) OPENAI_TAIL_MS else GateParams().tailMs,
                freeTpmLimit = if (tier == OnlineTier.FREE) GeminiLiveProtocol.FREE_TPM else null,
            )
            return Result.success(OnlinePlan(provider, tier, protocol, cfg, params))
        }

        /** OpenAI で、話し終わりのあとも送り続けるミリ秒（変更前と同じ）。 */
        const val OPENAI_TAIL_MS = 2000

        fun keyLabel(name: String) = when (name) {
            ApiKeys.GEMINI_FREE -> "Gemini の無料枠のキー"
            ApiKeys.GEMINI_PAID -> "Gemini の有料枠のキー"
            else -> "OpenAI のキー"
        }

        /** Gemini の用意された声。「話している人に合わせる」と「端末の標準」は、話している人の声に似せる（声の名前を送らない）。 */
        fun voiceName(mode: VoiceMode): String? = when (mode) {
            VoiceMode.FEMALE -> "Kore"
            VoiceMode.MALE -> "Charon"
            VoiceMode.MATCH_SPEAKER, VoiceMode.ENGINE_DEFAULT -> null
        }

        /** 場面の説明・用語集・文体を、Gemini への訳し方の指示にする（何も入れていなければ送らない）。 */
        fun instructions(s: Settings): String? {
            val lines = mutableListOf<String>()
            s.context.trim().takeIf { it.isNotEmpty() }?.let { lines += "Context of this conversation: $it" }
            val g = s.glossaryEntries()
            if (g.isNotEmpty()) {
                lines += "Always use these translations (source => translation):"
                g.forEach { lines += "${it.source} => ${it.target}" }
            }
            if (s.targetLang == "ja") when (s.form) {
                PlamoPrompt.Form.PLAIN -> lines += "Use the plain style (da/de aru) in Japanese."
                PlamoPrompt.Form.POLITE -> lines += "Use the polite style (desu/masu) in Japanese."
                null -> {}
            }
            return lines.joinToString("\n").ifEmpty { null }
        }
    }
}
