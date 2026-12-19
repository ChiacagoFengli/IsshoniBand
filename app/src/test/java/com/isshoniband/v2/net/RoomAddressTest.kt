package com.isshoniband.v2.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RoomAddressTest {
    @Test fun preferCurrentWifiAndKeepAlternativeWithoutDuplicates() {
        val active = "192.168.1.46"
        val hotspot = "192.168.43.1"
        assertEquals(listOf(active, hotspot), orderedAddresses(listOf(active), listOf(hotspot, active), listOf(hotspot)))
        assertEquals(emptyList<String>(), orderedAddresses(emptyList(), emptyList(), listOf("")))
    }

    @Test
    fun 直接粘贴备用端口和只填IP都能用() {
        assertEquals(RoomAddress("192.168.1.2", 9097), RoomAddress.parse(" 192.168.1.2:9097\n"))
        assertEquals(RoomAddress("192.168.1.2", 9090), RoomAddress.parse("192.168.1.2"))
        assertEquals(RoomAddress("192.168.1.2", 9091), RoomAddress.parse("192.168.1.2：9091"))
    }

    @Test
    fun 无效端口不会悄悄换成默认端口() {
        for (bad in listOf("", ":9090", "host:", "host:-1", "host:65536", "ip:0", "ip:x", "host:1:2")) {
            assertNull(bad, RoomAddress.parse(bad))
        }
    }
}
