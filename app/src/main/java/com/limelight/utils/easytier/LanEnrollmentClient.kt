package com.limelight.utils.easytier

import android.content.Context
import com.limelight.computers.ComputerDatabaseManager
import com.limelight.nvstream.http.ComputerDetails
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

/** LAN-only enrollment authenticated by an existing GameStream pairing. */
internal object LanEnrollmentClient {
    class ApprovalRequired(val code: String) : Exception()

    private const val APPROVAL_VERSION_HEADER = "X-EasyTier-Enrollment-Approval"
    private const val APPROVAL_CODE_HEADER = "X-EasyTier-Approval-Code"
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
    ) = synchronized(enrollmentLock) {
        check(LanDirectRuntime.isFeatureEnabled()) { "Strict direct connection is unavailable" }
        val lease = LanEnrollmentNetwork.acquire(context, lanHostIpv4)
        register(context, hostUuid, lanHostIpv4, httpsPort, pairedCertificate, crypto, lease, allowHostKeyChange = true)
    }

    /** Try the saved LAN routes when the user opens an already paired host. */
    fun enrollPairedHost(context: Context, host: ComputerDetails, crypto: LimelightCryptoProvider) {
        if (!LanDirectRuntime.isFeatureEnabled()) return
        val uuid = host.uuid ?: return
        val certificate = host.serverCert ?: return
        var failure: IOException? = null
        for ((route, lease) in LanEnrolledHostRoute.lanCandidates(context, host, enrolledHttpPort = null)) {
            val address = route.endpoint.host
            try {
                synchronized(enrollmentLock) {
                    register(context, uuid, address, route.httpsPort, certificate, crypto, lease)
                }
                return
            } catch (error: IOException) {
                // Retry transport failures on another saved LAN route.
                // A malformed response or changed pairing or host key ends enrollment.
                failure = error
            }
        }
        failure?.let { throw it }
    }

    private fun register(
        context: Context,
        hostUuid: String,
        lanHostIpv4: String,
        httpsPort: Int,
        pairedCertificate: X509Certificate,
        crypto: LimelightCryptoProvider,
        lease: LanEnrollmentNetwork.Lease,
        allowHostKeyChange: Boolean = false
    ) {
        require(httpsPort in 1..65535) { "Invalid paired HTTPS port" }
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
        val existing = LanEnrollmentStore.existing(context, hostUuid, pairedCertificate, clientCert)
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
            val challenge = post(client, base, "challenge", "{}") { body, headers ->
                // An older Sunshine accepts new keys immediately. Keep its
                // enrollment endpoint out of the old-pairing upgrade path.
                if (!allowHostKeyChange && existing?.activeRecord == null && headers[APPROVAL_VERSION_HEADER] != "1") {
                    null
                } else {
                    LanEnrollmentProtocol.challenge(body)
                }
            } ?: return
            lease.requireCurrent()
            // Sunshine accepts this challenge only from a currently authorized LAN client.
            val identity = existing?.identity ?: LanEnrollmentStore.prepare(context, hostUuid, pairedCertificate, clientCert)
            val proof = LanEnrollmentStore.withIdentityPrivateKey(context, identity) { privateKey ->
                LanEnrollmentProof.create(challenge.challenge, challenge.hostEphemeralPublicKey, privateKey,
                    LanEnrollmentProof.decodeHex(identity.clientPublicKeyHex))
            }
            val request = JSONObject().put("version", 1).put("challenge", challenge.challenge)
                .put("client_public_key", identity.clientPublicKeyHex).put("proof", proof).toString()
            lease.requireCurrent()
            val configuration = post(client, base, "complete", request) { body, headers ->
                LanEnrollmentProtocol.configuration(body, headers.values(BACKUP_PEER_HEADER))
            }
            existing?.activeRecord?.let { prior ->
                check(allowHostKeyChange || configuration.hostPublicKeyHex == prior.hostPublicKeyHex) {
                    "Host EasyTier identity changed"
                }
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
            LanEnrollmentStore.activate(context, identity, configuration, existing)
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
            if (action == "complete" && response.code == 409) {
                val code = response.header(APPROVAL_CODE_HEADER)
                if (code != null && code.matches(Regex("[0-9a-f]{8}"))) throw ApprovalRequired(code)
            }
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
