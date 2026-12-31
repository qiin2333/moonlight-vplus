package com.limelight.nvstream.http

import android.content.Context
import java.security.cert.X509Certificate

class ComputerDetails {
    enum class State {
        ONLINE, OFFLINE, UNKNOWN
    }

    class AddressTuple(address: String, val port: Int) {
        val address: String

        init {
            require(port > 0) { "Invalid port" }

            // Only IPv6 literals may use brackets. Preserve other bracketed input for validation.
            this.address = if (address.startsWith("[") && address.endsWith("]") && ':' in address)
                address.substring(1, address.length - 1) else address
        }

        override fun hashCode(): Int {
            return address.hashCode() * 31 + port
        }

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is AddressTuple) return false
            return port == other.port && address == other.address
        }

        override fun toString(): String {
            return if (address.contains(":")) "[$address]:$port" else "$address:$port"
        }
    }

    // Persistent attributes
    var uuid: String? = null
    var name: String? = null
    var localAddress: AddressTuple? = null
    var remoteAddress: AddressTuple? = null
    var remoteAddressFromStun = false
    var manualAddress: AddressTuple? = null
    var ipv6Address: AddressTuple? = null
    var macAddress: String? = null
    var serverCert: X509Certificate? = null
    var ipv6Disabled = false
    var savedRoutes: List<HostRoute> = emptyList()
    var preferredRoute: RouteEndpoint? = null
    var routeSettingsUpdatedAt = 0L

    // Transient attributes
    internal var routeNetworkGeneration = 0
    internal var routePortVersions: Map<RouteEndpoint, Long> = emptyMap()
    var state: State = State.UNKNOWN
    var activeAddress: AddressTuple? = null
    var availableAddresses: MutableList<AddressTuple> = ArrayList()
    var httpsPort = 0
    var externalPort = 0
    var pairState: PairingManager.PairState? = null
    var serverInfoTrustedByCert = false
    // Legacy HTTPS 401 authenticates NOT_PAIRED even when details come from HTTP.
    var pairStateTrusted = false
    var runningGameId = 0
    var rawAppList: String? = null
    var nvidiaServer = false
    var useVdd = false
    var sunshineVersion: String? = null
    var supportsDesktopSpecialApp = false
    var vddCapabilityVersion: Int? = null

    constructor()

    constructor(details: ComputerDetails) : this() {
        update(details)
        // update() merges network observations. A session snapshot also owns the host's settings.
        ipv6Disabled = details.ipv6Disabled
        ipv6Address = details.ipv6Address
        preferredRoute = details.preferredRoute
        routeSettingsUpdatedAt = details.routeSettingsUpdatedAt
        routeNetworkGeneration = details.routeNetworkGeneration
        routePortVersions = details.routePortVersions
    }

    fun recordRoute(route: HostRoute) {
        savedRoutes = mergeHostRoutes(savedRoutes, listOf(route))
    }

    fun knownRoutes(): List<HostRoute> {
        val legacy = mutableListOf<HostRoute>()
        fun add(tuple: AddressTuple?, source: RouteSource?, port: Int = 0): RouteEndpoint? {
            val endpoint = RouteEndpoint.fromLegacy(tuple) ?: return null
            legacy.add(HostRoute(endpoint, httpsPort = port, sources = setOfNotNull(source)))
            return endpoint
        }
        val local = add(localAddress, RouteSource.LOCAL)
        add(manualAddress, RouteSource.MANUAL)
        val remote = add(remoteAddress, if (remoteAddressFromStun) RouteSource.STUN else RouteSource.REMOTE)
        val ipv6 = add(ipv6Address, RouteSource.IPV6)
        availableAddresses.forEach { add(it, null) }
        val active = add(activeAddress, RouteSource.LAST_ACTIVE, httpsPort)
        // A fresh reply on the matching endpoint supersedes its old cached HTTPS port.
        val routes = mergeHostRoutes(savedRoutes, legacy)
        if (savedRoutes.isEmpty()) return routes

        val current = legacy.mapNotNullTo(HashSet()) { if (RouteSource.MANUAL in it.sources) null else it.endpoint }
        // LocalIP has no port. A WAN reply can supply the router's forwarded port instead of the LAN listener.
        val localConfirmed = local != null && (local == active || local.asTuple() in availableAddresses)
        // A host can report an overlay LocalIP while mDNS finds its physical interface.
        val currentMdns = routes.filter { RouteSource.MDNS in it.sources && it.endpoint in current }
        return routes.filterNot { route ->
            if (route.endpoint in current || route.endpoint == preferredRoute ||
                RouteSource.MANUAL in route.sources || route.label != null) return@filterNot false
            when {
                RouteSource.MDNS in route.sources -> currentMdns.any {
                    (':' in it.endpoint.host) == (':' in route.endpoint.host)
                }
                RouteSource.IPV6 in route.sources -> ipv6 != null
                RouteSource.LOCAL in route.sources -> local != null &&
                    (route.endpoint.httpPort == local.httpPort || localConfirmed)
                RouteSource.REMOTE in route.sources || RouteSource.STUN in route.sources -> remote != null
                else -> false
            }
        }
    }

    fun forRoute(route: HostRoute): ComputerDetails = ComputerDetails(this).also { snapshot ->
        snapshot.activeAddress = route.endpoint.asTuple()
        snapshot.httpsPort = route.httpsPort.takeIf { it in 1..65535 }
            ?: knownRoutes().find { it.endpoint == route.endpoint }?.httpsPort ?: 0
    }

    internal val canRefreshRemoteAddressWithStun: Boolean
        get() = remoteAddress == null || remoteAddressFromStun

    internal fun updateStunRemoteAddress(address: AddressTuple) {
        if (!canRefreshRemoteAddressWithStun) return
        remoteAddress = address
        remoteAddressFromStun = true
    }

    fun guessExternalPort(): Int {
        if (externalPort != 0) return externalPort
        if (remoteAddress != null) return (remoteAddress?.port ?: 0)
        if (activeAddress != null) return (activeAddress?.port ?: 0)
        if (ipv6Address != null) return (ipv6Address?.port ?: 0)
        if (localAddress != null) return (localAddress?.port ?: 0)
        return NvHTTP.DEFAULT_HTTP_PORT
    }

    fun update(details: ComputerDetails) {
        this.state = details.state
        this.name = details.name
        this.uuid = details.uuid

        if (details.activeAddress != null) {
            this.activeAddress = details.activeAddress
        }
        if (details.localAddress != null && details.localAddress?.address?.startsWith("127.") != true) {
            this.localAddress = details.localAddress
        }
        if (details.remoteAddress != null && (!details.remoteAddressFromStun || canRefreshRemoteAddressWithStun)) {
            this.remoteAddress = details.remoteAddress
            this.remoteAddressFromStun = details.remoteAddressFromStun
        } else if (this.remoteAddress != null && details.externalPort != 0) {
            this.remoteAddress = this.remoteAddress?.let { AddressTuple(it.address, details.externalPort) }
        }
        if (details.manualAddress != null && details.manualAddress != this.manualAddress) {
            RouteEndpoint.fromLegacy(this.manualAddress)?.let {
                recordRoute(HostRoute(it, sources = setOf(RouteSource.MANUAL)))
            }
            this.manualAddress = details.manualAddress
        }
        if (details.ipv6Address != null && !this.ipv6Disabled) {
            this.ipv6Address = details.ipv6Address
        }
        if (details.macAddress != null && ZERO_MAC != details.macAddress) {
            this.macAddress = details.macAddress
        }
        if (details.serverCert != null) {
            this.serverCert = details.serverCert
        }

        this.externalPort = details.externalPort
        this.httpsPort = details.httpsPort
        this.pairState = details.pairState
        this.serverInfoTrustedByCert = details.serverInfoTrustedByCert
        this.pairStateTrusted = details.pairStateTrusted
        this.runningGameId = details.runningGameId
        this.nvidiaServer = details.nvidiaServer
        this.useVdd = details.useVdd
        this.rawAppList = details.rawAppList
        if (details.sunshineVersion != null) {
            this.sunshineVersion = details.sunshineVersion
        }
        this.supportsDesktopSpecialApp = details.supportsDesktopSpecialApp
        this.vddCapabilityVersion = details.vddCapabilityVersion

        this.availableAddresses = ArrayList(details.availableAddresses)
        if (details.savedRoutes.isNotEmpty()) {
            savedRoutes = mergeHostRoutes(savedRoutes, details.savedRoutes)
        }
    }

    fun addAvailableAddress(address: AddressTuple?) {
        if (address == null) return

        if (ipv6Disabled && isIpv6Address(address)) {
            return
        }

        if (!availableAddresses.contains(address)) {
            availableAddresses.add(address)
        }
    }

    fun getPairName(context: Context): String {
        val prefs = context.getSharedPreferences("pair_name_map", Context.MODE_PRIVATE)
        return prefs.getString(uuid, "")!!
    }

    fun getSunshineVersionDisplay(): String {
        return if (!sunshineVersion.isNullOrEmpty()) sunshineVersion!! else "Unknown"
    }

    override fun toString(): String {
        val str = StringBuilder()
        str.append("Name: ").append(name).append("\n")
        str.append("State: ").append(state).append("\n")
        str.append("Active Address: ").append(activeAddress).append("\n")
        str.append("UUID: ").append(uuid).append("\n")
        str.append("Local Address: ").append(localAddress).append("\n")
        str.append("Remote Address: ").append(remoteAddress).append("\n")
        str.append("IPv6 Address: ").append(if (ipv6Disabled) "Disabled" else ipv6Address).append("\n")
        str.append("Manual Address: ").append(manualAddress).append("\n")
        str.append("MAC Address: ").append(macAddress).append("\n")
        str.append("Pair State: ").append(pairState).append("\n")
        str.append("Running Game ID: ").append(runningGameId).append("\n")
        str.append("HTTPS Port: ").append(httpsPort).append("\n")
        str.append("Sunshine Version: ").append(getSunshineVersionDisplay()).append("\n")
        str.append("Desktop Special App Support: ").append(supportsDesktopSpecialApp).append("\n")
        str.append("VDD Capability Version: ").append(vddCapabilityVersion).append("\n")
        return str.toString()
    }

    companion object {
        private const val ZERO_MAC = "00:00:00:00:00:00"

        fun isIpv6Address(address: AddressTuple?): Boolean {
            return address?.address?.contains(":") == true
        }
    }
}
