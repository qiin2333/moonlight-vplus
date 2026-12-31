package com.limelight.nvstream.http

import android.annotation.SuppressLint
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.io.Reader
import java.io.StringReader
import java.net.Inet4Address
import java.net.InetAddress
import java.net.Proxy
import java.security.KeyManagementException
import java.security.KeyStore
import java.security.NoSuchAlgorithmException
import java.security.Principal
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.LinkedList
import java.util.Locale
import java.util.Stack
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs

import org.json.JSONObject

import javax.net.SocketFactory
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.KeyManager
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.TrustManager
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509KeyManager
import javax.net.ssl.X509TrustManager

import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException
import org.xmlpull.v1.XmlPullParserFactory

import com.limelight.BuildConfig
import com.limelight.LimeLog
import com.limelight.nvstream.ConnectionContext
import com.limelight.nvstream.http.PairingManager.PairState
import com.limelight.nvstream.jni.MoonBridge

import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody

private fun JSONObject.optNullablePositiveInt(name: String): Int? {
    if (isNull(name)) return null
    return optInt(name).takeIf { it > 0 }
}

private fun JSONObject.optIntArray(name: String): List<Int> {
    val array = optJSONArray(name) ?: return emptyList()
    return buildList(array.length()) {
        for (index in 0 until array.length()) {
            array.optInt(index).takeIf { it > 0 }?.let(::add)
        }
    }.distinct().sorted()
}

class NvHTTP(
    address: ComputerDetails.AddressTuple,
    httpsPort: Int,
    uniqueId: String,
    clientName: String,
    serverCert: X509Certificate?,
    private val cryptoProvider: LimelightCryptoProvider,
    private val timeoutConfig: TimeoutConfig = TimeoutConfig.DEFAULT,
    private val socketFactory: SocketFactory? = null,
    private val invitationOnly: Boolean = false
) {
    private val uniqueId = if (invitationOnly) uniqueId else "0123456789ABCDEF"
    val pairingManager: PairingManager
    private var clientName: String? = null

    private val baseUrlHttp: HttpUrl

    internal var httpsPort: Int
        private set

    private lateinit var httpClientLongConnectTimeout: OkHttpClient
    private lateinit var httpClientLongConnectNoReadTimeout: OkHttpClient
    private lateinit var httpClientShortConnectTimeout: OkHttpClient
    private val activePairingCall = AtomicReference<Call?>()
    @Volatile private var pairingCancelled = false
    private val activeNetworkProbeCall = AtomicReference<okhttp3.Call?>()

    private lateinit var defaultTrustManager: X509TrustManager
    private lateinit var trustManager: X509TrustManager
    private lateinit var keyManager: X509KeyManager
    internal var serverCert: X509Certificate? = null
    private var lastServerInfoTrustedByCert = false
    internal var lastPairStateTrusted = false
        private set

    data class TimeoutConfig(
        val connectTimeoutMs: Int,
        val readTimeoutMs: Int,
        val shortConnectTimeoutMs: Int,
        val bitrateCallTimeoutMs: Int = 15_000
    ) {
        init {
            require(connectTimeoutMs > 0) { "connectTimeoutMs must be positive" }
            require(readTimeoutMs >= 0) { "readTimeoutMs must be non-negative" }
            require(shortConnectTimeoutMs > 0) { "shortConnectTimeoutMs must be positive" }
            require(bitrateCallTimeoutMs > 0) { "bitrateCallTimeoutMs must be positive" }
        }

        companion object {
            val DEFAULT = TimeoutConfig(
                LONG_CONNECTION_TIMEOUT,
                READ_TIMEOUT,
                SHORT_CONNECTION_TIMEOUT
            )
        }
    }

    data class NetworkProbeCapabilities(
        val endpoint: String,
        val minBytes: Long,
        val maxBytes: Long
    ) {
        internal fun followUpBytes(initial: Long, elapsedNanos: Long): Long {
            if (elapsedNanos <= 0 || elapsedNanos >= 1_000_000_000L) return 0
            val remaining = minOf(maxBytes, MAX_NETWORK_PROBE_BYTES) - initial
            val target = initial * 1_000_000_000L / elapsedNanos
            return minOf(target, remaining).takeIf { it >= minBytes } ?: 0
        }
    }

    data class NetworkProbeMeasurement(
        val bandwidthMbps: Double,
        val responseLatencyMs: Double,
        val responseJitterMs: Double,
        val receivedBytes: Long
    )

    internal class HostCertificateChanged : CertificateException("Certificate mismatch")

    class NetworkProbeException(
        val reason: String,
        val retryAfterMs: Long = 0,
        cause: Throwable? = null
    ) : IOException(reason, cause)

    class DisplayInfo(
        val index: Int,
        val name: String,
        val guid: String,
        /** Sunshine's native display name (the Windows GDI name). */
        val displayName: String = name,
        val friendlyName: String = name,
        val isPrimary: Boolean = false,
        val currentScalePercent: Int? = null,
        val recommendedScalePercent: Int? = null,
        val supportedScalePercents: List<Int> = emptyList(),
        val scaleSetSupported: Boolean = false
    )

    data class DisplayScaleInfo(
        val displayName: String,
        val deviceId: String,
        val friendlyName: String,
        val isPrimary: Boolean,
        val currentScalePercent: Int?,
        val recommendedScalePercent: Int?,
        val supportedScalePercents: List<Int>,
        val scaleSetSupported: Boolean
    ) {
        val isAvailable: Boolean
            get() = scaleSetSupported && supportedScalePercents.isNotEmpty()
    }

    data class DisplayScaleResult(
        val displayName: String,
        val deviceId: String,
        val previousScalePercent: Int?,
        val currentScalePercent: Int?,
        val supportedScalePercents: List<Int>,
        val restartRequired: Boolean,
        val effectiveImmediately: Boolean,
        val statusMessage: String
    )

    class DisplayScaleException(
        val statusCode: Int,
        val errorCode: String?,
        message: String
    ) : IOException(message)

    enum class VddState {
        READY,
        DRIVER_MISSING,
        DRIVER_UNREACHABLE,
        UNSUPPORTED_PLATFORM,
        UNKNOWN;

        companion object {
            fun fromWireValue(value: String?): VddState = when (value) {
                "ready" -> READY
                "driver_missing" -> DRIVER_MISSING
                "driver_unreachable" -> DRIVER_UNREACHABLE
                "unsupported_platform" -> UNSUPPORTED_PLATFORM
                else -> UNKNOWN
            }
        }
    }

    data class DisplayCatalog(
        val displays: List<DisplayInfo>,
        val vddCapabilityVersion: Int?,
        val vddState: VddState
    ) {
        fun supportsVdd(serverInfoCapabilityVersion: Int?): Boolean {
            val advertisedVersions = listOfNotNull(
                serverInfoCapabilityVersion,
                vddCapabilityVersion
            )
            // Legacy hosts do not advertise this field. Only reject VDD when every
            // capability source that is present explicitly reports no support.
            return advertisedVersions.isEmpty() || advertisedVersions.any { it > 0 }
        }
    }

    init {

        if (clientName.isNotEmpty()) this.clientName = clientName

        this.serverCert = serverCert

        initializeHttpState(cryptoProvider)

        this.httpsPort = httpsPort

        try {
            var addressString = address.address
            if (addressString.contains(":") && addressString.contains(".")) {
                val addr = InetAddress.getByName(addressString)
                if (addr is Inet4Address) {
                    addressString = addr.hostAddress!!
                }
            }

            this.baseUrlHttp = HttpUrl.Builder()
                .scheme("http")
                .host(addressString)
                .port(address.port)
                .build()
        } catch (e: IllegalArgumentException) {
            throw IOException(e)
        }

        this.pairingManager = PairingManager(this, cryptoProvider)
    }

    private fun initializeHttpState(cryptoProvider: LimelightCryptoProvider) {
        keyManager = object : X509KeyManager {
            override fun chooseClientAlias(keyTypes: Array<String>?, issuers: Array<Principal>?, socket: java.net.Socket?): String = "Limelight-RSA"
            override fun chooseServerAlias(keyType: String?, issuers: Array<Principal>?, socket: java.net.Socket?): String? = null
            override fun getCertificateChain(alias: String?): Array<X509Certificate> = arrayOf(cryptoProvider.getClientCertificate())
            override fun getClientAliases(keyType: String?, issuers: Array<Principal>?): Array<String>? = null
            override fun getPrivateKey(alias: String?) = cryptoProvider.getClientPrivateKey()
            override fun getServerAliases(keyType: String?, issuers: Array<Principal>?): Array<String>? = null
        }

        defaultTrustManager = getDefaultTrustManager()
        trustManager = @SuppressLint("CustomX509TrustManager")
        object : X509TrustManager {
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            override fun checkClientTrusted(certs: Array<X509Certificate>, authType: String) {
                throw IllegalStateException("Should never be called")
            }
            override fun checkServerTrusted(certs: Array<X509Certificate>, authType: String) {
                val pinnedCert = this@NvHTTP.serverCert
                if (pinnedCert != null) {
                    if (certs.firstOrNull() != pinnedCert) {
                        throw HostCertificateChanged()
                    }
                    return
                }

                defaultTrustManager.checkServerTrusted(certs, authType)
            }
        }

        val hv = HostnameVerifier { hostname, session ->
            val pinnedCert = this@NvHTTP.serverCert
            try {
                val certificates = session.peerCertificates
                if (pinnedCert != null) {
                    return@HostnameVerifier certificates.firstOrNull() == pinnedCert
                }
            } catch (e: SSLPeerUnverifiedException) {
                return@HostnameVerifier false
            }
            HttpsURLConnection.getDefaultHostnameVerifier().verify(hostname, session)
        }

        val sc = createSslContext()

        httpClientLongConnectTimeout = OkHttpClient.Builder()
            .apply { this@NvHTTP.socketFactory?.let { socketFactory(it) } }
            .connectionPool(ConnectionPool(0, 1, TimeUnit.MILLISECONDS))
            .hostnameVerifier(hv)
            .sslSocketFactory(sc.socketFactory, trustManager)
            .readTimeout(timeoutConfig.readTimeoutMs.toLong(), TimeUnit.MILLISECONDS)
            .connectTimeout(timeoutConfig.connectTimeoutMs.toLong(), TimeUnit.MILLISECONDS)
            .proxy(Proxy.NO_PROXY)
            .followRedirects(!invitationOnly)
            .followSslRedirects(!invitationOnly)
            .build()

        httpClientShortConnectTimeout = httpClientLongConnectTimeout.newBuilder()
            .connectTimeout(timeoutConfig.shortConnectTimeoutMs.toLong(), TimeUnit.MILLISECONDS)
            .build()

        httpClientLongConnectNoReadTimeout = httpClientLongConnectTimeout.newBuilder()
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .build()
    }

    @Synchronized
    private fun rebuildHttpClientsAfterTlsFailure(failedClient: OkHttpClient): OkHttpClient {
        val wasShortConnectClient = failedClient === httpClientShortConnectTimeout
        val wasNoReadTimeoutClient = failedClient === httpClientLongConnectNoReadTimeout

        httpClientLongConnectTimeout.dispatcher.cancelAll()
        httpClientLongConnectTimeout.connectionPool.evictAll()
        httpClientShortConnectTimeout.dispatcher.cancelAll()
        httpClientShortConnectTimeout.connectionPool.evictAll()
        httpClientLongConnectNoReadTimeout.dispatcher.cancelAll()
        httpClientLongConnectNoReadTimeout.connectionPool.evictAll()

        initializeHttpState(cryptoProvider)

        return when {
            wasShortConnectClient -> httpClientShortConnectTimeout
            wasNoReadTimeoutClient -> httpClientLongConnectNoReadTimeout
            else -> httpClientLongConnectTimeout
        }
    }

    private fun shouldRetryTlsHandshake(e: SSLHandshakeException): Boolean {
        val pending = ArrayDeque<Throwable>()
        val visited = HashSet<Throwable>()
        pending.add(e)
        while (pending.isNotEmpty()) {
            val current = pending.removeFirst()
            if (!visited.add(current)) continue
            if (current is CertificateException) return false
            current.cause?.let(pending::addLast)
            current.suppressed.forEach(pending::addLast)
        }
        return true
    }

    private fun executeRequest(
        client: OkHttpClient,
        request: Request,
        deadline: HttpRequestDeadline? = null,
        followRedirects: Boolean = true,
        trackPairing: Boolean = false
    ): Response {
        fun executeWith(current: OkHttpClient): Response {
            val requestClient = if (followRedirects) current else current.newBuilder().followRedirects(false).build()
            val call = requestClient.newCall(request)
            if (trackPairing) {
                activePairingCall.set(call)
                if (pairingCancelled) call.cancel()
            }
            return deadline?.execute(call) ?: call.execute()
        }

        return try {
            executeWith(client)
        } catch (e: SSLHandshakeException) {
            if (!shouldRetryTlsHandshake(e)) throw e
            if (!invitationOnly) LimeLog.warning("${request.url} -> TLS handshake failed; rebuilding HTTP client and retrying once")
            executeWith(rebuildHttpClientsAfterTlsFailure(client))
        }
    }

    @Throws(IOException::class, InterruptedException::class)
    fun getHttpsUrl(likelyOnline: Boolean): HttpUrl = getHttpsUrl(likelyOnline, null)

    /** Uses the HTTPS port already negotiated by this stream's authenticated serverinfo request. */
    internal suspend fun requestCrownAi(request: JSONObject): String {
        val pin = serverCert ?: throw IOException("Crown AI requires a paired host")
        if (httpsPort !in 1..65535) throw IOException("No negotiated HTTPS port")
        val url = HttpUrl.Builder().scheme("https").host(baseUrlHttp.host).port(httpsPort)
            .addPathSegments("ai/completions").build()
        val client = httpClientLongConnectTimeout.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .hostnameVerifier { _, session -> session.peerCertificates.firstOrNull() == pin }
            .readTimeout(90, TimeUnit.SECONDS)
            .callTimeout(95, TimeUnit.SECONDS)
            .build()
        return postCrownAiCompletion(client, url, request)
    }

    private fun getHttpsUrl(likelyOnline: Boolean, deadline: HttpRequestDeadline?): HttpUrl {
        if (httpsPort == 0) {
            httpsPort = getHttpsPort(
                openHttpConnectionToString(
                    if (likelyOnline) httpClientLongConnectTimeout else httpClientShortConnectTimeout,
                    baseUrlHttp, "serverinfo", deadline = deadline
                )
            )
        }
        return HttpUrl.Builder().scheme("https").host(baseUrlHttp.host).port(httpsPort).build()
    }

    @Throws(IOException::class, XmlPullParserException::class, InterruptedException::class)
    fun getUsbForwardingCapability(): UsbForwardingCapability {
        val deadline = HttpRequestDeadline(5, TimeUnit.SECONDS)
        val pinned = checkNotNull(serverCert) { "USB forwarding requires a paired host" }
        // This credential request must not inherit legacy route encoding,
        // redirects, CA-only trust, response logging, or an unbounded retry.
        val client = httpClientShortConnectTimeout.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .callTimeout(5, TimeUnit.SECONDS)
            .hostnameVerifier { _, session -> session.peerCertificates.firstOrNull() == pinned }
            .build()
        if (httpsPort == 0) {
            val discoveryUrl = getCompleteUrl(baseUrlHttp, "serverinfo", null)
            httpsPort = deadline.execute(client.newCall(Request.Builder().url(discoveryUrl).get().build())).use { response ->
                if (!response.isSuccessful) throw HostHttpResponseException(response.code, "HTTPS port discovery failed")
                val discoveryBody = response.peekBody(65537)
                require(discoveryBody.contentLength() <= 65536) { "HTTPS port discovery response too large" }
                getHttpsPort(discoveryBody.string())
            }
        }
        val url = HttpUrl.Builder().scheme("https").host(baseUrlHttp.host).port(httpsPort)
            .addPathSegments("api/v1/usb-forwarding").build()
        return deadline.execute(client.newCall(Request.Builder().url(url).get().build())).use { response ->
            if (response.code == 404) throw FileNotFoundException("USB capability endpoint unavailable")
            if (response.code != 200) throw HostHttpResponseException(response.code, "USB capability request failed")
            val buffer = ByteArray(4097)
            val input = response.body.byteStream()
            var size = 0
            while (size < buffer.size) {
                val count = input.read(buffer, size, buffer.size - size)
                if (count < 0) break
                size += count
            }
            require(size <= 4096) { "USB capability response too large" }
            UsbForwardingCapability.parse(String(buffer, 0, size, Charsets.UTF_8))
        }
    }

    @Throws(IOException::class, XmlPullParserException::class, InterruptedException::class)
    fun getServerInfo(likelyOnline: Boolean): String {
        return getServerInfo(likelyOnline, null)
    }

    @Throws(IOException::class, XmlPullParserException::class, InterruptedException::class)
    internal fun getServerInfo(likelyOnline: Boolean, deadline: HttpRequestDeadline?): String {
        val client = if (likelyOnline) httpClientLongConnectTimeout else httpClientShortConnectTimeout
        lastServerInfoTrustedByCert = false
        lastPairStateTrusted = false

        if (serverCert != null) {
            val httpsUrl = getHttpsUrl(likelyOnline, deadline)
            try {
                val resp = openHttpConnectionToString(client, httpsUrl, "serverinfo", deadline = deadline)
                getServerVersion(resp)
                lastServerInfoTrustedByCert = true
                lastPairStateTrusted = true
                return resp
            } catch (e: HostHttpResponseException) {
                if (e.getErrorCode() == 401) {
                    // The pinned HTTPS response authenticates NOT_PAIRED; HTTP only supplies details.
                    val resp = openHttpConnectionToString(client, baseUrlHttp, "serverinfo", deadline = deadline)
                    lastPairStateTrusted = true
                    return resp
                }
                throw e
            }
        } else {
            return openHttpConnectionToString(client, baseUrlHttp, "serverinfo", deadline = deadline)
        }
    }

    @Throws(IOException::class, XmlPullParserException::class)
    fun getComputerDetails(serverInfo: String): ComputerDetails {
        val details = ComputerDetails()

        details.name = getXmlString(serverInfo, "hostname", false)
        if (details.name.isNullOrEmpty()) {
            details.name = "UNKNOWN"
        }

        details.uuid = getXmlString(serverInfo, "uniqueid", true)

        // A forwarded HTTPS port can differ from the port the host advertises on its LAN.
        details.httpsPort = if (lastPairStateTrusted) httpsPort else getHttpsPort(serverInfo)

        details.macAddress = getXmlString(serverInfo, "mac", false)

        details.localAddress = makeTuple(getXmlString(serverInfo, "LocalIP", false), baseUrlHttp.port)

        details.externalPort = getExternalPort(serverInfo)
        details.remoteAddress = makeTuple(getXmlString(serverInfo, "ExternalIP", false), details.externalPort)

        details.pairState = PairStateTrust.resolvePairState(
            getPairState(serverInfo),
            lastServerInfoTrustedByCert,
            lastPairStateTrusted
        )
        details.serverInfoTrustedByCert = lastServerInfoTrustedByCert
        details.pairStateTrusted = lastPairStateTrusted
        details.runningGameId = getCurrentGame(serverInfo)

        details.nvidiaServer = getXmlString(serverInfo, "state", true)!!.contains("MJOLNIR")
        details.supportsDesktopSpecialApp = getXmlString(serverInfo, "DesktopSpecialAppSupport", false) == "1"
        details.vddCapabilityVersion = parseVddCapabilityVersion(
            getXmlString(serverInfo, "VddCapabilityVersion", false)
        )

        try {
            details.sunshineVersion = getSunshineVersion(serverInfo)
        } catch (e: Exception) {
            details.sunshineVersion = null
        }

        details.state = ComputerDetails.State.ONLINE

        return details
    }

    @Throws(IOException::class, XmlPullParserException::class, InterruptedException::class)
    fun getComputerDetails(likelyOnline: Boolean): ComputerDetails {
        return getComputerDetails(getServerInfo(likelyOnline))
    }

    private fun createSslContext(): SSLContext {
        try {
            val sc = SSLContext.getInstance("TLS")
            sc.init(arrayOf<KeyManager>(keyManager), arrayOf<TrustManager>(trustManager), SecureRandom())
            return sc
        } catch (e: NoSuchAlgorithmException) {
            throw RuntimeException(e)
        } catch (e: KeyManagementException) {
            throw RuntimeException(e)
        }
    }

    private fun getCompleteUrl(
        baseUrl: HttpUrl,
        path: String,
        query: String?,
        displayName: String? = null,
        requestUid: String = uniqueId
    ): HttpUrl {
        return baseUrl.newBuilder()
            .addPathSegment(path)
            .query(query)
            .apply {
                displayName?.takeIf { it.isNotEmpty() }?.let {
                    addQueryParameter("display_name", it)
                }
            }
            .addQueryParameter("uniqueid", requestUid)
            .addQueryParameter("clientname", clientName)
            .addQueryParameter("uuid", UUID.randomUUID().toString())
            .build()
    }

    @Throws(IOException::class, InterruptedException::class)
    private fun openHttpConnection(
        client: OkHttpClient,
        baseUrl: HttpUrl,
        path: String,
        query: String? = null,
        displayName: String? = null,
        deadline: HttpRequestDeadline? = null,
        requestUid: String = uniqueId
    ): ResponseBody {
        val completeUrl = getCompleteUrl(baseUrl, path, query, displayName, requestUid)
        val request = Request.Builder().url(completeUrl).get().build()
        val pinnedRoute = serverCert != null && baseUrl.isHttps && (path == "serverinfo" || path == "applist")
        val response = executeRequest(client, request, deadline, followRedirects = !pinnedRoute, trackPairing = path == "pair")
        val body = response.body

        if (response.isSuccessful) {
            return body
        }

        body.close()

        if (response.code == 404) {
            throw FileNotFoundException(completeUrl.toString())
        } else {
            throw HostHttpResponseException(response.code, response.message)
        }
    }

    @Throws(IOException::class, InterruptedException::class)
    private fun openHttpConnectionToString(
        client: OkHttpClient,
        baseUrl: HttpUrl,
        path: String,
        query: String? = null,
        displayName: String? = null,
        deadline: HttpRequestDeadline? = null,
        requestUid: String = uniqueId
    ): String {
        try {
            val respString = openHttpConnection(client, baseUrl, path, query, displayName, deadline, requestUid = requestUid).use { it.string() }

            if (verbose && !invitationOnly && path != "serverinfo") {
                LimeLog.info("${getCompleteUrl(baseUrl, path, query, displayName, requestUid)} -> $respString")
            }

            return respString
        } catch (e: IOException) {
            if (verbose && !invitationOnly && path != "serverinfo") {
                LimeLog.warning("${getCompleteUrl(baseUrl, path, query, displayName, requestUid)} -> ${e.message}")
                e.printStackTrace()
            }
            throw e
        }
    }

    @Throws(XmlPullParserException::class, IOException::class)
    fun getServerVersion(serverInfo: String): String {
        return getXmlString(serverInfo, "appversion", true)!!
    }

    @Throws(IOException::class, XmlPullParserException::class, InterruptedException::class)
    fun getPairState(): PairState {
        val serverInfo = getServerInfo(true)
        return PairStateTrust.resolvePairState(
            getPairState(serverInfo),
            lastServerInfoTrustedByCert,
            lastPairStateTrusted
        )
    }

    @Throws(IOException::class, XmlPullParserException::class)
    fun getPairState(serverInfo: String): PairState {
        return if (getXmlString(serverInfo, "PairStatus", true) == "1") PairState.PAIRED else PairState.NOT_PAIRED
    }

    @Throws(XmlPullParserException::class, IOException::class)
    fun getMaxLumaPixelsH264(serverInfo: String): Long {
        val str = getXmlString(serverInfo, "MaxLumaPixelsH264", false)
        return str?.toLong() ?: 0
    }

    @Throws(XmlPullParserException::class, IOException::class)
    fun getMaxLumaPixelsHEVC(serverInfo: String): Long {
        val str = getXmlString(serverInfo, "MaxLumaPixelsHEVC", false)
        return str?.toLong() ?: 0
    }

    @Throws(XmlPullParserException::class, IOException::class)
    fun getServerCodecModeSupport(serverInfo: String): Long {
        val str = getXmlString(serverInfo, "ServerCodecModeSupport", false)
        return str?.toLong() ?: 0
    }

    @Throws(XmlPullParserException::class, IOException::class)
    fun getGpuType(serverInfo: String): String? {
        return getXmlString(serverInfo, "gputype", false)
    }

    @Throws(XmlPullParserException::class, IOException::class)
    fun getGfeVersion(serverInfo: String): String? {
        return getXmlString(serverInfo, "GfeVersion", false)
    }

    @Throws(XmlPullParserException::class, IOException::class)
    fun getSunshineVersion(serverInfo: String): String? {
        return getXmlString(serverInfo, "SunshineVersion", false)
    }

    @Throws(XmlPullParserException::class, IOException::class)
    fun supports4K(serverInfo: String): Boolean {
        val gfeVersionStr = getXmlString(serverInfo, "GfeVersion", false)
        return !(gfeVersionStr == null || gfeVersionStr.startsWith("2."))
    }

    @Throws(IOException::class, XmlPullParserException::class)
    fun getCurrentGame(serverInfo: String): Int {
        return if (getXmlString(serverInfo, "state", true)!!.endsWith("_SERVER_BUSY")) {
            getXmlString(serverInfo, "currentgame", true)!!.toInt()
        } else {
            0
        }
    }

    fun getHttpsPort(serverInfo: String): Int {
        return try {
            getXmlString(serverInfo, "HttpsPort", true)!!.toInt()
        } catch (e: XmlPullParserException) {
            e.printStackTrace()
            DEFAULT_HTTPS_PORT
        } catch (e: IOException) {
            e.printStackTrace()
            DEFAULT_HTTPS_PORT
        }
    }

    fun getExternalPort(serverInfo: String): Int {
        return try {
            getXmlString(serverInfo, "ExternalPort", true)!!.toInt()
        } catch (e: XmlPullParserException) {
            baseUrlHttp.port
        } catch (e: IOException) {
            e.printStackTrace()
            baseUrlHttp.port
        }
    }

    @Throws(IOException::class, XmlPullParserException::class, InterruptedException::class)
    fun getAppById(appId: Int): NvApp? {
        val appList = getAppList()
        for (app in appList) {
            if (app.appId == appId) {
                return app
            }
        }
        return null
    }

    @Throws(IOException::class, XmlPullParserException::class, InterruptedException::class)
    fun getAppByName(appName: String): NvApp? {
        val appList = getAppList()
        for (app in appList) {
            if (app.appName.equals(appName, ignoreCase = true)) {
                return app
            }
        }
        return null
    }

    @Throws(IOException::class, InterruptedException::class)
    fun getAppListRaw(): String {
        val url = try {
            getHttpsUrl(true)
        } catch (e: HostHttpResponseException) {
            // A plain HTTP port-discovery error cannot establish the client's pairing state.
            throw IOException("Failed to discover HTTPS port for app list", e)
        }
        return openHttpConnectionToString(httpClientLongConnectTimeout, url, "applist")
    }

    @Throws(HostHttpResponseException::class, IOException::class, XmlPullParserException::class, InterruptedException::class)
    fun getAppList(): LinkedList<NvApp> {
        return if (verbose) {
            getAppListByReader(StringReader(getAppListRaw()))
        } else {
            openHttpConnection(httpClientLongConnectTimeout, getHttpsUrl(true), "applist").use { resp ->
                getAppListByReader(InputStreamReader(resp.byteStream()))
            }
        }
    }

    // Sunshine keys pending PIN requests and later handshake steps by uniqueid.
    // Keep the legacy identity for other hosts and for requests outside this attempt.
    internal fun beginPairing(serverInfo: String): PairingAttempt {
        val uid = if (!invitationOnly && getSunshineVersion(serverInfo).isNullOrBlank()) {
            uniqueId
        } else {
            UUID.randomUUID().toString().replace("-", "").take(16)
        }
        return PairingAttempt(uid)
    }

    internal inner class PairingAttempt(private val uid: String) {
        fun command(additionalArguments: String, enableReadTimeout: Boolean): String {
            return openHttpConnectionToString(
                if (enableReadTimeout) httpClientLongConnectTimeout else httpClientLongConnectNoReadTimeout,
                baseUrlHttp, "pair", "devicename=roth&updateState=1&$additionalArguments", requestUid = uid
            )
        }

        fun challenge(): String {
            return openHttpConnectionToString(
                httpClientLongConnectTimeout, getHttpsUrl(true),
                "pair", "devicename=roth&updateState=1&phrase=pairchallenge", requestUid = uid
            )
        }

        fun unpair() {
            openHttpConnectionToString(httpClientLongConnectTimeout, baseUrlHttp, "unpair", requestUid = uid)
        }
    }

    /** Permanently cancels pairing on this attempt's HTTP client. */
    internal fun cancelPairing() {
        pairingCancelled = true
        activePairingCall.get()?.cancel()
    }

    @Throws(IOException::class, InterruptedException::class)
    fun unpair() {
        openHttpConnectionToString(httpClientLongConnectTimeout, baseUrlHttp, "unpair")
    }

    @Throws(IOException::class, InterruptedException::class)
    fun getBoxArt(app: NvApp): InputStream {
        val resp = openHttpConnection(httpClientLongConnectTimeout, getHttpsUrl(true), "appasset", "appid=${app.appId}&AssetType=2&AssetIdx=0")
        return resp.byteStream()
    }

    @Throws(IOException::class, InterruptedException::class)
    fun getDisplays(): DisplayCatalog {
        try {
            val jsonStr = openHttpConnectionToString(httpClientLongConnectTimeout, getHttpsUrl(true), "displays")
            return parseDisplayCatalog(jsonStr)
        } catch (e: org.json.JSONException) {
            throw IOException("Failed to parse displays response: ${e.message}", e)
        }
    }

    @Throws(IOException::class, InterruptedException::class)
    fun getDisplayScaleOptions(displayName: String?, deviceId: String?): DisplayScaleInfo {
        return try {
            val url = getCompleteUrl(getHttpsUrl(true), "display-scale-options", null)
                .newBuilder()
                .apply {
                    displayName?.takeIf { it.isNotBlank() }?.let { addQueryParameter("display_name", it) }
                    deviceId?.takeIf { it.isNotBlank() }?.let { addQueryParameter("device_id", it) }
                }
                .build()
            val json = executeDisplayScaleJson(Request.Builder().url(url).get().build(), url)
            parseDisplayScaleInfo(json)
        } catch (e: org.json.JSONException) {
            throw IOException("Failed to parse display scale response: ${e.message}", e)
        }
    }

    @Throws(IOException::class, InterruptedException::class)
    fun setDisplayScale(displayName: String?, deviceId: String?, scalePercent: Int): DisplayScaleResult {
        require(scalePercent > 0) { "scalePercent must be positive" }
        return try {
            val url = getCompleteUrl(getHttpsUrl(true), "display-scale", null)
            val payload = JSONObject().apply {
                displayName?.takeIf { it.isNotBlank() }?.let { put("display_name", it) }
                deviceId?.takeIf { it.isNotBlank() }?.let { put("device_id", it) }
                put("scale_percent", scalePercent)
            }
            val json = executeDisplayScaleJson(
                Request.Builder()
                    .url(url)
                    .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaTypeOrNull()))
                    .addHeader("Content-Type", "application/json")
                    .build(),
                url
            )
            if (!json.optBoolean("success", false)) {
                throw DisplayScaleException(
                    json.optInt("status_code", 500),
                    json.optString("error_code").takeIf { it.isNotBlank() },
                    json.optString("status_message", "Failed to set display scale")
                )
            }
            DisplayScaleResult(
                displayName = json.optString("display_name", displayName.orEmpty()),
                deviceId = json.optString("device_id", deviceId.orEmpty()),
                previousScalePercent = json.optNullablePositiveInt("previous_scale_percent"),
                currentScalePercent = json.optNullablePositiveInt("current_scale_percent"),
                supportedScalePercents = json.optIntArray("supported_scale_percents"),
                restartRequired = json.optBoolean("restart_required", false),
                effectiveImmediately = json.optBoolean("effective_immediately", true),
                statusMessage = json.optString("status_message", "OK")
            )
        } catch (e: org.json.JSONException) {
            throw IOException("Failed to parse display scale response: ${e.message}", e)
        }
    }

    private fun executeDisplayScaleJson(request: Request, url: HttpUrl): JSONObject {
        val response = executeRequest(httpClientLongConnectTimeout, request)
        response.use {
            val body = it.body?.string().orEmpty()
            val json = try {
                JSONObject(body)
            } catch (e: org.json.JSONException) {
                if (!it.isSuccessful) {
                    throw DisplayScaleException(it.code, null, it.message.ifEmpty { "HTTP ${it.code}" })
                }
                throw e
            }
            if (!it.isSuccessful) {
                throw DisplayScaleException(
                    it.code,
                    json.optString("error_code").takeIf { it.isNotBlank() },
                    json.optString("status_message", it.message.ifEmpty { "HTTP ${it.code}" })
                )
            }
            if (verbose) LimeLog.info("$url -> $body")
            return json
        }
    }

    private fun parseDisplayScaleInfo(json: JSONObject): DisplayScaleInfo {
        return DisplayScaleInfo(
            displayName = json.optString("display_name", ""),
            deviceId = json.optString("device_id", ""),
            friendlyName = json.optString(
                "friendly_name",
                json.optString("display_name", "Display")
            ),
            isPrimary = json.optBoolean("is_primary", false),
            currentScalePercent = json.optNullablePositiveInt("current_scale_percent"),
            recommendedScalePercent = json.optNullablePositiveInt("recommended_scale_percent"),
            supportedScalePercents = json.optIntArray("supported_scale_percents"),
            scaleSetSupported = json.optBoolean("scale_set_supported", false)
        )
    }

    @Throws(IOException::class, InterruptedException::class)
    fun rotateDisplay(angle: Int, displayName: String?): Boolean {
        try {
            val jsonStr = openHttpConnectionToString(
                httpClientLongConnectTimeout,
                getHttpsUrl(true),
                "rotate-display",
                "angle=$angle",
                displayName
            )
            val json = JSONObject(jsonStr)

            val statusCode = json.optInt("status_code", 0)
            val success = json.optBoolean("success", false)

            if (statusCode != 200 || !success) {
                val errorMsg = json.optString("status_message", "Unknown error")
                LimeLog.warning("Failed to rotate display: $errorMsg")
                return false
            }

            LimeLog.info("Display rotation changed successfully to $angle degrees")
            return true
        } catch (e: org.json.JSONException) {
            throw IOException("Failed to parse rotate display response: ${e.message}", e)
        }
    }

    @Throws(XmlPullParserException::class, IOException::class)
    fun getServerMajorVersion(serverInfo: String): Int {
        return getServerAppVersionQuad(serverInfo)[0]
    }

    @Throws(XmlPullParserException::class, IOException::class)
    fun getServerAppVersionQuad(serverInfo: String): IntArray {
        val serverVersion = getServerVersion(serverInfo)
        val serverVersionSplit = serverVersion.split("\\.".toRegex()).dropLastWhile { it.isEmpty() }.toTypedArray()
        if (serverVersionSplit.size != 4) {
            throw IllegalArgumentException("Malformed server version field: $serverVersion")
        }
        return IntArray(serverVersionSplit.size) { serverVersionSplit[it].toInt() }
    }

    @Throws(IOException::class, XmlPullParserException::class, InterruptedException::class)
    fun launchApp(context: ConnectionContext, verb: String, appId: Int, enableHdr: Boolean, resumeInstance: Long = 0L): Boolean {
        if (appId == NvApp.DESKTOP_APP_ID && !context.supportsDesktopSpecialApp) {
            LimeLog.warning("Refusing Desktop special app launch without DesktopSpecialAppSupport")
            return false
        }

        val streamConfig = context.streamConfig
        val fps = if (context.isNvidiaServerSoftware && streamConfig.launchRefreshRate > 60)
            0 else streamConfig.launchRefreshRate

        var enableSops = streamConfig.sops
        if (context.isNvidiaServerSoftware) {
            if (context.negotiatedWidth * context.negotiatedHeight > 1280 * 720 &&
                context.negotiatedWidth * context.negotiatedHeight != 1920 * 1080 &&
                context.negotiatedWidth * context.negotiatedHeight != 3840 * 2160
            ) {
                LimeLog.info("Disabling SOPS due to non-standard resolution: ${context.negotiatedWidth}x${context.negotiatedHeight}")
                enableSops = false
            }
        }

        var queryParams = "appid=$appId" +
            "&mode=${streamConfig.reqWidth}x${streamConfig.reqHeight}x$fps" +
            "&additionalStates=1&sops=${if (enableSops) 1 else 0}" +
            "&resolutionScale=${streamConfig.resolutionScale}" +
            "&rikey=${bytesToHex(context.riKey.encoded)}" +
            "&rikeyid=${context.riKeyId}" +
            (if (!enableHdr) "" else "&hdrMode=1&clientHdrCapVersion=0&clientHdrCapSupportedFlagsInUint32=0&clientHdrCapMetaDataId=NV_STATIC_METADATA_TYPE_1&clientHdrCapDisplayData=0x0x0x0x0x0x0x0x0x0x0") +
            "&localAudioPlayMode=${if (streamConfig.getPlayLocalAudio()) 1 else 0}" +
            "&surroundAudioInfo=${streamConfig.audioConfiguration.surroundAudioInfo}" +
            "&remoteControllersBitmap=${streamConfig.attachedGamepadMask}" +
            "&gcmap=${streamConfig.attachedGamepadMask}" +
            "&gcpersist=${if (streamConfig.getPersistGamepadsAfterDisconnect()) 1 else 0}" +
            context.hdrBrightness?.toQueryParameters().orEmpty()

        streamConfig.getUseVdd()?.let { useVdd ->
            queryParams += "&useVdd=${if (useVdd) 1 else 0}"
        }
        // Sunshine extension: touch-keyboard auto-invoke intent. Explicitly
        // sending 0 lets the client override a host-side per-client opt-in.
        streamConfig.getTouchKeyboard()?.let { touchKeyboard ->
            queryParams += "&touchKeyboard=${if (touchKeyboard) 1 else 0}"
        }

        val customScreenMode = streamConfig.customScreenMode
        if (customScreenMode != -1) {
            queryParams += "&customScreenMode=$customScreenMode"
        }

        if (!context.isNvidiaServerSoftware) {
            streamConfig.hostGamepad?.let { queryParams += "&gamepad=$it" }
        }
        if (resumeInstance > 0) queryParams += "&resumeInstance=$resumeInstance"
        queryParams += MoonBridge.getLaunchUrlQueryParameters()

        val xmlStr = openHttpConnectionToString(
            httpClientLongConnectNoReadTimeout,
            getHttpsUrl(true),
            verb,
            queryParams,
            context.displayName
        )
        return if ((verb == "launch" && getXmlString(xmlStr, "gamesession", true) != "0") ||
            (verb == "resume" && getXmlString(xmlStr, "resume", true) != "0")
        ) {
            context.appInstance = getXmlString(xmlStr, "appInstance", false)?.toLongOrNull() ?: 0L
            if (resumeInstance > 0 && context.appInstance != resumeInstance) return false
            context.rtspSessionUrl = getXmlString(xmlStr, "sessionUrl0", false)
            true
        } else {
            false
        }
    }

    @Throws(IOException::class, XmlPullParserException::class, InterruptedException::class)
    fun quitApp(): Boolean {
        return quitApp(null)
    }

    /** Shares one monotonic deadline with cancel, discovery, and the first idle check. */
    @Throws(IOException::class, XmlPullParserException::class, InterruptedException::class)
    internal fun quitApp(deadline: HttpRequestDeadline?): Boolean {
        val xmlStr = openHttpConnectionToString(
            httpClientLongConnectNoReadTimeout, getHttpsUrl(true, deadline), "cancel",
            deadline = deadline
        )
        if (getXmlString(xmlStr, "cancel", true) == "0") {
            return false
        }

        if (getCurrentGame(getServerInfo(true, deadline)) != 0) {
            throw HostHttpResponseException(599, "")
        }

        return true
    }

    @Throws(IOException::class, XmlPullParserException::class, InterruptedException::class)
    fun pcSleep(): Boolean {
        val xmlStr = openHttpConnectionToString(httpClientLongConnectNoReadTimeout, getHttpsUrl(true), "pcsleep")
        return getXmlString(xmlStr, "pcsleep", true) != "0"
    }

    @Throws(IOException::class, XmlPullParserException::class, InterruptedException::class)
    fun sendSuperCmd(cmdId: String): Boolean {
        val xmlStr = openHttpConnectionToString(httpClientLongConnectNoReadTimeout, getHttpsUrl(true), "supercmd", "cmdId=$cmdId")
        return getXmlString(xmlStr, "supercmd", true) != "0"
    }

    @SuppressLint("DefaultLocale")
    @Throws(IOException::class, XmlPullParserException::class, InterruptedException::class)
    fun setBitrate(bitrateKbps: Int): Boolean {
        val deadline = HttpRequestDeadline(timeoutConfig.bitrateCallTimeoutMs.toLong(), TimeUnit.MILLISECONDS)
        val query = String.format("bitrate=%d", bitrateKbps)
        val xmlStr = openHttpConnectionToString(
            // A stalled host must release the serial manual-adjustment queue.
            httpClientLongConnectTimeout,
            getHttpsUrl(true, deadline), "bitrate", query,
            deadline = deadline
        )
        return getXmlString(xmlStr, "bitrate", true) != "0"
    }

    // ---------------------------------------------------------------------------
    // 智能码率 (ABR) — Sunshine 扩展 API
    // ---------------------------------------------------------------------------

    /** ABR HTTPS GET 助手；返回响应正文或 null。*/
    private fun abrGet(pathSegments: String): String? = try {
        val url = getHttpsUrl(true).newBuilder().addPathSegments(pathSegments).build()
        httpClientLongConnectTimeout.newCall(Request.Builder().url(url).get().build())
            .execute()
            .use { if (it.isSuccessful) it.body.string() else null }
    } catch (e: Exception) { null }

    /** ABR HTTPS POST 助手；返回响应正文或 null（失败/非 2xx 也返回 null）。*/
    private fun abrPost(pathSegments: String, payload: JSONObject): String? = try {
        val url = getHttpsUrl(true).newBuilder().addPathSegments(pathSegments).build()
        val body = payload.toString()
            .toRequestBody("application/json; charset=utf-8".toMediaTypeOrNull())
        httpClientLongConnectTimeout.newCall(Request.Builder().url(url).post(body).build())
            .execute()
            .use { if (it.isSuccessful) it.body.string() else null }
    } catch (e: Exception) { null }

    /** 查询服务端 ABR 能力。失败返回 supported=false 的占位对象。*/
    fun getAbrCapabilities(): AbrCapabilities {
        val body = abrGet("api/abr/capabilities").takeUnless { it.isNullOrEmpty() }
            ?: return AbrCapabilities(false, 0, emptyList())
        return try {
            val json = JSONObject(body)
            val features = mutableListOf<String>()
            json.optJSONArray("features")?.let { arr ->
                for (i in 0 until arr.length()) features.add(arr.optString(i))
            }
            AbrCapabilities(
                json.optBoolean("supported", false),
                json.optInt("version", 0),
                features
            )
        } catch (e: Exception) {
            AbrCapabilities(false, 0, emptyList())
        }
    }

    /**
     * Runs Foundation Sunshine's paired-client startup bandwidth probe.
     * The probe is deliberately unavailable while a video session is active.
     */
    @Throws(IOException::class, InterruptedException::class)
    fun runNetworkProbe(progress: ((receivedBytes: Long, totalBytes: Long) -> Unit)? = null): NetworkProbeMeasurement {
        val probeClient = httpClientLongConnectTimeout.newBuilder()
            .connectionPool(ConnectionPool(1, 5, TimeUnit.SECONDS))
            .readTimeout(5, TimeUnit.SECONDS)
            .build()

        val capabilityUrl = getHttpsUrl(true).newBuilder()
            .addPathSegments("api/network/capabilities")
            .build()

        val latencySamples = ArrayList<Double>(4)
        var capabilities: NetworkProbeCapabilities? = null
        repeat(4) {
            val startedAt = System.nanoTime()
            val call = probeClient.newCall(Request.Builder().url(capabilityUrl).get().build())
            activeNetworkProbeCall.set(call)
            try {
                if (Thread.currentThread().isInterrupted) throw InterruptedException()
                call.execute().use {
                    val body = it.body.string()
                    if (!it.isSuccessful) {
                        throw parseNetworkProbeError(it.code, body)
                    }
                    if (capabilities == null) {
                        capabilities = parseNetworkProbeCapabilities(body)
                    }
                }
            } finally {
                activeNetworkProbeCall.compareAndSet(call, null)
            }
            latencySamples += (System.nanoTime() - startedAt) / 1_000_000.0
        }

        val caps = capabilities ?: throw NetworkProbeException("invalid_capabilities")
        if (caps.minBytes > MAX_NETWORK_PROBE_BYTES) {
            throw NetworkProbeException("invalid_capabilities")
        }
        val limit = minOf(caps.maxBytes, MAX_NETWORK_PROBE_BYTES)
        val nonce = UUID.randomUUID().toString()
        val endpoint = caps.endpoint.trimStart('/')
        fun sample(sampleBytes: Long, offset: Long, total: Long): Double {
            val probeUrl = getHttpsUrl(true).newBuilder()
                .addPathSegments(endpoint)
                .addQueryParameter("bytes", sampleBytes.toString())
                .addQueryParameter("nonce", nonce)
                .build()

            val call = probeClient.newCall(Request.Builder().url(probeUrl).get().build())
            var receivedBytes = 0L
            val bodyDurationSeconds: Double
            activeNetworkProbeCall.set(call)
            try {
                if (Thread.currentThread().isInterrupted) throw InterruptedException()
                call.execute().use {
                    if (!it.isSuccessful) {
                        throw parseNetworkProbeError(it.code, it.body.string())
                    }
                    if (it.header("X-Bandwidth-Probe-Version") != "1" ||
                        it.header("X-Bandwidth-Probe-Nonce") != nonce
                    ) {
                        throw NetworkProbeException("invalid_response")
                    }

                    val probeStartedAt = System.nanoTime()
                    val buffer = ByteArray(DEFAULT_NETWORK_PROBE_BUFFER_BYTES)
                    val stream = it.body.byteStream()
                    while (true) {
                        if (Thread.currentThread().isInterrupted) throw InterruptedException()
                        val count = stream.read(buffer)
                        if (count < 0) break
                        receivedBytes += count
                        progress?.invoke(offset + receivedBytes, total)
                    }
                    bodyDurationSeconds = (System.nanoTime() - probeStartedAt) / 1_000_000_000.0
                }
            } finally {
                activeNetworkProbeCall.compareAndSet(call, null)
            }

            if (receivedBytes != sampleBytes) {
                throw NetworkProbeException("incomplete_response")
            }
            if (bodyDurationSeconds <= 0.0) {
                throw NetworkProbeException("invalid_duration")
            }
            return bodyDurationSeconds
        }

        // Both requests share one Sunshine session. Include round-trip time when sizing the second.
        val initial = (128L * 1024).coerceIn(caps.minBytes, limit)
        val started = System.nanoTime()
        val firstDuration = sample(initial, 0, limit)
        val elapsed = System.nanoTime() - started
        val followUp = caps.followUpBytes(initial, elapsed)
        val receivedBytes = initial + followUp
        val bodyDurationSeconds = firstDuration +
            if (followUp > 0) sample(followUp, initial, receivedBytes) else 0.0
        progress?.invoke(receivedBytes, receivedBytes)

        // Drop the first request because it includes connection establishment and TLS setup.
        val steadySamples = latencySamples.drop(1).ifEmpty { latencySamples }
        val averageLatency = steadySamples.average()
        val averageJitter = if (steadySamples.size < 2) 0.0 else
            steadySamples.zipWithNext { left, right -> abs(right - left) }.average()

        return NetworkProbeMeasurement(
            bandwidthMbps = receivedBytes * 8.0 / bodyDurationSeconds / 1_000_000.0,
            responseLatencyMs = averageLatency,
            responseJitterMs = averageJitter,
            receivedBytes = receivedBytes
        )
    }

    fun cancelNetworkProbe() {
        activeNetworkProbeCall.getAndSet(null)?.cancel()
    }

    internal fun parseNetworkProbeCapabilities(body: String): NetworkProbeCapabilities {
        try {
            val root = JSONObject(body)
            val probe = root.getJSONObject("bandwidthProbe")
            if (root.optInt("version", 0) < 1 || probe.optInt("version", 0) < 1) {
                throw NetworkProbeException("unsupported_version")
            }
            val endpoint = probe.getString("endpoint")
            val minBytes = probe.getLong("minBytes")
            val maxBytes = probe.getLong("maxBytes")
            if (endpoint != "/api/network/probe" || minBytes <= 0 || maxBytes < minBytes) {
                throw NetworkProbeException("invalid_capabilities")
            }
            return NetworkProbeCapabilities(endpoint, minBytes, maxBytes)
        } catch (e: NetworkProbeException) {
            throw e
        } catch (e: Exception) {
            throw NetworkProbeException("invalid_capabilities", cause = e)
        }
    }

    private fun parseNetworkProbeError(statusCode: Int, body: String): NetworkProbeException {
        val json = runCatching { JSONObject(body) }.getOrNull()
        val reason = json?.optString("error")?.takeIf { it.isNotBlank() }
            ?: String.format(Locale.US, "http_%d", statusCode)
        return NetworkProbeException(reason, json?.optLong("retryAfterMs", 0) ?: 0)
    }

    /** 通知服务端启用/关闭 ABR。*/
    fun setAbrMode(config: AbrConfig): Boolean {
        val payload = JSONObject().apply {
            put("enabled", config.enabled)
            put("minBitrate", config.minBitrate)
            put("maxBitrate", config.maxBitrate)
            put("mode", config.mode)
        }
        return abrPost("api/abr", payload) != null
    }

    /** 上报客户端网络指标，可能返回服务端建议的新码率。*/
    fun reportNetworkFeedback(feedback: NetworkFeedback): AbrAction? {
        val payload = JSONObject().apply {
            put("packetLoss", feedback.packetLoss)
            put("rttMs", feedback.rttMs)
            put("decodeFps", feedback.decodeFps)
            put("droppedFrames", feedback.droppedFrames)
            put("currentBitrate", feedback.currentBitrate)
        }
        val body = abrPost("api/abr/feedback", payload).takeUnless { it.isNullOrEmpty() }
            ?: return null
        return try {
            val json = JSONObject(body)
            AbrAction(
                if (json.has("newBitrate")) json.optInt("newBitrate") else null,
                if (json.has("reason")) json.optString("reason") else null
            )
        } catch (e: Exception) {
            null
        }
    }

    // ---------------------------------------------------------------------------
    // 剪贴板 blob 通道 (Sunshine /api/v1/clipboard/blob)
    //
    // 当 0x5508 控制包负载（>~64 KiB）超过 ENet 帧上限时，先把数据上传到
    // 该 HTTPS 端点拿到 id，然后通过 LI_CLIPBOARD_KIND_REF 帧把 id 发送给
    // 主机；主机再 GET 同一端点取回原始字节。所有调用走 mTLS（客户端证书）。
    // ---------------------------------------------------------------------------

    /**
     * Upload an oversized clipboard payload to the host. Blocks on the calling
     * thread (do NOT call from the UI thread). Returns the id/mime/size needed
     * to construct a [LI_CLIPBOARD_KIND_REF] frame.
     */
    @Throws(IOException::class, InterruptedException::class)
    fun uploadClipboardBlob(mime: String, data: ByteArray): ClipboardBlobUploadResult {
        val url = getHttpsUrl(true).newBuilder()
            .addPathSegments("api/v1/clipboard/blob")
            .build()
        val body = data.toRequestBody(mime.toMediaTypeOrNull())
        val request = Request.Builder()
            .url(url)
            .post(body)
            .addHeader("X-Clipboard-Mime", mime)
            .build()
        clipboardBlobClient().newCall(request).execute().use { response ->
                val responseBody = response.body
                if (!response.isSuccessful) {
                    throw HostHttpResponseException(response.code, response.message)
                }
                val text = responseBody.string()
                return parseClipboardBlobUploadResponse(text, mime, data.size.toLong())
            }
    }

    /**
     * Download a previously advertised clipboard blob by id. Blocks on the
     * calling thread. Caller is responsible for enforcing any size cap before
     * passing the bytes on to a decoder.
     */
    @Throws(IOException::class, InterruptedException::class)
    fun downloadClipboardBlob(id: String): ByteArray {
        val url = getHttpsUrl(true).newBuilder()
            .addPathSegments("api/v1/clipboard/blob")
            .addPathSegment(id)
            .build()
        val request = Request.Builder().url(url).get().build()
        clipboardBlobClient().newCall(request).execute().use { response ->
                val responseBody = response.body
                if (!response.isSuccessful) {
                    throw HostHttpResponseException(response.code, response.message)
                }
                return responseBody.bytes()
            }
    }

    /**
     * OkHttp client tuned for clipboard blob transfers: same mTLS pipeline as
     * the regular long-timeout client but with a finite read timeout so a
     * silently wedged server socket eventually surfaces as IOException instead
     * of hanging the IO executor forever.
     */
    private fun clipboardBlobClient(): OkHttpClient =
        httpClientLongConnectTimeout.newBuilder()
            .readTimeout(CLIPBOARD_BLOB_TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
            .writeTimeout(CLIPBOARD_BLOB_TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
            .build()

    private fun parseClipboardBlobUploadResponse(
        body: String,
        fallbackMime: String,
        fallbackSize: Long
    ): ClipboardBlobUploadResult {
        val trimmed = body.trim()
        if (trimmed.isEmpty()) {
            throw IOException("Empty clipboard blob upload response")
        }
        val obj = try {
            JSONObject(trimmed)
        } catch (e: org.json.JSONException) {
            throw IOException("Clipboard blob upload response is not JSON: ${e.message}")
        }
        val id = obj.optString("id").trim()
        if (id.isEmpty()) {
            throw IOException("Clipboard blob upload response missing id")
        }
        val mime = obj.optString("mime").ifBlank { fallbackMime }
        val sizeRaw = obj.optLong("size", -1L)
        val size = if (sizeRaw >= 0) sizeRaw else fallbackSize
        return ClipboardBlobUploadResult(id, mime, size)
    }

    companion object {
        const val DEFAULT_HTTPS_PORT = 47984
        const val DEFAULT_HTTP_PORT = 47989
        const val SHORT_CONNECTION_TIMEOUT = 3000
        const val LONG_CONNECTION_TIMEOUT = 5000
        const val READ_TIMEOUT = 7000
        private const val MAX_NETWORK_PROBE_BYTES = 4L * 1024L * 1024L
        private const val DEFAULT_NETWORK_PROBE_BUFFER_BYTES = 64 * 1024

        /**
         * Per-attempt timeout for clipboard blob upload/download. Generous
         * enough for a multi-MiB image over a slow link, but bounded so a
         * silently dead host eventually surfaces as a retryable IOException.
         */
        private const val CLIPBOARD_BLOB_TIMEOUT_MS = 30_000

        private val verbose = BuildConfig.DEBUG

        private fun getDefaultTrustManager(): X509TrustManager {
            try {
                val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
                tmf.init(null as KeyStore?)

                for (tm in tmf.trustManagers) {
                    if (tm is X509TrustManager) {
                        return tm
                    }
                }
            } catch (e: NoSuchAlgorithmException) {
                throw RuntimeException(e)
            } catch (e: java.security.KeyStoreException) {
                throw RuntimeException(e)
            }

            throw IllegalStateException("No X509 trust manager found")
        }

        @Throws(XmlPullParserException::class, IOException::class)
        fun getXmlString(r: Reader, tagname: String, throwIfMissing: Boolean): String? {
            val factory = XmlPullParserFactory.newInstance()
            factory.isNamespaceAware = true
            val xpp = factory.newPullParser()

            xpp.setInput(r)
            var eventType = xpp.eventType
            val currentTag = Stack<String>()

            while (eventType != XmlPullParser.END_DOCUMENT) {
                when (eventType) {
                    XmlPullParser.START_TAG -> {
                        if (xpp.name == "root") {
                            verifyResponseStatus(xpp)
                        }
                        currentTag.push(xpp.name)
                    }
                    XmlPullParser.END_TAG -> {
                        currentTag.pop()
                    }
                    XmlPullParser.TEXT -> {
                        if (currentTag.peek() == tagname) {
                            return xpp.text
                        }
                    }
                }
                eventType = xpp.next()
            }

            if (throwIfMissing) {
                throw XmlPullParserException("Missing mandatory field in host response: $tagname")
            }

            return null
        }

        @Throws(XmlPullParserException::class, IOException::class)
        fun getXmlString(str: String, tagname: String, throwIfMissing: Boolean): String? {
            try {
                return getXmlString(StringReader(str), tagname, throwIfMissing)
            } catch (e: HostHttpResponseException) {
                val sunshineErrorCode = try {
                    getXmlTextIgnoringStatus(str, "sunshine_error_code")
                } catch (_: Exception) {
                    null
                }
                throw e.withSunshineErrorCode(sunshineErrorCode)
            }
        }

        internal fun parseDisplayCatalog(jsonStr: String): DisplayCatalog {
            val json = JSONObject(jsonStr)
            val statusCode = json.optInt("status_code", 0)
            if (statusCode != 200) {
                throw IOException(
                    "Failed to get displays: " +
                        json.optString("status_message", "Unknown error")
                )
            }

            val displaysArray = json.optJSONArray("displays")
            val displays = ArrayList<DisplayInfo>(displaysArray?.length() ?: 0)
            if (displaysArray != null) {
                for (i in 0 until displaysArray.length()) {
                    val displayObj = displaysArray.getJSONObject(i)
                    var friendlyName = displayObj.optString("friendly_name", "")
                    if (friendlyName.isEmpty()) {
                        friendlyName =
                            displayObj.optString("display_name", "Display ${i + 1}")
                    }

                    val displayName = displayObj.optString("display_name", "")
                    val deviceId = displayObj.optString("device_id", "")

                    displays.add(
                        DisplayInfo(
                            i,
                            friendlyName,
                            deviceId,
                            displayName = displayName,
                            friendlyName = friendlyName,
                            isPrimary = displayObj.optBoolean("is_primary", false),
                            currentScalePercent = displayObj.optNullablePositiveInt("current_scale_percent"),
                            recommendedScalePercent = displayObj.optNullablePositiveInt("recommended_scale_percent"),
                            supportedScalePercents = displayObj.optIntArray("supported_scale_percents"),
                            scaleSetSupported = displayObj.optBoolean("scale_set_supported", false)
                        )
                    )
                }
            }

            val vdd = json.optJSONObject("vdd")
            return DisplayCatalog(
                displays = displays,
                vddCapabilityVersion = parseVddCapabilityVersion(
                    vdd?.opt("capability_version")
                ),
                vddState = VddState.fromWireValue(vdd?.optString("state"))
            )
        }

        internal fun parseVddCapabilityVersion(value: Any?): Int? =
            value?.toString()?.toIntOrNull()?.takeIf { it >= 0 }

        private fun getXmlTextIgnoringStatus(str: String, tagname: String): String? {
            val factory = XmlPullParserFactory.newInstance()
            factory.isNamespaceAware = true
            val xpp = factory.newPullParser()
            xpp.setInput(StringReader(str))

            var insideTarget = false
            var eventType = xpp.eventType
            while (eventType != XmlPullParser.END_DOCUMENT) {
                when (eventType) {
                    XmlPullParser.START_TAG -> insideTarget = xpp.name == tagname
                    XmlPullParser.TEXT -> if (insideTarget) return xpp.text
                    XmlPullParser.END_TAG -> if (xpp.name == tagname) insideTarget = false
                }
                eventType = xpp.next()
            }
            return null
        }

        private fun verifyResponseStatus(xpp: XmlPullParser) {
            // Nonconforming hosts (or proxies) can answer with a bare <root>. Both the
            // missing-attribute and non-numeric cases must surface as a typed host error
            // rather than an NPE/NumberFormatException on the calling thread.
            val statusCode = xpp.getAttributeValue(XmlPullParser.NO_NAMESPACE, "status_code")
                ?.toIntOrNull()
                ?: throw HostHttpResponseException(400, "Missing or invalid status_code in host response")
            if (statusCode != 200) {
                var statusMsg = xpp.getAttributeValue(XmlPullParser.NO_NAMESPACE, "status_message")
                    ?: "Unknown error"
                var code = statusCode
                if (code == -1 && "Invalid" == statusMsg) {
                    code = 418
                    statusMsg = "Missing audio capture device. Reinstall GeForce Experience."
                }
                throw HostHttpResponseException(code, statusMsg)
            }
        }

        private fun makeTuple(address: String?, port: Int): ComputerDetails.AddressTuple? {
            return if (address == null) null else ComputerDetails.AddressTuple(address, port)
        }

        @Throws(XmlPullParserException::class, IOException::class)
        fun getAppListByReader(r: Reader): LinkedList<NvApp> {
            val factory = XmlPullParserFactory.newInstance()
            factory.isNamespaceAware = true
            val xpp = factory.newPullParser()

            xpp.setInput(r)
            var eventType = xpp.eventType
            val appList = LinkedList<NvApp>()
            val currentTag = Stack<String>()
            var rootTerminated = false

            while (eventType != XmlPullParser.END_DOCUMENT) {
                when (eventType) {
                    XmlPullParser.START_TAG -> {
                        if (xpp.name == "root") {
                            verifyResponseStatus(xpp)
                        }
                        currentTag.push(xpp.name)
                        if (xpp.name == "App") {
                            appList.addLast(NvApp())
                        }
                    }
                    XmlPullParser.END_TAG -> {
                        currentTag.pop()
                        if (xpp.name == "root") {
                            rootTerminated = true
                        }
                    }
                    XmlPullParser.TEXT -> {
                        val app = appList.last()
                        when (currentTag.peek()) {
                            "AppTitle" -> app.appName = xpp.text
                            "ID" -> app.setAppId(xpp.text)
                            "IsHdrSupported" -> app.hdrSupported = (xpp.text == "1")
                            "SuperCmds" -> {
                                val cmdListStr = xpp.text
                                if (cmdListStr != "null") {
                                    app.setCmdList(xpp.text)
                                }
                            }
                        }
                    }
                }
                eventType = xpp.next()
            }

            if (!rootTerminated) {
                throw XmlPullParserException("Malformed XML: Root tag was not terminated")
            }

            val i: MutableListIterator<NvApp> = appList.listIterator()
            while (i.hasNext()) {
                val app = i.next()
                if (!app.isInitialized()) {
                    LimeLog.warning("GFE returned incomplete app: ${app.appId} ${app.appName}")
                    i.remove()
                }
            }

            return appList
        }

        private val hexArray = "0123456789ABCDEF".toCharArray()

        private fun bytesToHex(bytes: ByteArray): String {
            val hexChars = CharArray(bytes.size * 2)
            for (j in bytes.indices) {
                val v = bytes[j].toInt() and 0xFF
                hexChars[j * 2] = hexArray[v ushr 4]
                hexChars[j * 2 + 1] = hexArray[v and 0x0F]
            }
            return String(hexChars)
        }
    }
}

// ---------------------------------------------------------------------------
// 智能码率 (ABR) 数据结构
// ---------------------------------------------------------------------------

data class AbrCapabilities(
    val supported: Boolean,
    val version: Int,
    val features: List<String>
)

data class AbrConfig(
    val enabled: Boolean,
    val minBitrate: Int,
    val maxBitrate: Int,
    val mode: String  // "quality" | "balanced" | "lowLatency"
)

data class NetworkFeedback(
    val packetLoss: Float,
    val rttMs: Int,
    val decodeFps: Float,
    val droppedFrames: Int,
    val currentBitrate: Int
)

data class AbrAction(
    val newBitrate: Int?,
    val reason: String?
)

// ---------------------------------------------------------------------------
// 剪贴板 blob 通道 (Sunshine /api/v1/clipboard/blob)
// ---------------------------------------------------------------------------

/**
 * Result of a successful clipboard blob upload. The host stores the blob
 * temporarily and addresses it by [id]; clients (this one and the host's
 * peers) fetch it back via GET /api/v1/clipboard/blob/{id}.
 */
data class ClipboardBlobUploadResult(
    val id: String,
    val mime: String,
    val size: Long,
)

