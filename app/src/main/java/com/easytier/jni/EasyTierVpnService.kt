package com.easytier.jni

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Log
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.limelight.R
import com.limelight.utils.easytier.EasyTierController
import com.limelight.utils.easytier.EasyTierLocalForward

class EasyTierVpnService : VpnService() {
    private var tunnel: ParcelFileDescriptor? = null
    private var session: Long? = null
    private var localManager: EasyTierManager? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val token = intent?.getLongExtra(SESSION, 0L)
        if (token == null || token == 0L) {
            if (session == null) stopSelfResult(startId)
            return START_NOT_STICKY
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(
                        CHANNEL, getString(R.string.easytier_tile_name), NotificationManager.IMPORTANCE_LOW))
            }
            startForeground(0x4554, NotificationCompat.Builder(this, CHANNEL)
                    .setSmallIcon(R.drawable.ic_easytier_tile).setContentTitle(getString(R.string.easytier_tile_name))
                    .setContentText(getString(R.string.easytier_status_running)).setOngoing(true).setSilent(true).build())
            if (discardStaleStart(token, startId)) return START_NOT_STICKY
            if (session == token) return START_NOT_STICKY
            session = token
            sessions.attach(token, ::shutdown)
            check(prepare(this) == null)
            val network = EasyTierManager("Default", EasyTierController.readConfig(this), ::updateTunnel)
            localManager = network
            network.start()
            check(network.isRunning)
            manager = network
        } catch (failure: Exception) {
            if (!discardStaleStart(token, startId)) failStart(token, failure)
        } catch (failure: LinkageError) {
            if (!discardStaleStart(token, startId)) failStart(token, failure)
        }
        return START_NOT_STICKY
    }

    private fun discardStaleStart(token: Long, startId: Int): Boolean {
        val current = requested.value
        if (current == token) return false
        if (current == null) {
            removeNotification()
            stopSelfResult(startId)
        }
        return true
    }

    private fun failStart(token: Long, failure: Throwable) {
        Log.w(CHANNEL, "Unable to start ET", failure)
        Toast.makeText(this, R.string.easytier_start_failed, Toast.LENGTH_LONG).show()
        if (shutdown()) sessions.finish(token)
    }

    private fun updateTunnel(ipv4: String?, proxyCidrs: List<String>): Boolean {
        if (ipv4 == null) {
            closeDescriptor(tunnel)
            tunnel = null
            return true
        }
        val descriptor = try {
            val builder = Builder().setSession("EasyTier VPN").addDnsServer("223.5.5.5")
            builder.addAddress(ipv4.substringBefore('/'), ipv4.substringAfter('/', "24").toInt())
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                // EasyTier has no data tariff of its own. Inherit the cost of the underlying link.
                builder.setMetered(false)
            }
            runCatching { builder.addAddress("fd00::1", 128) }
            for (cidr in proxyCidrs) {
                try {
                    builder.addRoute(cidr.substringBefore('/'), cidr.substringAfter('/', "24").toInt())
                } catch (failure: IllegalArgumentException) {
                    Log.w(CHANNEL, "Invalid VPN route", failure)
                }
            }
            checkNotNull(builder.establish())
        } catch (failure: Exception) {
            if (tunnel == null) session?.let { failStart(it, failure) }
            else Log.w(CHANNEL, "Could not replace VPN tunnel; retaining current routes", failure)
            return false
        }
        val previous = tunnel
        tunnel = descriptor
        try {
            check(EasyTierJNI.setTunFd("Default", descriptor.fd) == 0)
        } catch (failure: Exception) {
            session?.let { failStart(it, failure) }
            return false
        } catch (failure: LinkageError) {
            session?.let { failStart(it, failure) }
            return false
        } finally {
            closeDescriptor(previous)
        }
        return true
    }

    private fun closeDescriptor(descriptor: ParcelFileDescriptor?) {
        try {
            descriptor?.close()
        } catch (failure: java.io.IOException) {
            Log.w(CHANNEL, "Closing VPN descriptor failed", failure)
        }
    }

    private fun releaseSession(): Boolean {
        closeDescriptor(tunnel)
        tunnel = null
        if (manager === localManager) manager = null
        if (localManager?.stop() == false) return false
        sessions.finish(session)
        localManager = null
        session = null
        return true
    }

    @Suppress("DEPRECATION")
    private fun removeNotification() {
        stopForeground(true)
    }

    private fun shutdown(): Boolean {
        if (!releaseSession()) {
            Toast.makeText(this, R.string.easytier_stop_failed, Toast.LENGTH_LONG).show()
            return false
        }
        removeNotification()
        stopSelf()
        return true
    }

    override fun onRevoke() {
        android.os.Handler(mainLooper).post {
            try {
                releaseSession()
            } finally {
                // Android already withdrew the VPN. onDestroy retries any pending native cleanup.
                removeNotification()
                stopSelf()
            }
        }
    }

    override fun onDestroy() {
        if (!releaseSession()) {
            // Keep retries available without retaining a destroyed service.
            session?.let { sessions.attach(it, EasyTierManager.Companion::stopManualRuntime) }
        }
        super.onDestroy()
    }

    companion object {
        private const val SESSION = "et_session"
        private const val CHANNEL = "easytier_vpn"
        private const val ROUTE_WAIT_MS = 15_000L
        private val sessions = EasyTierSessions()
        internal val requested get() = sessions.requested
        internal val isRequested get() = requested.value != null
        internal var manager by mutableStateOf<EasyTierManager?>(null)
            private set

        internal fun requestStart(context: Context): Long? {
            val token = sessions.request() ?: return null
            val config = EasyTierController.readConfig(context)
            if (EasyTierLocalForward.isNoTun(config)) return startWithoutVpn(context, token, config)
            return try {
                if (prepare(context) != null) {
                    sessions.finish(token)
                    Toast.makeText(context, R.string.easytier_tile_needs_consent, Toast.LENGTH_LONG).show()
                    return null
                }
                ContextCompat.startForegroundService(context, Intent(context, EasyTierVpnService::class.java).putExtra(SESSION, token))
                token
            } catch (failure: RuntimeException) {
                sessions.finish(token)
                Log.w(CHANNEL, "VPN service unavailable", failure)
                Toast.makeText(context, R.string.easytier_start_failed, Toast.LENGTH_LONG).show()
                null
            }
        }

        /**
         * The network without the system VPN: no consent, no TUN. The instance runs in the app
         * process, which the stream's foreground service keeps alive while streaming.
         */
        private fun startWithoutVpn(context: Context, token: Long, config: String): Long? {
            val plan = try {
                EasyTierLocalForward.plan(context, config)
            } catch (failure: RuntimeException) {
                Log.w(CHANNEL, "Unable to read the hosts to forward", failure)
                EasyTierLocalForward.plan(config, emptySet())
            }
            val network = EasyTierManager("Default", plan.config) { _, _ -> true }
            try {
                network.start()
            } catch (failure: LinkageError) {
                Log.w(CHANNEL, "EasyTier unavailable", failure)
            }
            if (!network.isRunning) {
                sessions.finish(token)
                Toast.makeText(context, R.string.easytier_start_failed, Toast.LENGTH_LONG).show()
                return null
            }
            EasyTierLocalForward.activate(plan) { next ->
                // The restart drops the peers: the forwards work once the route is learned again.
                network.restart(next.config).also { if (it) network.awaitRoutes(next.forwarded.keys, ROUTE_WAIT_MS) }
            }
            manager = network
            sessions.attach(token) {
                EasyTierLocalForward.deactivate()
                if (manager === network) manager = null
                network.stop()
            }
            if (plan.forwarded.isEmpty()) {
                Toast.makeText(context, R.string.easytier_no_vpn_no_hosts, Toast.LENGTH_LONG).show()
            }
            return token
        }

        internal fun stopIfOwner(token: Long) = sessions.stop(token)

        internal fun stop() = sessions.stop()
    }
}
