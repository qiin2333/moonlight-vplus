package com.easytier.jni

import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.util.Objects

class EasyTierManager(
    private val instanceName: String,
    private val networkConfig: String,
    private val updateTunnel: (String?, List<String>) -> Boolean
) {
    private val handler = Handler(Looper.getMainLooper())
    private var nativeStarted = false

    @Volatile
    var isRunning = false
        private set
    @Volatile
    private var currentIpv4: String? = null
    @Volatile
    private var currentProxyCidrs: MutableList<String> = ArrayList()
    var latestNetworkInfoJson by mutableStateOf<String?>(null)
        private set

    private val monitorRunnable = object : Runnable {
        override fun run() {
            if (isRunning) {
                refreshStatus()
                if (isRunning) handler.postDelayed(this, MONITOR_INTERVAL)
            }
        }
    }

    fun start() {
        if (nativeStarted) return
        try {
            if (EasyTierJNI.runNetworkInstance(networkConfig) == 0) {
                nativeStarted = true
                isRunning = true
                Log.i(TAG, "EasyTier 实例启动成功: $instanceName")
                handler.post(monitorRunnable)
            } else {
                Log.e(TAG, "EasyTier 实例启动失败: ${EasyTierJNI.getLastError()}")
            }
        } catch (e: Exception) {
            Log.e(TAG, "启动 EasyTier 实例时发生异常", e)
        }
    }

    fun stop(): Boolean {
        isRunning = false
        handler.removeCallbacks(monitorRunnable)
        latestNetworkInfoJson = null
        currentIpv4 = null
        currentProxyCidrs.clear()
        if (nativeStarted) nativeStarted = !stopNativeInstance(instanceName)
        return !nativeStarted
    }

    fun refreshStatus() {
        if (!isRunning) return
        try {
            val infosJson = if (com.limelight.BuildConfig.LAN_STRICT_EASYTIER_SHA256.isNotEmpty()) {
                EasyTierJNI.collectNetworkInfos(256) ?: ""
            } else {
                EasyTierJNI.collectNetworkInfos()
            }
            latestNetworkInfoJson = infosJson

            if (infosJson.isNullOrEmpty()) {
                if (currentIpv4 != null) {
                    Log.w(TAG, "网络信息为空，停止VPN服务。")
                    stopVpnService()
                    currentIpv4 = null
                    currentProxyCidrs.clear()
                }
                return
            }

            var newIpv4: String? = null
            val newProxyCidrs = ArrayList<String>()

            try {
                val root = JSONObject(infosJson)
                val instance = resolveInstanceInfo(root)
                if (instance == null) {
                    if (currentIpv4 != null) {
                        stopVpnService()
                        currentIpv4 = null
                        currentProxyCidrs.clear()
                    }
                    return
                }

                var myIp: String? = null
                var myPrefix = 0

                val myNodeInfo = instance.optJSONObject("my_node_info")
                if (myNodeInfo != null) {
                    val virtualIpv4 = myNodeInfo.optJSONObject("virtual_ipv4")
                    if (virtualIpv4 != null) {
                        val myAddrInt = virtualIpv4.getJSONObject("address").getInt("addr")
                        myPrefix = virtualIpv4.getInt("network_length")
                        myIp = ipFromInt(myAddrInt)
                        newIpv4 = "$myIp/$myPrefix"
                    }
                }

                val routes = instance.optJSONArray("routes")
                if (routes != null) {
                    for (i in 0 until routes.length()) {
                        val route = routes.getJSONObject(i)

                        if (myIp != null && myPrefix > 0) {
                            val ipv4AddrJson = route.optJSONObject("ipv4_addr")
                            if (ipv4AddrJson != null) {
                                val peerAddrInt = ipv4AddrJson.getJSONObject("address").getInt("addr")
                                val peerIp = ipFromInt(peerAddrInt)
                            }
                        }

                        val proxyCidrsArray = route.optJSONArray("proxy_cidrs")
                        if (proxyCidrsArray != null) {
                            for (j in 0 until proxyCidrsArray.length()) {
                                newProxyCidrs.add(proxyCidrsArray.getString(j))
                            }
                        }
                    }
                }

            } catch (e: JSONException) {
                Log.e(TAG, "解析网络信息失败", e)
                if (currentIpv4 != null) {
                    stopVpnService()
                    currentIpv4 = null
                    currentProxyCidrs.clear()
                }
                return
            }

            val ipv4Changed = currentIpv4 != newIpv4
            val proxyCidrsChanged = newProxyCidrs != currentProxyCidrs

            if (ipv4Changed || proxyCidrsChanged) {
                Log.i(TAG, "网络拓扑变化，需要重启 VpnService。")

                if (updateTunnel(newIpv4, newProxyCidrs)) {
                    currentIpv4 = newIpv4
                    currentProxyCidrs = newProxyCidrs
                }
            }

        } catch (e: Exception) {
            Log.e(TAG, "监控网络状态时发生严重异常", e)
            latestNetworkInfoJson = null
            if (currentIpv4 != null) {
                stopVpnService()
                currentIpv4 = null
                currentProxyCidrs.clear()
            }
        }
    }

    private fun stopVpnService() {
        updateTunnel(null, emptyList())
    }

    private fun resolveInstanceInfo(root: JSONObject): JSONObject? {
        val instances = root.optJSONObject("map") ?: return null
        instances.optJSONObject(instanceName)?.let { return it }

        // A strict build can have an independent no-TUN instance. Never use
        // that instance's snapshot to configure the legacy VPN instance.
        if (com.limelight.BuildConfig.LAN_STRICT_EASYTIER_SHA256.isNotEmpty()) return null

        val keys = instances.keys()
        while (keys.hasNext()) {
            val fallbackName = keys.next()
            val fallback = instances.optJSONObject(fallbackName)
            if (fallback != null) {
                Log.w(TAG, "EasyTier instance '$instanceName' not found; using '$fallbackName'")
                return fallback
            }
        }

        return null
    }

    private fun ipFromInt(addr: Int): String {
        return "${(addr ushr 24) and 0xFF}.${(addr ushr 16) and 0xFF}.${(addr ushr 8) and 0xFF}.${addr and 0xFF}"
    }

    companion object {
        internal fun stopNativeInstance(name: String): Boolean = try {
            val result = if (com.limelight.BuildConfig.LAN_STRICT_EASYTIER_SHA256.isNotEmpty()) {
                EasyTierJNI.deleteNetworkInstance(name)
            } else {
                EasyTierJNI.stopAllInstances()
            }
            if (result != 0) Log.w(TAG, "Failed to stop ET: ${EasyTierJNI.getLastError()}")
            result == 0
        } catch (failure: Exception) {
            Log.e(TAG, "Unable to stop the requested EasyTier instance", failure)
            false
        } catch (failure: LinkageError) {
            Log.e(TAG, "EasyTier stop API unavailable", failure)
            false
        }

        private const val TAG = "EasyTierManager"
        private const val MONITOR_INTERVAL = 3000L
    }
}
