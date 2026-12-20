package io.github.goodlight999.eyewear

import android.app.Application
import android.app.DownloadManager
import androidx.test.core.app.ApplicationProvider
import io.github.goodlight999.eyewear.model.ModelFile
import io.github.goodlight999.eyewear.model.ModelManager
import io.github.goodlight999.eyewear.model.ModelSpec
import io.github.goodlight999.eyewear.core.ModelStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/** 手で置いたモデルの確かめ方と、配布元に問い合わせられないときの動き。 */
@RunWith(RobolectricTestRunner::class)
class ModelManagerTest {
    private lateinit var app: Application
    private lateinit var server: MockWebServer
    private lateinit var models: ModelManager

    @Before fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        server = MockWebServer().apply { start() }
        models = ModelManager(app)
    }

    @After fun tearDown() = server.shutdown()

    private fun spec(path: String = "/model.bin") = ModelSpec(
        id = "test-${System.nanoTime()}", label = "試験", note = "",
        files = listOf(ModelFile(server.url(path).toString(), "model.bin", 10)),
    )

    private fun place(spec: ModelSpec, size: Int) = models.file(spec, "model.bin").apply { writeBytes(ByteArray(size)) }

    private fun requests() = shadowOf(app.getSystemService(DownloadManager::class.java)).requestCount

    @Test fun matchingSizeKeepsTheFileAndMakesItReady() = runBlocking {
        val s = spec()
        place(s, 1234)
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "/elsewhere").setHeader("X-Linked-Size", "1234"))
        val notes = models.download(s, wifiOnly = true)
        assertTrue(notes.joinToString(), notes.single().contains("一致"))
        assertTrue(models.isReady(s))
        assertEquals(0, requests())
        assertEquals("HEAD", server.takeRequest().method)
    }

    @Test fun redirectThenContentLengthIsFollowed() = runBlocking {
        val s = spec()
        place(s, 500)
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "/real"))
        server.enqueue(MockResponse().setResponseCode(200).setHeader("Content-Length", "500"))
        val notes = models.download(s, wifiOnly = true)
        assertTrue(notes.joinToString(), notes.single().contains("一致"))
        assertTrue(models.isReady(s))
    }

    @Test fun differentSizeIsDownloadedAgain() = runBlocking {
        val s = spec()
        val f = place(s, 500)
        server.enqueue(MockResponse().setResponseCode(200).setHeader("Content-Length", "501"))
        val notes = models.download(s, wifiOnly = true)
        assertTrue(notes.joinToString(), notes.single().contains("違う"))
        assertFalse(f.exists())
        assertEquals(1, requests())
    }

    @Test fun serverErrorKeepsTheFile() = runBlocking {
        val s = spec()
        val f = place(s, 500)
        server.enqueue(MockResponse().setResponseCode(500))
        val notes = models.download(s, wifiOnly = true)
        assertTrue(notes.joinToString(), notes.single().contains("比べられなかった"))
        assertTrue(f.exists())
        assertEquals(0, requests())
        assertFalse(models.isReady(s))
    }

    @Test fun unreachableServerKeepsTheFile() = runBlocking {
        val s = spec()
        val f = place(s, 500)
        server.shutdown()
        val notes = models.download(s, wifiOnly = true)
        assertTrue(notes.joinToString(), notes.single().contains("比べられなかった"))
        assertTrue(f.exists())
        assertEquals(0, requests())
    }

    @Test fun missingFileIsSimplyRequested() = runBlocking {
        val s = spec()
        val notes = models.download(s, wifiOnly = true)
        assertTrue(notes.isEmpty())
        assertEquals(1, requests())
        assertEquals(0, server.requestCount)
    }

    @Test fun deleteRemovesEverything() = runBlocking {
        val s = spec()
        place(s, 100)
        models.delete(s)
        assertEquals(0L, models.usedBytes(s))
        assertFalse(models.isReady(s))
    }

    // ---- 実機で見つかった不具合（取得の連打・同時取得・取得中の翻訳）の再現 ----

    private val dm get() = shadowOf(app.getSystemService(DownloadManager::class.java))

    private fun setStatus(id: Long, status: Int, bytes: Long = 0, total: Long = 0) {
        val r = org.robolectric.shadow.api.Shadow.extract<org.robolectric.shadows.ShadowDownloadManager.ShadowRequest>(dm.getRequest(id))
        r.status = status; r.bytesSoFar = bytes; r.totalSize = total
    }

    private fun multi(n: Int) = ModelSpec(
        id = "multi-${System.nanoTime()}", label = "複数", note = "",
        files = (1..n).map { ModelFile(server.url("/f$it").toString(), "f$it.bin", 100) },
    )

    @Test fun queuedFilesAreStillSeenAsDownloading() = runBlocking {
        // 順番待ちのあいだは保存先がまだ決まらず、以前は「取得していない」に見えて取得ボタンが復活していた
        val s = multi(3)
        models.download(s, wifiOnly = true)
        assertEquals(3, requests())
        (0 until 3).forEach { i -> setStatus(dmIds()[i], DownloadManager.STATUS_PENDING) }
        val st = models.status(s)
        assertTrue("$st", st is ModelStatus.Downloading)
        assertEquals("順番を待っています", (st as ModelStatus.Downloading).note)
        // もう一度押しても二重に頼まない
        models.download(s, wifiOnly = true)
        assertEquals(3, requests())
    }

    private fun dmIds(): List<Long> {
        val out = ArrayList<Long>()
        app.getSystemService(DownloadManager::class.java).query(DownloadManager.Query()).use { c ->
            val id = c.getColumnIndexOrThrow(DownloadManager.COLUMN_ID)
            while (c.moveToNext()) out += c.getLong(id)
        }
        return out.sorted()
    }

    @Test fun manyPressesAtOnceRequestEachFileOnce() = runBlocking {
        val a = multi(5)
        val b = multi(1)
        coroutineScope {
            repeat(8) { launch(Dispatchers.IO) { models.download(a, wifiOnly = true) } }
            repeat(8) { launch(Dispatchers.IO) { models.download(b, wifiOnly = true) } }
        }
        // 状態を「進行中」にしたうえで、まだ押しても増えない
        dmIds().forEach { setStatus(it, DownloadManager.STATUS_RUNNING, 10, 100) }
        repeat(3) { models.download(a, wifiOnly = true); models.download(b, wifiOnly = true) }
        assertEquals(6, requests())
    }

    @Test fun anotherModelDownloadingDoesNotHideAReadyOne() = runBlocking {
        val ready = spec()
        place(ready, 1234)
        server.enqueue(MockResponse().setResponseCode(200).setHeader("Content-Length", "1234"))
        models.download(ready, wifiOnly = true)
        assertTrue(models.isReady(ready))
        val other = multi(2)
        models.download(other, wifiOnly = true)
        dmIds().forEach { setStatus(it, DownloadManager.STATUS_RUNNING, 10, 100) }
        assertTrue(models.status(other) is ModelStatus.Downloading)
        assertTrue(models.isReady(ready))
    }

    @Test fun cancelStopsTheDownloadAndLetsItStartAgain() = runBlocking {
        val s = multi(2)
        models.download(s, wifiOnly = true)
        dmIds().forEach { setStatus(it, DownloadManager.STATUS_RUNNING, 10, 100) }
        models.cancel(s)
        assertEquals(0, requests())
        assertEquals(ModelStatus.Absent, models.status(s))
        models.download(s, wifiOnly = true)
        assertEquals(2, requests())
    }

    @Test fun failedDownloadIsReportedAndCanBeRetried() = runBlocking {
        val s = multi(1)
        models.download(s, wifiOnly = true)
        setStatus(dmIds().single(), DownloadManager.STATUS_FAILED)
        assertTrue(models.status(s) is ModelStatus.Failed)
        models.download(s, wifiOnly = true)
        assertEquals("失敗した取得は片づけてから1件だけ頼み直す", 1, requests())
    }

    @Test fun deleteWhileDownloadingStopsTheDownload() = runBlocking {
        val s = multi(2)
        models.download(s, wifiOnly = true)
        dmIds().forEach { setStatus(it, DownloadManager.STATUS_RUNNING, 10, 100) }
        models.delete(s)
        assertEquals(0, requests())
        assertEquals(ModelStatus.Absent, models.status(s))
    }
}
