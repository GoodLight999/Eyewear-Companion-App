package io.github.goodlight999.eyewear

import android.app.Application
import android.app.DownloadManager
import androidx.test.core.app.ApplicationProvider
import io.github.goodlight999.eyewear.model.ModelFile
import io.github.goodlight999.eyewear.model.ModelManager
import io.github.goodlight999.eyewear.model.ModelSpec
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

    @Test fun deleteRemovesEverything() {
        val s = spec()
        place(s, 100)
        models.delete(s)
        assertEquals(0L, models.usedBytes(s))
        assertFalse(models.isReady(s))
    }
}
