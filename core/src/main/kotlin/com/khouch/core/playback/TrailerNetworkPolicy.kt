package com.khouch.core.playback

/** Settings "Play trailers" (phone background previews). Stored by name. */
enum class TrailerPlayMode(val label: String) {
    WIFI_ONLY("Wi-Fi only"),
    ALWAYS("Always"),
    OFF("Off");

    companion object {
        fun of(stored: String?): TrailerPlayMode = entries.firstOrNull { it.name == stored } ?: WIFI_ONLY
    }
}

/** What the policy needs to know about one Android network. */
data class TrailerNetwork(
    val vpn: Boolean = false,
    val wifi: Boolean = false,
    val ethernet: Boolean = false,
    val cellular: Boolean = false,
    val metered: Boolean = true,
    val internet: Boolean = true,
    val validated: Boolean = true,
)

object TrailerNetworkPolicy {
    /**
     * Whether a background trailer may start. [active] is the app's default
     * network, [all] every network the system lists (only read under a VPN).
     *
     * A VPN is metered by default whatever it runs over, so in Wi-Fi only its
     * own flag is ignored and the network underneath decides: the VPN must not
     * report cellular as a transport (it carries its underlying transports),
     * and a working, unmetered Wi-Fi / Ethernet network must be up. A VPN that
     * reports nothing underneath counts as Wi-Fi then too, because Android
     * routes over a working Wi-Fi / Ethernet ahead of cellular.
     */
    fun allows(
        mode: TrailerPlayMode,
        dataSaver: Boolean,
        active: TrailerNetwork?,
        all: List<TrailerNetwork> = emptyList(),
    ): Boolean = when (mode) {
        TrailerPlayMode.OFF -> false
        TrailerPlayMode.ALWAYS -> true
        TrailerPlayMode.WIFI_ONLY -> when {
            dataSaver || active == null -> false
            !active.vpn -> unmeteredLan(active)
            active.cellular -> false
            else -> all.any { !it.vpn && it.internet && it.validated && unmeteredLan(it) }
        }
    }

    private fun unmeteredLan(n: TrailerNetwork) = (n.wifi || n.ethernet) && !n.metered
}
