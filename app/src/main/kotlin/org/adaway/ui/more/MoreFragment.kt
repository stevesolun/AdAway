package org.adaway.ui.more

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentTransaction
import com.google.android.material.snackbar.Snackbar
import org.adaway.R
import org.adaway.databinding.FragmentMoreBinding
import org.adaway.ui.about.AboutActivity
import org.adaway.ui.adware.AdwareFragment
import org.adaway.ui.domainchecker.DomainCheckerFragment
import org.adaway.ui.home.HomeActivity
import org.adaway.ui.lists.ListsActivity
import org.adaway.ui.log.LogActivity
import org.adaway.ui.prefs.PrefsActivity
import timber.log.Timber

/** More tab: tools and settings entries. */
open class MoreFragment : Fragment() {
    private var binding: FragmentMoreBinding? = null

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View? {
        val content = FragmentMoreBinding.inflate(inflater, container, false)
        binding = content
        return content.root
    }

    override fun onDestroyView() {
        super.onDestroyView()
        binding = null
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val binding = checkNotNull(binding)

        // A commit is asynchronous. Don't enqueue a second replacement from the same view.
        var navigating = false
        fun canNavigate() = !navigating && this.binding === binding && isAdded && !isStateSaved

        binding.domainCheckerCard.setOnClickListener {
            if (!canNavigate()) return@setOnClickListener
            navigating = true
            parentFragmentManager.beginTransaction()
                .replace(R.id.nav_fragment_container, DomainCheckerFragment())
                .addToBackStack(null)
                .commit()
        }
        binding.moreRowDnsLog.setOnClickListener {
            if (!canNavigate()) return@setOnClickListener
            startActivity(Intent(requireContext(), LogActivity::class.java))
        }
        binding.moreRowCustomRules.setOnClickListener {
            if (!canNavigate()) return@setOnClickListener
            startActivity(Intent(requireContext(), ListsActivity::class.java))
        }
        binding.moreRowFilterSources.setOnClickListener {
            if (!canNavigate()) return@setOnClickListener
            val home = activity as? HomeActivity ?: return@setOnClickListener
            navigating = true
            home.navigateTo(R.id.nav_sources)
        }
        binding.moreRowAdwareScanner.setOnClickListener {
            if (!canNavigate()) return@setOnClickListener
            navigating = true
            parentFragmentManager.beginTransaction()
                .setTransition(FragmentTransaction.TRANSIT_FRAGMENT_OPEN)
                .replace(R.id.nav_fragment_container, AdwareFragment(), ADWARE)
                .addToBackStack(ADWARE)
                .commit()
        }
        binding.moreRowPreferences.setOnClickListener {
            if (!canNavigate()) return@setOnClickListener
            startActivity(Intent(requireContext(), PrefsActivity::class.java))
        }
        binding.moreRowBackup.setOnClickListener {
            if (!canNavigate()) return@setOnClickListener
            startActivity(PrefsActivity.createBackupRestoreIntent(requireContext()))
        }
        binding.moreRowAbout.setOnClickListener {
            if (!canNavigate()) return@setOnClickListener
            startActivity(Intent(requireContext(), AboutActivity::class.java))
        }
        binding.moreRowGithub.setOnClickListener {
            if (!canNavigate()) return@setOnClickListener
            openExternalUri(Uri.parse(GITHUB_URL))
        }
    }

    private fun openExternalUri(uri: Uri) {
        val intent = Intent(Intent.ACTION_VIEW, uri)
        try {
            if (intent.resolveActivity(requireContext().packageManager) == null) {
                Timber.w("No Activity available to open external URL: %s", uri)
                showLinkUnavailable()
                return
            }
            startActivity(intent)
        } catch (exception: ActivityNotFoundException) {
            Timber.w(exception, "Failed to open external URL: %s", uri)
            showLinkUnavailable()
        } catch (exception: SecurityException) {
            Timber.w(exception, "Failed to open external URL: %s", uri)
            showLinkUnavailable()
        }
    }

    private fun showLinkUnavailable() {
        Snackbar.make(requireView(), R.string.update_support_link_unavailable, Snackbar.LENGTH_LONG).show()
    }

    private companion object {
        private const val GITHUB_URL = "https://github.com/AdAway/AdAway"
        private const val ADWARE = "adware"
    }
}
