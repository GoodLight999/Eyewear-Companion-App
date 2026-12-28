package io.github.goodlight999.eyewear.core

/** 名前を変更した機器は候補として提示し、ユーザーが選んだアドレスを保存する。 */
object DevicePick {
    fun automatic(candidates: List<Pair<String?, String>>): String? =
        candidates.singleOrNull { it.first?.contains("Eyewear", ignoreCase = true) == true }?.second

    fun suggestion(candidates: List<Pair<String?, String>>, connected: Set<String>): String? {
        if (candidates.any { it.first?.contains("Eyewear", ignoreCase = true) == true }) return null
        val up = connected.map { it.uppercase() }.toSet()
        return candidates.filter { it.second.uppercase() in up }.singleOrNull()?.second
    }
}

/** 不明な応答には名前や識別子が含まれ得る。診断には既知の項目と単一バイトの値だけ残す。 */
object MbbRedact {
    private fun hidden(t: MbbTlv) = "${t.tag}:<${t.value.size}バイト伏せ>"

    fun describe(p: MbbPacket): String {
        val parts = p.tlvs.map { t ->
            val hide = when (p.op) {
                Mbb.PEERS -> t.tag !in listOf(2, 3, 5, 7, 8) || t.value.size !in 1..2
                Mbb.PREFERRED, Mbb.HOST_ACTION, 0x2B36 -> t.value.isNotEmpty()
                Mbb.VERSION -> t.tag != 7 && t.tag != 10 && t.value.isNotEmpty()
                // 言語の一覧と、鳴らす状態（左右と状態の2バイト）は、人や機器を指す値ではないので残す
                Mbb.LANGUAGE_READ -> false
                Mbb.RING_READ -> t.value.size > 2
                else -> t.value.size > 1 && !(p.op in listOf(Mbb.BATTERY, Mbb.BATTERY_NOTIFY) && t.tag in 2..3 && t.value.size <= 3)
            }
            if (hide) hidden(t) else t.toString()
        }
        return "%02X %02X %s".format(p.service, p.command, parts.joinToString(" "))
    }
}
