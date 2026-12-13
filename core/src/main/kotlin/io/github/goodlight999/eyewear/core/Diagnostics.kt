package io.github.goodlight999.eyewear.core

/**
 * 機器の選び方。アドレスが指定されていないときに使う。
 * - 名前に Eyewear を含む機器が1台ならそれ（2台以上なら決めない）
 * - 1台もなければ、いまつながっている機器が1台だけのときにそれ（名前を変えたメガネのため）
 */
object DevicePick {
    fun pick(candidates: List<Pair<String?, String>>, connected: Set<String>): String? {
        val named = candidates.filter { it.first?.contains("Eyewear", ignoreCase = true) == true }
        if (named.isNotEmpty()) return named.singleOrNull()?.second
        val up = connected.map { it.uppercase() }.toSet()
        return candidates.filter { it.second.uppercase() in up }.singleOrNull()?.second
    }
}

/**
 * 診断画面に出す返事の書き方。中身はそのまま見せ、接続先のアドレスや名前など人や端末を特定できる値だけ伏せる。
 * - 接続先一覧（2B 31）: tag4 のアドレスと tag9 の名前
 * - 優先端末・接続操作（2B 32 / 33）: アドレス
 * - 機器情報（01 07）: ソフトの版（tag7）と型番（tag10）以外（製造番号が入ることがあるため）
 * - 0x2B36 と、上以外の命令の 6 バイトの値（アドレスの可能性が高い）
 */
object MbbRedact {
    private fun hidden(t: MbbTlv) = "${t.tag}:<${t.value.size}バイト伏せ>"

    fun describe(p: MbbPacket): String {
        val parts = p.tlvs.map { t ->
            val hide = when (p.op) {
                Mbb.PEERS -> t.tag == 4 || t.tag == 9 || t.value.size == 6
                Mbb.PREFERRED, Mbb.HOST_ACTION, 0x2B36 -> t.value.isNotEmpty()
                Mbb.VERSION -> t.tag != 7 && t.tag != 10 && t.value.isNotEmpty()
                else -> t.value.size == 6
            }
            if (hide) hidden(t) else t.toString()
        }
        return "%02X %02X %s".format(p.service, p.command, parts.joinToString(" "))
    }
}
