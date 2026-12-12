package org.adaway.vpn

import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.content.Context.ACTIVITY_SERVICE
import android.content.Context.CONNECTIVITY_SERVICE
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.NetworkCapabilities.TRANSPORT_VPN
import android.os.Build
import org.adaway.broadcast.Command.START
import org.adaway.broadcast.Command.STOP
import org.adaway.helper.PreferenceHelper
import org.adaway.vpn.VpnStatus.RUNNING
import timber.log.Timber

/**
 * Controls the AdAway VPN service.
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
object VpnServiceControls {
    internal const val RECONFIGURE_ONLY = "org.adaway.vpn.RECONFIGURE_ONLY"
    /** Alias for [isTunnelEstablished], not a service-process liveness check. */
    @JvmStatic
    fun isRunning(context: Context): Boolean = isTunnelEstablished(context)

    /** Require both the worker's post-establish [RUNNING] status and an AdAway VPN network. */
    @JvmStatic
    fun isTunnelEstablished(context: Context): Boolean {
        val networkVpnCapability = checkAdAwayNetworkVpnCapability(context)
        val status = PreferenceHelper.getVpnServiceStatus(context)
        // Connectivity and the service publish independently. A missing network in
        // this snapshot must not erase the worker's post-establishment state.
        return status == RUNNING && networkVpnCapability
    }

    @JvmStatic
    fun isStarted(context: Context): Boolean = PreferenceHelper.getVpnServiceStatus(context).isStarted

    /** Passive Home switch state, including a live service still waiting for a tunnel. */
    @JvmStatic
    fun isEnabled(context: Context): Boolean {
        val status = PreferenceHelper.getVpnServiceStatus(context)
        if (status == RUNNING) {
            return checkAdAwayNetworkVpnCapability(context) || isVpnServiceRunning(context)
        }
        return status.isStarted && status != VpnStatus.STOPPING && isVpnServiceRunning(context)
    }

    @JvmStatic
    @JvmName("isVpnServiceRunning")
    internal fun isVpnServiceRunning(context: Context): Boolean = findRunningVpnService(context) != null

    @JvmStatic
    @Suppress("DEPRECATION")
    private fun findRunningVpnService(context: Context): ActivityManager.RunningServiceInfo? {
        val manager = context.getSystemService(ACTIVITY_SERVICE) as ActivityManager? ?: return null
        val component = ComponentName(context, VpnService::class.java)
        return manager.getRunningServices(Int.MAX_VALUE).firstOrNull { service ->
            component == service.service && service.pid > 0 && service.restarting == 0L
        }
    }

    /** A successful start request does not guarantee that the tunnel is established. */
    @JvmStatic
    fun start(context: Context): Boolean {
        Timber.d("VpnServiceControls.start() called")
        if (isRunning(context)) {
            Timber.d("VPN already running")
            return true
        }
        return launchVpn(context)
    }

    /** Replace the worker directly: a STOP/START pair can lose START while the old tunnel is up. */
    @JvmStatic
    fun restart(context: Context): Boolean {
        val update = Intent(context, VpnService::class.java).putExtra(RECONFIGURE_ONLY, true)
        return launchVpn(context, update)
    }

    @JvmStatic
    internal fun launchVpn(context: Context, backgroundRequest: Intent? = null): Boolean {
        val intent = backgroundRequest ?: Intent(context, VpnService::class.java)
        START.appendToIntent(intent)
        return try {
            Timber.d("Attempting to launch service intent")
            val component = context.startForegroundService(intent)
            val started = component != null
            Timber.d("Service launch result: %s", component)
            if (started && backgroundRequest == null) VpnServiceHeartbeat.start(context)
            started
        } catch (e: Exception) {
            Timber.d(e, "Failed to start service with exception")
            false
        }
    }

    @JvmStatic
    fun stop(context: Context) {
        val intent = Intent(context, VpnService::class.java)
        STOP.appendToIntent(intent)
        checkNotNull(context.startService(intent)) { "Android did not accept the VPN stop request." }
        VpnServiceHeartbeat.stop(context)
    }

    /** Automatic starts must not compete with a VPN the user has chosen since. */
    @Suppress("DEPRECATION")
    internal fun noActiveVpn(context: Context): Boolean = try {
        val manager = context.getSystemService(CONNECTIVITY_SERVICE) as? ConnectivityManager
        manager != null && noActiveVpn {
            manager.allNetworks.asSequence().map { manager.getNetworkCapabilities(it)?.hasTransport(TRANSPORT_VPN) }
        }
    } catch (_: SecurityException) {
        false
    } catch (_: IllegalStateException) {
        false
    }

    internal fun noActiveVpn(readVpnTransports: () -> Sequence<Boolean?>): Boolean {
        // A secondary network can disappear between enumeration and capability lookup.
        // Re-enumerate once, but never retry past a known VPN or assume unknown means clear.
        repeat(2) {
            var incomplete = false
            for (vpn in readVpnTransports()) {
                if (vpn == true) return false
                if (vpn == null) incomplete = true
            }
            if (!incomplete) return true
        }
        return false
    }

    @JvmStatic
    @Suppress("DEPRECATION")
    private fun checkAdAwayNetworkVpnCapability(context: Context): Boolean {
        val manager = context.getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager? ?: return false
        return manager.allNetworks.any { network ->
            val capabilities = manager.getNetworkCapabilities(network) ?: return@any false
            isAdAwayVpnNetwork(context, capabilities)
        }
    }

    @JvmStatic
    private fun isAdAwayVpnNetwork(context: Context, networkCapabilities: NetworkCapabilities): Boolean {
        if (!networkCapabilities.hasTransport(TRANSPORT_VPN)) return false
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            return findRunningVpnService(context)?.foreground == true
        }
        return networkCapabilities.ownerUid == context.applicationInfo.uid
    }
}
