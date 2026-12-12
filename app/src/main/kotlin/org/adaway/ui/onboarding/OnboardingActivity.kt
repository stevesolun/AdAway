package org.adaway.ui.onboarding

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.VpnService
import android.os.Bundle
import android.provider.Settings
import android.view.View
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.topjohnwu.superuser.NoShellException
import com.topjohnwu.superuser.Shell
import org.adaway.AdAwayApplication
import org.adaway.R
import org.adaway.databinding.ActivityOnboardingBinding
import org.adaway.helper.PreferenceHelper
import org.adaway.helper.ThemeHelper
import org.adaway.model.adblocking.AdBlockMethod
import org.adaway.model.error.HostError
import org.adaway.model.error.HostErrorException
import org.adaway.ui.home.HomeActivity
import org.adaway.util.log.SentryLog
import org.adaway.vpn.VpnServiceControls
import org.adaway.vpn.VpnServiceHeartbeat
import timber.log.Timber

/**
 * Choose VPN or Root protection. Preselecting VPN must not request Android's VPN
 * slot until the user explicitly starts protection.
 */
open class OnboardingActivity : AppCompatActivity() {
    private lateinit var binding: ActivityOnboardingBinding
    private lateinit var prepareVpnLauncher: ActivityResultLauncher<Intent>
    private var selectedMethod = AdBlockMethod.UNDEFINED
    private var finishAfterVpnAuthorization = false
    private var selectionRevision = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(R.style.Theme_AdAway_NoActionBar_Content)
        super.onCreate(savedInstanceState)
        ThemeHelper.applyTheme(this)

        binding = ActivityOnboardingBinding.inflate(layoutInflater)
        setContentView(binding.root)
        if (savedInstanceState != null) {
            selectedMethod = AdBlockMethod.fromCode(
                savedInstanceState.getInt(STATE_SELECTED_METHOD, AdBlockMethod.UNDEFINED.toCode()),
            )
            finishAfterVpnAuthorization = selectedMethod == AdBlockMethod.VPN &&
                savedInstanceState.getBoolean(STATE_FINISH_AFTER_VPN)
        }

        prepareVpnLauncher = registerForActivityResult(StartActivityForResult()) { result ->
            if (!finishAfterVpnAuthorization || selectedMethod != AdBlockMethod.VPN ||
                isFinishing || isDestroyed
            ) return@registerForActivityResult
            finishAfterVpnAuthorization = false
            if (result.resultCode == RESULT_OK) {
                SentryLog.recordBreadcrumb("Onboarding: VPN selected")
                finishOnboarding(AdBlockMethod.VPN)
            } else {
                selectedMethod = AdBlockMethod.UNDEFINED
                updateMethodCards()
                checkAlwaysOnVpn()
            }
        }

        binding.onboardingVpnCard.setOnClickListener { preselectVpn() }
        binding.onboardingRootCard.setOnClickListener { trySelectRoot() }
        binding.onboardingStartButton.setOnClickListener { startProtecting() }
        updateMethodCards()

        if (savedInstanceState == null && !intent.getBooleanExtra(EXTRA_SKIP_AUTO_DETECT, false)) {
            autoDetectAndPreselectMethod()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt(STATE_SELECTED_METHOD, selectedMethod.toCode())
        outState.putBoolean(STATE_FINISH_AFTER_VPN, finishAfterVpnAuthorization)
        super.onSaveInstanceState(outState)
    }

    private fun autoDetectAndPreselectMethod() {
        Thread {
            val hasRoot = Shell.isAppGrantedRoot() == true
            runOnUiThread {
                if (isFinishing || isDestroyed || selectionRevision != 0) return@runOnUiThread
                if (!hasRoot && selectedMethod == AdBlockMethod.UNDEFINED) preselectVpn()
            }
        }.start()
    }

    private fun preselectVpn() {
        if (finishAfterVpnAuthorization || isFinishing) return
        selectionRevision++
        SentryLog.recordBreadcrumb("Onboarding: VPN preselected")
        selectedMethod = AdBlockMethod.VPN
        updateMethodCards()
    }

    private fun trySelectRoot() {
        if (finishAfterVpnAuthorization || isFinishing || !binding.onboardingRootCard.isEnabled) return
        // Start must not use a previous VPN selection while root authorization is pending.
        val request = ++selectionRevision
        selectedMethod = AdBlockMethod.UNDEFINED
        updateMethodCards()
        binding.onboardingRootCard.isEnabled = false
        Thread {
            val hasRoot = try {
                Shell.getShell()
                Shell.isAppGrantedRoot() == true
            } catch (_: NoShellException) {
                false
            } catch (_: SecurityException) {
                false
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                binding.onboardingRootCard.isEnabled = true
                if (request != selectionRevision) return@runOnUiThread
                if (hasRoot) {
                    SentryLog.recordBreadcrumb("Onboarding: Root selected")
                    selectedMethod = AdBlockMethod.ROOT
                    updateMethodCards()
                } else {
                    MaterialAlertDialogBuilder(this)
                        .setTitle(R.string.welcome_root_missing_title)
                        .setMessage(R.string.welcome_root_missile_description)
                        .setPositiveButton(R.string.button_close, null)
                        .show()
                }
            }
        }.start()
    }

    private fun checkAlwaysOnVpn() {
        val otherAlwaysOn = try {
            val alwaysOn = Settings.Secure.getString(contentResolver, "always_on_vpn_app")
            !alwaysOn.isNullOrEmpty() && alwaysOn != packageName
        } catch (_: SecurityException) {
            // A restricted setting is not evidence of an always-on VPN.
            false
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(
                if (otherAlwaysOn) R.string.welcome_vpn_alwayson_title
                else R.string.onboarding_vpn_denied_title,
            )
            .setMessage(
                if (otherAlwaysOn) R.string.welcome_vpn_alwayson_description
                else R.string.onboarding_vpn_denied_description,
            )
            .setNegativeButton(R.string.button_close, null)
            .setPositiveButton(R.string.welcome_vpn_alwayson_settings_action) { _, _ ->
                try {
                    startActivity(Intent(Settings.ACTION_VPN_SETTINGS))
                } catch (_: ActivityNotFoundException) {
                    showSettingsUnavailable()
                } catch (_: SecurityException) {
                    showSettingsUnavailable()
                }
            }
            .show()
    }

    private fun showSettingsUnavailable() {
        Snackbar.make(binding.root, R.string.update_support_link_unavailable, Snackbar.LENGTH_LONG).show()
    }

    private fun updateMethodCards() {
        val vpnSelected = selectedMethod == AdBlockMethod.VPN
        val rootSelected = selectedMethod == AdBlockMethod.ROOT
        binding.onboardingStartButton.isEnabled = vpnSelected || rootSelected
        binding.onboardingVpnNotice.visibility = if (rootSelected) View.GONE else View.VISIBLE
        binding.onboardingVpnCard.isChecked = vpnSelected
        binding.onboardingRootCard.isChecked = rootSelected
        val accent = getColor(R.color.home_protection_on_text)
        val outline = getColor(R.color.ui_glass_stroke)
        binding.onboardingVpnCard.setStrokeColor(if (vpnSelected) accent else outline)
        binding.onboardingRootCard.setStrokeColor(if (rootSelected) accent else outline)
        binding.onboardingVpnCard.contentDescription = getString(
            R.string.onboarding_method_accessibility,
            getString(R.string.onboarding_vpn_title),
            getString(R.string.onboarding_vpn_desc),
            selectionDescription(vpnSelected),
        )
        binding.onboardingRootCard.contentDescription = getString(
            R.string.onboarding_method_accessibility,
            getString(R.string.onboarding_root_title),
            getString(R.string.onboarding_root_desc),
            selectionDescription(rootSelected),
        )
    }

    private fun selectionDescription(selected: Boolean) = getString(
        if (selected) R.string.onboarding_method_selected else R.string.onboarding_method_not_selected,
    )

    private fun startProtecting() {
        if (finishAfterVpnAuthorization || isFinishing) return
        if (!canLeaveMethod(PreferenceHelper.getAdBlockMethod(this), selectedMethod)) return
        when (selectedMethod) {
            AdBlockMethod.UNDEFINED -> return
            AdBlockMethod.VPN -> startVpnProtection()
            AdBlockMethod.ROOT -> finishOnboarding(AdBlockMethod.ROOT)
        }
    }

    private fun startVpnProtection() {
        try {
            val prepareIntent = VpnService.prepare(this)
            if (prepareIntent != null) {
                finishAfterVpnAuthorization = true
                prepareVpnLauncher.launch(prepareIntent)
                return
            }
        } catch (exception: ActivityNotFoundException) {
            onVpnLaunchFailed(exception)
            return
        } catch (exception: SecurityException) {
            onVpnLaunchFailed(exception)
            return
        } catch (exception: IllegalStateException) {
            onVpnLaunchFailed(exception)
            return
        }
        finishOnboarding(AdBlockMethod.VPN)
    }

    private fun onVpnLaunchFailed(exception: RuntimeException) {
        finishAfterVpnAuthorization = false
        Timber.w(exception, "VPN authorization could not be opened.")
        Snackbar.make(binding.root, R.string.error_enable_vpn_failed_message, Snackbar.LENGTH_LONG).show()
    }

    private fun canLeaveMethod(previous: AdBlockMethod, next: AdBlockMethod): Boolean {
        if (previous == next || previous == AdBlockMethod.UNDEFINED) return true
        val current = (application as AdAwayApplication).getAdBlockModel()
        val paused = if (previous == AdBlockMethod.VPN) {
            !VpnServiceControls.isEnabled(this) && !VpnServiceControls.isVpnServiceRunning(this)
        } else {
            current.isApplied().value == false
        }
        if (!paused) {
            MaterialAlertDialogBuilder(this)
                .setMessage(R.string.onboarding_pause_before_switch)
                .setPositiveButton(R.string.nav_home) { _, _ ->
                    startActivity(Intent(this, HomeActivity::class.java))
                    finish()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
        return paused
    }

    private fun finishOnboarding(method: AdBlockMethod) {
        val app = application as AdAwayApplication
        val lease = app.sourceOperations.tryAcquire()
        if (lease == null) {
            Snackbar.make(binding.root, HostError.UPDATE_IN_PROGRESS.messageKey, Snackbar.LENGTH_LONG).show()
            return
        }
        lease.use {
            // Another operation may have started while Android was asking for consent.
            val previousMethod = PreferenceHelper.getAdBlockMethod(this)
            if (!canLeaveMethod(previousMethod, method)) return
            if (previousMethod == AdBlockMethod.VPN && method != previousMethod) {
                VpnServiceHeartbeat.stop(this)
                app.getAdBlockModel().setRecordingLogs(false)
            }
            PreferenceHelper.setAbBlockMethod(this, method)
            if (method == AdBlockMethod.VPN && !applyVpnProtection()) {
                PreferenceHelper.setAbBlockMethod(this, previousMethod)
                return
            }
        }
        val intent = Intent(this, HomeActivity::class.java)
            .putExtra(HomeActivity.EXTRA_ONBOARDING_COMPLETE, true)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivity(intent)
        finish()
    }

    private fun applyVpnProtection(): Boolean {
        val error = try {
            val adBlockModel = (application as AdAwayApplication).getAdBlockModel()
            adBlockModel.apply()
            return true
        } catch (exception: HostErrorException) {
            exception.getError()
        } catch (_: SecurityException) {
            HostError.ENABLE_VPN_FAIL
        }
        SentryLog.recordBreadcrumb("Onboarding: VPN start failed")
        MaterialAlertDialogBuilder(this)
            .setTitle(error.getMessageKey())
            .setMessage(error.getDetailsKey())
            .setPositiveButton(R.string.button_close, null)
            .show()
        return false
    }

    companion object {
        const val EXTRA_SKIP_AUTO_DETECT = "org.adaway.ui.onboarding.SKIP_AUTO_DETECT"
        private const val STATE_SELECTED_METHOD = "selected_method"
        private const val STATE_FINISH_AFTER_VPN = "finish_after_vpn_authorization"
    }
}
