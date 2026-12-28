package com.bibliotecadenoe.app.data

import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Timeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class HttpCallsTest {

    @Test
    fun awaitResponse_deliversResponseAndFailure() = runBlocking {
        supervisorScope {
            val request = Request.Builder().url("https://example.test/books").build()

            val successCall = FakeCall(request)
            val success = async { successCall.awaitResponse() }
            waitForCallback(successCall)
            successCall.respond(responseFor(request, "contenido"))
            val response = success.await()
            assertEquals(200, response.code)
            assertEquals("contenido", response.body?.string())

            val failureCall = FakeCall(request)
            val failure = async { failureCall.awaitResponse() }
            waitForCallback(failureCall)
            failureCall.fail(IOException("sin conexión"))
            val error = runCatching { failure.await() }.exceptionOrNull()
            assertTrue(error is IOException)
            assertEquals("sin conexión", error?.message)
        }
    }

    @Test
    fun awaitResponse_cancelsUnderlyingCallWhenCoroutineIsCancelled() = runBlocking {
        val call = FakeCall(Request.Builder().url("https://example.test/slow").build())
        val deferred = async { call.awaitResponse() }
        waitForCallback(call)
        assertFalse(call.isCanceled())

        deferred.cancelAndJoin()

        assertTrue(call.isCanceled())
        assertTrue(deferred.isCancelled)
    }

    @Test
    fun searchTimeout_cancelsUnderlyingOkHttpCallAndMarksSourceAsTimedOut() = runBlocking {
        withTimeout(3_000) {
            val call = FakeCall(Request.Builder().url("https://example.test/nunca-responde").build())
            val engine = SearchEngine(
                providers = mapOf(
                    SearchSource.BIBLIOTECA to SearchProvider {
                        call.awaitResponse().use { ProviderResult(emptyList()) }
                    }
                ),
                timeoutsMs = mapOf(SearchSource.BIBLIOTECA to 40L)
            )

            val snapshot = engine.search(SearchCriteria(null, null)) { }

            assertTrue(call.isCanceled())
            assertEquals(SourceStatus.TIMED_OUT, snapshot.blogOutcome?.status)
            assertTrue(snapshot.isComplete)
            assertFalse(snapshot.hasSuccessfulSource)
        }
    }

    @Test
    fun cancellingSearchJob_cancelsUnderlyingOkHttpCall() = runBlocking {
        withTimeout(3_000) {
            val call = FakeCall(Request.Builder().url("https://example.test/lento").build())
            val engine = SearchEngine(
                providers = mapOf(
                    SearchSource.BIBLIOTECA to SearchProvider {
                        call.awaitResponse().use { ProviderResult(emptyList()) }
                    }
                ),
                timeoutsMs = mapOf(SearchSource.BIBLIOTECA to 0L)
            )
            val updates = mutableListOf<SearchSnapshot>()
            val job = launch { engine.search(SearchCriteria(null, null)) { updates += it } }
            waitForCallback(call)
            assertFalse(call.isCanceled())

            job.cancelAndJoin()

            assertTrue(call.isCanceled())
            assertTrue(updates.isEmpty())
        }
    }

    private suspend fun waitForCallback(call: FakeCall) {
        withTimeout(2_000) {
            while (call.registeredCallback == null) delay(2)
        }
    }

    private fun responseFor(request: Request, body: String): Response = Response.Builder()
        .request(request)
        .protocol(Protocol.HTTP_1_1)
        .code(200)
        .message("OK")
        .body(body.toResponseBody("text/plain".toMediaType()))
        .build()

    private class FakeCall(private val request: Request) : Call {
        @Volatile
        var registeredCallback: Callback? = null
            private set

        @Volatile
        private var executed = false

        @Volatile
        private var canceled = false

        override fun request(): Request = request

        override fun execute(): Response = throw UnsupportedOperationException("No se usa en los tests")

        override fun enqueue(responseCallback: Callback) {
            registeredCallback = responseCallback
            executed = true
        }

        override fun cancel() {
            canceled = true
        }

        override fun isExecuted(): Boolean = executed

        override fun isCanceled(): Boolean = canceled

        override fun timeout(): Timeout = Timeout.NONE

        override fun clone(): Call = FakeCall(request)

        fun respond(response: Response) {
            registeredCallback?.onResponse(this, response)
        }

        fun fail(error: IOException) {
            registeredCallback?.onFailure(this, error)
        }
    }
}
