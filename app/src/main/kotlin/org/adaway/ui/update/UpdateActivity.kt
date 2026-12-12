package org.adaway.ui.update

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View.GONE
import android.view.View.INVISIBLE
import android.view.View.VISIBLE
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.ViewModelProvider
import com.google.android.material.snackbar.Snackbar
import org.adaway.R
import org.adaway.databinding.UpdateActityBinding
import org.adaway.helper.ThemeHelper
import org.adaway.model.update.UpdateModel.InstallState

/**
 * Application update screen.
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
open class UpdateActivity : AppCompatActivity() {
    private lateinit var binding: UpdateActityBinding
    private lateinit var updateViewModel: UpdateViewModel

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ThemeHelper.applyTheme(this)
        binding = UpdateActityBinding.inflate(layoutInflater)
        setContentView(binding.root)
        updateViewModel = ViewModelProvider(this)[UpdateViewModel::class.java]
        bindListeners()
        updateViewModel.getAppManifest().observe(this) { renderManifest() }
        updateViewModel.getDownloadProgress().observe(this, ::renderProgress)
    }

    private fun bindListeners() {
        binding.updateButton.setOnClickListener { updateViewModel.update() }
        binding.updateDonateButton.setOnClickListener { openSupportLink(SUPPORT_LINK) }
        binding.updateSponsorButton.setOnClickListener { openSupportLink(SPONSORSHIP_LINK) }
    }

    private fun openSupportLink(uri: Uri) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, uri))
        } catch (_: ActivityNotFoundException) {
            supportLinkUnavailable()
        } catch (_: SecurityException) {
            supportLinkUnavailable()
        }
    }

    private fun supportLinkUnavailable() {
        Snackbar.make(binding.root, R.string.update_support_link_unavailable, Snackbar.LENGTH_LONG).show()
    }

    override fun onResume() {
        super.onResume()
        updateViewModel.expireAuthorization()
        renderManifest()
        updateViewModel.resumePendingInstall()
    }

    private fun renderManifest() {
        renderProgress(updateViewModel.getDownloadProgress().value)
    }

    private fun renderProgress(progress: DownloadStatus?) {
        val result = updateViewModel.getAppManifest()
        val install = progress as? InstallDownloadStatus
        val checking = install?.state == InstallState.CHECKING || install?.state?.requiresCheck() == true
        val manifest = if (checking) null else updateViewModel.usableManifest()
        val canCheck = updateViewModel.canCheckForUpdates()

        val header = when {
            manifest?.updateAvailable == true -> R.string.update_update_available_header
            manifest != null -> R.string.update_up_to_date_header
            progress == null && (result.isInitialized || !canCheck) -> R.string.update_unavailable_header
            else -> R.string.update_title
        }
        binding.headerTextView.setText(header)
        if (binding.changelogTextView.text.toString() != manifest?.changelog.orEmpty()) {
            binding.changelogTextView.text = manifest?.changelog
        }
        binding.changelogTitleTextView.visibility = if (manifest != null) VISIBLE else GONE
        binding.changelogTextView.visibility = if (manifest != null) VISIBLE else GONE

        val retry = install?.canRetry() == true
        val offerCheck = manifest == null && canCheck && progress == null
        val action = when {
            retry && result.value != null && manifest == null -> R.string.update_check_again_button
            retry -> install.actionLabel()
            offerCheck && result.isInitialized -> R.string.update_check_again_button
            offerCheck -> R.string.menu_check_updates
            else -> R.string.update_update_button
        }
        binding.updateButton.setText(action)
        binding.updateButton.visibility = when {
            retry -> VISIBLE
            progress != null -> INVISIBLE
            offerCheck || manifest?.updateAvailable == true -> VISIBLE
            else -> GONE
        }
        binding.downloadProgressBar.apply {
            val active = progress != null && !retry
            visibility = if (active) VISIBLE else GONE
            isIndeterminate = active && install != null
            if (active && install == null) {
                setProgress(progress.getProgress(), true)
            } else if (!active) {
                setProgress(0, false)
            }
        }
        binding.progressTextView.text = progress?.format(this)
    }

    private companion object {
        private val SUPPORT_LINK = Uri.parse("https://paypal.me/BruceBUJON")
        private val SPONSORSHIP_LINK = Uri.parse("https://github.com/sponsors/PerfectSlayer")
    }
}
