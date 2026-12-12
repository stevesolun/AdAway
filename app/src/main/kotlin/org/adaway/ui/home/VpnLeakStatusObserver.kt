package org.adaway.ui.home

import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Handler
import android.os.Looper
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import org.adaway.R
import org.adaway.util.Constants
import timber.log.Timber

/** Re-sample VPN state while the observing screen or Quick Settings tile is visible. */
class VpnLeakStatusObserver(context: Context, private val refresh: Runnable) :
    ConnectivityManager.NetworkCallback(),
    DefaultLifecycleObserver,
    SharedPreferences.OnSharedPreferenceChangeListener {

    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val preferences = context.getSharedPreferences(Constants.PREFS_NAME, Context.MODE_PRIVATE)
    private val statusKey = context.getString(R.string.pref_vpn_service_status_key)
    private val main = Handler(Looper.getMainLooper())
    private var started = false
    private var registered = false

    override fun onStart(owner: LifecycleOwner) = start()

    fun start() {
        if (started) return
        started = true
        preferences.registerOnSharedPreferenceChangeListener(this)
        val vpn = NetworkRequest.Builder()
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .addTransportType(NetworkCapabilities.TRANSPORT_VPN)
            .build()
        if (connectivity != null) {
            try {
                connectivity.registerNetworkCallback(vpn, this, main)
                registered = true
            } catch (exception: RuntimeException) {
                Timber.w(exception, "Cannot observe VPN network changes.")
            }
        }
        scheduleRefresh()
    }

    override fun onStop(owner: LifecycleOwner) = stop()

    fun stop() {
        if (!started) return
        started = false
        preferences.unregisterOnSharedPreferenceChangeListener(this)
        if (registered) {
            try {
                connectivity?.unregisterNetworkCallback(this)
            } catch (exception: RuntimeException) {
                Timber.w(exception, "Could not release VPN status observer.")
            }
            registered = false
        }
        main.removeCallbacks(refresh)
    }

    override fun onSharedPreferenceChanged(preferences: SharedPreferences?, key: String?) {
        if (key == null || statusKey == key) scheduleRefresh()
    }

    override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
        scheduleRefresh()
    }

    override fun onLost(network: Network) {
        scheduleRefresh()
    }

    private fun scheduleRefresh() {
        if (started) {
            main.removeCallbacks(refresh)
            main.post(refresh)
        }
    }
}
