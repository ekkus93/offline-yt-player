package com.ekkus.offlineytplayer.coregateway

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * ADR 0007: a direct media link analyzed through the real APK-packaged production gateway
 * (FfiProductionSourceService) against a loopback HTTP server. No live network.
 */
@RunWith(AndroidJUnit4::class)
class DirectLinkSourceGatewayInstrumentedTest {
    private val stopping = AtomicBoolean(false)
    private lateinit var server: ServerSocket
    private lateinit var baseUrl: String

    @Before
    fun startServer() {
        server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        baseUrl = "http://127.0.0.1:${server.localPort}"
        thread(name = "direct-link-fixture", isDaemon = true) {
            while (!stopping.get()) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                socket.use { client ->
                    val input = client.getInputStream().bufferedReader(StandardCharsets.US_ASCII)
                    val requestLine = input.readLine() ?: return@use
                    while (true) {
                        val line = input.readLine() ?: break
                        if (line.isEmpty()) break
                    }
                    val isHead = requestLine.startsWith("HEAD ")
                    val path = requestLine.split(' ').getOrNull(1).orEmpty()
                    val contentType = if (path.endsWith(".mp3")) "audio/mpeg" else "video/mp4"
                    val headers = "HTTP/1.1 200 OK\r\n" +
                        "Content-Type: $contentType\r\n" +
                        "Content-Length: $BODY_BYTES\r\n" +
                        "Connection: close\r\n\r\n"
                    val output = client.getOutputStream()
                    output.write(headers.toByteArray(StandardCharsets.US_ASCII))
                    if (!isHead) output.write(ByteArray(BODY_BYTES) { 7 })
                    output.flush()
                }
            }
        }
    }

    @After
    fun stopServer() {
        stopping.set(true)
        server.close()
    }

    @Test
    fun directVideoLinkResolvesToOneOriginalFileChoice() {
        GeneratedUniffiSourceAnalysisGateway.open().use { gateway ->
            val result = gateway.analyze("$baseUrl/films/Evening_Walk.mp4")
            assertNull(result.error)
            assertNotNull(result.value)
            val analysis = result.value!!
            assertEquals("direct-link", analysis.sourceProvider)
            assertEquals("$baseUrl/films/Evening_Walk.mp4", analysis.sourceUrl)
            assertEquals("Evening Walk", analysis.title)
            assertEquals(listOf("Original file"), analysis.qualityOptions.map { it.label })
            assertEquals(BODY_BYTES.toLong(), analysis.estimatedBytes)
            assertEquals(listOf("mp4"), analysis.containerOptions)
        }
    }

    @Test
    fun directAudioLinkResolvesAsAudio() {
        GeneratedUniffiSourceAnalysisGateway.open().use { gateway ->
            val result = gateway.analyze("$baseUrl/talks/episode-12.mp3")
            assertNull(result.error)
            assertEquals(listOf("Original audio file"), result.value!!.qualityOptions.map { it.label })
            assertEquals(listOf("mp3"), result.value!!.containerOptions)
        }
    }

    @Test
    fun linksThatAreNotMediaFilesAreRejectedBeforeAnyRequest() {
        GeneratedUniffiSourceAnalysisGateway.open().use { gateway ->
            val result = gateway.analyze("$baseUrl/page.html")
            assertNull(result.value)
            assertEquals("UNSUPPORTED_SOURCE", result.error?.kind)
        }
    }

    private companion object {
        const val BODY_BYTES = 2048
    }
}
