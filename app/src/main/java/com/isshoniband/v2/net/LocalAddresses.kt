package com.isshoniband.v2.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.net.Inet4Address
import java.net.NetworkInterface

internal fun orderedAddresses(primary: List<String>, networks: List<String>, local: List<String>) =
    (primary + networks + local).filter { it.isNotBlank() }.distinct()

/** 只展示本机可用的无线/有线局域网地址。热点接口不一定有 Network。 */
internal fun localAddresses(context: Context): Flow<List<String>> {
    val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    val addresses = mutableMapOf<Network, List<String>>()
    return callbackFlow<Unit> {
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onLinkPropertiesChanged(network: Network, props: LinkProperties) {
                val ips = props.linkAddresses.map { it.address }
                    .filterIsInstance<Inet4Address>().filterNot { it.isLoopbackAddress || it.isLinkLocalAddress }
                    .mapNotNull { it.hostAddress }
                synchronized(addresses) { addresses[network] = ips }
                trySend(Unit)
            }
            override fun onLost(network: Network) {
                synchronized(addresses) { addresses.remove(network) }
                trySend(Unit)
            }
        }
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        val registered = runCatching { manager.registerNetworkCallback(request, callback) }.isSuccess
        trySend(Unit)
        // 热点开启或关闭时，部分系统不发 Wi-Fi 网络回调。
        val poll = launch {
            while (true) {
                kotlinx.coroutines.delay(5000)
                trySend(Unit)
            }
        }
        awaitClose {
            poll.cancel()
            if (registered) runCatching { manager.unregisterNetworkCallback(callback) }
        }
    }.conflate().map {
        val active = runCatching { manager.activeNetwork }.getOrNull()
        val all = synchronized(addresses) { addresses.toMap() }
        val fallback = runCatching {
            NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback && it.name.matches(Regex("(wlan|wifi|swlan|ap|softap|eth|en|br)[a-z0-9_-]*")) }
                .flatMap { it.inetAddresses.toList() }.filterIsInstance<Inet4Address>()
                .filter { it.isSiteLocalAddress }.mapNotNull { it.hostAddress }
        }.getOrDefault(emptyList())
        orderedAddresses(all[active].orEmpty(), all.values.flatten(), fallback)
    }.distinctUntilChanged()
}
