package com.limelight.utils.easytier

import android.content.Context
import android.os.Looper
import com.limelight.LimeLog
import com.limelight.computers.ComputerDatabaseManager
import com.limelight.nvstream.http.ComputerDetails

/**
 * The manual EasyTier network without the system VPN (`no_tun`).
 *
 * Without a TUN the hosts' virtual IPs are not routed on the phone. EasyTier forwards each saved
 * host's Sunshine ports from a loopback address instead, and [translate] sends Moonlight's
 * connections to a host's virtual IP there. Hosts keep their virtual IP everywhere else (the host
 * list, routes, pairing): only the socket goes to the loopback address.
 *
 * A host at a.b.c.d is forwarded from 127.77.c.d, one address per host, so hosts using the same
 * ports do not collide. The forwards are set when the network starts, for the saved hosts; a host
 * added later restarts the network with its forwards on the first connection to it.
 */
internal object EasyTierLocalForward {
    private const val LOOPBACK_PREFIX = "127.77."

    /** Sunshine's ports from its HTTP port: HTTPS, HTTP and RTSP over TCP; video, control, audio, mic over UDP. */
    private val TCP_OFFSETS = intArrayOf(-5, 0, 21)
    private val UDP_OFFSETS = intArrayOf(9, 10, 11, 12)

    private val ipv4Line = Regex("""(?m)^\s*ipv4\s*=\s*"(\d{1,3}(?:\.\d{1,3}){3})(?:/(\d{1,2}))?"""")
    private val noTunLine = Regex("""(?m)^\s*no_tun\s*=\s*true\s*$""")

    /** The plan the running network uses, while it runs without a TUN. */
    @Volatile
    private var active: Plan? = null
    private var restart: ((Plan) -> Boolean)? = null
    /** Addresses a restart failed for: not retried until the network starts again. */
    private val failed = mutableSetOf<ComputerDetails.AddressTuple>()
    private val lock = Any()

    /**
     * A network config with the forwards for [addresses]: [forwarded] maps each host's virtual IPv4
     * to its loopback address. [base] is the config without forwards.
     */
    class Plan(
        val base: String,
        val addresses: Set<ComputerDetails.AddressTuple>,
        val config: String,
        val forwarded: Map<String, String>,
    ) {
        fun covers(address: ComputerDetails.AddressTuple) = address in addresses
    }

    fun isNoTun(config: String): Boolean = noTunLine.containsMatchIn(config)

    /** Whether [address] is reached through the running network without a TUN. */
    @JvmStatic
    fun reaches(address: String): Boolean {
        val plan = active ?: return false
        return inNetwork(plan.base, ComputerDetails.AddressTuple(address, 0))
    }

    /**
     * The address to open a socket to: a forwarded host's loopback address, otherwise [address].
     *
     * A host in the network not forwarded yet (added after the network started) gets its forwards
     * by restarting the network with them. Off the main thread that happens before returning; on it,
     * in the background, and the next attempt goes through.
     */
    @JvmStatic
    fun translate(address: ComputerDetails.AddressTuple): ComputerDetails.AddressTuple {
        val plan = active ?: return address
        if (!plan.covers(address) && address !in failed && inNetwork(plan.base, address)) {
            if (Looper.myLooper() == Looper.getMainLooper()) {
                Thread({ addForward(address) }, "EasyTierForward").start()
                return address
            }
            addForward(address)
        }
        val loopback = active?.forwarded?.get(address.address) ?: return address
        return ComputerDetails.AddressTuple(loopback, address.port)
    }

    private fun addForward(address: ComputerDetails.AddressTuple) = synchronized(lock) {
        val plan = active ?: return@synchronized
        if (plan.covers(address) || address in failed) return@synchronized
        val next = plan(plan.base, plan.addresses + address)
        LimeLog.info("EasyTier without VPN: restarting to forward ${address.address}:${address.port}")
        if (restart?.invoke(next) == true) active = next else failed += address
    }

    /** The network started with [plan]; [restart] runs it again with another plan. */
    fun activate(plan: Plan, restart: (Plan) -> Boolean) = synchronized(lock) {
        active = plan
        this.restart = restart
        failed.clear()
        LimeLog.info("EasyTier without VPN: forwarding ${plan.forwarded.size} host(s)")
    }

    fun deactivate() = synchronized(lock) {
        active = null
        restart = null
    }

    /** [config] plus the port forwards for the saved hosts in the network's subnet. */
    fun plan(context: Context, config: String): Plan {
        val db = ComputerDatabaseManager(context)
        val hosts = try {
            db.getAllComputers()
        } finally {
            db.close()
        }
        return plan(config, hosts.flatMap(::addressesOf).toSet())
    }

    internal fun plan(config: String, hostAddresses: Set<ComputerDetails.AddressTuple>): Plan {
        val inNetwork = hostAddresses.filter { inNetwork(config, it) && it.port in 6..65514 }.toSet()
        // Each host IP once, with every HTTP port it is known on.
        val ports = sortedMapOf<String, MutableSet<Int>>()
        for (tuple in inNetwork) ports.getOrPut(tuple.address) { sortedSetOf() }.add(tuple.port)

        val forwarded = LinkedHashMap<String, String>()
        val text = StringBuilder(config.trimEnd()).append('\n')
        for ((address, httpPorts) in ports) {
            val octets = address.split('.')
            val loopback = LOOPBACK_PREFIX + octets[2] + "." + octets[3]
            // Subnets wider than /16 can map two hosts to one loopback address: forward the first only.
            if (loopback in forwarded.values) {
                LimeLog.warning("EasyTier without VPN: $address shares $loopback with another host, not forwarded")
                continue
            }
            forwarded[address] = loopback
            for (httpPort in httpPorts) {
                for ((protocol, offsets) in listOf("tcp" to TCP_OFFSETS, "udp" to UDP_OFFSETS)) {
                    for (offset in offsets) {
                        val port = httpPort + offset
                        text.append("\n[[port_forward]]\n")
                            .append("proto = \"").append(protocol).append("\"\n")
                            .append("bind_addr = \"").append(loopback).append(':').append(port).append("\"\n")
                            .append("dst_addr = \"").append(address).append(':').append(port).append("\"\n")
                    }
                }
            }
        }
        return Plan(config, inNetwork, text.toString(), forwarded)
    }

    /** Whether [address] is another node's IPv4 in the subnet of the network's own address. */
    private fun inNetwork(config: String, address: ComputerDetails.AddressTuple): Boolean {
        val match = ipv4Line.find(config) ?: return false
        val own = ipv4ToInt(match.groupValues[1]) ?: return false
        val prefix = match.groupValues[2].toIntOrNull() ?: 24
        if (prefix !in 8..30) return false
        val mask = -1 shl (32 - prefix)
        val ip = ipv4ToInt(address.address) ?: return false
        return ip and mask == own and mask && ip != own
    }

    private fun addressesOf(host: ComputerDetails): List<ComputerDetails.AddressTuple> =
        listOfNotNull(host.localAddress, host.remoteAddress, host.manualAddress, host.ipv6Address, host.activeAddress) +
            host.savedRoutes.map { it.endpoint.asTuple() }

    private fun ipv4ToInt(address: String): Int? {
        val parts = address.split('.')
        if (parts.size != 4) return null
        var value = 0
        for (part in parts) {
            val octet = part.toIntOrNull() ?: return null
            if (octet !in 0..255 || part.length > 3) return null
            value = (value shl 8) or octet
        }
        return value
    }
}
