package com.lenid.zoh.dex

import java.net.InetAddress
import org.junit.Assert.assertEquals
import org.junit.Test

class DexPeerTest {
    private val sourceMac = "AA:01:02:03:04:05"
    private val phone = InetAddress.getByName("192.168.49.1")
    private val car = InetAddress.getByName("192.168.49.27")
    private val source = DexGroupMember(sourceMac, 7250, null)
    private val groupNic = listOf(DexInterfaceAddress(car, 24))

    @Test fun phoneOwnsGroupOnAndroid11() {
        val result = resolveDexEndpoint(false, phone, false, listOf(source), emptyMap(), groupNic)
        assertEquals(DexEndpoint.Found(DexPeer(phone, 7250, car)), result)
    }

    @Test fun phoneIsAClientOnNewerAndroid() {
        val result = resolveDexEndpoint(true, car, true, listOf(source.copy(clientIp = phone)), emptyMap(), groupNic)
        assertEquals(DexEndpoint.Found(DexPeer(phone, 7250, car)), result)
    }

    @Test fun missingClientAddressNeverFallsBackToGroupOwner() {
        assertEquals(DexEndpoint.NoClientAddressApi, resolveDexEndpoint(true, car, false, listOf(source), emptyMap(), groupNic))
        assertEquals(DexEndpoint.IpPending, resolveDexEndpoint(true, car, true, listOf(source), emptyMap(), groupNic))
    }

    @Test fun discoveryOnlyCompletesMissingWfdDetailsForIdenticalGroupMember() {
        val member = source.copy(sourcePort = null)
        val expected = DexEndpoint.Found(DexPeer(phone, 7236, car))
        assertEquals(expected, resolveDexEndpoint(false, phone, false, listOf(member), mapOf(sourceMac.lowercase() to 7236), groupNic))
        assertEquals(DexEndpoint.NoSource, resolveDexEndpoint(false, phone, false, listOf(member), mapOf("aa:01:02:03:04:06" to 7236), groupNic))
        assertEquals(DexEndpoint.NoSource, resolveDexEndpoint(false, phone, false, listOf(source.copy(sourcePort = 0)), mapOf(sourceMac.lowercase() to 7236), groupNic))
    }

    @Test fun redactedIdentityAndUnknownPortCannotMatch() {
        for (mac in listOf("00:00:00:00:00:00", "02:00:00:00:00:00", "", null)) {
            assertEquals(DexEndpoint.NoSource, resolveDexEndpoint(false, phone, false, listOf(source.copy(deviceAddress = mac)), emptyMap(), groupNic))
        }
        assertEquals(DexEndpoint.NoSource, resolveDexEndpoint(false, phone, false, listOf(source.copy(sourcePort = 65536)), emptyMap(), groupNic))
    }

    @Test fun ambiguousSourcesRequireSelection() {
        val members = listOf(source, source.copy(deviceAddress = "aa:01:02:03:04:06"))
        assertEquals(DexEndpoint.MultipleSources, resolveDexEndpoint(true, car, true, members, emptyMap(), groupNic))
    }

    @Test fun addressMustBelongToWifiDirectInterfaceAndMustNotPointToUs() {
        for (remote in listOf(car, InetAddress.getByName("192.168.1.1"), InetAddress.getByName("127.0.0.1"))) {
            assertEquals(DexEndpoint.IpPending, resolveDexEndpoint(false, remote, false, listOf(source), emptyMap(), groupNic))
        }
        assertEquals(DexEndpoint.IpPending, resolveDexEndpoint(false, phone, false, listOf(source), emptyMap(), emptyList()))
    }
}
