package de.kleinabersmart.earloft.core.data.share

import java.net.Inet6Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.SocketException

/** The IPv6 networks this device is in itself, for [ShareLinks.leadsToHomeNetwork]. */
object OwnNetwork {

    /** Whether the IPv6 address [ip] (as text, without a lookup) is in the same network as this device. */
    fun contains(ip: String): Boolean {
        val address = (if (':' in ip) InetAddress.getByName(ip) else null) as? Inet6Address ?: return false
        return try {
            NetworkInterface.getNetworkInterfaces()?.asSequence().orEmpty()
                // Mobile data and VPNs are point-to-point: nothing of the home network is in there.
                .filter { it.isUp && !it.isLoopback && !it.isPointToPoint }
                .flatMap { it.interfaceAddresses }
                .any { own -> own.address is Inet6Address && samePrefix(address.address, own.address.address, own.networkPrefixLength.toInt()) }
        } catch (_: SocketException) {
            false
        }
    }

    /** Whether the first [prefixLength] bits are equal; an address without a network (0) matches nothing. */
    internal fun samePrefix(a: ByteArray, b: ByteArray, prefixLength: Int): Boolean {
        if (a.size != b.size || prefixLength !in 1..a.size * 8) return false
        return (0 until prefixLength).all { bit ->
            val mask = 0x80 shr (bit % 8)
            (a[bit / 8].toInt() and mask) == (b[bit / 8].toInt() and mask)
        }
    }
}
