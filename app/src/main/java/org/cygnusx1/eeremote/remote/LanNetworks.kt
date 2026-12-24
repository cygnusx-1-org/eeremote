package org.cygnusx1.eeremote.remote

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import java.io.IOException
import java.net.DatagramSocket
import java.net.NetworkInterface
import java.net.Socket
import java.net.SocketException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import org.cygnusx1.eeremote.protocol.FoundTv
import org.cygnusx1.eeremote.protocol.MdnsBrowser
import org.cygnusx1.eeremote.protocol.SocketMaker
import org.cygnusx1.eeremote.protocol.firetv.FireTvProtocol

/** The network the TV is in: Wi-Fi or Ethernet, whatever the phone uses for the internet. */
class LanNetworks(context: Context) : SocketMaker {
    private val connectivity = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager

    private data class Lan(val network: Network, val interfaceName: String)

    /** A socket that goes out over the local network, or the phone's usual way when there's none or a VPN takes everything. */
    override fun create(): Socket {
        val network = localNetwork() ?: return Socket()
        val socket = Socket()
        return try {
            network.bindSocket(socket)
            socket
        } catch (e: IOException) {
            socket.close()
            Socket()
        }
    }

    /** Whether the phone is in a local network, be it the TV's or not. */
    fun isInOne() = localNetwork() != null

    /** Whether Android keeps the app off the local network the phone is in, as it does with one that's in the background. */
    fun isKeptOff() = isInOne() && connectivity.activeNetwork == null

    // Asking once is what's needed for a socket. The replacement only tells about changes, later.
    @Suppress("DEPRECATION")
    private fun localNetwork(): Network? = connectivity.allNetworks.firstOrNull { network ->
        val capabilities = connectivity.getNetworkCapabilities(network)
        capabilities != null && capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) &&
            (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
    }

    /** The TVs in the local network, starting anew when the network changes. Searches for as long as it's collected. */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun tvs(): Flow<List<FoundTv>> = networks().distinctUntilChanged().flatMapLatest { lan ->
        flow {
            emit(emptyList())
            val networkInterface = lan?.let {
                try {
                    NetworkInterface.getByName(it.interfaceName)
                } catch (e: SocketException) {
                    null
                }
            } ?: awaitCancellation()
            // Without it many phones drop the answers, which go to everyone in the network, to save power
            val lock = wifi.createMulticastLock("eeremote")
            lock.acquire()
            try {
                emitAll(MdnsBrowser(networkInterface, isFireTv = ::isFireTv, bind = { bindIfAllowed(lan.network, it) }).browse())
            } finally {
                lock.release()
            }
        }
    }

    private suspend fun isFireTv(host: String) = FireTvProtocol.isFireTv(this, host)

    private fun bindIfAllowed(network: Network, socket: DatagramSocket) {
        try {
            network.bindSocket(socket)
        } catch (e: IOException) {
            // A VPN that takes everything. The search still goes out over the interface it names.
        }
    }

    private fun networks(): Flow<Lan?> = callbackFlow {
        val names = LinkedHashMap<Network, String>()
        fun update() {
            trySend(names.entries.firstOrNull()?.let { Lan(it.key, it.value) })
        }

        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                names[network] = linkProperties.interfaceName ?: return
                update()
            }

            override fun onLost(network: Network) {
                names -= network
                update()
            }
        }
        trySend(null)
        // The request's defaults ask for internet access, which a TV's network may not have
        val request = NetworkRequest.Builder()
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_TRUSTED)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
            .build()
        connectivity.registerNetworkCallback(request, callback)
        awaitClose { connectivity.unregisterNetworkCallback(callback) }
    }
}
