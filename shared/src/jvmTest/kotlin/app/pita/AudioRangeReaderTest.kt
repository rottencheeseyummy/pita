package app.pita

import app.pita.core.PitaError
import app.pita.core.pitaHttp
import app.pita.provider.ResolvedStream
import app.pita.provider.YouTubeMusicProvider
import app.pita.provider.retryAudioLookup
import io.ktor.client.engine.okhttp.OkHttp
import kotlinx.coroutines.test.runTest
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import java.io.IOException
import java.net.SocketTimeoutException
import kotlin.test.*

class AudioRangeReaderTest {
    private val source = ResolvedStream.Direct("https://audio.invalid/song", contentLength = 8, itag = 140)
    private fun client(reply: (Request) -> Response) =
        OkHttpClient.Builder().addInterceptor { reply(it.request()) }.build()

    private fun Request.reply(code: Int, data: String = "", span: String? = null) =
        Response.Builder().request(this).protocol(Protocol.HTTP_1_1).code(code).message("test")
            .apply { if (span != null) header("Content-Range", "bytes $span") }
            .body(data.toResponseBody()).build()

    private fun AudioRangeReader.collect(): String = use {
        assertNull(open())
        val buffer = ByteArray(3)
        buildString {
            while (true) {
                val n = read(buffer, 0, buffer.size)
                if (n < 0) break
                append(String(buffer, 0, n))
            }
        }
    }

    @Test fun resumesAfterEarlyEofAndTimeout() {
        val requests = mutableListOf<String?>()
        val http = client {
            requests += it.header("Range")
            when (requests.size) {
                1 -> it.reply(206, "abc", "0-7/8")
                2 -> throw SocketTimeoutException()
                else -> it.reply(206, "defgh", "3-7/8")
            }
        }
        assertEquals("abcdefgh", AudioRangeReader(http, source, 0, null) { null }.collect())
        assertEquals(listOf("bytes=0-7", "bytes=3-7", "bytes=3-7"), requests.toList().filterNotNull())
    }

    @Test fun refreshPreservesOffsetAndEnd() {
        val http = client {
            when {
                it.header("Range") == "bytes=2-6" -> it.reply(206, "cd", "2-3/8")
                it.url.encodedPath == "/song" -> it.reply(410)
                else -> {
                    assertEquals("bytes=4-6", it.header("Range"))
                    it.reply(206, "efg", "4-6/8")
                }
            }
        }
        assertEquals("cdefg", AudioRangeReader(http, source, 2, 6) {
            source.copy(url = "https://audio.invalid/new")
        }.collect())
    }

    @Test fun refusesWrongOffsetOrIncompatibleRefresh() {
        for (code in listOf(200, 206, 403)) {
            val http = client { it.reply(code, "abcdefgh", "0-7/8") }
            assertFailsWith<IOException> {
                AudioRangeReader(http, source, 4, null) { source.copy(itag = 251) }.collect()
            }
        }
    }

    @Test fun transientFailuresAreBoundedAndRateLimitsAreRespected() {
        for (code in listOf(503, 429)) {
            var count = 0
            val http = client { count++; it.reply(code) }
            assertFailsWith<IOException> { AudioRangeReader(http, source, 0, null) { null }.collect() }
            assertEquals(if (code == 503) 3 else 1, count)
        }
    }

    @Test fun retriesOnlyTemporaryLookupFailure() = runTest {
        var calls = 0
        assertEquals("ok", retryAudioLookup { if (++calls == 1) throw PitaError.Offline() else "ok" })
        assertFailsWith<PitaError.NotPlayable> {
            retryAudioLookup { calls++; throw PitaError.NotPlayable("unavailable") }
        }
        assertEquals(3, calls)
    }

    @Test fun proxyServesExactTailAndRejectsInvalidSeek() {
        val http = pitaHttp(OkHttp.create())
        val proxy = DesktopAudioProxy(YouTubeMusicProvider(http), client {
            assertEquals("bytes=5-7", it.header("Range"))
            it.reply(206, "fgh", "5-7/8")
        })
        try {
            val url = proxy.register("test", source)
            val player = OkHttpClient()
            fun get(range: String) = player.newCall(Request.Builder().url(url).header("Range", range).build()).execute()
            get("bytes=-3").use {
                assertEquals(206, it.code)
                assertEquals("bytes 5-7/8", it.header("Content-Range"))
                assertEquals("fgh", it.body.string())
            }
            get("bytes=8-").use { assertEquals(416, it.code) }
        } finally {
            proxy.stop()
            http.close()
        }
    }
}
