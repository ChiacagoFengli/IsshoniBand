package com.isshoniband.v2.net

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import java.util.concurrent.Executors

/** NSD 注册与发现（同一 WiFi 下的房间）。 */
class Discovery(context: Context, private val kind: String = SERVICE_TYPE) {

    private val nsd = context.applicationContext
        .getSystemService(Context.NSD_SERVICE) as NsdManager
    private val wifi = context.applicationContext
        .getSystemService(Context.WIFI_SERVICE) as WifiManager

    @Volatile private var registration: NsdManager.RegistrationListener? = null
    @Volatile private var discoveryListener: NsdManager.DiscoveryListener? = null
    private var multicastLock: WifiManager.MulticastLock? = null
    private val resolveExecutor = Executors.newSingleThreadExecutor()

    fun register(title: String, port: Int, owner: String = "", identity: String = java.util.UUID.randomUUID().toString(), onFailure: () -> Unit = {}) {
        unregister()
        val info = NsdServiceInfo().apply {
            // 显示名与服务标识分离，改名时的旧 onLost 不会移除同名或新注册的服务。
            this.serviceName = "isshoni-$identity"
            serviceType = kind
            setAttribute("label", RoomNames.label(title))
            if (owner.isNotBlank()) setAttribute("owner", RoomNames.label(owner))
            this.port = port
            setAttribute("app", APP_VERSION)
            setAttribute("ver", (if (kind == TRANSFER_TYPE) TRANSFER_VERSION else PROTOCOL_VERSION).toString())
        }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) {}
            override fun onRegistrationFailed(info: NsdServiceInfo, errorCode: Int) {
                if (registration === this) onFailure()
            }
            override fun onServiceUnregistered(info: NsdServiceInfo) {}
            override fun onUnregistrationFailed(info: NsdServiceInfo, errorCode: Int) {}
        }
        registration = listener
        try {
            nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
        } catch (_: Exception) {
            onFailure()
        }
    }

    fun unregister() {
        registration?.let {
            try {
                nsd.unregisterService(it)
            } catch (_: Exception) {
            }
        }
        registration = null
    }

    fun startDiscovery(
        onRoom: (DiscoveredRoom) -> Unit,
        onLost: (String) -> Unit,
        onFailure: () -> Unit = {}
    ) {
        stopDiscovery()
        acquireMulticastLock()

        val visible = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        val listener = object : NsdManager.DiscoveryListener {
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                if (discoveryListener === this) onFailure()
            }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onDiscoveryStarted(serviceType: String) {}
            override fun onDiscoveryStopped(serviceType: String) {}

            override fun onServiceFound(info: NsdServiceInfo) {
                if (discoveryListener !== this || info.serviceType.trimEnd('.') != kind.trimEnd('.')) return
                val owner = this
                visible.add(info.serviceName)
                runCatching {
                    resolveExecutor.execute {
                        if (discoveryListener === owner && info.serviceName in visible)
                            resolve(info) { if (discoveryListener === owner && it.serviceId in visible) onRoom(it) }
                    }
                }
            }

            override fun onServiceLost(info: NsdServiceInfo) {
                if (discoveryListener === this && visible.remove(info.serviceName)) onLost(info.serviceName)
            }
        }
        discoveryListener = listener
        try {
            nsd.discoverServices(kind.trimEnd('.'), NsdManager.PROTOCOL_DNS_SD, listener)
        } catch (_: Exception) {
            if (discoveryListener === listener) onFailure()
        }
    }

    private fun resolve(info: NsdServiceInfo, onRoom: (DiscoveredRoom) -> Unit) {
        try {
            val done = java.util.concurrent.CountDownLatch(1)
            nsd.resolveService(info, object : NsdManager.ResolveListener {
                override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) { done.countDown() }
                override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                    done.countDown()
                    val host = serviceInfo.host?.hostAddress ?: return
                    onRoom(
                        DiscoveredRoom(
                            name = serviceInfo.attributes["label"]?.toString(Charsets.UTF_8)?.let(RoomNames::label)
                                ?.ifBlank { null } ?: serviceInfo.serviceName,
                            serviceId = info.serviceName,
                            owner = RoomNames.label(serviceInfo.attributes["owner"]?.toString(Charsets.UTF_8).orEmpty()),
                            host = host,
                            port = serviceInfo.port,
                            ver = serviceInfo.attributes["ver"]?.toString(Charsets.UTF_8)?.toIntOrNull() ?: 0,
                            appVersion = serviceInfo.attributes["app"]?.toString(Charsets.UTF_8).orEmpty()
                        )
                    )
                }
            })
            // 旧版 Android 一次只能解析一台设备。等待回调后再取下一台。
            done.await(4, java.util.concurrent.TimeUnit.SECONDS)
        } catch (_: Exception) {
        }
    }

    fun stopDiscovery() {
        discoveryListener?.let {
            try {
                nsd.stopServiceDiscovery(it)
            } catch (_: Exception) {
            }
        }
        discoveryListener = null
        releaseMulticastLock()
    }

    private fun acquireMulticastLock() {
        try {
            if (multicastLock == null) {
                multicastLock = wifi.createMulticastLock("isshoni-discover").apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun releaseMulticastLock() {
        try {
            multicastLock?.release()
        } catch (_: Exception) {
        }
        multicastLock = null
    }

    fun release() {
        unregister()
        stopDiscovery()
        resolveExecutor.shutdownNow()
    }

    companion object {
        const val SERVICE_TYPE = "_isshoni._tcp."
        internal const val TRANSFER_TYPE = "_isshonifile._tcp."
    }
}
