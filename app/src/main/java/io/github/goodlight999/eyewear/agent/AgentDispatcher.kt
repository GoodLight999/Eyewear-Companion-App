package io.github.goodlight999.eyewear.agent

import android.content.Context
import io.github.goodlight999.eyewear.AgentRoute
import io.github.goodlight999.eyewear.AppState
import io.github.goodlight999.eyewear.Settings
import io.github.goodlight999.eyewear.core.AgentTarget
import io.github.goodlight999.eyewear.core.RoutedCommand

/** エージェントの返事（読み上げる文章）。null なら読み上げるものはない。 */
data class AgentOutcome(val spoken: String?, val route: AgentRoute)

/**
 * 宛先ごとに届け方を選んで送る。
 * おまかせ: 画面が使えれば公式アプリを自動操作、ロック中は Termux の公式CLI、
 * CLI のない Muse はロック中なら受け渡し（通知）。
 */
class AgentDispatcher(private val context: Context, private val settings: Settings) {

    fun resolveRoute(target: AgentTarget): AgentRoute {
        if (target == AgentTarget.MUSE) return AgentRoute.HANDOFF
        val chosen = settings.route(target)
        if (chosen != AgentRoute.AUTO) return chosen
        val auto = AppAutomationService.instance
        if (auto != null && auto.canOperate()) return AgentRoute.AUTOMATE
        val cli = AgentApps.of(target).cliName
        if (cli != null && TermuxBridge.installed(context) && TermuxBridge.permitted(context)) return AgentRoute.CLI
        return AgentRoute.HANDOFF
    }

    suspend fun send(cmd: RoutedCommand, newConversation: Boolean = false): AgentOutcome {
        if (!settings.agentEnabled) return AgentOutcome(null, AgentRoute.AUTO)
        val target = cmd.target
        val text = cmd.body
        if (text.isBlank()) return AgentOutcome("${target.label}への内容が聞き取れませんでした", AgentRoute.AUTO)
        val route = resolveRoute(target)
        AppState.add("送信", "${target.label}（${route.label}）: $text")
        return when (route) {
            AgentRoute.AUTOMATE -> viaAutomation(target, text)
            AgentRoute.CLI -> viaCli(target, text, newConversation)
            AgentRoute.HANDOFF, AgentRoute.AUTO -> {
                val message = when (AppHandoff.handoff(context, target, text)) {
                    AppHandoff.Result.OPENED -> "宛先と文章を確認して送信してください"
                    AppHandoff.Result.NOTIFIED -> "通知を開き、宛先と文章を確認して送信してください"
                    AppHandoff.Result.MISSING -> "送信先のアプリが見つかりません。文章を記録に残しました"
                    AppHandoff.Result.BLOCKED -> "通知が無効です。文章を記録に残しました"
                }
                AppState.add("受け渡し", message)
                AgentOutcome(message, AgentRoute.HANDOFF)
            }
        }
    }

    private suspend fun viaAutomation(target: AgentTarget, text: String): AgentOutcome {
        val svc = AppAutomationService.instance
            ?: return AgentOutcome("自動操作がオフです。設定のユーザー補助で有効にしてください", AgentRoute.AUTOMATE)
        val r = svc.ask(
            target, text,
            timeoutMs = settings.automationTimeoutSec * 1000L,
            goHome = settings.automationGoHome,
        ) { AppState.setStatus(it) }
        return when (r) {
            is AutomationResult.Reply -> {
                AppState.add(target.label, r.text)
                val suffix = if (r.complete) "" else "。まだ続きがあるかもしれません"
                AgentOutcome(r.text + suffix, AgentRoute.AUTOMATE)
            }
            is AutomationResult.Failed -> {
                AppState.add("失敗", "${target.label}: ${r.reason}")
                // 画面ロックで操作できなかったときは CLI に回す
                val cli = AgentApps.of(target).cliName
                if (!r.attempted && settings.route(target) == AgentRoute.AUTO && cli != null && TermuxBridge.installed(context) && TermuxBridge.permitted(context)) {
                    AppState.add("切替", "${target.label}を Termux の CLI で送ります")
                    viaCli(target, text, false)
                } else {
                    AgentOutcome(r.reason, AgentRoute.AUTOMATE)
                }
            }
        }
    }

    private suspend fun viaCli(target: AgentTarget, text: String, newConversation: Boolean): AgentOutcome {
        val cli = AgentApps.of(target).cliName
            ?: return AgentOutcome("この宛先に対応する CLI がありません", AgentRoute.CLI)
        if (!TermuxBridge.installed(context)) return AgentOutcome("Termux が入っていません", AgentRoute.CLI)
        if (!TermuxBridge.permitted(context)) return AgentOutcome("Termux を動かす権限がまだありません", AgentRoute.CLI)
        AppState.setStatus("${target.label}（CLI）の返事を待っています")
        val r = TermuxBridge.ask(
            context, settings.termuxScript, cli, text, newConversation,
            timeoutMs = 10 * 60 * 1000L,
        )
        val out = r.stdout.trim()
        return if (r.error == null && r.exitCode == 0 && out.isNotEmpty()) {
            AppState.add(target.label, out)
            AgentOutcome(out, AgentRoute.CLI)
        } else {
            val why = r.error ?: r.stderr.lines().lastOrNull { it.isNotBlank() } ?: "終了コード ${r.exitCode}"
            AppState.add("失敗", "${target.label}（CLI）: $why")
            AgentOutcome("${target.label}から返事がありませんでした", AgentRoute.CLI)
        }
    }
}
