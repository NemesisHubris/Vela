package app.vela.core.safety

import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A streamed reply is whole or null: never cut short, never an exception. */
class SafetyStreamTest {
    private val url = "https://example.test/x"

    private fun fetcher(code: Int, body: String, maxStreamBytes: Long = 1_000): SafetyFetcher {
        val client = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("m").body(body.toResponseBody(null)).build()
        }).build()
        return SafetyFetcher(OkHttpSafetyHttp(client, maxBytes = 10, maxStreamBytes = maxStreamBytes))
    }

    @Test fun `a body over the buffered cap still streams`() = runBlocking {
        assertEquals(500, fetcher(200, "x".repeat(500)).stream(url) { it.readUtf8().length })
        assertNull(fetcher(200, "x".repeat(500)).get(url))
    }

    @Test fun `a body over the stream cap is a failure`() = runBlocking {
        assertNull(fetcher(200, "x".repeat(500), maxStreamBytes = 499).stream(url) { it.readUtf8() })
    }

    @Test fun `an error status is a failure and is never parsed`() = runBlocking {
        var parsed = false
        assertNull(fetcher(500, "[]").stream(url) { parsed = true })
        assertEquals(false, parsed)
    }

    @Test fun `bodies that do not parse are failures and hold the host back after three`() = runBlocking {
        val f = fetcher(200, "nonsense")
        repeat(SafetyFetcher.CONSECUTIVE_FAILURES) { assertNull(f.stream<String>(url) { throw IllegalArgumentException("bad") }) }
        assertTrue(f.backingOff(url))
        assertNull(f.stream(url) { it.readUtf8() })
        assertEquals(SafetyFetcher.CONSECUTIVE_FAILURES, f.requests)
    }

    @Test fun `a transport with no stream of its own hands over the read body`() = runBlocking {
        assertEquals("[1]", SafetyFetcher(FakeHttp { ok("[1]") }).stream(url) { it.readUtf8() })
    }
}
