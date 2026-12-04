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
            if (token != requested.value) {
                if (requested.value == null) removeNotification()
                stopSelfResult(startId)
                return START_NOT_STICKY
            }
            if (session == token) return START_NOT_STICKY
            releaseSession()
            session = token
            sessions.attach(token, ::shutdown)
            check(prepare(this) == null)
            val network = EasyTierManager("Default", EasyTierController.readConfig(this), ::updateTunnel)
            localManager = network
            network.start()
            check(network.isRunning)
            manager = network
        } catch (failure: Exception) {
            failStart(token, failure)
        } catch (failure: LinkageError) {
            failStart(token, failure)
        }
        return START_NOT_STICKY
    }

    private fun failStart(token: Long, failure: Throwable) {
        Log.w(CHANNEL, "Unable to start ET", failure)
        sessions.finish(token)
        Toast.makeText(this, R.string.easytier_start_failed, Toast.LENGTH_LONG).show()
        shutdown()
    }

    private fun updateTunnel(ipv4: String?, proxyCidrs: List<String>) {
        tunnel?.close()
        tunnel = null
        if (ipv4 == null) return
        try {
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
            val descriptor = checkNotNull(builder.establish())
            tunnel = descriptor
            check(EasyTierJNI.setTunFd("Default", descriptor.fd) == 0)
        } catch (failure: Exception) {
            session?.let { failStart(it, failure) }
        }
    }

    private fun releaseSession() {
        if (manager === localManager) manager = null
        sessions.finish(session)
        localManager?.stop()
        localManager = null
        session = null
        tunnel?.close()
        tunnel = null
    }

    @Suppress("DEPRECATION")
    private fun removeNotification() {
        stopForeground(true)
    }

    private fun shutdown() {
        try {
            releaseSession()
        } finally {
            removeNotification()
            stopSelf()
        }
    }

    override fun onRevoke() {
        android.os.Handler(mainLooper).post { shutdown() }
    }

    override fun onDestroy() {
        releaseSession()
        super.onDestroy()
    }

    companion object {
        private const val SESSION = "et_session"
        private const val CHANNEL = "easytier_vpn"
        private val sessions = EasyTierSessions()
        internal val requested get() = sessions.requested
        internal val isRequested get() = requested.value != null
        internal var manager by mutableStateOf<EasyTierManager?>(null)
            private set

        internal fun requestStart(context: Context): Long? {
            if (isRequested) return null
            val token = sessions.request() ?: return null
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

        internal fun stopIfOwner(token: Long) = sessions.stop(token)

        internal fun stop() = sessions.stop()
    }
}
