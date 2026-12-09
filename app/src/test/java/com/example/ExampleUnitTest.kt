package com.example

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.Socket

class ExampleUnitTest {
    @Test
    fun proxyReturns404ForSha256SumWithoutNetwork() {
        val proxyPort = LocalLatexCompiler.javaClass
            .getDeclaredMethod("getProxyPort")
            .apply { isAccessible = true }
            .invoke(LocalLatexCompiler) as Int

        assertTrue("Proxy port must be positive", proxyPort > 0)

        Socket("127.0.0.1", proxyPort).use { socket ->
            socket.soTimeout = 3000
            val out = socket.getOutputStream()
            out.write("HEAD /default_bundle_v33.tar.sha256sum HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n".toByteArray())
            out.flush()

            val response = socket.getInputStream().bufferedReader().readLine()
            assertEquals("HTTP/1.1 404 Not Found", response)
        }
    }
}
