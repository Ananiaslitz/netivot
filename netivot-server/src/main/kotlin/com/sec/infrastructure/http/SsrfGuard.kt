package com.sec.infrastructure.http

import java.net.InetAddress
import java.net.URI

/**
 * Validates outbound webhook URLs against Server-Side Request Forgery (SSRF) vectors.
 */
object SsrfGuard {
    fun validateWebhookUrl(rawUrl: String, allowPrivateUrls: Boolean = false): URI {
        val uri = runCatching { URI(rawUrl.trim()) }.getOrElse {
            throw IllegalArgumentException("Invalid webhook URL: $rawUrl")
        }
        val scheme = uri.scheme?.lowercase()
        require(scheme == "http" || scheme == "https") {
            "Webhook URL must use http or https scheme"
        }
        val host = uri.host?.takeIf { it.isNotBlank() }
            ?: throw IllegalArgumentException("Webhook URL must include a valid host")

        if (!allowPrivateUrls) {
            val lowerHost = host.lowercase()
            require(lowerHost != "localhost" && !lowerHost.endsWith(".local") && !lowerHost.endsWith(".internal")) {
                "SSRF blocked: private/local hostname '$host' is not allowed"
            }
            val addresses = runCatching { InetAddress.getAllByName(host) }.getOrElse {
                throw IllegalArgumentException("Unable to resolve webhook host '$host': ${it.message}")
            }
            for (addr in addresses) {
                require(!isRestrictedAddress(addr)) {
                    "SSRF blocked: resolved IP '${addr.hostAddress}' for host '$host' is in a restricted range"
                }
            }
        }
        return uri
    }

    fun isRestrictedAddress(addr: InetAddress): Boolean {
        if (addr.isAnyLocalAddress ||
            addr.isLoopbackAddress ||
            addr.isLinkLocalAddress ||
            addr.isSiteLocalAddress ||
            addr.isMulticastAddress
        ) {
            return true
        }
        val bytes = addr.address
        if (bytes.size == 4) {
            val b0 = bytes[0].toInt() and 0xFF
            val b1 = bytes[1].toInt() and 0xFF
            // 100.64.0.0/10 (CGNAT) and 169.254.0.0/16 (cloud metadata)
            if (b0 == 100 && b1 in 64..127) return true
            if (b0 == 169 && b1 == 254) return true
            if (b0 == 0) return true
        }
        return false
    }
}
