package com.limelight.utils.easytier

import android.content.Context
import com.limelight.computers.ComputerDatabaseManager
import com.limelight.nvstream.http.LimelightCryptoProvider
import okhttp3.ConnectionPool
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.net.Proxy
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit

/** LAN-only registration after a locally completed GameStream pairing. */
internal object LanEnrollmentClient {
    private const val BACKUP_PEER_HEADER = "X-EasyTier-Discovery-Peer"
    private val mediaType = "application/json; charset=utf-8".toMediaType()
    private val enrollmentLock = Any()

    /**
     * Invoke only for the actual successful PairingManager result, never for a
     * discovered/imported record or an untrusted PairStatus. `pairedCertificate`
     * is the certificate returned by that pairing, not by this HTTP request.
     */
    fun registerAfterPairing(
        context: Context,
        hostUuid: String,
        lanHostIpv4: String,
        httpsPort: Int,
        pairedCertificate: X509Certificate,
        crypto: LimelightCryptoProvider
    ): LanEnrollmentRecord = synchronized(enrollmentLock) {
        check(LanDirectRuntime.isFeatureEnabled(context)) { "Strict direct connection is unavailable" }
        requireNotNull(register(context, hostUuid, lanHostIpv4, httpsPort, pairedCertificate, crypto, createIdentity = true))
    }

    /** Refreshes only an existing local pending or active identity; never creates one. */
    fun refreshExisting(
        context: Context,
        hostUuid: String,
        lanHostIpv4: String,
        httpsPort: Int,
        pairedCertificate: X509Certificate,
        crypto: LimelightCryptoProvider
    ): LanEnrollmentRecord? = synchronized(enrollmentLock) {
        if (!LanDirectRuntime.isFeatureEnabled(context)) return@synchronized null
        register(context, hostUuid, lanHostIpv4, httpsPort, pairedCertificate, crypto, createIdentity = false)
    }

    private fun register(
        context: Context,
        hostUuid: String,
        lanHostIpv4: String,
        httpsPort: Int,
        pairedCertificate: X509Certificate,
        crypto: LimelightCryptoProvider,
        createIdentity: Boolean
    ): LanEnrollmentRecord? {
        require(httpsPort in 1..65535) { "Invalid paired HTTPS port" }
        val lease = LanEnrollmentNetwork.acquire(context, lanHostIpv4)
        val pinned = MessageDigest.getInstance("SHA-256").digest(pairedCertificate.encoded)
        val database = ComputerDatabaseManager(context.applicationContext)
        try {
            val saved = database.getComputerByUUID(hostUuid)?.serverCert
            check(saved != null && MessageDigest.isEqual(pinned, MessageDigest.getInstance("SHA-256").digest(saved.encoded))) {
                "Paired host certificate is not durably stored"
            }
        } finally {
            database.close()
        }
        val clientCert = crypto.getClientCertificate()
        val existing = if (createIdentity) null else
            LanEnrollmentStore.existing(context, hostUuid, pairedCertificate, clientCert) ?: return null
        val identity = existing?.identity ?: LanEnrollmentStore.prepare(context, hostUuid, pairedCertificate, clientCert)
        val tls = EnrollmentTlsTrust.create(pinned, arrayOf(EnrollmentTlsTrust.clientKeyManager(crypto)))
        val client = OkHttpClient.Builder()
            .socketFactory(lease.network.socketFactory)
            .sslSocketFactory(tls.context.socketFactory, tls.trustManager)
            .hostnameVerifier { _, session ->
                val leaf = session.peerCertificates.firstOrNull() as? X509Certificate
                leaf != null && MessageDigest.isEqual(pinned, MessageDigest.getInstance("SHA-256").digest(leaf.encoded))
            }
            .proxy(Proxy.NO_PROXY)
            .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
            .protocols(listOf(Protocol.HTTP_1_1))
            .connectionPool(ConnectionPool(1, 30, TimeUnit.SECONDS))
            .connectTimeout(5, TimeUnit.SECONDS).readTimeout(5, TimeUnit.SECONDS)
            .writeTimeout(5, TimeUnit.SECONDS).callTimeout(10, TimeUnit.SECONDS)
            .build()
        try {
            val base = HttpUrl.Builder().scheme("https").host(lanHostIpv4).port(httpsPort).build()
            lease.requireCurrent()
            val challenge = post(client, base, "challenge", "{}") { body, _ ->
                LanEnrollmentProtocol.challenge(body)
            }
            lease.requireCurrent()
            val proof = LanEnrollmentStore.withIdentityPrivateKey(context, identity) { privateKey ->
                LanEnrollmentProof.create(challenge.challenge, challenge.hostEphemeralPublicKey, privateKey,
                    LanEnrollmentProof.decodeHex(identity.clientPublicKeyHex))
            }
            val request = JSONObject().put("version", 1).put("challenge", challenge.challenge)
                .put("client_public_key", identity.clientPublicKeyHex).put("proof", proof).toString()
            val configuration = post(client, base, "complete", request) { body, headers ->
                LanEnrollmentProtocol.configuration(body, headers.values(BACKUP_PEER_HEADER))
            }
            existing?.activeRecord?.let { prior ->
                check(configuration.hostPublicKeyHex == prior.hostPublicKeyHex) { "Host EasyTier identity changed" }
            }
            lease.requireNoVirtualSubnetConflict(configuration.clientVirtualIpv4)
            // Pairing and both certificates must still be the same after the
            // exchange. Re-read the persisted server identity before committing.
            val currentDatabase = ComputerDatabaseManager(context.applicationContext)
            try {
                val saved = currentDatabase.getComputerByUUID(hostUuid)?.serverCert
                check(saved != null && MessageDigest.isEqual(pinned, MessageDigest.getInstance("SHA-256").digest(saved.encoded))) {
                    "Paired host certificate changed"
                }
                check(MessageDigest.isEqual(clientCert.encoded, crypto.getClientCertificate().encoded)) { "Client certificate changed" }
            } finally {
                currentDatabase.close()
            }
            return LanEnrollmentStore.activate(context, identity, configuration, existing)
        } finally {
            client.dispatcher.cancelAll()
            client.connectionPool.evictAll()
            pinned.fill(0)
        }
    }

    private fun <T> post(client: OkHttpClient, base: HttpUrl, action: String, json: String,
                         decode: (String, Headers) -> T): T {
        val url = base.newBuilder().addPathSegments("api/v1/easytier-enrollment").addPathSegment(action).build()
        val request = Request.Builder().url(url).post(json.toRequestBody(mediaType)).build()
        client.newCall(request).execute().use { response ->
            if (response.code != 200) throw IOException("Enrollment request failed")
            val body = response.body
            if (body.contentLength() > LanEnrollmentProtocol.MAX_RESPONSE_BYTES) throw IOException("Enrollment response too large")
            val buffer = ByteArray(LanEnrollmentProtocol.MAX_RESPONSE_BYTES + 1)
            val size = body.byteStream().use { stream ->
                var count = 0
                while (count < buffer.size) {
                    val n = stream.read(buffer, count, buffer.size - count)
                    if (n < 0) break
                    if (n == 0) continue
                    count += n
                }
                count
            }
            if (size > LanEnrollmentProtocol.MAX_RESPONSE_BYTES) throw IOException("Enrollment response too large")
            val text = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(buffer, 0, size)).toString()
            return decode(text, response.headers)
        }
    }
}
