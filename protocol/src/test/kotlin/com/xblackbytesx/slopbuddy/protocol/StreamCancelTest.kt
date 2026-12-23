// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.protocol

import com.xblackbytesx.slopbuddy.protocol.hermes.HermesClient
import com.xblackbytesx.slopbuddy.protocol.hermes.HermesEndpoint
import com.xblackbytesx.slopbuddy.protocol.openai.ChatMessage
import com.xblackbytesx.slopbuddy.protocol.openai.OpenAiClient
import com.xblackbytesx.slopbuddy.protocol.openai.OpenAiEndpoint
import java.io.IOException
import java.net.ServerSocket
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Stop must close the connection at once. A model that is still loading
 * sends nothing for minutes, so the read is blocked when you press Stop.
 */
class StreamCancelTest {
    /** Takes requests and never answers; a read ends once the client hangs up. */
    private val silent = ServerSocket(0)
    @Volatile private var hungUp = false
    private val accept = thread(isDaemon = true) {
        try {
            while (true) {
                val socket = silent.accept()
                thread(isDaemon = true) {
                    val input = socket.getInputStream()
                    while (input.read() != -1) { /* the request; nothing is answered */ }
                    hungUp = true
                }
            }
        } catch (_: IOException) {
            // The test is over.
        }
    }
    private val url = "http://127.0.0.1:${silent.localPort}".toHttpUrl()

    @After fun close() {
        silent.close()
        accept.join(1_000)
    }

    private fun cancelsAtOnce(call: suspend () -> Unit) = runBlocking {
        val job = launch(Dispatchers.Default) { call() }
        delay(500)
        val start = System.nanoTime()
        job.cancelAndJoin()
        val took = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)
        assertTrue("cancel took $took ms", took < 2_000)
        delay(300)
        assertTrue("the server sees the connection close", hungUp)
    }

    @Test fun `stopping a chat that has not answered yet`() = cancelsAtOnce {
        OpenAiClient(OpenAiEndpoint(url, null), Wire.baseClient().newBuilder().readTimeout(6, TimeUnit.SECONDS).build())
            .chat("m", listOf(ChatMessage(ChatMessage.USER, "hi"))).collect { }
    }

    @Test fun `leaving a run's stream`() = cancelsAtOnce {
        HermesClient(HermesEndpoint(url, "k"), Wire.baseClient()).runEvents("r", null).collect { }
    }

    @Test fun `leaving an ordinary request`() = cancelsAtOnce {
        HermesClient(HermesEndpoint(url, "k"), Wire.baseClient()).sessions()
    }
}
