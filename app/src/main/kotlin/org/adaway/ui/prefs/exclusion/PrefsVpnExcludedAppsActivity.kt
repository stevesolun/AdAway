package org.adaway.ui.prefs.exclusion

import android.annotation.SuppressLint
import android.content.pm.ApplicationInfo
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import org.adaway.R
import org.adaway.databinding.VpnExcludedAppActivityBinding
import org.adaway.helper.PreferenceHelper
import org.adaway.helper.ThemeHelper

/**
 * Selects user applications to exclude from the VPN.
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
open class PrefsVpnExcludedAppsActivity : AppCompatActivity(), ExcludedAppController {
    private lateinit var userApplications: Array<UserApp>
    private lateinit var adapter: UserAppRecycleViewAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ThemeHelper.applyTheme(this)
        val binding = VpnExcludedAppActivityBinding.inflate(layoutInflater)
        setContentView(binding.root)
        supportActionBar?.apply {
            setDisplayShowTitleEnabled(true)
            setDisplayHomeAsUpEnabled(true)
        }

        binding.vpnExcludedAppList.setHasFixedSize(true)
        binding.vpnExcludedAppList.layoutManager = LinearLayoutManager(this)
        userApplications = getUserApplications()
        if (userApplications.isEmpty()) {
            binding.vpnExcludedAppList.visibility = View.GONE
            binding.vpnExcludedAppEmpty.visibility = View.VISIBLE
        }
        adapter = UserAppRecycleViewAdapter(this)
        binding.vpnExcludedAppList.adapter = adapter
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        if (userApplications.isEmpty()) return false
        menuInflater.inflate(R.menu.vpn_excluded_app_menu, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            android.R.id.home -> {
                finish()
                return true
            }
            R.id.select_all -> excludeApplications(*userApplications)
            R.id.deselect_all -> includeApplications(*userApplications)
            else -> return super.onOptionsItemSelected(item)
        }
        adapter.notifyItemRangeChanged(0, adapter.itemCount)
        return true
    }

    @SuppressLint("QueryPermissionsNeeded")
    @Suppress("DEPRECATION")
    override fun getUserApplications(): Array<UserApp> {
        if (!::userApplications.isInitialized) {
            val manager = packageManager
            val excludedApps = PreferenceHelper.getVpnExcludedApps(this)
            userApplications = manager.getInstalledApplications(0)
                .filter { isSelectableUserApp(it, packageName) }
                .map { app ->
                    UserApp(
                        manager.getApplicationLabel(app),
                        app.packageName,
                        manager.getApplicationIcon(app),
                        app.packageName in excludedApps,
                    )
                }
                .sorted()
                .toTypedArray()
        }
        return userApplications
    }

    override fun excludeApplications(vararg applications: UserApp) {
        setExcluded(true, applications)
    }

    override fun includeApplications(vararg applications: UserApp) {
        setExcluded(false, applications)
    }

    private fun setExcluded(excluded: Boolean, applications: Array<out UserApp>) {
        // The picker cannot enumerate every saved package. Edit only the requested rows.
        val packages = HashSet(PreferenceHelper.getVpnExcludedApps(this))
        for (application in applications) {
            application.excluded = excluded
            val packageName = application.packageName.toString()
            if (excluded) packages.add(packageName) else packages.remove(packageName)
        }
        PreferenceHelper.setVpnExcludedApps(this, packages)
    }

    companion object {
        @JvmStatic
        @JvmName("isSelectableUserApp")
        internal fun isSelectableUserApp(app: ApplicationInfo, ownPackage: String): Boolean =
            (app.flags and ApplicationInfo.FLAG_SYSTEM) == 0 && ownPackage != app.packageName
    }
}
