package com.limelight.nvstream.http

import okhttp3.HttpUrl
import org.json.JSONArray
import org.json.JSONObject

/** A route is keyed by the original host and HTTP port, never by a DNS lookup. */
class RouteEndpoint(host: String, val httpPort: Int) {
    val host: String

    init {
        require(httpPort in 1..65535) { "Invalid HTTP port" }
        val raw = host.trim()
        val bracketed = raw.startsWith('[') && raw.endsWith(']')
        val literal = if (bracketed) raw.substring(1, raw.length - 1) else raw
        require(!bracketed || ':' in literal) { "Only IPv6 literals may be bracketed" }
        val base = literal.substringBefore('%')
        val scope = literal.substringAfter('%', "")
        if ('%' in literal) {
            require(':' in base && scope.isNotEmpty() && scope.all { it.isLetterOrDigit() || it in "_.-" }) {
                "Invalid IPv6 scope"
            }
        }
        val canonical = HttpUrl.Builder().scheme("http").host(base).build().host
        this.host = if (scope.isEmpty()) canonical else "$canonical%$scope"
    }

    fun asTuple() = ComputerDetails.AddressTuple(host, httpPort)

    override fun equals(other: Any?) = other is RouteEndpoint && host == other.host && httpPort == other.httpPort
    override fun hashCode() = 31 * host.hashCode() + httpPort
    override fun toString() = asTuple().toString()

    companion object {
        fun from(tuple: ComputerDetails.AddressTuple) = RouteEndpoint(tuple.address, tuple.port)
        internal fun fromLegacy(tuple: ComputerDetails.AddressTuple?) =
            tuple?.let { runCatching { from(it) }.getOrNull() }
    }
}

enum class RouteSource { MANUAL, MDNS, LOCAL, REMOTE, STUN, IPV6, LAST_ACTIVE }

data class HostRoute(
    val endpoint: RouteEndpoint,
    val label: String? = null,
    val httpsPort: Int = 0,
    val sources: Set<RouteSource> = emptySet()
) {
    internal fun withObservation(other: HostRoute) = copy(
        label = other.label ?: label,
        httpsPort = other.httpsPort.takeIf { it in 1..65535 } ?: httpsPort,
        sources = sources + other.sources
    )
}

internal fun mergeHostRoutes(first: List<HostRoute>, second: List<HostRoute>): List<HostRoute> {
    val routes = LinkedHashMap<RouteEndpoint, HostRoute>()
    for (route in first + second) {
        routes[route.endpoint] = routes[route.endpoint]?.withObservation(route) ?: route
    }
    return routes.values.toList()
}

/** Shared by the host database and the pairing backup, including its normalization pass. */
internal object HostRouteJson {
    const val ROUTES = "routes"
    const val PREFERRED = "preferredRoute"
    const val UPDATED_AT = "routeSettingsUpdatedAt"

    private fun encodeEndpoint(endpoint: RouteEndpoint) = JSONObject()
        .put("address", endpoint.host)
        .put("port", endpoint.httpPort)

    private fun decodeEndpoint(obj: JSONObject?): RouteEndpoint? {
        val host = obj?.optString("address")?.takeIf { it.isNotBlank() } ?: return null
        return runCatching { RouteEndpoint(host, obj.optInt("port")) }.getOrNull()
    }

    fun routes(json: JSONObject): List<HostRoute> {
        val array = json.optJSONArray(ROUTES) ?: return emptyList()
        val routes = mutableListOf<HostRoute>()
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val endpoint = decodeEndpoint(item) ?: continue
            val sources = mutableSetOf<RouteSource>()
            item.optJSONArray("sources")?.let { encoded ->
                for (j in 0 until encoded.length()) {
                    RouteSource.entries.find { it.name == encoded.optString(j) }?.let(sources::add)
                }
            }
            val label = item.optString("label").takeIf { !item.isNull("label") && it.isNotBlank() }
            routes.add(HostRoute(endpoint, label, item.optInt("httpsPort").takeIf { it in 1..65535 } ?: 0, sources))
        }
        return mergeHostRoutes(emptyList(), routes)
    }

    fun preferred(json: JSONObject) = decodeEndpoint(json.optJSONObject(PREFERRED))

    fun write(json: JSONObject, routes: List<HostRoute>, preferred: RouteEndpoint?) {
        val array = JSONArray()
        for (route in routes.sortedWith(compareBy({ it.endpoint.host }, { it.endpoint.httpPort }))) {
            val item = encodeEndpoint(route.endpoint)
            route.label?.let { item.put("label", it) }
            if (route.httpsPort in 1..65535) item.put("httpsPort", route.httpsPort)
            item.put("sources", JSONArray(route.sources.map { it.name }.sorted()))
            array.put(item)
        }
        json.put(ROUTES, array)
        json.put(PREFERRED, preferred?.let(::encodeEndpoint) ?: JSONObject.NULL)
    }
}
