package app.vela.core.safety

import app.vela.core.data.OpenServiceDials
import app.vela.core.net.GoogleTransport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.Buffer
import okio.BufferedSource
import okio.ForwardingSource
import okio.Source
import okio.buffer
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.resume
import kotlin.math.min

/**
 * The HTTP library's own name. Several of the portals (every Socrata city, the Australian and Irish statistics
 * offices) refuse a name their filter does not know, [app.vela.core.VelaConfig.VELA_UA] included, and accept this one.
 * Nominatim and Overpass ask for a contactable name and get [app.vela.core.VelaConfig.VELA_UA].
 */
private val SAFETY_UA = "okhttp/${okhttp3.OkHttp.VERSION}"

/** [body] is null when the reply was not a 2xx or was larger than the transport's cap. [retryAfterMs] carries a Retry-After answer in milliseconds when the server sent seconds. */
class SafetyReply(val status: Int, val body: String?, val retryAfterMs: Long? = null)

/** The network seam: tests pass a fake. A null reply means the call failed at the socket. A non-null [body] makes it a JSON POST (CKAN's SQL endpoint takes nothing else). */
fun interface SafetyHttp {
    suspend fun get(url: String, headers: Map<String, String>, body: String?): SafetyReply?

    /** The raw body of a GET (zip files, protobuf); null on any failure. Transports that cannot do binary leave this null. */
    suspend fun getBytes(url: String, headers: Map<String, String>): ByteArray? = null

    /**
     * Hands a 2xx body to [parse] as it arrives, so a large reply is never held whole. Null on any failure, [parse] throwing included.
     * This default reads the body first; a transport with a real stream overrides it.
     */
    suspend fun <T : Any> stream(url: String, headers: Map<String, String>, body: String?, parse: (BufferedSource) -> T): T? =
        get(url, headers, body)?.body?.let { parse(Buffer().writeUtf8(it)) }
}

/** OkHttp transport: GET (POST only for a [SafetyHttp.get] with a body), no cookies, no key; cancelling the coroutine cancels the call; a body over [maxBytes], or over [maxStreamBytes] when it is streamed, is dropped. */
class OkHttpSafetyHttp(
    private val client: OkHttpClient = defaultClient(),
    private val maxBytes: Long = 8L * 1024 * 1024,
    private val maxStreamBytes: Long = 32L * 1024 * 1024,
) : SafetyHttp {
    /** A large reply can take longer than the client's timeouts, to start as well as to arrive (a year of New York or Chicago starts after 20 seconds when nobody asked lately); the caller's own deadline ends it. */
    private val streamClient by lazy { client.newBuilder().callTimeout(0, TimeUnit.SECONDS).readTimeout(0, TimeUnit.SECONDS).build() }

    override suspend fun get(url: String, headers: Map<String, String>, body: String?): SafetyReply? =
        exchange(client, request(url, headers, body)) { r ->
            val text = if (r.isSuccessful) buffered(r)?.readUtf8() else null
            SafetyReply(r.code, text, retryAfterMs(r.header("Retry-After")))
        }

    override suspend fun <T : Any> stream(url: String, headers: Map<String, String>, body: String?, parse: (BufferedSource) -> T): T? =
        exchange(streamClient, request(url, headers, body)) { r ->
            if (r.isSuccessful) parse(CappedSource(r.body.source(), maxStreamBytes).buffer()) else null
        }

    private fun request(url: String, headers: Map<String, String>, body: String?): Request? = try {
        val b = Request.Builder().url(url).header("User-Agent", SAFETY_UA)
            .header("Accept", "application/json, text/csv;q=0.9, */*;q=0.5").header("Accept-Language", "en-US,en;q=0.9")
        // A POST is JSON unless the caller names another content type (the crimemapping.com form post).
        val contentType = headers.entries.firstOrNull { it.key.equals("Content-Type", ignoreCase = true) }?.value ?: "application/json"
        headers.forEach { (k, v) -> if (!k.equals("Content-Type", ignoreCase = true)) b.header(k, v) }
        if (body != null) b.post(body.toRequestBody(contentType.toMediaType()))
        b.build()
    } catch (e: IllegalArgumentException) {
        null
    }

    /** Runs [req] and hands the response to [read] on the call's own thread. Null when there is no request, the socket fails or [read] throws. */
    private suspend fun <T : Any> exchange(client: OkHttpClient, req: Request?, read: (Response) -> T?): T? = suspendCancellableCoroutine { cont ->
        if (req == null) {
            cont.resume(null)
            return@suspendCancellableCoroutine
        }
        val call = client.newCall(req)
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (!isCancelledFailure(call.isCanceled(), e)) runCatching { android.util.Log.i("VelaSafety", "http fail exc=${e.javaClass.simpleName}") }
                if (cont.isActive) cont.resume(null)
            }
            override fun onResponse(call: Call, response: Response) {
                val result = try {
                    response.use(read)
                } catch (e: IOException) {
                    if (!isCancelledFailure(call.isCanceled(), e)) logReadFailure(e)
                    null
                } catch (e: RuntimeException) { // a streamed body that does not parse
                    logReadFailure(e)
                    null
                } catch (e: OutOfMemoryError) {
                    logReadFailure(e)
                    null
                }
                if (cont.isActive) cont.resume(result)
            }
        })
    }

    private fun logReadFailure(e: Throwable) {
        runCatching { android.util.Log.i("VelaSafety", "http body read failed exc=${e.javaClass.simpleName}") }
    }

    /** The whole body, read into memory; null when it is over [maxBytes]. */
    private fun buffered(r: Response): BufferedSource? {
        if (refused(r.body.contentLength())) return null
        val src = r.body.source()
        src.request(maxBytes + 1)
        return if (refused(src.buffer.size)) null else src
    }

    /** Fails once more than [maxBytes] have been read, so a parser never takes a cut body for a whole one. */
    private class CappedSource(source: Source, private val maxBytes: Long) : ForwardingSource(source) {
        private var total = 0L
        override fun read(sink: Buffer, byteCount: Long): Long {
            val n = super.read(sink, byteCount)
            if (n > 0) total += n
            if (total > maxBytes) throw IOException("body over the cap")
            return n
        }
    }

    /** True (with a VelaSafety warning) when a body of [size] bytes is over the cap; -1 means the size is not known yet. */
    private fun refused(size: Long): Boolean {
        if (size <= maxBytes) return false
        runCatching { android.util.Log.w("VelaSafety", "body refused, over the ${maxBytes / (1024 * 1024)} MB cap") }
        return true
    }

    override suspend fun getBytes(url: String, headers: Map<String, String>): ByteArray? {
        val req = try {
            val b = Request.Builder().url(url).header("User-Agent", SAFETY_UA).header("Accept", "*/*")
            headers.forEach { (k, v) -> b.header(k, v) }
            b.build()
        } catch (e: IllegalArgumentException) {
            null
        }
        return exchange(client, req) { r -> if (r.isSuccessful) buffered(r)?.readByteArray() else null }
    }

    companion object {
        /**
         * True when a failed request was only cancelled or closed under us (the caller gave up, a timeout fired, the screen moved
         * on): that is not a network failure and is not logged as one. The sweeps showed about 25 such lines per city
         * ("Canceled", "Socket closed", "stream was reset: CANCEL") for requests that could not have succeeded.
         */
        internal fun isCancelledFailure(callCanceled: Boolean, e: IOException): Boolean {
            if (callCanceled) return true
            val m = e.message ?: return false
            return m.equals("Canceled", ignoreCase = true) || m.equals("Socket closed", ignoreCase = true) ||
                m.equals("Socket is closed", ignoreCase = true) || m.contains("stream was reset: CANCEL", ignoreCase = true)
        }

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS)
            .callTimeout(25, TimeUnit.SECONDS).retryOnConnectionFailure(false)
            .addInterceptor(tls13Carrier()).build()

        /** Safety hosts that accept TLS 1.3 only (`openssl -tls1_2` gets no answer from data.police.uk, probed 2026-11-30). */
        internal val TLS13_ONLY_HOSTS = setOf("data.police.uk")

        /**
         * Android 9 and older have no TLS 1.3 in the platform stack, so every OkHttp request to a [TLS13_ONLY_HOSTS] host
         * died in the handshake (SSLHandshakeException) and the UK street-level tier never answered on those phones.
         * On such a phone the app's Cronet transport (the one GoogleTransport already carries the TLS 1.3-only routers
         * with) takes the request; a transport that throws an IOException before answering, or none, leaves it to OkHttp.
         */
        internal fun tls13Carrier(
            platformLacksTls13: () -> Boolean = { android.os.Build.VERSION.SDK_INT < 29 },
            transport: () -> Interceptor? = { GoogleTransport.interceptor },
        ) = Interceptor { chain ->
            val request = chain.request()
            val t = if (request.url.host.lowercase() in TLS13_ONLY_HOSTS && platformLacksTls13()) transport() else null
            if (t == null) return@Interceptor chain.proceed(request)
            try {
                t.intercept(chain)
            } catch (e: IOException) {
                if (chain.call().isCanceled()) throw e
                chain.proceed(request)
            }
        }

        /** A Retry-After answer in seconds to milliseconds; an HTTP date, garbage, negative or overlong (>15 s) answer is null (the caller falls back). */
        fun retryAfterMs(header: String?): Long? {
            val s = header?.trim()?.toLongOrNull() ?: return null
            if (s < 0 || s > MAX_RETRY_AFTER_S) return null
            return s * 1_000L
        }

        /** Retry-After answers above this are ignored (the caller falls back) so one header cannot stall the shared gate. */
        const val MAX_RETRY_AFTER_S = 15L
    }
}

/** While a coroutine runs with this, every [SafetyFetcher] call in it is refused and not counted: for reading what the phone already has. */
object NoRequests : AbstractCoroutineContextElement(NoRequestsKey)

/** The key of [NoRequests]. */
object NoRequestsKey : CoroutineContext.Key<NoRequests>

/**
 * Timeout and per-host backoff around a [SafetyHttp]. A host backs off only after [CONSECUTIVE_FAILURES]
 * consecutive failed requests (a lone 429 never quiets the host); the backoff starts at [backoffBaseMs]
 * and doubles to an hour while it keeps failing. During it [get] answers null without touching the network.
 * The remote settings can move or stop a reader's address (`openDataUrls`, SPEC 11, Community services).
 * [getWithStatus] exposes the status and Retry-After so a source can retry one month without tripping the
 * host backoff. Nothing here is ever retried in a loop. [get] never throws except [CancellationException].
 */
class SafetyFetcher(
    private val http: SafetyHttp = OkHttpSafetyHttp(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val timeoutMs: Long = 25_000,
    private val backoffBaseMs: Long = 5 * 60_000L,
) {
    private class Backoff(var until: Long = 0L, var runs: Int = 0)
    private val backoffs = HashMap<String, Backoff>()

    /** Requests made through this fetcher (the budget the repository reports and tests pin). */
    @Volatile var requests: Int = 0
        private set

    private fun host(url: String): String = url.substringAfter("://").substringBefore('/').lowercase()

    @Synchronized fun backingOff(url: String): Boolean = (backoffs[host(url)]?.until ?: 0L) > clock()

    suspend fun get(url: String, headers: Map<String, String> = emptyMap(), body: String? = null): String? =
        getWithStatus(url, headers, body)?.body

    /** The full reply (status and Retry-After included) with the same timeout and per-host backoff. Null only on socket failure, timeout or an active backoff. A throttled retry (429/503 with [countThrottle] false) never counts toward the host backoff; a 2xx always resets it. */
    suspend fun getWithStatus(url: String, headers: Map<String, String> = emptyMap(), body: String? = null, countThrottle: Boolean = true): SafetyReply? {
        if (currentCoroutineContext()[NoRequestsKey] != null) return null
        val at = OpenServiceDials.openDataUrl(url) ?: return null
        if (backingOff(at)) return null
        synchronized(this) { requests++ }
        val reply = try {
            withTimeoutOrNull(timeoutMs) { http.get(at, headers, body) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
        // A month's throttled retry: only the month that gives up counts toward the host backoff.
        val throttled = !countThrottle && (reply?.status == 429 || reply?.status == 503)
        if (!throttled) countAttempt(at, ok = reply != null && reply.status in 200..299)
        return reply
    }

    @Synchronized private fun countAttempt(url: String, ok: Boolean) {
        val b = backoffs.getOrPut(host(url)) { Backoff() }
        if (ok) {
            b.runs = 0
            return
        }
        b.runs++
        if (b.runs >= CONSECUTIVE_FAILURES) {
            b.until = clock() + min(backoffBaseMs shl min(b.runs - CONSECUTIVE_FAILURES, 4), 60 * 60_000L)
        }
    }

    /**
     * [get] for a large reply: [parse] reads the body as it arrives (`SAFETY_JSON.decodeFromStream` into a small class, never a string or a
     * [kotlinx.serialization.json.JsonElement] tree). It runs on the network thread. Null on any failure, a body that does not parse included.
     */
    suspend fun <T : Any> stream(
        url: String, headers: Map<String, String> = emptyMap(), body: String? = null, timeoutMs: Long = STREAM_TIMEOUT_MS, parse: (BufferedSource) -> T,
    ): T? {
        if (currentCoroutineContext()[NoRequestsKey] != null) return null
        val at = OpenServiceDials.openDataUrl(url) ?: return null
        if (backingOff(at)) return null
        synchronized(this) { requests++ }
        val value = try {
            withTimeoutOrNull(timeoutMs) { http.stream(at, headers, body, parse) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
        countAttempt(at, ok = value != null)
        return value
    }

    /** [get] for binary bodies, with the same timeout and per-host backoff (a null answer cannot tell a 403 from a dead socket, so it only starts a short backoff after a failure). */
    suspend fun getBytes(url: String, headers: Map<String, String> = emptyMap()): ByteArray? {
        if (currentCoroutineContext()[NoRequestsKey] != null) return null
        val at = OpenServiceDials.openDataUrl(url) ?: return null
        if (backingOff(at)) return null
        synchronized(this) { requests++ }
        val bytes = try {
            withTimeoutOrNull(timeoutMs) { http.getBytes(at, headers) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
        synchronized(this) {
            val b = backoffs.getOrPut(host(at)) { Backoff() }
            if (bytes == null) {
                b.until = clock() + backoffBaseMs / 5
                b.runs++
            } else {
                b.runs = 0
            }
        }
        return bytes
    }

    companion object {
        /** A host backs off only after this many consecutive failed requests. */
        const val CONSECUTIVE_FAILURES = 3

        /** How long a streamed reply may take; the slowest feeds need 20 seconds for a page. */
        const val STREAM_TIMEOUT_MS = 60_000L
    }
}
