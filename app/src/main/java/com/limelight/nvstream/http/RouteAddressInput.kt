package com.limelight.nvstream.http

/** Bare IPv6 is always a complete host. Use brackets or the separate field to specify its port. */
internal fun parseRouteAddress(input: String, separatePort: String = ""): RouteEndpoint? {
    val value = input.trim()
    if (value.isEmpty() || value.any { it.isWhitespace() || it in "/\\@?#" }) return null
    val host: String
    val inlinePort: String?
    when {
        value.startsWith('[') -> {
            val end = value.indexOf(']')
            if (end < 0) return null
            host = value.substring(0, end + 1)
            val rest = value.substring(end + 1)
            if (rest.isNotEmpty() && !rest.startsWith(':')) return null
            inlinePort = rest.takeIf { it.isNotEmpty() }?.substring(1)
        }
        value.count { it == ':' } == 1 -> {
            host = value.substringBefore(':')
            inlinePort = value.substringAfter(':')
        }
        else -> {
            host = value
            inlinePort = null
        }
    }
    val portField = separatePort.trim().takeIf { it.isNotEmpty() }
    if (inlinePort != null && portField != null) return null
    val portText = inlinePort ?: portField
    val port = if (portText == null) NvHTTP.DEFAULT_HTTP_PORT else {
        if (portText.isEmpty() || portText.any { it !in '0'..'9' }) return null
        portText.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
    }
    // OkHttp cannot use an IPv6 zone identifier in the URL sent to the host.
    if (host.isEmpty() || '%' in host) return null
    val endpoint = runCatching { RouteEndpoint(host, port) }.getOrNull() ?: return null
    if (':' !in endpoint.host) {
        val labels = endpoint.host.removeSuffix(".").split('.')
        if (endpoint.host.removeSuffix(".").length > 253 || labels.any { label ->
                label.length !in 1..63 || label.first() == '-' || label.last() == '-' ||
                    label.any { !it.isLetterOrDigit() && it != '-' && it != '_' }
            }) return null
        if (labels.size > 1 && labels.all { it.all(Char::isDigit) } &&
            (labels.size != 4 || labels.any { it.toIntOrNull() !in 0..255 })) return null
    }
    return endpoint
}
