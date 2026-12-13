package com.limelight.utils.easytier

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.limelight.nvstream.http.LimelightCryptoProvider
import android.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import java.net.InetAddress
import java.net.Socket
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Principal
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.spec.PKCS8EncodedKeySpec
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.net.ssl.KeyManager
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509KeyManager
import javax.net.ssl.X509TrustManager

/** Exercises the actual Android TLS provider over loopback with disposable test identities. */
@RunWith(AndroidJUnit4::class)
class EnrollmentTlsTrustDeviceTest {
    @Test
    fun androidTlsAcceptsOnlyThePinnedLeaf() {
        // These public test-only fixtures are never used by the app. Software
        // RSA matches the current GameStream provider and avoids device-specific
        // AndroidKeyStore signature-padding behaviour in the test server.
        val alias = "vplus-test-only"
        val certificate = CertificateFactory.getInstance("X.509").generateCertificate(
            fixture("test-only-server-cert.pem", "CERTIFICATE").inputStream()) as X509Certificate
        val privateKey = KeyFactory.getInstance("RSA").generatePrivate(
            PKCS8EncodedKeySpec(fixture("test-only-server-key.pem", "PRIVATE KEY")))
            val keyManager = object : X509KeyManager {
                private fun supports(keyType: String?) = keyType.equals("RSA", ignoreCase = true) ||
                    keyType.equals("RSASSA-PSS", ignoreCase = true)
                override fun chooseServerAlias(keyType: String?, issuers: Array<Principal>?, socket: Socket?): String? =
                    if (supports(keyType)) alias else null
                override fun getServerAliases(keyType: String?, issuers: Array<Principal>?): Array<String>? =
                    if (supports(keyType)) arrayOf(alias) else null
                override fun getCertificateChain(requested: String?): Array<X509Certificate>? =
                    if (requested == alias) arrayOf(certificate) else null
                override fun getPrivateKey(requested: String?): PrivateKey? =
                    if (requested == alias) privateKey else null
                override fun chooseClientAlias(keyTypes: Array<String>?, issuers: Array<Principal>?, socket: Socket?): String? = null
                override fun getClientAliases(keyType: String?, issuers: Array<Principal>?): Array<String>? = null
            }
            val serverContext = SSLContext.getInstance("TLS").apply { init(arrayOf<KeyManager>(keyManager), null, null) }
            val pin = MessageDigest.getInstance("SHA-256").digest(certificate.encoded)
            handshakeFailure(serverContext, EnrollmentTlsTrust.create(pin).context)?.let {
                throw AssertionError("Pinned TLS handshake failed", it)
            }
            val wrongPin = pin.copyOf().apply { this[0] = (this[0].toInt() xor 1).toByte() }
            assertNotNull(handshakeFailure(serverContext, EnrollmentTlsTrust.create(wrongPin).context))

            // Require a certificate at the server and prove that the same identity
            // adapter used by enrollment is selected by Android's TLS provider.
            val clientTrust = object : X509TrustManager {
                override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf(certificate)
                override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                    if (chain.isNullOrEmpty() || !MessageDigest.isEqual(pin,
                            MessageDigest.getInstance("SHA-256").digest(chain[0].encoded))) {
                        throw CertificateException("Unexpected client identity")
                    }
                }
                override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) =
                    throw CertificateException("Client trust only")
            }
            val mutualServer = SSLContext.getInstance("TLS").apply {
                init(arrayOf<KeyManager>(keyManager), arrayOf(clientTrust), null)
            }
            val crypto = object : LimelightCryptoProvider {
                override fun getClientCertificate(): X509Certificate = certificate
                override fun getClientPrivateKey(): PrivateKey = privateKey
                override fun getPemEncodedClientCertificate(): ByteArray = throw UnsupportedOperationException()
                override fun encodeBase64String(data: ByteArray): String = throw UnsupportedOperationException()
            }
            val mutualClient = EnrollmentTlsTrust.create(pin, arrayOf(EnrollmentTlsTrust.clientKeyManager(crypto))).context
            handshakeFailure(mutualServer, mutualClient, requireClientCertificate = true)?.let {
                throw AssertionError("Pinned mutual TLS handshake failed", it)
            }
            assertNotNull(handshakeFailure(mutualServer, EnrollmentTlsTrust.create(pin).context, requireClientCertificate = true))
    }

    private fun fixture(file: String, type: String): ByteArray {
        val pem = InstrumentationRegistry.getInstrumentation().context.assets.open("enrollment/$file")
            .bufferedReader(Charsets.US_ASCII).use { it.readText() }
        val begin = "-----BEGIN $type-----"
        val end = "-----END $type-----"
        require(pem.contains(begin) && pem.contains(end))
        return Base64.decode(pem.substringAfter(begin).substringBefore(end), Base64.DEFAULT)
    }

    private fun handshakeFailure(server: SSLContext, client: SSLContext, requireClientCertificate: Boolean = false): Throwable? {
        val executor = Executors.newSingleThreadExecutor()
        val listener = server.serverSocketFactory.createServerSocket(0, 1, InetAddress.getByName("127.0.0.1")) as SSLServerSocket
        listener.needClientAuth = requireClientCertificate
        listener.soTimeout = 5_000
        val serverResult = executor.submit<Throwable?> {
            try {
                (listener.accept() as SSLSocket).use { socket ->
                    socket.soTimeout = 5_000
                    socket.startHandshake()
                    assertEquals(42, socket.inputStream.read())
                    socket.outputStream.write(7)
                    socket.outputStream.flush()
                }
                null
            } catch (t: Throwable) { t }
        }
        val failure = try {
            (client.socketFactory.createSocket("127.0.0.1", listener.localPort) as SSLSocket).use { socket ->
                socket.soTimeout = 5_000
                socket.startHandshake()
                socket.outputStream.write(42)
                socket.outputStream.flush()
                assertEquals(7, socket.inputStream.read())
            }
            null
        } catch (t: Throwable) { t }
        return try {
            val serverFailure = serverResult.get(10, TimeUnit.SECONDS)
            if (serverFailure != null && failure != null) serverFailure.addSuppressed(failure)
            serverFailure ?: failure
        } finally {
            listener.close()
            executor.shutdownNow()
        }
    }
}
