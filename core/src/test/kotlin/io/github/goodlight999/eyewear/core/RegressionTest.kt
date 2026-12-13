package io.github.goodlight999.eyewear.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RegressionTest {
    @Test fun rejectIncompleteDownloads() {
        val ok = DownloadState(10L, false, true, 123L, 123L)
        assertTrue(ok.complete(123L))
        assertTrue(ok.copy(total = -1L).complete(123L))
        assertFalse(ok.copy(active = true).complete(123L))
        assertFalse(ok.copy(successful = false).complete(123L))
        assertFalse(ok.copy(total = 124L).complete(123L))
        assertFalse(ok.complete(122L))
        assertFalse(ok.copy(bytes = 0L, total = 0L).complete(0L))
    }

    @Test fun keepOriginalOffsetsAndAvoidPartialNames() {
        val router = AgentRouter()
        assertEquals("İstanbul", router.route("ＣＨＡＴＧＰＴ、İstanbul").body)
        assertEquals(AgentTarget.CHATGPT, router.route("museum hours").target)
        assertEquals(AgentTarget.MUSE, router.route("Museさん、こんにちは").target)
    }
}
