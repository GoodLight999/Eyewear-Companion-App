package io.github.goodlight999.eyewear.core

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive

/**
 * 設定の書き出しと読み込み（JSON）。入れ直しや機種変更のときに使う。
 * 設定は名前と型つきで書く（文字・真偽・整数・長整数・小数・文字の集まり）。API キーは含めるときだけ別の欄に平文で書く。
 */
object SettingsBackup {
    const val FORMAT = "eyewear-companion-settings"
    const val VERSION = 1

    /** 読み込んだ中身。[settings] の値は String / Boolean / Int / Long / Float / Set<String> のどれか。 */
    data class Parsed(val settings: Map<String, Any>, val keys: Map<String, String>, val skipped: Int)

    class BadFile(message: String) : Exception(message)

    private val NAME = Regex("[A-Za-z0-9_]{1,64}")

    fun encode(settings: Map<String, Any?>, keys: Map<String, String>?, createdAt: String): String {
        val s = JsonObject()
        for ((name, v) in settings.toSortedMap()) {
            if (!NAME.matches(name)) continue
            val e = JsonObject()
            when (v) {
                is String -> { e.addProperty("t", "s"); e.addProperty("v", v) }
                is Boolean -> { e.addProperty("t", "b"); e.addProperty("v", v) }
                is Int -> { e.addProperty("t", "i"); e.addProperty("v", v) }
                is Long -> { e.addProperty("t", "l"); e.addProperty("v", v) }
                is Float -> { e.addProperty("t", "f"); e.addProperty("v", v) }
                is Set<*> -> {
                    e.addProperty("t", "ss")
                    e.add("v", com.google.gson.JsonArray().apply { v.filterIsInstance<String>().sorted().forEach { add(it) } })
                }
                else -> continue
            }
            s.add(name, e)
        }
        val root = JsonObject().apply {
            addProperty("format", FORMAT)
            addProperty("version", VERSION)
            addProperty("createdAt", createdAt)
            add("settings", s)
            if (keys != null) add("apiKeys", JsonObject().apply { keys.toSortedMap().forEach { (k, v) -> addProperty(k, v) } })
        }
        return com.google.gson.GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create().toJson(root)
    }

    /** 読む。このアプリの書き出したファイルでなければ [BadFile]。型の合わない項目は飛ばして数える。 */
    fun decode(text: String): Parsed {
        val root = runCatching { JsonParser.parseString(text) }.getOrNull()
            ?.takeIf { it.isJsonObject }?.asJsonObject
            ?: throw BadFile("JSON として読めませんでした")
        if (root.get("format")?.takeIf { it.isJsonPrimitive }?.asString != FORMAT) throw BadFile("このアプリの設定ファイルではありません")
        val version = root.get("version")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asInt ?: 0
        if (version < 1) throw BadFile("このアプリの設定ファイルではありません（版の番号がありません）")
        if (version > VERSION) throw BadFile("新しい版のアプリで書き出したファイルです。アプリを新しくしてから読み込んでください")
        val out = LinkedHashMap<String, Any>()
        var skipped = 0
        root.get("settings")?.takeIf { it.isJsonObject }?.asJsonObject?.entrySet()?.forEach { (name, el) ->
            val v = runCatching { value(el.asJsonObject) }.getOrNull()
            if (!NAME.matches(name) || v == null) skipped++ else out[name] = v
        }
        val keys = LinkedHashMap<String, String>()
        root.get("apiKeys")?.takeIf { it.isJsonObject }?.asJsonObject?.entrySet()?.forEach { (name, el) ->
            val v = (el as? JsonPrimitive)?.takeIf { it.isString }?.asString
            if (NAME.matches(name) && !v.isNullOrBlank()) keys[name] = v else skipped++
        }
        return Parsed(out, keys, skipped)
    }

    private fun value(e: JsonObject): Any? {
        val v = e.get("v") ?: return null
        return when (e.get("t")?.asString) {
            "s" -> v.asJsonPrimitive.takeIf { it.isString }?.asString
            "b" -> v.asJsonPrimitive.takeIf { it.isBoolean }?.asBoolean
            "i" -> v.asJsonPrimitive.takeIf { it.isNumber }?.asNumber?.toString()?.toIntOrNull()
            "l" -> v.asJsonPrimitive.takeIf { it.isNumber }?.asNumber?.toString()?.toLongOrNull()
            "f" -> v.asJsonPrimitive.takeIf { it.isNumber }?.asFloat?.takeIf { it.isFinite() }
            "ss" -> v.takeIf { it.isJsonArray }?.asJsonArray?.mapNotNull { x -> (x as? JsonPrimitive)?.takeIf { it.isString }?.asString }?.toSet()
            else -> null
        }
    }
}
