package io.github.goodlight999.eyewear.core

/**
 * 読み上げ（TTS）の声の性別。Android は声の性別を教えてくれないので、名前から判断する。
 * 1. 名前に「#male」「#female」が入っていればそれに従う（Google の古い形式 en-us-x-sfg#male_1-local など）
 * 2. Google 音声サービスの声の名前（ja-jp-x-jac-local の jac の部分）を下の表で引く
 * 表は RT-Voice PRO の資料（Android 11 / Google TTS、2021-08-27 に確認された一覧）にもとづく。
 * 表にない声（他社の読み上げエンジンなど）は null。
 */
object TtsVoices {
    private val GOOGLE: Map<String, VoiceGender> = buildMap {
        fun f(prefix: String, vararg codes: String) = codes.forEach { put("$prefix-x-$it", VoiceGender.FEMALE) }
        fun m(prefix: String, vararg codes: String) = codes.forEach { put("$prefix-x-$it", VoiceGender.MALE) }
        f("ja-jp", "htm", "jab"); m("ja-jp", "jac", "jad")
        f("en-us", "iob", "iog", "sfg", "tpc", "tpf"); m("en-us", "iol", "iom", "tpd")
        f("en-gb", "fis", "gba", "gbc", "gbg"); m("en-gb", "gbb", "gbd", "rjs")
        f("en-au", "afh", "aua"); m("en-au", "aub", "aud")
        f("cmn-cn", "ccc", "ssa"); m("cmn-cn", "ccd", "cce")
        f("cmn-tw", "ctc"); m("cmn-tw", "ctd", "cte")
        f("ko-kr", "ism"); m("ko-kr", "koc", "kod")
        f("fr-fr", "fra", "frc", "vlf"); m("fr-fr", "frb", "frd")
        f("fr-ca", "caa", "cac"); m("fr-ca", "cab", "cad")
        f("de-de", "nfh"); m("de-de", "deb", "deg")
        f("es-es", "eea", "eec", "eee"); m("es-es", "eed", "eef")
        f("es-us", "esc"); m("es-us", "esd")
        f("it-it", "itb", "kda"); m("it-it", "itc", "itd")
        f("pt-br", "afs"); f("pt-pt", "jfb", "sfs"); m("pt-pt", "jmn", "pmj")
        f("nl-nl", "lfc", "tfb", "yfr"); m("nl-nl", "bmh", "dma")
        f("pl-pl", "afb", "oda", "zfg"); m("pl-pl", "bmg", "jmk")
        f("el-gr", "vfz")
        f("vi-vn", "gft", "vic", "vie"); m("vi-vn", "vid")
        f("ar-xa", "arc", "arz"); m("ar-xa", "ard", "are")
    }

    fun genderOf(voiceName: String): VoiceGender? {
        val name = voiceName.lowercase()
        if ("#female" in name) return VoiceGender.FEMALE
        if ("#male" in name) return VoiceGender.MALE
        val m = Regex("^([a-z]{2,3}-[a-z]{2})-x-([a-z]{3})").find(name) ?: return null
        return GOOGLE["${m.groupValues[1]}-x-${m.groupValues[2]}"]
    }
}
