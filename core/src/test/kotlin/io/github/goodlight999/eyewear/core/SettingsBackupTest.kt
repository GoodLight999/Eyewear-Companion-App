package io.github.goodlight999.eyewear.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class SettingsBackupTest {
    private val sample: Map<String, Any?> = mapOf(
        "targetLang" to "ja",
        "speakTranslation" to false,
        "speechRate" to 135,
        "big" to 12_345_678_901L,
        "onlineCostUsd" to 0.25f,
        "tags" to setOf("b", "a"),
        "context" to "会議の場面\n「引用」と \"記号\" <tag>",
        "nothing" to null,
    )

    @Test fun everyTypeComesBackTheSame() {
        val text = SettingsBackup.encode(sample, null, "2026-12-23")
        val p = SettingsBackup.decode(text)
        assertEquals(sample.filterValues { it != null }, p.settings)
        assertTrue(p.keys.isEmpty())
        assertTrue(!text.contains("apiKeys"))
    }

    @Test fun keysAreWrittenOnlyWhenAsked() {
        val text = SettingsBackup.encode(sample, mapOf("geminiFreeKey" to "AIza-test"), "2026-12-23")
        assertEquals(mapOf("geminiFreeKey" to "AIza-test"), SettingsBackup.decode(text).keys)
    }

    @Test fun otherFilesAreRefused() {
        assertFailsWith<SettingsBackup.BadFile> { SettingsBackup.decode("not json") }
        assertFailsWith<SettingsBackup.BadFile> { SettingsBackup.decode("""{"format":"other","settings":{}}""") }
        assertFailsWith<SettingsBackup.BadFile> { SettingsBackup.decode("""{"format":"eyewear-companion-settings","version":99}""") }
        assertFailsWith<SettingsBackup.BadFile> { SettingsBackup.decode("""{"format":"eyewear-companion-settings","settings":{}}""") }
        assertFailsWith<SettingsBackup.BadFile> { SettingsBackup.decode("""{"format":"eyewear-companion-settings","version":0,"settings":{}}""") }
    }

    @Test fun badEntriesAreSkippedAndCounted() {
        val text = """
            {"format":"eyewear-companion-settings","version":1,"settings":{
              "ok":{"t":"i","v":3},
              "wrongType":{"t":"i","v":"three"},
              "bad name!":{"t":"s","v":"x"},
              "unknown":{"t":"zz","v":1},
              "huge":{"t":"f","v":1e500}
            },"apiKeys":{"k":"","j":123}}
        """.trimIndent()
        val p = SettingsBackup.decode(text)
        assertEquals(mapOf<String, Any>("ok" to 3), p.settings)
        assertEquals(6, p.skipped)
    }
}
