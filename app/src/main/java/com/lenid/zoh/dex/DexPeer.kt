package com.lenid.zoh.dex

import java.net.Inet4Address
import java.net.InetAddress

internal data class DexPeer(val address: InetAddress, val port: Int, val localAddress: InetAddress)

internal data class DexGroupMember(
    val deviceAddress: String?,
    // null means the group entry lacks WFD information. Zero means it is explicitly not a usable source.
    val sourcePort: Int?,
    val clientIp: InetAddress?
)

internal data class DexInterfaceAddress(val address: InetAddress, val prefixLength: Int)

internal sealed class DexEndpoint {
    object NoSource : DexEndpoint()
    object MultipleSources : DexEndpoint()
    object NoClientAddressApi : DexEndpoint()
    object IpPending : DexEndpoint()
    data class Found(val peer: DexPeer) : DexEndpoint()
}

/** Only members of the current group can supply the remote endpoint. A discovery result on its own cannot. */
internal fun resolveDexEndpoint(
    localIsGroupOwner: Boolean,
    ownerIp: InetAddress?,
    hasClientAddressApi: Boolean,
    groupMembers: List<DexGroupMember>,
    discoveredSources: Map<String, Int>,
    interfaceAddresses: List<DexInterfaceAddress>
): DexEndpoint {
    val sources = groupMembers.mapNotNull { member ->
        val deviceAddress = member.deviceAddress?.lowercase() ?: return@mapNotNull null
        if (deviceAddress == "02:00:00:00:00:00" || deviceAddress == "00:00:00:00:00:00" || deviceAddress.isBlank()) return@mapNotNull null
        val port = member.sourcePort ?: discoveredSources[deviceAddress] ?: return@mapNotNull null
        if (port !in 1..65535) return@mapNotNull null
        member to port
    }
    if (sources.isEmpty()) return DexEndpoint.NoSource
    if (sources.size != 1) return DexEndpoint.MultipleSources
    val (source, port) = sources.single()
    if (localIsGroupOwner && !hasClientAddressApi) return DexEndpoint.NoClientAddressApi
    val remote = (if (localIsGroupOwner) source.clientIp else ownerIp) as? Inet4Address ?: return DexEndpoint.IpPending
    if (remote.isAnyLocalAddress || remote.isLoopbackAddress || remote.isMulticastAddress) return DexEndpoint.IpPending
    val local = interfaceAddresses.firstOrNull { (ip, prefix) ->
        ip is Inet4Address && ip != remote && !ip.isLoopbackAddress && !ip.isAnyLocalAddress &&
            prefix in 1..32 && sameSubnet(ip.address, remote.address, prefix)
    } ?: return DexEndpoint.IpPending
    return DexEndpoint.Found(DexPeer(remote, port, local.address))
}

private fun sameSubnet(local: ByteArray, remote: ByteArray, prefix: Int): Boolean {
    for (i in local.indices) {
        val bits = (prefix - i * 8).coerceIn(0, 8)
        val mask = (0xff shl (8 - bits)) and 0xff
        if ((local[i].toInt() and mask) != (remote[i].toInt() and mask)) return false
    }
    return true
}
