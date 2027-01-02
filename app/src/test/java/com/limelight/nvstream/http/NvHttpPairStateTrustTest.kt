package com.limelight.nvstream.http

import java.io.IOException
import java.io.StringReader
import java.net.InetAddress
import java.net.Socket
import java.security.PrivateKey
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.SocketFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.SocketEffect
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class NvHttpPairStateTrustTest {
    private val sunshineInfo = """<root status_code="200"><appversion>7.1.0.0</appversion><SunshineVersion>Sunshine</SunshineVersion></root>"""
    private val legacyInfo = """<root status_code="200"><appversion>7.1.0.0</appversion></root>"""

    @Test(timeout = 10_000)
    fun serverInfoUsesTheSelectedSocketFactory() {
        val pin = certificate("host")
        MockWebServer().use { server ->
            configureHttps(server, pin)
            server.start()
            server.enqueue(serverInfoResponse(server.port, pairStatus = 1))
            val sockets = AtomicInteger()
            val factory = object : SocketFactory() {
                override fun createSocket(): Socket {
                    sockets.incrementAndGet()
                    return Socket()
                }

                override fun createSocket(host: String, port: Int): Socket = error("Expected an unconnected socket")
                override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int): Socket =
                    error("Expected an unconnected socket")
                override fun createSocket(host: InetAddress, port: Int): Socket = error("Expected an unconnected socket")
                override fun createSocket(host: InetAddress, port: Int, localHost: InetAddress, localPort: Int): Socket =
                    error("Expected an unconnected socket")
            }
            val http = client(server, pinned = pin, socketFactory = factory)
            val details = http.getComputerDetails(http.getServerInfo(true))
            assertTrue(details.pairStateTrusted)
            assertTrue(sockets.get() > 0)
            assertEquals(1, server.requestCount)
        }
    }

    @Test(timeout = 10_000)
    fun crownAiUsesOnlyThePairedHttpsRouteAndNeverReplaysTheBody() {
        val pin = certificate("host")
        val clientIdentity = certificate("paired-client")
        MockWebServer().use { plain ->
            MockWebServer().use { tls ->
                val certificates = HandshakeCertificates.Builder()
                    .heldCertificate(pin).addTrustedCertificate(clientIdentity.certificate).build()
                tls.useHttps(certificates.sslSocketFactory())
                tls.requireClientAuth()
                plain.start()
                tls.start()
                val http = client(plain, tls, pinned = pin, clientIdentity = clientIdentity)
                val request = JSONObject("""{"messages":[{"role":"user","content":"layout"}],"stream":false}""")
                tls.enqueue(MockResponse.Builder().body("""{"choices":[{"message":{"content":"draft"}}]}""").build())
                assertEquals("draft", runBlocking { http.requestCrownAi(request) })
                val posted = tls.takeRequest()
                assertEquals("POST", posted.method)
                assertEquals("/ai/completions", posted.url.encodedPath)
                assertEquals(request.toString(), posted.body?.utf8())

                tls.enqueue(MockResponse.Builder().code(307).addHeader("Location", plain.url("/redirect")).build())
                assertEquals(307, assertThrows(HostHttpResponseException::class.java) {
                    runBlocking { http.requestCrownAi(request) }
                }.getErrorCode())
                tls.enqueue(MockResponse.Builder().code(503).addHeader("Retry-After", "0").build())
                assertEquals(503, assertThrows(HostHttpResponseException::class.java) {
                    runBlocking { http.requestCrownAi(request) }
                }.getErrorCode())
                assertEquals(0, plain.requestCount)
                assertEquals(3, tls.requestCount)

                // The byte limit alone does not bound the parser's nesting depth.
                val nested = "[".repeat(80) + "0" + "]".repeat(80)
                val valid = """{"choices":[{"message":{"content":"draft"}}]}"""
                for (malformed in listOf(
                    """{"choices":[{"message":{"content":"draft"}}],"ignored":$nested}""",
                    valid + "{}",
                    """{"choices":[{"message":{"content":123}}]}"""
                )) {
                    tls.enqueue(MockResponse.Builder().body(malformed).build())
                    assertThrows(IOException::class.java) {
                        runBlocking { http.requestCrownAi(request) }
                    }
                }
                tls.enqueue(MockResponse.Builder().body(valid).build())
                assertEquals("draft", runBlocking { http.requestCrownAi(request) })
                assertEquals(0, plain.requestCount)
            }
        }
    }

    @Test(timeout = 10_000)
    fun crownAiRejectsMissingPairingAndCancelsAStalledModel() {
        val pin = certificate("host")
        MockWebServer().use { plain ->
            MockWebServer().use { tls ->
                configureHttps(tls, pin)
                plain.start()
                tls.start()
                val request = JSONObject("""{"messages":[{"role":"user","content":"layout"}]}""")
                assertThrows(IOException::class.java) {
                    runBlocking { client(plain, tls, pinned = null).requestCrownAi(request) }
                }
                assertEquals(0, tls.requestCount)
                val http = client(plain, tls, pinned = pin)
                tls.enqueue(MockResponse.Builder().onResponseStart(SocketEffect.Stall).build())
                runBlocking {
                    val job = launch(Dispatchers.IO) { http.requestCrownAi(request) }
                    assertTrue(tls.takeRequest(3, TimeUnit.SECONDS) != null)
                    job.cancelAndJoin()
                    assertTrue(job.isCancelled)
                }
                assertEquals(0, plain.requestCount)
            }
        }
    }

    @Test(timeout = 10_000)
    fun cancellingPairingStopsThePendingPinWaitAndAllowsAFreshAttempt() {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse.Builder().onResponseStart(SocketEffect.Stall).build())
            val http = client(server, pinned = null)
            val attempt = http.beginPairing(sunshineInfo)
            val pending = FutureTask {
                assertThrows(IOException::class.java) {
                    attempt.command("phrase=getservercert", enableReadTimeout = false)
                }
            }
            Thread(pending).apply { isDaemon = true }.start()
            val initialUid: String
            try {
                val url = requireNotNull(server.takeRequest(3, TimeUnit.SECONDS)).url
                assertEquals("/pair", url.encodedPath)
                initialUid = requireNotNull(url.queryParameter("uniqueid"))
                assertFalse(pending.isDone)
            } finally {
                http.cancelPairing()
            }
            pending.get(2, TimeUnit.SECONDS)
            assertThrows(IOException::class.java) {
                attempt.command("phrase=getservercert", enableReadTimeout = false)
            }
            assertEquals(1, server.requestCount)

            server.enqueue(MockResponse.Builder().body("fresh response").build())
            assertEquals("fresh response", client(server, pinned = null)
                .beginPairing(sunshineInfo).command("phrase=getservercert", enableReadTimeout = false))
            assertEquals(2, server.requestCount)
            assertFalse(initialUid == server.takeRequest().url.queryParameter("uniqueid"))
        }
    }

    @Test
    fun certificateMismatchDoesNotFallBackToHttp() {
        val pinned = certificate("pinned")
        val presented = certificate("presented")
        MockWebServer().use { httpServer ->
            MockWebServer().use { httpsServer ->
                configureHttps(httpsServer, presented)
                httpServer.start()
                httpsServer.start()
                httpServer.enqueue(MockResponse.Builder().body("untrusted-http").build())

                val error = assertThrows(IOException::class.java) {
                    client(httpServer, httpsServer, pinned).getServerInfo(true)
                }

                assertTrue(error.stackTraceToString(), error.hasCertificateFailure())
                assertEquals(0, httpServer.requestCount)
            }
        }
    }

    @Test
    fun authenticatedHttps401RetainsCompatibilityFallback() {
        val pinned = certificate("pinned")
        MockWebServer().use { httpServer ->
            MockWebServer().use { httpsServer ->
                configureHttps(httpsServer, pinned)
                httpServer.start()
                httpsServer.start()
                httpsServer.enqueue(MockResponse.Builder().code(401).build())
                httpServer.enqueue(serverInfoResponse(httpServer.port, pairStatus = 1))

                val http = client(httpServer, httpsServer, pinned)
                val details = http.getComputerDetails(true)

                assertEquals(httpsServer.port, details.httpsPort)
                assertEquals(PairingManager.PairState.NOT_PAIRED, details.pairState)
                assertEquals(false, details.serverInfoTrustedByCert)
                assertEquals(true, details.pairStateTrusted)
                assertTrue(http.lastPairStateTrusted)
                assertEquals(1, httpServer.requestCount)
                assertEquals(1, httpsServer.requestCount)
            }
        }
    }

    @Test
    fun malformedServerVersionFailsPairingBeforeSendingAnyRequest() {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse.Builder().code(400).build())
            val http = client(server, pinned = null)
            val info = """<root status_code="200"><appversion>99.99.99</appversion></root>"""
            assertEquals(PairingManager.PairState.FAILED, http.pairingManager.pair(info, "1234").state)
            assertEquals(0, server.requestCount)
        }
    }

    @Test(timeout = 10_000)
    fun sunshinePairingUsesAFreshUidForEachClientAndRetry() {
        MockWebServer().use { server ->
            server.start()
            val a = client(server, pinned = null)
            val b = client(server, pinned = null)
            fun start(http: NvHTTP, info: String): String {
                server.enqueue(MockResponse.Builder().body("""<root status_code="409"><paired>0</paired></root>""").build())
                assertEquals(PairingManager.PairState.FAILED, http.pairingManager.pair(info, "1234").state)
                val url = server.takeRequest().url
                assertEquals("getservercert", url.queryParameter("phrase"))
                return url.queryParameterValues("uniqueid").single()!!
            }
            val ids = listOf(start(a, sunshineInfo), start(b, sunshineInfo), start(a, sunshineInfo))
            assertTrue(ids.all { it.matches(Regex("[a-f0-9]{16}")) })
            assertEquals(3, ids.toSet().size)
            assertEquals("0123456789ABCDEF", start(a, legacyInfo))
        }
    }

    @Test(timeout = 10_000)
    fun failedPairingCleansUpOnlyItsOwnAttempt() {
        MockWebServer().use { server ->
            server.start()
            val http = client(server, pinned = null)
            server.enqueue(MockResponse.Builder().body("""<root status_code="200"><paired>1</paired></root>""").build())
            server.enqueue(MockResponse.Builder().body("ok").build())
            val result = http.pairingManager.pair(sunshineInfo, "1234")
            assertEquals(PairingManager.PairState.ALREADY_IN_PROGRESS, result.state)
            val start = server.takeRequest().url
            val cleanup = server.takeRequest().url
            assertEquals("/unpair", cleanup.encodedPath)
            assertEquals(requireNotNull(start.queryParameter("uniqueid")), cleanup.queryParameter("uniqueid"))
        }
    }

    @Test(timeout = 10_000)
    fun pairingUidStaysWithTheAttemptThroughHttpsAndCleanup() {
        val pin = certificate("host")
        MockWebServer().use { plain ->
            MockWebServer().use { tls ->
                configureHttps(tls, pin)
                plain.start()
                tls.start()
                val http = client(plain, tls, pinned = pin)
                val first = http.beginPairing(sunshineInfo)
                plain.enqueue(MockResponse.Builder().body("ok").build())
                first.command("phrase=getservercert", false)
                val uid = plain.takeRequest().url.queryParameterValues("uniqueid").single()!!
                val second = http.beginPairing(sunshineInfo)
                plain.enqueue(MockResponse.Builder().body("ok").build())
                second.command("phrase=getservercert", false)
                assertFalse(uid == plain.takeRequest().url.queryParameter("uniqueid"))
                plain.enqueue(MockResponse.Builder().body("ok").build())
                first.command("clientchallenge=00", true)
                assertEquals(uid, plain.takeRequest().url.queryParameter("uniqueid"))
                tls.enqueue(MockResponse.Builder().body("ok").build())
                first.challenge()
                val challenge = tls.takeRequest().url
                assertEquals("pairchallenge", challenge.queryParameter("phrase"))
                assertEquals(uid, challenge.queryParameter("uniqueid"))
                plain.enqueue(MockResponse.Builder().body("ok").build())
                first.unpair()
                assertEquals(uid, plain.takeRequest().url.queryParameter("uniqueid"))
                plain.enqueue(MockResponse.Builder().body("ok").build())
                http.unpair()
                assertEquals("0123456789ABCDEF", plain.takeRequest().url.queryParameter("uniqueid"))
                tls.enqueue(serverInfoResponse(tls.port, pairStatus = 1))
                http.getServerInfo(true)
                assertEquals("0123456789ABCDEF", tls.takeRequest().url.queryParameter("uniqueid"))
            }
        }
    }

    @Test
    fun rePairingKeepsTheSavedPinWhenThePairResponseOffersADifferentCertificate() {
        val pinned = certificate("pinned")
        val different = certificate("different").certificate.encoded.joinToString("") { "%02x".format(it) }
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse.Builder().body(
                """<root status_code="200"><paired>1</paired><plaincert>$different</plaincert></root>"""
            ).build())
            server.enqueue(MockResponse.Builder().code(400).build())
            val http = client(server, pinned = pinned)
            val result = http.pairingManager.pair("""<root status_code="200"><appversion>7.1.0.0</appversion></root>""", "1234")

            assertEquals(PairingManager.PairState.FAILED, result.state)
            assertTrue(result.certificateChanged)
            assertEquals(pinned.certificate, http.serverCert)
            assertEquals(1, server.requestCount)
        }
    }

    @Test
    fun redirectedServerInfoCannotAuthorizePairing() {
        val pinned = certificate("pinned")
        MockWebServer().use { plain ->
            MockWebServer().use { tls ->
                configureHttps(tls, pinned)
                plain.start()
                tls.start()
                tls.enqueue(MockResponse.Builder().code(302).addHeader("Location", plain.url("/elsewhere")).build())
                plain.enqueue(MockResponse.Builder().code(401).build())
                val http = client(plain, tls, pinned)

                val error = assertThrows(HostHttpResponseException::class.java) { http.getComputerDetails(true) }
                assertEquals(302, error.getErrorCode())
                assertFalse(http.lastPairStateTrusted)
                assertEquals(0, plain.requestCount)
            }
        }
    }

    @Test
    fun onlyDirectPinnedAppListRejectionReturnsUnauthorized() {
        val pinned = certificate("pinned")
        MockWebServer().use { plain ->
            MockWebServer().use { tls ->
                configureHttps(tls, pinned)
                plain.start()
                tls.start()
                plain.enqueue(MockResponse.Builder().code(401).build())
                val undiscovered = client(plain, tls, pinned, httpsPort = 0)
                val discoveryError = assertThrows(IOException::class.java) { undiscovered.getAppListRaw() }
                assertFalse(discoveryError is HostHttpResponseException)
                assertEquals(401, (discoveryError.cause as HostHttpResponseException).getErrorCode())

                val direct = client(plain, tls, pinned)
                tls.enqueue(MockResponse.Builder().code(302).addHeader("Location", plain.url("/elsewhere")).build())
                tls.enqueue(MockResponse.Builder().code(401).build())
                plain.enqueue(MockResponse.Builder().code(401).build())
                assertEquals(302, assertThrows(HostHttpResponseException::class.java) {
                    direct.getAppListRaw()
                }.getErrorCode())
                assertEquals(401, assertThrows(HostHttpResponseException::class.java) {
                    direct.getAppListRaw()
                }.getErrorCode())
                assertEquals(1, plain.requestCount)
            }
        }
    }

    @Test
    fun httpPortDiscovery401IsNotAuthenticated() {
        val pinned = certificate("pinned")
        MockWebServer().use { httpServer ->
            MockWebServer().use { unusedHttpsServer ->
                httpServer.start()
                unusedHttpsServer.start()
                httpServer.enqueue(MockResponse.Builder().code(401).build())
                httpServer.enqueue(serverInfoResponse(unusedHttpsServer.port, pairStatus = 0))

                val http = client(httpServer, unusedHttpsServer, pinned, httpsPort = 0)
                val error = assertThrows(HostHttpResponseException::class.java) {
                    http.getServerInfo(true)
                }

                assertEquals(401, error.getErrorCode())
                assertFalse(http.lastPairStateTrusted)
                assertEquals(1, httpServer.requestCount)
                assertEquals(0, unusedHttpsServer.requestCount)
            }
        }
    }

    @Test
    fun failedCompatibilityFallbackDoesNotRetainPairStateTrust() {
        val pinned = certificate("pinned")
        MockWebServer().use { httpServer ->
            MockWebServer().use { httpsServer ->
                configureHttps(httpsServer, pinned)
                httpServer.start()
                httpsServer.start()
                httpsServer.enqueue(MockResponse.Builder().code(401).build())
                httpServer.enqueue(MockResponse.Builder().code(500).build())

                val http = client(httpServer, httpsServer, pinned)
                val error = assertThrows(HostHttpResponseException::class.java) {
                    http.getServerInfo(true)
                }

                assertEquals(500, error.getErrorCode())
                assertFalse(http.lastPairStateTrusted)
                assertEquals(1, httpServer.requestCount)
                assertEquals(1, httpsServer.requestCount)
            }
        }
    }

    @Test
    fun directPairStateUsesAuthenticatedHttps401() {
        val pinned = certificate("pinned")
        MockWebServer().use { httpServer ->
            MockWebServer().use { httpsServer ->
                configureHttps(httpsServer, pinned)
                httpServer.start()
                httpsServer.start()
                httpsServer.enqueue(MockResponse.Builder().code(401).build())
                httpServer.enqueue(serverInfoResponse(httpsServer.port, pairStatus = 1))

                val pairState = client(httpServer, httpsServer, pinned).getPairState()

                assertEquals(PairingManager.PairState.NOT_PAIRED, pairState)
                assertEquals(1, httpServer.requestCount)
                assertEquals(1, httpsServer.requestCount)
            }
        }
    }

    @Test
    fun pausedPairedHostDeniesServerInfoAndAppListAndCanResumeWithTheSamePin() {
        val pinned = certificate("pinned")
        MockWebServer().use { httpServer ->
            MockWebServer().use { httpsServer ->
                configureHttps(httpsServer, pinned)
                httpServer.start()
                httpsServer.start()
                val paused = MockResponse.Builder()
                    .body("""<root status_code="403" status_message="Client is disabled"/>""").build()
                httpServer.enqueue(serverInfoResponse(httpsServer.port, pairStatus = 1))
                httpsServer.enqueue(paused)
                httpsServer.enqueue(paused)
                httpsServer.enqueue(serverInfoResponse(httpsServer.port, pairStatus = 1))

                val http = client(httpServer, httpsServer, pinned)
                assertEquals(403, assertThrows(HostHttpResponseException::class.java) {
                    http.getComputerDetails(true)
                }.getErrorCode())
                assertFalse(http.lastPairStateTrusted)
                assertEquals(403, assertThrows(HostHttpResponseException::class.java) {
                    NvHTTP.getAppListByReader(StringReader(http.getAppListRaw()))
                }.getErrorCode())
                assertEquals(pinned.certificate, http.serverCert)

                val resumed = http.getComputerDetails(true)
                assertEquals(PairingManager.PairState.PAIRED, resumed.pairState)
                assertTrue(resumed.pairStateTrusted)
                assertEquals(0, httpServer.requestCount)
                assertEquals(3, httpsServer.requestCount)
            }
        }
    }

    @Test
    fun pinnedHttpsResponseTrustsBodyAndPairState() {
        val pinned = certificate("pinned")
        MockWebServer().use { httpServer ->
            MockWebServer().use { httpsServer ->
                configureHttps(httpsServer, pinned)
                httpServer.start()
                httpsServer.start()
                httpsServer.enqueue(serverInfoResponse(httpServer.port, pairStatus = 1))

                val details = client(httpServer, httpsServer, pinned).getComputerDetails(true)

                assertEquals(PairingManager.PairState.PAIRED, details.pairState)
                assertEquals(httpsServer.port, details.httpsPort)
                assertEquals(true, details.serverInfoTrustedByCert)
                assertEquals(true, details.pairStateTrusted)
                assertEquals(0, httpServer.requestCount)
                assertEquals(1, httpsServer.requestCount)
            }
        }
    }

    @Test
    fun unpairedHttpDiscoveryRemainsUntrusted() {
        MockWebServer().use { httpServer ->
            MockWebServer().use { unusedHttpsServer ->
                httpServer.start()
                unusedHttpsServer.start()
                httpServer.enqueue(serverInfoResponse(unusedHttpsServer.port, pairStatus = 0))

                val details = client(httpServer, unusedHttpsServer, pinned = null)
                    .getComputerDetails(true)

                assertEquals(PairingManager.PairState.NOT_PAIRED, details.pairState)
                assertEquals(false, details.serverInfoTrustedByCert)
                assertEquals(false, details.pairStateTrusted)
                assertEquals(1, httpServer.requestCount)
                assertEquals(0, unusedHttpsServer.requestCount)
            }
        }
    }

    private fun client(
        httpServer: MockWebServer,
        httpsServer: MockWebServer = httpServer,
        pinned: HeldCertificate?,
        httpsPort: Int = httpsServer.port,
        clientIdentity: HeldCertificate = certificate("client"),
        socketFactory: SocketFactory? = null
    ): NvHTTP {
        return NvHTTP(
            ComputerDetails.AddressTuple(httpServer.hostName, httpServer.port),
            httpsPort,
            "test-client-id",
            "test-client",
            pinned?.certificate,
            TestCryptoProvider(clientIdentity),
            socketFactory = socketFactory
        )
    }

    private fun configureHttps(server: MockWebServer, certificate: HeldCertificate) {
        val certificates = HandshakeCertificates.Builder()
            .heldCertificate(certificate)
            .build()
        server.useHttps(certificates.sslSocketFactory())
    }

    private fun certificate(commonName: String): HeldCertificate {
        return HeldCertificate.Builder()
            .commonName(commonName)
            .addSubjectAlternativeName("localhost")
            .build()
    }

    private fun serverInfoResponse(httpsPort: Int, pairStatus: Int): MockResponse {
        val body = """
            <?xml version="1.0" encoding="utf-8"?>
            <root status_code="200">
                <hostname>test-host</hostname>
                <uniqueid>test-host-id</uniqueid>
                <HttpsPort>$httpsPort</HttpsPort>
                <ExternalPort>47989</ExternalPort>
                <LocalIP>127.0.0.1</LocalIP>
                <ExternalIP>127.0.0.1</ExternalIP>
                <mac>00:11:22:33:44:55</mac>
                <PairStatus>$pairStatus</PairStatus>
                <state>MJOLNIR_SERVER_AVAILABLE</state>
                <currentgame>0</currentgame>
                <appversion>7.1.0</appversion>
                <GfeVersion>3.0.0</GfeVersion>
            </root>
        """.trimIndent()
        return MockResponse.Builder().code(200).body(body).build()
    }

    private fun Throwable.hasCertificateFailure(): Boolean {
        val pending = ArrayDeque<Throwable>()
        val visited = HashSet<Throwable>()
        pending.add(this)
        while (pending.isNotEmpty()) {
            val current = pending.removeFirst()
            if (!visited.add(current)) continue
            if (current is CertificateException) return true
            current.cause?.let(pending::addLast)
            current.suppressed.forEach(pending::addLast)
        }
        return false
    }

    private class TestCryptoProvider(
        private val identity: HeldCertificate
    ) : LimelightCryptoProvider {
        override fun getClientCertificate(): X509Certificate = identity.certificate

        override fun getClientPrivateKey(): PrivateKey = identity.keyPair.private

        override fun getPemEncodedClientCertificate(): ByteArray =
            identity.certificatePem().toByteArray(Charsets.UTF_8)

        override fun encodeBase64String(data: ByteArray): String =
            java.util.Base64.getEncoder().encodeToString(data)
    }
}
