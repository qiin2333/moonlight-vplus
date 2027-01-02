package com.limelight.nvstream

import android.app.ActivityManager
import android.content.Context
import android.net.ConnectivityManager
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.view.Display

import com.limelight.utils.NetHelper

import java.io.FileNotFoundException
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.security.NoSuchAlgorithmException
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock

import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

import org.xmlpull.v1.XmlPullParserException
import org.json.JSONObject

import com.limelight.LimeLog
import com.limelight.R
import com.limelight.nvstream.av.audio.AudioRenderer
import com.limelight.nvstream.av.video.VideoDecoderRenderer
import com.limelight.nvstream.http.ComputerDetails
import com.limelight.nvstream.http.HostHttpResponseException
import com.limelight.nvstream.http.LimelightCryptoProvider
import com.limelight.nvstream.http.NvApp
import com.limelight.nvstream.http.NvHTTP
import com.limelight.nvstream.http.PairingManager
import com.limelight.nvstream.http.PairStateTrust
import com.limelight.nvstream.http.HttpRequestDeadline
import com.limelight.nvstream.input.MouseButtonPacket
import com.limelight.nvstream.input.MousePositionOwner
import com.limelight.nvstream.input.PenKeyOutput
import com.limelight.nvstream.jni.MoonBridge
import com.limelight.utils.HdrCapabilityHelper

open class NvConnection(
    private val appContext: Context,
    host: ComputerDetails.AddressTuple,
    httpsPort: Int,
    private val uniqueId: String,
    pairName: String,
    config: StreamConfiguration,
    private val cryptoProvider: LimelightCryptoProvider,
    serverCert: X509Certificate?,
    outputDisplay: Display,
    displayName: String? = null,
    forceResumeCurrentSession: Boolean = false,
    forceLaunchCurrentSession: Boolean = false,
    hostRestartFailed: Boolean = false,
    private val resumeIfRunning: Boolean = false,
    private val sdr8RetryAppId: Int = StreamConfiguration.INVALID_APP_ID,
    private val sdr8RetryInstance: Long = 0L
) {
    private val clientName: String =
        pairName.ifEmpty {
            // Settings.Global.getString can return null on some OEM ROMs.
            Settings.Global.getString(appContext.contentResolver, "device_name")
                ?: Build.MODEL
                ?: "Moonlight V+ Client"
        }
    private val context: ConnectionContext = ConnectionContext()
    private val isMonkey: Boolean = ActivityManager.isUserAMonkey()
    @Volatile
    private var stopped = false
    @Volatile private var crownAiHost: NvHTTP? = null
    @Volatile private var confirmedLaunchItem = false
    internal val startedInstance: Long get() = context.appInstance
    @Volatile internal var startedAppId = StreamConfiguration.INVALID_APP_ID
        private set
    @Volatile internal var resumedAppId: Int? = null
        private set
    private val connectionSlotOwned = AtomicBoolean(false)
    private val stopLock = ReentrantLock()

    @Volatile
    var serverVersion: String? = null
        private set

    init {
        context.serverAddress = host
        context.httpsPort = httpsPort
        context.streamConfig = config
        context.serverCert = serverCert
        context.displayName = displayName
        context.forceResumeCurrentSession = forceResumeCurrentSession
        context.forceLaunchCurrentSession = forceLaunchCurrentSession
        context.hostRestartFailed = hostRestartFailed

        context.riKey = generateRiAesKey()
        context.riKeyId = generateRiKeyId()

        context.hdrBrightness = HdrCapabilityHelper.getBrightnessReport(
            outputDisplay,
            config.hdrPeakBrightnessNits.takeIf { config.hdrBrightnessOverride },
        )

        if (config.hdrBrightnessOverride) {
            val brightness = context.hdrBrightness
            LimeLog.info(
                "HDR brightness override: min=${brightness?.minNits}, " +
                    "max=${brightness?.maxNits}, avg=${brightness?.maxFullFrameNits} nits"
            )
        }
    }

    internal fun requestStop() {
        stopped = true
        mousePositionOwner.clear()
    }

    fun stop() {
        stopLock.lock()
        try {
            performStop()
        } finally {
            stopLock.unlock()
        }
    }

    /** Waits for an in-progress shutdown for the remaining deadline, then stops if acquired. */
    private fun stop(deadline: HttpRequestDeadline): Boolean {
        val remainingNanos = deadline.remainingNanos
        if (remainingNanos <= 0 || !stopLock.tryLock(remainingNanos, TimeUnit.NANOSECONDS)) return false
        try {
            performStop()
        } finally {
            stopLock.unlock()
        }
        return true
    }

    private fun performStop() {
        // Activity teardown and disconnect-and-quit can both stop this connection.
        // A second stop must not interrupt a newer native session or release its slot.
        requestStop()

        // Claim this attempt's slot before touching the process-wide native connection.
        // Startup failure and stop must never both release it.
        if (!connectionSlotOwned.compareAndSet(true, false)) return

        MoonBridge.interruptConnection()

        synchronized(MoonBridge::class.java) {
            MoonBridge.stopConnection()
            MoonBridge.cleanupBridge()
        }

        connectionAllowed.release()
    }

    /**
     * 创建一个新的 NvHTTP 实例（线程安全：调用方负责自行分线程）。
     * 主要用于 [com.limelight.AdaptiveBitrateService] 等需要直接访问服务端 API 的旁路逻辑。
     */
    fun createNvHttp(): NvHTTP =
        NvHTTP(context.serverAddress, context.httpsPort, uniqueId, clientName, context.serverCert, cryptoProvider)

    val crownAiStreamMatchesLaunch: Boolean get() = !stopped && confirmedLaunchItem

    /** Sunshine advertises the proxy, but does not advertise model image support. */
    suspend fun supportsCrownAi(): Boolean = !stopped && crownAiHost != null

    suspend fun requestCrownAi(request: JSONObject): String {
        val host = crownAiHost
        if (stopped || host == null) throw IOException("Crown AI is unavailable on this connection")
        return host.requestCrownAi(request)
    }

    /** Host display device id selected when the stream was started, if any. */
    fun displayName(): String? = context.displayName

    /** Serialize against stop and never target the process-wide native connection after losing ownership. */
    @Synchronized
    fun requestResolutionChange(width: Int, height: Int): Boolean = synchronized(MoonBridge::class.java) {
        if (stopped || !connectionSlotOwned.get()) return@synchronized false
        MoonBridge.requestResolutionChange(width, height) == 0
    }

    fun applyResolutionLocally(width: Int, height: Int) {
        context.streamConfig.updateResolution(width, height)
        context.negotiatedWidth = width
        context.negotiatedHeight = height
    }

    val authoredPcmHapticsRequested: Boolean get() = context.streamConfig.authoredPcmHaptics

    /** 应用 ABR 调整后的码率到本地配置（不发起网络请求）。*/
    fun applyBitrateLocally(bitrateKbps: Int) {
        context.streamConfig.bitrate = bitrateKbps
    }

    private fun resolveServerAddress(): InetAddress {
        val serverAddress = context.serverAddress
        val addrs = InetAddress.getAllByName(serverAddress.address)
        for (addr in addrs) {
            try {
                Socket().use { s ->
                    s.setSoLinger(true, 0)
                    s.connect(InetSocketAddress(addr, serverAddress.port), 1000)
                    return addr
                }
            } catch (e: IOException) {
                e.printStackTrace()
            }
        }

        if (addrs.isNotEmpty()) {
            return addrs[0]
        } else {
            throw IOException("No addresses found for ${context.serverAddress}")
        }
    }

    @Suppress("DEPRECATION")
    private fun detectServerConnectionType(): Int {
        val isVpn = NetHelper.isActiveNetworkVpn(appContext)
        val isMobile = NetHelper.isActiveNetworkMobile(appContext)

        if (isVpn || isMobile) {
            return StreamConfiguration.STREAM_CFG_REMOTE
        }

        val connMgr = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val activeNetwork = connMgr.activeNetwork
            if (activeNetwork != null) {
                val linkProperties = connMgr.getLinkProperties(activeNetwork)
                if (linkProperties != null) {
                    val serverAddress: InetAddress
                    try {
                        serverAddress = resolveServerAddress()
                    } catch (e: IOException) {
                        e.printStackTrace()
                        return StreamConfiguration.STREAM_CFG_AUTO
                    }

                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        val nat64Prefix = linkProperties.nat64Prefix
                        if (nat64Prefix != null && nat64Prefix.contains(serverAddress)) {
                            return StreamConfiguration.STREAM_CFG_REMOTE
                        }
                    }

                    for (route in linkProperties.routes) {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && route.type != android.net.RouteInfo.RTN_UNICAST) {
                            continue
                        }

                        if (route.matches(serverAddress)) {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                                if (!route.hasGateway()) {
                                    return StreamConfiguration.STREAM_CFG_LOCAL
                                }
                            } else {
                                val gateway = route.gateway
                                if (gateway == null || gateway.isAnyLocalAddress) {
                                    return StreamConfiguration.STREAM_CFG_LOCAL
                                }
                            }
                        }
                    }
                }
            }
        } else {
            val activeNetworkInfo = connMgr.activeNetworkInfo
            if (activeNetworkInfo != null) {
                when (activeNetworkInfo.type) {
                    ConnectivityManager.TYPE_VPN,
                    ConnectivityManager.TYPE_MOBILE,
                    ConnectivityManager.TYPE_MOBILE_DUN,
                    ConnectivityManager.TYPE_MOBILE_HIPRI,
                    ConnectivityManager.TYPE_MOBILE_MMS,
                    ConnectivityManager.TYPE_MOBILE_SUPL,
                    ConnectivityManager.TYPE_WIMAX ->
                        return StreamConfiguration.STREAM_CFG_REMOTE
                }
            }
        }

        return StreamConfiguration.STREAM_CFG_AUTO
    }

    private inline fun <T> timeConnectionStep(name: String, block: () -> T): T {
        val startTime = SystemClock.elapsedRealtime()
        return try {
            block()
        } finally {
            LimeLog.info("Connection step '$name' completed in ${SystemClock.elapsedRealtime() - startTime}ms")
        }
    }

    /**
     * Validate the complete Surface-backed PyroWave path before asking the
     * renderer for capabilities. This method is called from the connection
     * worker, never from the Activity's Surface callbacks.
     */
    private fun preparePyrowaveForSurface(videoDecoderRenderer: VideoDecoderRenderer): Boolean {
        if ((context.streamConfig.supportedVideoFormats and MoonBridge.VIDEO_FORMAT_PYROWAVE) == 0) {
            videoDecoderRenderer.setPyrowavePreflightResult(false)
            return true
        }
        val fullRange = ColorRangePolicy.isFullRange(context.streamConfig.colorRange)
        val available = videoDecoderRenderer.canInitializePyrowave(
                context.streamConfig.width,
                context.streamConfig.height,
                context.streamConfig.hdrMode,
                fullRange,
            )
        videoDecoderRenderer.setPyrowavePreflightResult(available)
        if (!available) {
            LimeLog.warning("PyroWave renderer Surface/device preflight failed; refusing codec fallback")
        }
        return available
    }

    /** Start the native connection with the current negotiated session state. */
    private fun startNativeConnection(ib: ByteBuffer): Int {
        MoonBridge.setAuthoredHapticsEnabled(context.streamConfig.authoredIrHaptics &&
            !context.streamConfig.authoredPcmHaptics && !context.streamConfig.getControlOnly())
        return MoonBridge.startConnection(
            context.serverAddress.address,
            context.serverAppVersion, context.serverGfeVersion, context.rtspSessionUrl,
            context.serverCodecModeSupport,
            context.negotiatedWidth, context.negotiatedHeight,
            context.streamConfig.refreshRate, context.streamConfig.bitrate,
            context.negotiatedPacketSize, context.negotiatedRemoteStreaming,
            context.streamConfig.audioConfiguration.toInt(),
            context.streamConfig.supportedVideoFormats,
            context.streamConfig.clientRefreshRateX100,
            context.riKey.encoded, ib.array(),
            context.videoCapabilities,
            context.streamConfig.colorSpace,
            context.streamConfig.colorRange,
            context.streamConfig.hdrMode,
            context.streamConfig.requestSdr10,
            context.streamConfig.getEnableMic(),
            context.streamConfig.getControlOnly(),
            context.streamConfig.audioCodec,
            context.streamConfig.audioBitrate,
            context.streamConfig.authoredPcmHaptics,
            context.streamConfig.fecPercentage
        )
    }

    @Throws(XmlPullParserException::class, IOException::class, InterruptedException::class)
    private fun startApp(): Boolean {
        val h = NvHTTP(context.serverAddress, context.httpsPort, uniqueId, clientName, context.serverCert, cryptoProvider)
        val connListener = context.connListener
        val streamConfig = context.streamConfig

        val serverInfo = timeConnectionStep("serverinfo") { h.getServerInfo(true) }

        context.serverAppVersion = h.getServerVersion(serverInfo)

        val details = h.getComputerDetails(serverInfo)
        details.serverCert = context.serverCert
        serverVersion = details.sunshineVersion ?: context.serverAppVersion
        context.isNvidiaServerSoftware = details.nvidiaServer
        context.supportsDesktopSpecialApp = details.supportsDesktopSpecialApp

        context.serverGfeVersion = h.getGfeVersion(serverInfo)

        if (details.pairState != PairingManager.PairState.PAIRED) {
            LimeLog.warning("Rejecting NOT_PAIRED serverinfo while starting stream; trusted=${details.serverInfoTrustedByCert}")
            connListener.displayMessage(appContext.getString(R.string.connection_not_paired))
            return false
        }

        context.serverCodecModeSupport = h.getServerCodecModeSupport(serverInfo).toInt()

        val pyrowaveHdrRequested =
            (streamConfig.supportedVideoFormats and MoonBridge.VIDEO_FORMAT_PYROWAVE) != 0 &&
                streamConfig.hdrMode != MoonBridge.HDR_MODE_SDR
        context.negotiatedHdr =
            (!streamConfig.requestSdr10 && (streamConfig.supportedVideoFormats and MoonBridge.VIDEO_FORMAT_MASK_10BIT) != 0) ||
                pyrowaveHdrRequested
        if ((context.serverCodecModeSupport and 0x20200) == 0 && context.negotiatedHdr && !pyrowaveHdrRequested) {
            connListener.displayTransientMessage(appContext.getString(R.string.connection_hdr_unsupported))
            context.negotiatedHdr = false
        }

        if ((streamConfig.reqWidth > 4096 || streamConfig.reqHeight > 4096) &&
            (h.getServerCodecModeSupport(serverInfo) and 0x200) == 0L && context.isNvidiaServerSoftware
        ) {
            connListener.displayMessage(appContext.getString(R.string.connection_above_4k_host))
            return false
        } else if ((streamConfig.reqWidth > 4096 || streamConfig.reqHeight > 4096) &&
            ((streamConfig.supportedVideoFormats and MoonBridge.VIDEO_FORMAT_PYROWAVE.inv()) and
                MoonBridge.VIDEO_FORMAT_MASK_H264.inv()) == 0
        ) {
            connListener.displayMessage(appContext.getString(R.string.connection_above_4k_client))
            return false
        } else if (streamConfig.reqHeight >= 2160 && !h.supports4K(serverInfo)) {
            connListener.displayTransientMessage(appContext.getString(R.string.connection_4k_update))
            context.negotiatedWidth = 1920
            context.negotiatedHeight = 1080
        } else {
            context.negotiatedWidth = streamConfig.width
            context.negotiatedHeight = streamConfig.height
        }

        if (streamConfig.remote == StreamConfiguration.STREAM_CFG_AUTO) {
            context.negotiatedRemoteStreaming = timeConnectionStep("connection type detection") {
                detectServerConnectionType()
            }
            context.negotiatedPacketSize =
                if (context.negotiatedRemoteStreaming == StreamConfiguration.STREAM_CFG_REMOTE)
                    1024 else streamConfig.maxPacketSize
        } else {
            context.negotiatedRemoteStreaming = streamConfig.remote
            context.negotiatedPacketSize = streamConfig.maxPacketSize
        }

        var app = streamConfig.app

        if (!streamConfig.app.isInitialized()) {
            LimeLog.info("Using deprecated app lookup method - Please specify an app ID in your StreamConfiguration instead")
            app = h.getAppByName(streamConfig.app.appName) ?: run {
                connListener.displayMessage(appContext.getString(R.string.connection_app_missing, streamConfig.app.appName))
                return false
            }
        }

        val currentGameId = h.getCurrentGame(serverInfo)
        // A codec retry can only resume the app selected by the first HTTP request.
        // Never select a different app, quit it, or relaunch an app that has since closed.
        val retryingSdr8 = sdr8RetryAppId != StreamConfiguration.INVALID_APP_ID
        if (retryingSdr8 && (currentGameId != sdr8RetryAppId || sdr8RetryInstance <= 0)) {
            connListener.displayMessage(appContext.getString(R.string.connection_resume_failed))
            return false
        }
        val resumeAnyGame = context.forceResumeCurrentSession || (resumeIfRunning && currentGameId != 0)
        val resumeAppId = if (currentGameId != 0) currentGameId else app.appId

        val started = when {
            retryingSdr8 -> timeConnectionStep("resume SDR retry") { resumeExistingSession(h, context, sdr8RetryAppId) }
            context.forceLaunchCurrentSession && currentGameId != 0 -> {
                if (context.hostRestartFailed) {
                    LimeLog.warning("Screen-mode restart failed to confirm host idle; quitting before launch")
                }
                timeConnectionStep("quit and launch app") {
                    quitAndLaunch(h, context, HOST_APP_RECOVERY_QUIT_TIMEOUT_MS)
                }
            }
            context.forceLaunchCurrentSession -> timeConnectionStep("launch app") { launchNotRunningApp(h, context) }
            resumeAnyGame -> timeConnectionStep("resume app") { resumeExistingSession(h, context, resumeAppId) }
            currentGameId != 0 && currentGameId == app.appId ->
                timeConnectionStep("resume app") { resumeExistingSession(h, context, app.appId) }
            currentGameId != 0 -> timeConnectionStep("quit and launch app") { quitAndLaunch(h, context) }
            else -> timeConnectionStep("launch app") { launchNotRunningApp(h, context) }
        }
        if (started && PairStateTrust.isTrustedPaired(details)) {
            if (resumeAnyGame && !context.forceLaunchCurrentSession && resumeAppId != app.appId) {
                resumedAppId = resumeAppId
            }
            // A forced resume can attach to a different game than the one named by the launch intent.
            confirmedLaunchItem = streamConfig.app.isInitialized() && app.appId != StreamConfiguration.INVALID_APP_ID &&
                    (context.forceLaunchCurrentSession || !resumeAnyGame || currentGameId == app.appId)
            if (NvHTTP.getXmlString(serverInfo, "AiCapability", false) == "1") crownAiHost = h
        }
        return started
    }

    @Throws(IOException::class, XmlPullParserException::class, InterruptedException::class)
    private fun resumeExistingSession(h: NvHTTP, context: ConnectionContext, appId: Int): Boolean {
        val connListener = context.connListener

        if (!ensureDesktopSpecialAppSupported(context, appId)) {
            return false
        }

        try {
            if (!h.launchApp(context, "resume", appId, context.negotiatedHdr, sdr8RetryInstance)) {
                connListener.displayMessage(appContext.getString(R.string.connection_resume_failed))
                return false
            }
        } catch (e: HostHttpResponseException) {
            when (e.getErrorCode()) {
                470 -> {
                    connListener.displayMessage(
                        appContext.getString(R.string.connection_foreign_session_resumed, e.getErrorCode())
                    )
                    return false
                }
                525 -> {
                    connListener.displayMessage(
                        appContext.getString(R.string.connection_app_minimized)
                    )
                    return false
                }
                else -> throw e
            }
        }

        startedAppId = appId
        LimeLog.info("Resumed existing game session")
        return true
    }

    @Throws(IOException::class, XmlPullParserException::class, InterruptedException::class)
    protected fun quitAndLaunch(h: NvHTTP, context: ConnectionContext, quitTimeoutMs: Long? = null): Boolean {
        val connListener = context.connListener
        val quitDeadline = quitTimeoutMs?.let { HttpRequestDeadline(it, TimeUnit.MILLISECONDS) }

        if (!ensureDesktopSpecialAppSupported(context, context.streamConfig.app.appId)) {
            return false
        }

        try {
            if (!h.quitApp(quitDeadline)) {
                connListener.displayMessage(appContext.getString(R.string.connection_quit_failed))
                return false
            }
        } catch (e: HostHttpResponseException) {
            if (e.getErrorCode() == 599) {
                connListener.displayMessage(
                    appContext.getString(R.string.connection_foreign_session_quit, e.getErrorCode())
                )
                return false
            } else {
                throw e
            }
        }

        return launchNotRunningApp(h, context)
    }

    @Throws(IOException::class, XmlPullParserException::class, InterruptedException::class)
    private fun launchNotRunningApp(h: NvHTTP, context: ConnectionContext): Boolean {
        if (!ensureDesktopSpecialAppSupported(context, context.streamConfig.app.appId)) {
            return false
        }

        if (!h.launchApp(context, "launch", context.streamConfig.app.appId, context.negotiatedHdr)) {
            context.connListener.displayMessage(appContext.getString(R.string.connection_launch_failed))
            return false
        }

        startedAppId = context.streamConfig.app.appId
        LimeLog.info("Launched new game session")
        return true
    }

    private fun ensureDesktopSpecialAppSupported(context: ConnectionContext, appId: Int): Boolean {
        if (appId != NvApp.DESKTOP_APP_ID || context.supportsDesktopSpecialApp) {
            return true
        }

        context.connListener.displayMessage(appContext.getString(R.string.error_desktop_special_app_unsupported))
        return false
    }

    fun start(
        audioRenderer: AudioRenderer,
        videoDecoderRenderer: VideoDecoderRenderer,
        connectionListener: NvConnectionListener,
        checkRoute: (() -> Boolean)? = null,
        onStartupFinished: (() -> Unit)? = null
    ) {
        val startup = Runnable {
            if (stopped) return@Runnable
            context.connListener = connectionListener
            val appName = context.streamConfig.app.appName
            // The preflight creates and tears down the Vulkan/Surface candidate.
            // Keep it on this worker so Surface callbacks remain responsive,
            // and complete it before capability/RTSP negotiation begins.
            if (!preparePyrowaveForSurface(videoDecoderRenderer)) {
                context.connListener.stageFailed(appName, 0, 0)
                return@Runnable
            }
            context.videoCapabilities = videoDecoderRenderer.getCapabilities()

            context.connListener.stageStarting(appName)
            if (checkRoute?.invoke() == false) {
                context.connListener.displayMessage(appContext.getString(R.string.lan_direct_connect_failed))
                context.connListener.stageFailed(appName, 0, 0)
                return@Runnable
            }
            if (stopped) return@Runnable

            try {
                if (!timeConnectionStep("app negotiation") { startApp() }) {
                    context.connListener.stageFailed(appName, 0, 0)
                    return@Runnable
                }
                context.connListener.stageComplete(appName)
            } catch (e: HostHttpResponseException) {
                e.printStackTrace()
                val hostMessage = when (e.getSunshineErrorCode()) {
                    "VDD_NOT_SUPPORTED" ->
                        appContext.getString(R.string.error_vdd_unsupported)
                    "VDD_DRIVER_MISSING", "VDD_DRIVER_UNREACHABLE" ->
                        appContext.getString(R.string.error_vdd_unavailable)
                    else -> e.message
                }
                context.connListener.displayMessage(hostMessage)
                context.connListener.stageFailed(appName, 0, e.getErrorCode())
                return@Runnable
            } catch (e: XmlPullParserException) {
                e.printStackTrace()
                context.connListener.displayMessage(e.message ?: "")
                context.connListener.stageFailed(appName, MoonBridge.ML_PORT_FLAG_TCP_47984 or MoonBridge.ML_PORT_FLAG_TCP_47989, 0)
                return@Runnable
            } catch (e: IOException) {
                e.printStackTrace()
                context.connListener.displayMessage(e.message ?: "")
                context.connListener.stageFailed(appName, MoonBridge.ML_PORT_FLAG_TCP_47984 or MoonBridge.ML_PORT_FLAG_TCP_47989, 0)
                return@Runnable
            } catch (e: InterruptedException) {
                context.connListener.displayMessage(appContext.getString(R.string.connection_interrupted))
                context.connListener.stageFailed(appName, 0, 0)
                return@Runnable
            }

            val ib = ByteBuffer.allocate(16)
            ib.putInt(context.riKeyId)

            if (stopped) return@Runnable
            try {
                val waitStartTime = SystemClock.elapsedRealtime()
                connectionAllowed.acquire()
                connectionSlotOwned.set(true)
                val waitMs = SystemClock.elapsedRealtime() - waitStartTime
                if (waitMs > 10) {
                    LimeLog.info("Connection step 'connection slot wait' completed in ${waitMs}ms")
                }
            } catch (e: InterruptedException) {
                context.connListener.displayMessage(e.message ?: "")
                context.connListener.stageFailed(appName, 0, 0)
                return@Runnable
            }

            synchronized(MoonBridge::class.java) {
                if (!MoonBridge.setupBridge(videoDecoderRenderer, audioRenderer, connectionListener) { stopped }) {
                    if (connectionSlotOwned.compareAndSet(true, false)) connectionAllowed.release()
                    return@synchronized
                }
                MoonBridge.setDynamicHdrNegotiation(
                    context.streamConfig.dynamicHdrCaps,
                    if (context.streamConfig.dolbyVisionDirectSurface) 1 else 0,
                    context.streamConfig.dynamicHdrPreference,
                )
                val ret = timeConnectionStep("native connection") {
                    // A cancelled pending start follows the normal failure/permit cleanup path.
                    if (stopped) -1 else startNativeConnection(ib)
                }
                if (ret != 0) {
                    MoonBridge.cleanupBridge()
                    if (connectionSlotOwned.compareAndSet(true, false)) connectionAllowed.release()
                    return@synchronized
                }
            }
        }
        Thread {
            try {
                startup.run()
            } finally {
                onStartupFinished?.invoke()
            }
        }.start()
    }

    internal val mousePositionOwner = MousePositionOwner()

    fun sendMouseMove(deltaX: Short, deltaY: Short) {
        if (!isMonkey) {
            mousePositionOwner.sendRelative(deltaX, deltaY) {
                MoonBridge.sendMouseMove(deltaX, deltaY)
            }
        }
    }

    open fun sendMousePosition(x: Short, y: Short, referenceWidth: Short, referenceHeight: Short) {
        if (!isMonkey) {
            mousePositionOwner.sendAbsolute(x, y, referenceWidth, referenceHeight) {
                MoonBridge.sendMousePosition(x, y, referenceWidth, referenceHeight)
            }
        }
    }

    internal fun sendOverlayMouseMove(
        dx: Float, dy: Float, width: Int, height: Int, overlay: Runnable
    ) {
        if (!isMonkey) {
            mousePositionOwner.sendOverlayMove(overlay, dx, dy) { position ->
                MoonBridge.sendMousePosition(
                    position.pixelX(width).toShort(), position.pixelY(height).toShort(),
                    width.toShort(), height.toShort()
                )
            }
        }
    }

    fun sendMouseMoveAsMousePosition(deltaX: Short, deltaY: Short, referenceWidth: Short, referenceHeight: Short) {
        if (!isMonkey) {
            mousePositionOwner.sendRelative(deltaX, deltaY) {
                MoonBridge.sendMouseMoveAsMousePosition(deltaX, deltaY, referenceWidth, referenceHeight)
            }
        }
    }

    private val penKeys = PenKeyOutput(
        keyboard = { key, direction, modifiers, flags ->
            MoonBridge.sendKeyboardInput(key, direction, modifiers, flags)
        },
        mouse = { button, down ->
            MoonBridge.sendMouseButton(if (down) MouseButtonPacket.PRESS_EVENT else MouseButtonPacket.RELEASE_EVENT, button)
        }
    )

    internal fun pressPenKeys(owner: Any, value: String) {
        if (!isMonkey && !stopped) penKeys.press(owner, value)
    }

    internal fun releasePenKeys(owner: Any) {
        if (!isMonkey && !stopped) penKeys.release(owner)
    }

    open fun sendMouseButtonDown(mouseButton: Byte) {
        if (!isMonkey) {
            penKeys.button(mouseButton, true)
        }
    }

    open fun sendMouseButtonUp(mouseButton: Byte) {
        if (!isMonkey) {
            penKeys.button(mouseButton, false)
        }
    }

    fun sendControllerInput(
        controllerNumber: Short, activeGamepadMask: Short, buttonFlags: Int,
        leftTrigger: Byte, rightTrigger: Byte,
        leftStickX: Short, leftStickY: Short,
        rightStickX: Short, rightStickY: Short
    ) {
        if (!isMonkey) {
            MoonBridge.sendMultiControllerInput(
                controllerNumber, activeGamepadMask, buttonFlags,
                leftTrigger, rightTrigger, leftStickX, leftStickY, rightStickX, rightStickY
            )
        }
    }

    /** Used by ownership handoff: a dropped removal must abort USB export. */
    fun sendControllerInputChecked(
        controllerNumber: Short, activeGamepadMask: Short, buttonFlags: Int = 0,
        leftTrigger: Byte = 0, rightTrigger: Byte = 0,
        leftStickX: Short = 0, leftStickY: Short = 0,
        rightStickX: Short = 0, rightStickY: Short = 0
    ): Int = if (isMonkey) 0 else MoonBridge.sendMultiControllerInputChecked(
        controllerNumber, activeGamepadMask, buttonFlags, leftTrigger, rightTrigger,
        leftStickX, leftStickY, rightStickX, rightStickY
    )

    fun sendKeyboardInput(keyMap: Short, keyDirection: Byte, modifier: Byte, flags: Byte) {
        if (!isMonkey) {
            penKeys.key(keyMap, keyDirection, modifier, flags)
        }
    }

    internal fun sendVirtualKey(keyMap: Short, direction: Byte, modifier: Byte, flags: Byte) {
        if (!isMonkey) penKeys.key(keyMap, direction, modifier, flags, fromVirtual = true)
    }

    fun sendMouseScroll(scrollClicks: Byte) {
        if (!isMonkey) {
            MoonBridge.sendMouseHighResScroll((scrollClicks * 120).toShort())
        }
    }

    fun sendMouseHScroll(scrollClicks: Byte) {
        if (!isMonkey) {
            MoonBridge.sendMouseHighResHScroll((scrollClicks * 120).toShort())
        }
    }

    open fun sendMouseHighResScroll(scrollAmount: Short) {
        if (!isMonkey) {
            MoonBridge.sendMouseHighResScroll(scrollAmount)
        }
    }

    open fun sendMouseHighResHScroll(scrollAmount: Short) {
        if (!isMonkey) {
            MoonBridge.sendMouseHighResHScroll(scrollAmount)
        }
    }

    fun sendTouchEvent(
        eventType: Byte, pointerId: Int, x: Float, y: Float, pressureOrDistance: Float,
        contactAreaMajor: Float, contactAreaMinor: Float, rotation: Short
    ): Int {
        return if (!isMonkey) {
            MoonBridge.sendTouchEvent(eventType, pointerId, x, y, pressureOrDistance, contactAreaMajor, contactAreaMinor, rotation)
        } else {
            MoonBridge.LI_ERR_UNSUPPORTED
        }
    }

    fun sendTouchpadEvent(
        eventType: Byte, pointerId: Int, x: Float, y: Float, pressure: Float,
        contactAreaMajor: Float, contactAreaMinor: Float, rotation: Short,
        deviceWidthMm: Short, deviceHeightMm: Short, buttonState: Byte
    ): Int {
        return if (!isMonkey) {
            MoonBridge.sendTouchpadEvent(
                eventType, pointerId, x, y, pressure,
                contactAreaMajor, contactAreaMinor, rotation,
                deviceWidthMm, deviceHeightMm, buttonState
            )
        } else {
            MoonBridge.LI_ERR_UNSUPPORTED
        }
    }

    fun sendTouchpadFrameEvent(
        contactCount: Byte, eventTypes: ByteArray, pointerIds: IntArray,
        x: FloatArray, y: FloatArray, pressure: FloatArray, rotation: Short,
        deviceWidthMm: Short, deviceHeightMm: Short, buttonState: Byte
    ): Int {
        return if (!isMonkey) {
            MoonBridge.sendTouchpadFrameEvent(
                contactCount, eventTypes, pointerIds,
                x, y, pressure, rotation,
                deviceWidthMm, deviceHeightMm, buttonState
            )
        } else {
            MoonBridge.LI_ERR_UNSUPPORTED
        }
    }

    fun sendPenEvent(
        eventType: Byte, toolType: Byte, penButtons: Byte, x: Float, y: Float,
        pressureOrDistance: Float, contactAreaMajor: Float, contactAreaMinor: Float,
        rotation: Short, tilt: Byte
    ): Int {
        return if (!isMonkey) {
            MoonBridge.sendPenEvent(eventType, toolType, penButtons, x, y, pressureOrDistance, contactAreaMajor, contactAreaMinor, rotation, tilt)
        } else {
            MoonBridge.LI_ERR_UNSUPPORTED
        }
    }

    fun sendControllerArrivalEvent(
        controllerNumber: Byte, activeGamepadMask: Short, type: Byte,
        supportedButtonFlags: Int, capabilities: Short
    ): Int {
        return MoonBridge.sendControllerArrivalEvent(controllerNumber, activeGamepadMask, type, supportedButtonFlags, capabilities)
    }

    fun sendControllerTouchEvent(
        controllerNumber: Byte, eventType: Byte, pointerId: Int,
        x: Float, y: Float, pressure: Float
    ): Int {
        return if (!isMonkey) {
            MoonBridge.sendControllerTouchEvent(controllerNumber, eventType, pointerId, x, y, pressure)
        } else {
            MoonBridge.LI_ERR_UNSUPPORTED
        }
    }

    fun sendControllerMotionEvent(
        controllerNumber: Byte, motionType: Byte,
        x: Float, y: Float, z: Float
    ): Int {
        return if (!isMonkey) {
            MoonBridge.sendControllerMotionEvent(controllerNumber, motionType, x, y, z)
        } else {
            MoonBridge.LI_ERR_UNSUPPORTED
        }
    }

    fun sendControllerMotionFrame(controller: Byte, gx: Float, gy: Float, gz: Float, ax: Float, ay: Float, az: Float): Int =
        if (!isMonkey) MoonBridge.sendControllerMotionFrame(controller, gx, gy, gz, ax, ay, az)
        else MoonBridge.LI_ERR_UNSUPPORTED

    fun stopControllerMotionEvent(controller: Byte): Int =
        if (!isMonkey) MoonBridge.stopControllerMotionEvent(controller)
        else MoonBridge.LI_ERR_UNSUPPORTED

    fun sendControllerBatteryEvent(controllerNumber: Byte, batteryState: Byte, batteryPercentage: Byte): Int =
        MoonBridge.sendControllerBatteryEvent(controllerNumber, batteryState, batteryPercentage)

    fun sendUtf8Text(text: String) {
        if (!isMonkey) {
            MoonBridge.sendUtf8Text(text)
        }
    }

    fun doStopAndQuit(onFinished: (() -> Unit)? = null) {
        Thread {
            try {
                // Complete native shutdown before quitting the host app.
                stop()
                createNvHttp().quitApp()
            } catch (e: InterruptedException) {
                LimeLog.info("Quit app interrupted")
            } catch (e: IOException) {
                e.printStackTrace()
            } catch (e: XmlPullParserException) {
                e.printStackTrace()
            } finally {
                onFinished?.invoke()
            }
        }.start()
    }

    /**
     * Stops the local stream, cancels the host app, and waits until the host is idle.
     * Display-topology changes need this before reconnecting so the next request uses
     * /launch instead of preserving the old display layout through /resume.
     * The deadline starts before acquiring the stop lock, so an in-progress native
     * shutdown cannot extend the host-restart wait indefinitely.
     */
    fun stopAndQuitHost(timeoutMs: Long): Boolean {
        val deadline = HttpRequestDeadline(timeoutMs, TimeUnit.MILLISECONDS)
        if (!stop(deadline)) {
            LimeLog.warning("Timed out waiting for existing connection shutdown before quitting host")
            return false
        }

        val h = createNvHttp()
        try {
            // A 599 from quitApp means the host was still busy immediately after /cancel.
            // It may finish asynchronously, so keep polling below instead of failing early.
            try {
                if (h.quitApp(deadline)) return true
            } catch (e: HostHttpResponseException) {
                if (e.getErrorCode() != 599) throw e
            }

            while (!deadline.isExpired) {
                try {
                    if (h.getCurrentGame(h.getServerInfo(true, deadline)) == 0) return true
                } catch (e: IOException) {
                    LimeLog.warning("Waiting for host app to exit: " + e.message)
                }
                if (deadline.isExpired) return false
                Thread.sleep(100)
            }
            LimeLog.warning("Host app did not become idle within $timeoutMs ms")
            return false
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            LimeLog.info("Waiting for host app exit interrupted")
            return false
        } catch (e: IOException) {
            LimeLog.warning("Failed to quit host app: " + e.message)
            return false
        } catch (e: XmlPullParserException) {
            LimeLog.warning("Failed to parse host state while quitting app: " + e.message)
            return false
        }
    }

    @Throws(IOException::class, XmlPullParserException::class)
    fun sendSuperCmd(cmdId: String) {
        Thread {
            val h: NvHTTP
            try {
                h = NvHTTP(context.serverAddress, context.httpsPort, uniqueId, clientName, context.serverCert, cryptoProvider)
            } catch (e: IOException) {
                throw RuntimeException(e)
            }
            try {
                h.sendSuperCmd(cmdId)
            } catch (e: InterruptedException) {
                LimeLog.info("Send super command interrupted")
            } catch (e: IOException) {
                e.printStackTrace()
            } catch (e: XmlPullParserException) {
                e.printStackTrace()
            }
        }.start()
    }

    @Throws(IOException::class, XmlPullParserException::class)
    fun setBitrate(bitrateKbps: Int, callback: BitrateAdjustmentCallback?) {
        Thread {
            val h: NvHTTP
            try {
                h = NvHTTP(context.serverAddress, context.httpsPort, uniqueId, clientName, context.serverCert, cryptoProvider)
                LimeLog.info("NvHTTP created successfully for bitrate adjustment")
            } catch (e: IOException) {
                LimeLog.warning("Failed to create NvHTTP for bitrate adjustment: ${e.message}")
                callback?.onFailure(appContext.getString(R.string.connection_http_failed, e.message.orEmpty()))
                return@Thread
            }
            // The catch blocks cover only the bitrate operation; callbacks run after it
            // settles so a throwing callback is not re-reported as a second failure.
            val failureMessage = try {
                LimeLog.info("Sending bitrate adjustment request...")
                if (h.setBitrate(bitrateKbps)) {
                    context.streamConfig.bitrate = bitrateKbps
                    LimeLog.info("Bitrate adjustment successful, updated local config to $bitrateKbps kbps")
                    null
                } else {
                    LimeLog.warning("Bitrate adjustment request failed (server returned false)")
                    appContext.getString(R.string.connection_server_failed)
                }
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                LimeLog.warning("Bitrate adjustment interrupted: ${e.message}")
                appContext.getString(R.string.connection_operation_interrupted)
            } catch (e: IOException) {
                LimeLog.warning("Failed to set bitrate: ${e.message}")
                e.printStackTrace()
                appContext.getString(R.string.connection_network_error, e.message.orEmpty())
            } catch (e: XmlPullParserException) {
                LimeLog.warning("Failed to set bitrate: ${e.message}")
                e.printStackTrace()
                appContext.getString(R.string.connection_network_error, e.message.orEmpty())
            } catch (e: Exception) {
                // A failed background bitrate adjustment must never kill the process.
                LimeLog.warning("Unexpected error during bitrate adjustment: ${e.message}")
                e.printStackTrace()
                appContext.getString(R.string.connection_network_error, e.message.orEmpty())
            }
            if (failureMessage != null) {
                callback?.onFailure(failureMessage)
            } else {
                callback?.onSuccess(bitrateKbps)
            }
        }.start()
    }

    interface BitrateAdjustmentCallback {
        fun onSuccess(newBitrate: Int)
        fun onFailure(errorMessage: String)
    }

    interface DisplayRotationCallback {
        fun onSuccess(angle: Int)
        fun onFailure(errorMessage: String)
    }

    fun rotateDisplay(angle: Int, callback: DisplayRotationCallback?) {
        Thread {
            val h: NvHTTP
            try {
                h = NvHTTP(context.serverAddress, context.httpsPort, uniqueId, clientName, context.serverCert, cryptoProvider)
            } catch (e: IOException) {
                LimeLog.warning("Failed to create NvHTTP for display rotation: ${e.message}")
                callback?.onFailure(appContext.getString(R.string.connection_http_failed, e.message.orEmpty()))
                return@Thread
            }

            try {
                LimeLog.info("Sending display rotation request: $angle degrees")
                val success = h.rotateDisplay(angle, context.displayName)

                if (success) {
                    LimeLog.info("Display rotation successful: $angle degrees")
                    callback?.onSuccess(angle)
                } else {
                    LimeLog.warning("Display rotation request failed (server returned false)")
                    callback?.onFailure(appContext.getString(R.string.connection_server_failed))
                }
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                LimeLog.warning("Display rotation interrupted: ${e.message}")
                callback?.onFailure(appContext.getString(R.string.connection_operation_interrupted))
            } catch (e: FileNotFoundException) {
                LimeLog.warning("Display rotation not supported by server (404): ${e.message}")
                callback?.onFailure(appContext.getString(R.string.connection_rotation_unsupported))
            } catch (e: IOException) {
                LimeLog.warning("Failed to rotate display: ${e.message}")
                callback?.onFailure(appContext.getString(R.string.connection_network_error, e.message.orEmpty()))
            }
        }.start()
    }

    val host: String
        get() = context.serverAddress.address

    val currentBitrate: Int
        get() = context.streamConfig.bitrate

    companion object {
        private const val HOST_APP_RECOVERY_QUIT_TIMEOUT_MS = 10_000L
        private val connectionAllowed = Semaphore(1)

        fun findExternalAddressForMdns(stunHostname: String, stunPort: Int): String {
            return MoonBridge.findExternalAddressIP4(stunHostname, stunPort)
        }

        private fun generateRiAesKey(): SecretKey {
            try {
                val keyGen = KeyGenerator.getInstance("AES")
                keyGen.init(128)
                return keyGen.generateKey()
            } catch (e: NoSuchAlgorithmException) {
                e.printStackTrace()
                throw RuntimeException(e)
            }
        }

        private fun generateRiKeyId(): Int {
            return SecureRandom().nextInt()
        }
    }
}
