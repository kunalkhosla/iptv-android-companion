package com.khouch.core.playback

import com.khouch.core.playback.TrailerPlayMode.ALWAYS
import com.khouch.core.playback.TrailerPlayMode.OFF
import com.khouch.core.playback.TrailerPlayMode.WIFI_ONLY
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TrailerNetworkPolicyTest {
    private val wifi = TrailerNetwork(wifi = true, metered = false)
    private val ethernet = TrailerNetwork(ethernet = true, metered = false)
    private val hotspot = TrailerNetwork(wifi = true, metered = true)
    private val cell = TrailerNetwork(cellular = true, metered = true)
    private val vpnOverWifi = TrailerNetwork(vpn = true, wifi = true, metered = true)
    private val vpnOverCell = TrailerNetwork(vpn = true, cellular = true, metered = true)
    private val vpnBare = TrailerNetwork(vpn = true, metered = true)

    private fun wifiOnly(active: TrailerNetwork?, vararg all: TrailerNetwork, saver: Boolean = false) =
        TrailerNetworkPolicy.allows(WIFI_ONLY, saver, active, all.toList())

    @Test fun plainNetworks() {
        assertTrue(wifiOnly(wifi))
        assertTrue(wifiOnly(ethernet))
        assertFalse(wifiOnly(hotspot))
        assertFalse(wifiOnly(cell, cell, wifi))
        assertFalse(wifiOnly(null))
    }

    @Test fun meteredVpnOverWifiOrEthernetCountsAsWifi() {
        assertTrue(wifiOnly(vpnOverWifi, vpnOverWifi, wifi))
        assertTrue(wifiOnly(vpnBare, vpnBare, wifi))
        assertTrue(wifiOnly(vpnBare, vpnBare, ethernet, cell))
    }

    @Test fun vpnOnCellularNeverCounts() {
        assertFalse(wifiOnly(vpnOverCell, vpnOverCell, cell))
        // A Wi-Fi network is up, but the VPN says it runs over cellular.
        assertFalse(wifiOnly(vpnOverCell, vpnOverCell, cell, wifi))
        assertFalse(wifiOnly(TrailerNetwork(vpn = true, wifi = true, cellular = true), wifi, cell))
        assertFalse(wifiOnly(vpnBare, vpnBare, cell))
        assertFalse(wifiOnly(vpnBare, vpnBare))
        // Not metered by its own flag, still over cellular.
        assertFalse(wifiOnly(vpnOverCell.copy(metered = false), cell))
    }

    @Test fun unusableUnderlyingWifiDoesNotCount() {
        assertFalse(wifiOnly(vpnBare, wifi.copy(validated = false), cell))
        assertFalse(wifiOnly(vpnBare, wifi.copy(internet = false), cell))
        assertFalse(wifiOnly(vpnOverWifi, hotspot))
        // The VPN's own entry in the list is not evidence of Wi-Fi.
        assertFalse(wifiOnly(vpnOverWifi, vpnOverWifi.copy(metered = false), cell))
    }

    @Test fun dataSaverBlocksWifiOnly() {
        assertFalse(wifiOnly(wifi, saver = true))
        assertFalse(wifiOnly(vpnOverWifi, wifi, saver = true))
    }

    @Test fun alwaysAndOff() {
        assertTrue(TrailerNetworkPolicy.allows(ALWAYS, true, cell))
        assertTrue(TrailerNetworkPolicy.allows(ALWAYS, false, vpnOverCell))
        assertFalse(TrailerNetworkPolicy.allows(OFF, false, wifi))
    }

    @Test fun storedValue() {
        assertEquals(WIFI_ONLY, TrailerPlayMode.of(null))
        assertEquals(WIFI_ONLY, TrailerPlayMode.of("junk"))
        TrailerPlayMode.entries.forEach { assertEquals(it, TrailerPlayMode.of(it.name)) }
    }
}
