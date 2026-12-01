package com.huangguo.app

import com.huangguo.app.core.network.ApiClient
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.Proxy
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class ApiClientTest {
    private fun newTestHttpClient(): OkHttpClient =
        OkHttpClient.Builder().proxy(Proxy.NO_PROXY).build()

    @Test
    fun `cache hits skip duplicate network call and forceRefresh bypasses cache`() = runTest {
        val server = MockWebServer()
        val hits = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val n = hits.incrementAndGet()
                return MockResponse().setResponseCode(200).setBody("""{"hit":$n}""")
            }
        }
        server.start()
        try {
            val url = server.url("/api/test").toString()
            val client = ApiClient(newTestHttpClient())

            val first = client.getText(url, ttlMs = 30_000L)
            val second = client.getText(url, ttlMs = 30_000L)
            assertEquals("""{"hit":1}""", first)
            assertEquals("""{"hit":1}""", second)
            assertEquals(1, hits.get())

            val refreshed = client.getText(url, ttlMs = 30_000L, forceRefresh = true)
            assertEquals("""{"hit":2}""", refreshed)
            assertEquals(2, hits.get())
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `concurrent callers share one in-flight request`() = runTest {
        val server = MockWebServer()
        val hits = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val n = hits.incrementAndGet()
                return MockResponse()
                    .setResponseCode(200)
                    .setBodyDelay(150, TimeUnit.MILLISECONDS)
                    .setBody("""{"shared":$n}""")
            }
        }
        server.start()
        try {
            val url = server.url("/api/coalesce").toString()
            val client = ApiClient(newTestHttpClient())

            val a = async { client.getText(url, ttlMs = 10_000L) }
            val b = async { client.getText(url, ttlMs = 10_000L) }

            assertEquals("""{"shared":1}""", a.await())
            assertEquals("""{"shared":1}""", b.await())
            assertEquals(1, hits.get())
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `cancelling first caller does not poison waiting caller`() = runTest {
        val server = MockWebServer()
        val hits = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val n = hits.incrementAndGet()
                return MockResponse()
                    .setResponseCode(200)
                    .setBodyDelay(200, TimeUnit.MILLISECONDS)
                    .setBody("""{"ok":true,"n":$n}""")
            }
        }
        server.start()
        try {
            val url = server.url("/api/cancel-test").toString()
            val client = ApiClient(newTestHttpClient())

            val owner = async { client.getText(url, ttlMs = 10_000L) }
            delay(30)
            val waiter = async { client.getText(url, ttlMs = 10_000L) }
            delay(30)
            owner.cancel()

            val result = waiter.await()
            assertTrue(result.contains(""""ok":true"""))
        } finally {
            server.shutdown()
        }
    }
}
