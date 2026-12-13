package com.limelight.utils.easytier

import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x509.BasicConstraints
import org.bouncycastle.asn1.x509.Extension
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.math.BigInteger
import java.net.InetAddress
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.Date
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.net.ssl.KeyManager
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

class EnrollmentTlsTrustTest {
    private val provider = BouncyCastleProvider()
    private val password = "test-only-password".toCharArray()

    private data class Identity(val pair: KeyPair, val certificate: X509Certificate)
    private data class Handshake(val clientFailure: Throwable?, val serverFailure: Throwable?)

    @Test
    fun exactLeafPinAuthenticatesRealHandshake() {
        val server = identity("server")
        val result = handshake(serverContext(server), EnrollmentTlsTrust.create(hash(server.certificate)).context)
        assertNull(result.clientFailure)
        assertNull(result.serverFailure)
    }

    @Test
    fun differentLeafFailsEvenWhenItsCaIsTrustedSeparately() {
        val ca = identity("test ca", isCa = true)
        val trustedByCa = identity("server", issuer = ca)
        val otherLeaf = identity("server", issuer = ca)
        // Demonstrate that ordinary CA validation accepts this server chain.
        val caTrust = trustManager(ca.certificate)
        caTrust.checkServerTrusted(arrayOf(trustedByCa.certificate, ca.certificate), "RSA")

        val result = handshake(
            serverContext(trustedByCa, arrayOf(trustedByCa.certificate, ca.certificate)),
            EnrollmentTlsTrust.create(hash(otherLeaf.certificate)).context
        )
        assertNotNull(result.clientFailure)
    }

    @Test
    fun pinIsForExactCertificateDerNotSubjectOrPublicKey() {
        val key = keyPair()
        val first = identity("same subject", key = key)
        val second = identity("same subject", key = key)
        val result = handshake(serverContext(second), EnrollmentTlsTrust.create(hash(first.certificate)).context)
        assertNotNull(result.clientFailure)
    }

    @Test
    fun expiredCertificateIsRejectedEvenWhenItsPinMatches() {
        val expired = identity("expired", notBeforeOffsetMs = -120_000, notAfterOffsetMs = -60_000)
        val result = handshake(serverContext(expired), EnrollmentTlsTrust.create(hash(expired.certificate)).context)
        assertNotNull(result.clientFailure)
    }

    @Test
    fun fingerprintIsValidatedAndCopiedAndClientTrustIsNotAccepted() {
        assertThrows(IllegalArgumentException::class.java) { EnrollmentTlsTrust.create(ByteArray(31)) }
        assertThrows(IllegalArgumentException::class.java) { EnrollmentTlsTrust.create(ByteArray(32)) }
        val server = identity("server")
        val pin = hash(server.certificate)
        val trust = EnrollmentTlsTrust.create(pin).trustManager
        pin.fill(0)
        trust.checkServerTrusted(arrayOf(server.certificate), "RSA")
        assertThrows(CertificateException::class.java) { trust.checkServerTrusted(emptyArray(), "RSA") }
        assertThrows(CertificateException::class.java) { trust.checkServerTrusted(arrayOf(server.certificate), "") }
        assertThrows(CertificateException::class.java) { trust.checkClientTrusted(arrayOf(server.certificate), "RSA") }
    }

    @Test
    fun suppliedClientKeyManagersSupportMutualTlsWithoutChangingThePin() {
        val server = identity("server")
        val client = identity("client")
        val serverContext = serverContext(server, clientCertificate = client.certificate)
        val security = EnrollmentTlsTrust.create(hash(server.certificate), keyManagers(client))
        val result = handshake(serverContext, security.context, requireClientCertificate = true)
        assertNull(result.clientFailure)
        assertNull(result.serverFailure)

        val withoutClientIdentity = handshake(
            serverContext, EnrollmentTlsTrust.create(hash(server.certificate)).context,
            requireClientCertificate = true
        )
        assertNotNull(withoutClientIdentity.clientFailure)
    }

    private fun keyPair(): KeyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()

    private fun identity(
        name: String, issuer: Identity? = null, isCa: Boolean = false, key: KeyPair = keyPair(),
        notBeforeOffsetMs: Long = -60_000, notAfterOffsetMs: Long = 3_600_000
    ): Identity {
        val subject = X500Name("CN=$name")
        val issuerName = issuer?.certificate?.subjectX500Principal?.name?.let(::X500Name) ?: subject
        val now = System.currentTimeMillis()
        val builder = JcaX509v3CertificateBuilder(
            issuerName, BigInteger(128, java.security.SecureRandom()).add(BigInteger.ONE),
            Date(now + notBeforeOffsetMs), Date(now + notAfterOffsetMs), subject, key.public
        ).addExtension(Extension.basicConstraints, true, BasicConstraints(isCa))
        val signer = JcaContentSignerBuilder("SHA256withRSA").setProvider(provider)
            .build(issuer?.pair?.private ?: key.private)
        return Identity(key, JcaX509CertificateConverter().setProvider(provider).getCertificate(builder.build(signer)))
    }

    private fun hash(cert: X509Certificate): ByteArray = MessageDigest.getInstance("SHA-256").digest(cert.encoded)

    private fun keyManagers(identity: Identity, chain: Array<X509Certificate> = arrayOf(identity.certificate)): Array<KeyManager> {
        val store = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null)
            setKeyEntry("identity", identity.pair.private, password, chain)
        }
        return KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(store, password) }.keyManagers
    }

    private fun trustManager(cert: X509Certificate): X509TrustManager {
        val store = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null); setCertificateEntry("trusted", cert) }
        return TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(store) }
            .trustManagers.filterIsInstance<X509TrustManager>().single()
    }

    private fun serverContext(
        server: Identity,
        chain: Array<X509Certificate> = arrayOf(server.certificate),
        clientCertificate: X509Certificate? = null
    ): SSLContext = SSLContext.getInstance("TLS").apply {
        init(keyManagers(server, chain), clientCertificate?.let { arrayOf(trustManager(it)) }, null)
    }

    private fun handshake(serverContext: SSLContext, clientContext: SSLContext, requireClientCertificate: Boolean = false): Handshake {
        val executor = Executors.newSingleThreadExecutor()
        val listener = serverContext.serverSocketFactory.createServerSocket(0, 1, InetAddress.getLoopbackAddress()) as SSLServerSocket
        listener.soTimeout = 5_000
        listener.needClientAuth = requireClientCertificate
        val server = executor.submit<Throwable?> {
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
        val clientFailure = try {
            (clientContext.socketFactory.createSocket(InetAddress.getLoopbackAddress(), listener.localPort) as SSLSocket).use { socket ->
                socket.soTimeout = 5_000
                socket.startHandshake()
                socket.outputStream.write(42)
                socket.outputStream.flush()
                assertEquals(7, socket.inputStream.read())
            }
            null
        } catch (t: Throwable) { t }
        return try {
            Handshake(clientFailure, server.get(10, TimeUnit.SECONDS))
        } finally {
            listener.close()
            executor.shutdownNow()
        }
    }
}
