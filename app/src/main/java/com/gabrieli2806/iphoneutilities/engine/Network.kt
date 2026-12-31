package com.gabrieli2806.iphoneutilities.engine

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import androidx.core.content.ContextCompat
import java.net.Inet4Address
import java.net.InetAddress
import java.util.concurrent.Executors
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

/** Finds the iPhones that a computer turned "use it without the cable" on for: they announce themselves on the network. */
class Network(private val context: Context) {
    private val nsd = context.getSystemService(NsdManager::class.java)

    /** Their addresses, IPv4 first. Looks for as long as it is collected. */
    val hosts: Flow<List<String>> = callbackFlow {
        val found = sortedMapOf<String, List<String>>()
        val pool = Executors.newSingleThreadExecutor()
        val watching = mutableMapOf<String, NsdManager.ServiceInfoCallback>()

        fun put(name: String, addresses: List<InetAddress>): Unit = synchronized(found) {
            // One of the link itself needs the name of the interface too, which the bridge does not get.
            found[name] = addresses.filterNot { it.isLinkLocalAddress }.sortedBy { it !is Inet4Address }.mapNotNull { it.hostAddress?.substringBefore('%') }
            trySend(found.values.flatten().distinct())
            Unit
        }

        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(type: String) = Unit
            override fun onDiscoveryStopped(type: String) = Unit
            override fun onStartDiscoveryFailed(type: String, error: Int) { close() }
            override fun onStopDiscoveryFailed(type: String, error: Int) = Unit
            override fun onServiceLost(info: NsdServiceInfo) { synchronized(found) { found.remove(info.serviceName); trySend(found.values.flatten().distinct()) } }
            override fun onServiceFound(info: NsdServiceInfo) {
                if (Build.VERSION.SDK_INT >= 34) {
                    val callback = object : NsdManager.ServiceInfoCallback {
                        override fun onServiceInfoCallbackRegistrationFailed(error: Int) = Unit
                        override fun onServiceInfoCallbackUnregistered() = Unit
                        override fun onServiceLost() = Unit
                        override fun onServiceUpdated(info: NsdServiceInfo) = put(info.serviceName, info.hostAddresses)
                    }
                    synchronized(watching) { if (watching.putIfAbsent(info.serviceName, callback) != null) return }
                    nsd.registerServiceInfoCallback(info, pool, callback)
                } else @Suppress("DEPRECATION") nsd.resolveService(info, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(info: NsdServiceInfo, error: Int) = Unit
                    override fun onServiceResolved(info: NsdServiceInfo) = put(info.serviceName, listOfNotNull(info.host))
                })
            }
        }
        nsd.discoverServices("_apple-mobdev2._tcp", NsdManager.PROTOCOL_DNS_SD, listener)
        awaitClose {
            runCatching { nsd.stopServiceDiscovery(listener) }
            if (Build.VERSION.SDK_INT >= 34) synchronized(watching) { watching.values.forEach { runCatching { nsd.unregisterServiceInfoCallback(it) } } }
            pool.shutdown()
        }
    }
}

/** Android 17 asks the person before an app may talk to the local network. */
object LocalNetwork {
    const val PERMISSION = Manifest.permission.ACCESS_LOCAL_NETWORK

    fun blocked(context: Context) = Build.VERSION.SDK_INT >= 37 &&
        ContextCompat.checkSelfPermission(context, PERMISSION) != PackageManager.PERMISSION_GRANTED
}
