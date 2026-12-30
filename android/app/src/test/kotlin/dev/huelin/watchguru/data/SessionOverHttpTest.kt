package dev.huelin.watchguru.data

import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.Socket
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * [SessionAuthenticator] inside a real OkHttp client, against a socket that
 * answers like the API.
 *
 * The other tests call `authenticate` by hand. These pin what those cannot:
 * that OkHttp gives the caller the authenticator's exception as it is (so a
 * renewal that could not be made is not reported as a refused session, #406),
 * and that it sends the call again with the request the authenticator returns.
 */
class SessionOverHttpTest {

    /**
     * Answers every request with the status [answer] chooses from its
     * `Authorization` header, and closes the connection.
     */
    private class StubApi(private val answer: (authorization: String?) -> Int) : AutoCloseable {
        private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))

        init {
            thread(isDaemon = true) {
                while (true) {
                    val client = try {
                        server.accept()
                    } catch (e: IOException) {
                        break // closed
                    }
                    // A connection the client gave up on must not stop the stub.
                    runCatching { client.use(::serve) }
                }
            }
        }

        fun request(accessToken: String): Request =
            Request.Builder()
                .url("http://127.0.0.1:${server.localPort}/api/v1/me")
                .header("Authorization", "Bearer $accessToken")
                .build()

        private fun serve(client: Socket) {
            val lines = client.getInputStream().bufferedReader()
            var authorization: String? = null
            while (true) {
                val line = lines.readLine() ?: return
                if (line.isEmpty()) break
                if (line.startsWith("Authorization:", ignoreCase = true)) {
                    authorization = line.substringAfter(":").trim()
                }
            }
            val status = answer(authorization)
            client.getOutputStream().run {
                write("HTTP/1.1 $status Stub\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                flush()
            }
        }

        override fun close() = server.close()
    }

    private fun tokens(access: String, refresh: String = "refresh-1") =
        Tokens(access, refresh, Instant.now().plusSeconds(900))

    private fun client(authenticator: SessionAuthenticator): OkHttpClient =
        OkHttpClient.Builder()
            // Straight to the stub, whatever proxy the machine running the tests has.
            .proxy(Proxy.NO_PROXY)
            .authenticator(authenticator)
            .build()

    @Test
    fun `a renewal that could not be made reaches the caller as what stopped it`() {
        StubApi { 401 }.use { api ->
            val store = InMemoryTokenStore(tokens("old-access"))
            val stoppedBy = ApiResult.Failure.Unexpected(503, null)
            val client = client(
                SessionAuthenticator(
                    tokens = store,
                    refresh = { Renewal.Unavailable(stoppedBy) },
                    onSessionLost = { throw AssertionError("session should not be lost") },
                ),
            )

            val thrown = try {
                client.newCall(api.request("old-access")).execute().close()
                null
            } catch (e: IOException) {
                e
            }

            // Not a 401 handed back (a refused session), and not "offline"
            // for a server error: what stopped the renewal.
            assertTrue("$thrown", thrown is SessionRenewalUnavailable)
            assertEquals(stoppedBy, failureOf(thrown!!))
            assertEquals("refresh-1", store.tokens()?.refreshToken)
        }
    }

    @Test
    fun `the calls of one screen share one renewal, more than five of them too`() {
        // As the repositories make them: handed to the client together, which
        // decides how many run at once. The renewal ends when all of them
        // have been refused, or after a while if some are still held back.
        val calls = 8
        val refused = CountDownLatch(calls)
        val renewals = AtomicInteger()
        StubApi {
            refused.countDown()
            401
        }.use { api ->
            val stoppedBy = ApiResult.Failure.Unexpected(503, null)
            val client = client(
                SessionAuthenticator(
                    tokens = InMemoryTokenStore(tokens("old-access")),
                    refresh = {
                        renewals.incrementAndGet()
                        refused.await(3, TimeUnit.SECONDS)
                        // The last refusal is written after it is counted.
                        Thread.sleep(200)
                        Renewal.Unavailable(stoppedBy)
                    },
                    onSessionLost = { throw AssertionError("session should not be lost") },
                ),
            ).newBuilder().dispatcher(apiDispatcher()).build()
            val failures = CopyOnWriteArrayList<IOException>()
            val ended = CountDownLatch(calls)

            repeat(calls) {
                client.newCall(api.request("old-access")).enqueue(object : Callback {
                    override fun onFailure(call: Call, e: IOException) {
                        failures += e
                        ended.countDown()
                    }

                    override fun onResponse(call: Call, response: Response) {
                        response.close()
                        ended.countDown()
                    }
                })
            }

            assertTrue(ended.await(20, TimeUnit.SECONDS))
            assertEquals(1, renewals.get())
            assertEquals(List(calls) { stoppedBy }, failures.map(::failureOf))
        }
    }

    @Test
    fun `the call is sent again with the renewed token`() {
        val seen = CopyOnWriteArrayList<String?>()
        StubApi { authorization ->
            seen += authorization
            if (authorization == "Bearer new-access") 200 else 401
        }.use { api ->
            val store = InMemoryTokenStore(tokens("old-access"))
            val client = client(
                SessionAuthenticator(
                    tokens = store,
                    refresh = { Renewal.Renewed(tokens("new-access", "refresh-2")) },
                    onSessionLost = { throw AssertionError("session should not be lost") },
                ),
            )

            client.newCall(api.request("old-access")).execute().use { response ->
                assertEquals(200, response.code)
            }

            assertEquals(listOf<String?>("Bearer old-access", "Bearer new-access"), seen.toList())
            assertEquals("refresh-2", store.tokens()?.refreshToken)
        }
    }

    @Test
    fun `a refused renewal gives the caller the 401`() {
        StubApi { 401 }.use { api ->
            val store = InMemoryTokenStore(tokens("old-access"))
            var lost = 0
            val client = client(
                SessionAuthenticator(
                    tokens = store,
                    refresh = { Renewal.Refused },
                    onSessionLost = { lost++ },
                ),
            )

            client.newCall(api.request("old-access")).execute().use { response ->
                assertEquals(401, response.code)
            }

            assertEquals(1, lost)
        }
    }
}
