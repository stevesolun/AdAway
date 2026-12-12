package org.adaway.vpn.worker

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.app.PendingIntent.FLAG_IMMUTABLE
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo.FLAG_SYSTEM
import android.content.pm.PackageManager
import android.net.Network
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.system.OsConstants.AF_INET
import android.system.OsConstants.AF_INET6
import org.adaway.helper.PreferenceHelper
import org.adaway.ui.home.HomeActivity
import org.adaway.vpn.dns.DnsServerMapper
import timber.log.Timber
import java.io.Closeable
import java.util.concurrent.locks.ReentrantLock

/**
 * Establishes a new VPN interface.
 *
 * @author Bruce BUJON
 */
object VpnBuilder {
    private val establishmentLock = ReentrantLock()

    /** Use the same upstream network as the worker's bound DNS and watchdog sockets. */
    @JvmStatic
    @JvmOverloads
    @Throws(InterruptedException::class)
    fun establish(
        service: VpnService,
        dnsServerMapper: DnsServerMapper,
        upstreamNetwork: Network?,
        isActive: () -> Boolean = { !Thread.currentThread().isInterrupted },
    ): ParcelFileDescriptor {
        Timber.d("Establishing VPN…")
        val builder = service.Builder()
        builder.setUnderlyingNetworks(arrayOf(upstreamNetwork!!))
        dnsServerMapper.configureVpn(service, builder)
        excludeApplicationsFromVpn(service) { packageName ->
            builder.addDisallowedApplication(packageName)
        }
        // By default, apps cannot use platform APIs to route around the VPN.
        if (PreferenceHelper.getVpnAllowAppBypass(service)) {
            builder.allowBypass()
        }
        builder.setBlocking(true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            builder.setMetered(false)
        }
        // Do not block an address family just because it has no DNS server.
        builder.allowFamily(AF_INET)
        builder.allowFamily(AF_INET6)
        // A slow, retired builder must not cancel its replacement's configuration intent.
        val configureIntent = PendingIntent.getActivity(
            service,
            1,
            Intent(service, HomeActivity::class.java),
            FLAG_IMMUTABLE,
        )
        builder.setSession("AdAway").setConfigureIntent(configureIntent)
        val pfd = establishIfActive(isActive) {
            builder.establish() ?: throw SecurityException("VPN consent was revoked before establishment.")
        }
        Timber.i("VPN established.")
        return pfd
    }

    // Android replaces the current tunnel on establish(). Only workers take this lock;
    // stop() can retire a worker even if its platform call cannot be interrupted.
    internal fun <T : Closeable> establishIfActive(isActive: () -> Boolean, openTunnel: () -> T): T {
        establishmentLock.lockInterruptibly()
        try {
            if (!isActive()) throw InterruptedException("VPN worker retired before establishment.")
            val tunnel = openTunnel()
            if (!isActive()) {
                tunnel.close()
                throw InterruptedException("VPN worker retired during establishment.")
            }
            return tunnel
        } finally {
            establishmentLock.unlock()
        }
    }

    @JvmStatic
    @JvmName("excludeApplicationsFromVpn")
    @SuppressLint("QueryPermissionsNeeded")
    @Suppress("DEPRECATION")
    internal fun excludeApplicationsFromVpn(
        context: Context,
        applicationExcluder: VpnApplicationExcluder,
    ) {
        val packageManager = context.packageManager
        val self = context.applicationInfo.packageName
        val excludedApps = PreferenceHelper.getVpnExcludedApps(context)
        val systemApps = PreferenceHelper.getVpnExcludedSystemApps(context)
        val browsers = if (systemApps == "allExceptBrowsers") {
            getWebBrowserPackageName(packageManager)
        } else {
            emptySet()
        }

        for (app in packageManager.getInstalledApplications(0)) {
            val packageName = app.packageName
            if (packageName == self) continue
            val excluded = if ((app.flags and FLAG_SYSTEM) != 0) {
                systemApps == "all" || (systemApps == "allExceptBrowsers" && packageName !in browsers)
            } else {
                packageName in excludedApps
            }
            if (excluded) {
                try {
                    applicationExcluder.addDisallowedApplication(packageName)
                } catch (e: PackageManager.NameNotFoundException) {
                    Timber.w(e, "Failed to exclude application %s from VPN.", packageName)
                }
            }
        }
    }

    internal fun interface VpnApplicationExcluder {
        @Throws(PackageManager.NameNotFoundException::class)
        fun addDisallowedApplication(packageName: String)
    }

    @Suppress("DEPRECATION")
    private fun getWebBrowserPackageName(packageManager: PackageManager): Set<String> {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://isabrowser.adaway.org/"))
        val packageNames = packageManager.queryIntentActivities(intent, 0)
            .mapTo(HashSet()) { it.activityInfo.packageName }
        packageNames.add("com.google.android.webview")
        packageNames.add("com.android.htmlviewer")
        packageNames.add("com.google.android.backuptransport")
        packageNames.add("com.google.android.gms")
        packageNames.add("com.google.android.gsf")
        return packageNames
    }
}
