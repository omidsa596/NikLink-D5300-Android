package com.niklink.d5300.wifi

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest

/**
 * در اندروید ۱۰ به بالا، وقتی گوشی به هات‌اسپات دوربین نیکون وصل می‌شود
 * چون اینترنت ندارد، سیستم عامل ممکن است ترافیک TCP را به دیتای موبایل بفرستد.
 * این کلاس شبکه وای‌فای فعال را بدون نیاز به اینترنت پیدا کرده و به سوکت PTP/IP متصل می‌کند.
 */
object NikonWifiBinder {

    fun findActiveWifiNetwork(context: Context): Network? {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val activeNetworks = cm.allNetworks
        return activeNetworks.firstOrNull { network ->
            val caps = cm.getNetworkCapabilities(network) ?: return@firstOrNull false
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
        }
    }

    fun requestWifiNetwork(
        context: Context,
        onAvailable: (Network) -> Unit,
        onUnavailable: () -> Unit,
    ): ConnectivityManager.NetworkCallback {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()

        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                onAvailable(network)
            }

            override fun onUnavailable() {
                onUnavailable()
            }
        }
        cm.requestNetwork(request, callback, 8000)
        return callback
    }
}
