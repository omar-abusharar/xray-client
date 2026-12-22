package com.oabsh.xrayclient

import org.json.JSONArray
import org.json.JSONObject

/**
 * A VLESS + Reality server profile.
 *
 * The server fields are empty by default; a profile is filled in from a redeemed code
 * or an imported link.
 *
 * MTU note: 1400, deliberately not Android's usual 1500. The path MTU on the link
 * in front of the server this was built for is ~1468, and the VLESS/TLS wrapper eats more on top. Too high
 * and handshakes succeed while bulk transfers stall — the exact failure that took a full
 * debugging session to find server-side.
 */
data class Profile(
    // NO credentials here. This APK is distributed to other people; anything baked in
    // as a default ships to everyone who downloads it. A profile only ever comes from
    // redeeming an access code or importing a link.
    val name: String = "",
    val address: String = "",
    val port: Int = 443,
    val uuid: String = "",
    val publicKey: String = "",
    val shortId: String = "",
    val serverName: String = "",
    val fingerprint: String = "chrome",
    val spiderX: String = "/",
    val mtu: Int = 1400,
    val dns: String = "8.8.8.8",
    /**
     * A private subnet behind the server to reach *through* the tunnel, e.g. the router's
     * admin page. Empty disables it.
     *
     * Private addresses normally go direct (so your own LAN keeps working). This carves
     * out one range and sends it to the server instead — which is what lets you manage
     * the remote router remotely.
     *
     * Caveat: if the network you're on uses the same range, your local devices become
     * unreachable while connected.
     */
    val remoteLan: String = ""
) {
    /** A profile is only usable once it has a server and a credential. */
    val isUsable: Boolean get() = address.isNotBlank() && uuid.isNotBlank()
}

/**
 * Generates the Xray-core JSON config.
 *
 * Shape validated with `xray -test` against the real Xray 26.7.11 binary. Field names for the
 * `tun` inbound come from Xray-core's `infra/conf/tun.go` (TunConfig) — note that `xray -test`
 * silently ignores unknown keys, so passing validation alone does NOT prove a field name is
 * real. Don't invent fields here; check the struct.
 */
object XrayConfig {

    /** Local address for the TUN interface. Must match VpnService.Builder.addAddress(). */
    const val TUN_ADDRESS = "10.10.14.1"
    const val TUN_PREFIX = 30

    fun build(p: Profile): String {
        val tunInbound = JSONObject().apply {
            put("protocol", "tun")
            put("tag", "tun-in")
            put("settings", JSONObject().apply {
                put("mtu", p.mtu)
                put("gateway", JSONArray().put("$TUN_ADDRESS/$TUN_PREFIX"))
                put("dns", JSONArray().put(p.dns))
            })
            // Needed so routing rules and Reality can see the real destination hostname
            put("sniffing", JSONObject().apply {
                put("enabled", true)
                put("destOverride", JSONArray().put("http").put("tls"))
            })
        }

        val realitySettings = JSONObject().apply {
            put("serverName", p.serverName)
            put("fingerprint", p.fingerprint)
            put("publicKey", p.publicKey)
            put("shortId", p.shortId)
            put("spiderX", p.spiderX)
        }

        val proxyOutbound = JSONObject().apply {
            put("protocol", "vless")
            put("tag", "proxy")
            put("settings", JSONObject().apply {
                put("vnext", JSONArray().put(JSONObject().apply {
                    put("address", p.address)
                    put("port", p.port)
                    put("users", JSONArray().put(JSONObject().apply {
                        put("id", p.uuid)
                        put("encryption", "none")
                    }))
                }))
            })
            put("streamSettings", JSONObject().apply {
                put("network", "tcp")
                put("security", "reality")
                put("realitySettings", realitySettings)
            })
        }

        val directOutbound = JSONObject().apply {
            put("protocol", "freedom")
            put("tag", "direct")
        }

        // Order matters — first match wins. The remote-LAN carve-out must come before
        // the blanket private-address rule, or it would never be reached.
        val rules = JSONArray()
        if (p.remoteLan.isNotBlank()) {
            rules.put(JSONObject().apply {
                put("type", "field")
                put("ip", JSONArray().put(p.remoteLan))
                put("outboundTag", "proxy")
            })
        }
        // Everything else private stays off the tunnel so the local network keeps working.
        rules.put(JSONObject().apply {
            put("type", "field")
            put("ip", JSONArray().put("geoip:private"))
            put("outboundTag", "direct")
        })

        val routing = JSONObject().apply {
            put("domainStrategy", "AsIs")
            put("rules", rules)
        }

        return JSONObject().apply {
            put("log", JSONObject().put("loglevel", "warning"))
            put("inbounds", JSONArray().put(tunInbound))
            put("outbounds", JSONArray().put(proxyOutbound).put(directOutbound))
            put("routing", routing)
        }.toString(2)
    }
}
