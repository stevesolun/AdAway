package org.adaway.ui.prefs

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.Toast
import android.widget.Toast.LENGTH_SHORT
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.SwitchPreferenceCompat
import org.adaway.R
import org.adaway.helper.PreferenceHelper
import org.adaway.util.AppExecutors
import org.adaway.util.Constants.PREFS_NAME
import org.adaway.util.WebServerUtils.TEST_URL
import org.adaway.util.WebServerUtils.getWebServerState
import org.adaway.util.WebServerUtils.isWebServerAvailable
import org.adaway.util.WebServerUtils.isWebServerRunning
import org.adaway.util.WebServerUtils.startWebServer
import org.adaway.util.WebServerUtils.stopWebServer
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress

/**
 * Preferences for the root ad blocker.
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
open class PrefsRootFragment : PreferenceFragmentCompat(), SharedPreferences.OnSharedPreferenceChangeListener {
    private var webServerPreferences: SharedPreferences? = null

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        preferenceManager.sharedPreferencesName = PREFS_NAME
        addPreferencesFromResource(R.xml.preferences_root)
        bindOpenHostsFile()
        bindRedirection()
        configureWebServerAvailability()
        bindWebServerPrefAction()
        bindWebServerTest()
        updateWebServerState()
    }

    override fun onAttach(context: Context) {
        super.onAttach(context)
        PrefsActivity.setAppBarTitle(this, R.string.pref_root_title)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        webServerPreferences = preferenceManager.sharedPreferences
        webServerPreferences?.registerOnSharedPreferenceChangeListener(this)
    }

    override fun onResume() {
        super.onResume()
        updateWebServerState()
    }

    override fun onDestroyView() {
        webServerPreferences?.unregisterOnSharedPreferenceChangeListener(this)
        webServerPreferences = null
        super.onDestroyView()
    }

    override fun onSharedPreferenceChanged(sharedPreferences: SharedPreferences?, key: String?) {
        val context = getContext()
        if (context == null || !isWebServerAvailable(context)) return
        if (key == context.getString(R.string.pref_webserver_icon_key) && isWebServerRunning()) {
            stopWebServer()
            startWebServer(context)
            updateWebServerState()
        }
    }

    private fun bindOpenHostsFile() {
        val row = findPreference<Preference>(getString(R.string.pref_open_hosts_key)) ?: return
        row.setSummary(R.string.hosts_viewer_read_only)
        row.setOnPreferenceClickListener { openHostsFile() }
    }

    private fun openHostsFile(): Boolean {
        val manager = childFragmentManager
        if (!manager.isStateSaved && manager.findFragmentByTag(HostsFileViewerDialog.TAG) == null) {
            HostsFileViewerDialog().showNow(manager, HostsFileViewerDialog.TAG)
        }
        return true
    }

    private fun bindRedirection() {
        findPreference<Preference>(getString(R.string.pref_redirection_ipv4_key))
            ?.setOnPreferenceChangeListener { _, newValue ->
                validateRedirection(Inet4Address::class.java, newValue as? String)
            }
        val ipv6 = findPreference<Preference>(getString(R.string.pref_redirection_ipv6_key)) ?: return
        ipv6.isEnabled = PreferenceHelper.getEnableIpv6(requireContext())
        ipv6.setOnPreferenceChangeListener { _, newValue ->
            validateRedirection(Inet6Address::class.java, newValue as? String)
        }
    }

    private fun validateRedirection(addressType: Class<out InetAddress>, redirection: String?): Boolean {
        val valid = RedirectionAddressValidator.isValid(addressType, redirection)
        if (!valid) {
            Toast.makeText(requireContext(), R.string.pref_redirection_invalid, LENGTH_SHORT).show()
        }
        return valid
    }

    private fun bindWebServerPrefAction() {
        val context = requireContext()
        findPreference<Preference>(getString(R.string.pref_webserver_enabled_key))
            ?.setOnPreferenceChangeListener { _, newValue ->
                if (!isWebServerAvailable(context)) {
                    Toast.makeText(context, R.string.pref_webserver_unavailable, LENGTH_SHORT).show()
                    return@setOnPreferenceChangeListener false
                }
                if (newValue !is Boolean) return@setOnPreferenceChangeListener false
                if (newValue) startWebServer(context) else stopWebServer()
                updateWebServerState()
                isWebServerRunning() == newValue
            }
    }

    private fun bindWebServerTest() {
        findPreference<Preference>(getString(R.string.pref_webserver_test_key))
            ?.setOnPreferenceClickListener {
                if (!isWebServerAvailable(requireContext())) {
                    Toast.makeText(requireContext(), R.string.pref_webserver_unavailable, LENGTH_SHORT).show()
                    return@setOnPreferenceClickListener false
                }
                launchExternal(R.string.update_support_link_unavailable) {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(TEST_URL)))
                }
                true
            }
    }

    private fun configureWebServerAvailability() {
        if (isWebServerAvailable(requireContext())) return
        val webServerEnabledPref = findPreference<Preference>(getString(R.string.pref_webserver_enabled_key))
        val webServerTest = findPreference<Preference>(getString(R.string.pref_webserver_test_key))
        val webServerIcon = findPreference<Preference>(getString(R.string.pref_webserver_icon_key))

        (webServerEnabledPref as? SwitchPreferenceCompat)?.isChecked = false
        webServerEnabledPref?.isEnabled = false
        webServerEnabledPref?.setSummary(R.string.pref_webserver_unavailable)
        webServerTest?.isEnabled = false
        webServerTest?.setSummary(R.string.pref_webserver_state_unavailable)
        webServerIcon?.isEnabled = false
        (webServerIcon as? SwitchPreferenceCompat)?.isChecked = false
    }

    private fun updateWebServerState() {
        val webServerTest = findPreference<Preference>(getString(R.string.pref_webserver_test_key)) ?: return
        if (!isWebServerAvailable(requireContext())) {
            webServerTest.setSummary(R.string.pref_webserver_state_unavailable)
            return
        }
        webServerTest.setSummary(R.string.pref_webserver_state_checking)
        val executors = AppExecutors.getInstance()
        executors.networkIO().execute {
            // Wait for the server to start.
            try {
                Thread.sleep(500)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return@execute
            }
            val summaryResId = getWebServerState()
            executors.mainThread().execute {
                if (view != null) webServerTest.setSummary(summaryResId)
            }
        }
    }
}
