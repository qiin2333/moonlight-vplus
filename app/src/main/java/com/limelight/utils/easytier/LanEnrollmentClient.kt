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
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit

/** Enrollment over a verified LAN or an owned invitation route, authenticated by GameStream mTLS. */
internal object LanEnrollmentClient {
    class ApprovalRequired(val code: String) : Exception()
    class HostKeyChanged : Exception()
    private class GrantRevoked : Exception()

    private const val APPROVAL_VERSION_HEADER = "X-EasyTier-Enrollment-Approval"
    private const val APPROVAL_CODE_HEADER = "X-EasyTier-Approval-Code"
    private val mediaType = "application/json; charset=utf-8".toMediaType()
    private val enrollmentLock = Any()

    internal fun mayRegister(invited: Boolean, hasGrant: Boolean) = invited || hasGrant

    /** Null means a previously confirmed removal finished. Missing records alone are not proof. */
    fun prepareForget(context: Context, uuid: String, hostCert: X509Certificate,
                      clientCert: X509Certificate): ExistingLanEnrollment? = synchronized(enrollmentLock) {
        if (LanEnrollmentStore.retryRemoval(context, uuid, hostCert, clientCert)) {
            LanDirectRuntime.retire(uuid, hostCert)
            return@synchronized null
        }
        checkNotNull(LanEnrollmentStore.existing(context, uuid, hostCert, clientCert))
    }

    /** Remove only the local grant shown to the user, serialized with enrollment and refresh. */
    fun forget(context: Context, uuid: String, hostCert: X509Certificate, clientCert: X509Certificate,
               expected: ExistingLanEnrollment): Boolean = synchronized(enrollmentLock) {
        if (expected.activeRecord == null || !LanEnrollmentStore.remove(context, uuid, hostCert, clientCert, expected)) {
            return@synchronized false
        }
        LanDirectRuntime.retire(uuid, hostCert)
        true
    }

    /** Opening the app list can refresh a grant, never request a new one. */
    fun refreshPairedHost(context: Context, host: ComputerDetails, crypto: LimelightCryptoProvider): Boolean {
        if (!LanDirectRuntime.isFeatureEnabled()) return false
        val uuid = host.uuid ?: return false
        val certificate = host.serverCert ?: return false
        if (!LanEnrolledHostRoute.hasEnrollment(context, host)) return false
        var failure: IOException? = null
        for ((route, lease) in LanEnrolledHostRoute.lanCandidates(context, host, enrolledHttpPort = null)) {
            val address = route.endpoint.host
            try {
                return synchronized(enrollmentLock) {
                    register(context, uuid, address, route.httpsPort, certificate, crypto, lease)
                }
            } catch (error: IOException) {
                // Retry transport failures on another saved LAN route.
                // A malformed response or changed pairing or host key ends enrollment.
                failure = error
            }
        }
        failure?.let { throw it }
        return false
    }

    fun registerInvited(context: Context, route: LanDirectRuntime.InviteRoute, certificate: X509Certificate,
                        crypto: LimelightCryptoProvider, newlyPaired: Boolean): Boolean = synchronized(enrollmentLock) {
        route.requireCurrent()
        register(context, route.uuid, LanDirectConfig.LOOPBACK, route.httpsPort, certificate, crypto,
            lease = null, allowHostKeyChange = newlyPaired, invitation = route)
    }

    private fun register(
        context: Context,
        hostUuid: String,
        lanHostIpv4: String,
        httpsPort: Int,
        pairedCertificate: X509Certificate,
        crypto: LimelightCryptoProvider,
        lease: LanEnrollmentNetwork.Lease?,
        allowHostKeyChange: Boolean = false,
        invitation: LanDirectRuntime.InviteRoute? = null
    ): Boolean {
        require((lease == null) != (invitation == null))
        fun requireRoute() {
            if (lease != null) lease.requireCurrent() else requireNotNull(invitation).requireCurrent()
        }
        require(httpsPort in 1..65535) { "Invalid paired HTTPS port" }
        val pinned = MessageDigest.getInstance("SHA-256").digest(pairedCertificate.encoded)
        fun checkPairing() {
            val database = ComputerDatabaseManager(context.applicationContext)
            try {
                val saved = database.getComputerByUUID(hostUuid)?.serverCert
                check(saved != null && MessageDigest.isEqual(pinned, MessageDigest.getInstance("SHA-256").digest(saved.encoded))) {
                    "Paired host certificate changed or was removed"
                }
            } finally {
                database.close()
            }
        }
        checkPairing()
        val clientCert = crypto.getClientCertificate()
        val existing = LanEnrollmentStore.existing(context, hostUuid, pairedCertificate, clientCert)
        // Recheck under enrollmentLock before sending any LAN request.
        if (!mayRegister(invitation != null, existing?.activeRecord != null)) return false
        val tls = EnrollmentTlsTrust.create(pinned, arrayOf(EnrollmentTlsTrust.clientKeyManager(crypto)))
        val client = OkHttpClient.Builder()
            .apply { if (lease != null) socketFactory(lease.network.socketFactory) }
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
            requireRoute()
            val challenge = post(client, base, "challenge", "{}") { body, headers ->
                // An older Sunshine accepts new keys immediately. Keep its
                // enrollment endpoint out of the old-pairing upgrade path.
                if (!allowHostKeyChange && existing?.activeRecord == null && headers[APPROVAL_VERSION_HEADER] != "1") {
                    null
                } else {
                    LanEnrollmentProtocol.challenge(body)
                }
            } ?: return false
            requireRoute()
            val identity = existing?.identity ?: LanEnrollmentStore.prepare(context, hostUuid, pairedCertificate, clientCert, ::checkPairing)
            val proof = LanEnrollmentStore.withIdentityPrivateKey(context, identity) { privateKey ->
                LanEnrollmentProof.create(challenge.challenge, challenge.hostEphemeralPublicKey, privateKey,
                    LanEnrollmentProof.decodeHex(identity.clientPublicKeyHex))
            }
            val request = JSONObject().put("version", 1).put("challenge", challenge.challenge)
                .put("client_public_key", identity.clientPublicKeyHex).put("proof", proof).toString()
            requireRoute()
            val configuration = try {
                post(client, base, "complete", request, refreshOnly = invitation == null) { body, _ ->
                    LanEnrollmentProtocol.configuration(body)
                }
            } catch (_: GrantRevoked) {
                val prior = requireNotNull(existing)
                if (LanEnrollmentStore.remove(context, hostUuid, pairedCertificate, clientCert, prior)) {
                    LanDirectRuntime.retire(hostUuid, pairedCertificate)
                }
                return false
            }
            existing?.activeRecord?.let { prior ->
                if (!allowHostKeyChange && configuration.hostPublicKeyHex != prior.hostPublicKeyHex) throw HostKeyChanged()
            }
            if (lease != null) lease.requireNoVirtualSubnetConflict(configuration.clientVirtualIpv4)
            else requireNotNull(invitation).verifyGrant(configuration)
            // Pairing and both certificates must still be the same after the
            // exchange. Re-read the persisted server identity before committing.
            checkPairing()
            check(MessageDigest.isEqual(clientCert.encoded, crypto.getClientCertificate().encoded)) { "Client certificate changed" }
            LanEnrollmentStore.activate(context, identity, configuration, existing)
            return true
        } finally {
            client.dispatcher.cancelAll()
            client.connectionPool.evictAll()
            pinned.fill(0)
        }
    }

    private fun <T> post(client: OkHttpClient, base: HttpUrl, action: String, json: String, refreshOnly: Boolean = false,
                         decode: (String, Headers) -> T): T {
        val url = base.newBuilder().addPathSegments("api/v1/easytier-enrollment").addPathSegment(action).build()
        val request = Request.Builder().url(url).post(json.toRequestBody(mediaType))
            .apply { if (refreshOnly) header("X-EasyTier-Refresh-Only", "1") }
            .build()
        client.newCall(request).execute().use { response ->
            if (refreshOnly && response.code == 410) {
                val body = response.body
                val text = body.byteStream().use { LanEnrollmentProtocol.readResponse(it, body.contentLength()) }
                if (LanEnrollmentProtocol.isRevokedRefresh(response.code, text)) throw GrantRevoked()
            }
            if (action == "complete" && response.code == 409) {
                val code = response.header(APPROVAL_CODE_HEADER)
                if (code != null && code.matches(Regex("[0-9a-f]{8}"))) throw ApprovalRequired(code)
            }
            if (response.code != 200) throw IOException("Enrollment request failed")
            val body = response.body
            val text = body.byteStream().use { LanEnrollmentProtocol.readResponse(it, body.contentLength()) }
            return decode(text, response.headers)
        }
    }
}
