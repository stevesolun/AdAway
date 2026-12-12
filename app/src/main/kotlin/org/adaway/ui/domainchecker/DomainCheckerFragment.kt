package org.adaway.ui.domainchecker

import android.graphics.Rect
import android.os.Bundle
import android.view.View
import android.view.View.GONE
import android.view.View.VISIBLE
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.doOnTextChanged
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModelProvider
import com.google.android.material.button.MaterialButton
import org.adaway.R
import org.adaway.databinding.FragmentDomainCheckerBinding
import org.adaway.db.entity.HostsSource
import org.adaway.db.entity.ListType
import org.adaway.db.entity.RuleKind
import org.adaway.ui.domainchecker.DomainCheckResult.Status
import org.adaway.ui.domainchecker.DomainCheckerViewModel.Action
import org.adaway.ui.domainchecker.DomainCheckerViewModel.OperationResult

open class DomainCheckerFragment : Fragment(R.layout.fragment_domain_checker) {
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        applyTopInsets(view)
        val model = ViewModelProvider(this)[DomainCheckerViewModel::class.java]
        val binding = FragmentDomainCheckerBinding.bind(view)
        binding.checkButton.setOnClickListener {
            if (this.view !== view || !binding.checkButton.isEnabled) return@setOnClickListener
            model.checkDomain(binding.domainEditText.text?.toString())
            view.context.getSystemService(InputMethodManager::class.java)
                ?.hideSoftInputFromWindow(view.windowToken, 0)
        }
        binding.domainEditText.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE) {
                if (binding.checkButton.isEnabled) binding.checkButton.performClick()
                true
            } else {
                false
            }
        }

        fun updateMutationControls() {
            val result = model.checkResult.value ?: return
            setMutationControlsEnabled(binding.resultCard, canMutate(binding, model, result))
        }
        binding.domainEditText.doOnTextChanged { _, _, _, _ -> updateMutationControls() }
        model.loading.observe(viewLifecycleOwner) { loading ->
            binding.checkButton.isEnabled = loading != true
            updateMutationControls()
        }
        model.getOperationResult().observe(viewLifecycleOwner) { result ->
            val feedback = binding.operationFeedback
            val message = result?.let { operationMessage(it, model.isRootMode()) }
            feedback.text = message
            feedback.visibility = if (message == null) GONE else VISIBLE
            if (message != null) {
                feedback.post {
                    if (this.view !== view || !feedback.isShown ||
                        model.getOperationResult().value !== result
                    ) return@post
                    val bounds = Rect()
                    feedback.getDrawingRect(bounds)
                    feedback.requestRectangleOnScreen(bounds, false)
                }
            }
        }
        binding.statusBadge.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        model.checkResult.observe(viewLifecycleOwner) { result ->
            binding.resultCard.visibility = if (result == null) GONE else VISIBLE
            binding.sourcesContainer.removeAllViews()
            if (result != null) {
                renderResult(binding, model, result)
                updateMutationControls()
            }
        }
    }

    // The text may have changed while the check was running, or after a result was shown.
    private fun canMutate(
        binding: FragmentDomainCheckerBinding,
        model: DomainCheckerViewModel,
        result: DomainCheckResult,
    ): Boolean = view === binding.root && model.checkResult.value === result && model.loading.value != true &&
        DomainNormalizer.normalize(binding.domainEditText.text?.toString()) == result.domain

    private fun operationMessage(result: OperationResult, rootMode: Boolean): String? {
        if (result.error != 0) return getString(result.error)
        val domain = result.domain ?: return null
        if (rootMode && result.action != Action.CHECK) return getString(R.string.domain_checker_root_saved, domain)
        return when (result.action) {
            Action.ALLOW -> getString(R.string.domain_checker_allowed_snack, domain)
            Action.BLOCK -> getString(R.string.domain_checker_blocked_snack, domain)
            Action.DELETE -> getString(R.string.domain_checker_rule_deleted)
            Action.REMOVE_ALLOW -> getString(R.string.domain_checker_allow_removed)
            Action.CHECK -> null
        }
    }

    private fun renderResult(
        binding: FragmentDomainCheckerBinding,
        model: DomainCheckerViewModel,
        result: DomainCheckResult,
    ) = with(binding) {
        fun MaterialButton.bindAction(available: Boolean, action: () -> Unit) {
            visibility = if (available) VISIBLE else GONE
            if (available) setOnClickListener { if (canMutate(binding, model, result)) action() }
            else setOnClickListener(null)
        }

        domainCheckedTextView.text = getString(R.string.domain_checker_checked_domain, result.domain)
        val (text, color) = when (result.status) {
            Status.BLOCKED -> R.string.domain_checker_status_blocked to android.R.color.holo_red_dark
            Status.ALLOWED -> R.string.allowed_hosts_label to android.R.color.holo_green_dark
            Status.REDIRECTED -> R.string.redirect_hosts_label to R.color.redirected
            Status.REJECTED_REDIRECT -> R.string.domain_checker_redirect_rejected to android.R.color.holo_red_dark
            Status.UNKNOWN -> R.string.domain_checker_status_unknown to android.R.color.darker_gray
        }
        statusBadge.text = if (model.isRootMode()) {
            getString(R.string.domain_checker_root_status, getString(text))
        } else {
            getString(text)
        }
        statusBadge.setTextColor(resources.getColor(color, null))

        sourcesLabel.visibility = if (result.blocked) VISIBLE else GONE
        sourcesContainer.visibility = if (result.status == Status.UNKNOWN) GONE else VISIBLE
        if (result.status == Status.ALLOWED) {
            for (source in result.allowSources) {
                val label = sourceLabel(source.sourceId == HostsSource.USER_SOURCE_ID, source.name)
                val rule = if (source.kind == RuleKind.SUFFIX) "||${source.host}^" else source.host
                val row = TextView(root.context)
                row.text = getString(R.string.domain_checker_allow_source_rule_format, label, rule)
                sourcesContainer.addView(row)
            }
        } else if (result.blocked) {
            for (source in result.blockingSources) {
                sourcesContainer.addView(blockingRow(source) {
                    if (canMutate(binding, model, result)) model.deleteRule(source.itemId, result.domain)
                })
            }
        }
        val unknown = result.status == Status.UNKNOWN
        val guidance = when (result.status) {
            Status.REJECTED_REDIRECT -> R.string.domain_checker_rejected_guidance
            Status.REDIRECTED -> R.string.domain_checker_redirect_priority
            else -> if (!unknown && result.userAllowed) R.string.domain_checker_already_allowed else null
        }
        guidance?.let { alreadyAllowedLabel.setText(it) }
        alreadyAllowedLabel.visibility = if (guidance != null) VISIBLE else GONE
        notBlockedLabel.visibility = if (unknown) VISIBLE else GONE
        removeAllowButton.bindAction(result.hasRemovableAllow()) { model.removeUserAllowRule(result.domain) }
        unblockButton.bindAction(result.status == Status.BLOCKED && !result.userAllowed) { model.unblockDomain(result.domain) }
        blockButton.bindAction(unknown) { model.blockDomain(result.domain) }
    }

    private fun sourceLabel(user: Boolean, name: String): String {
        val format = if (user) R.string.domain_checker_user_source_format
            else R.string.domain_checker_filter_source_format
        return getString(format, name)
    }

    private fun blockingRow(source: DomainCheckResult.BlockingSource, delete: () -> Unit): View {
        val context = requireContext()
        val row = LinearLayout(context)
        row.orientation = LinearLayout.HORIZONTAL
        val padding = (8 * resources.displayMetrics.density).toInt()
        row.setPadding(0, padding, 0, padding)
        val label = sourceLabel(source.isUserRule, source.name)
        val description = LinearLayout(context)
        description.orientation = LinearLayout.VERTICAL
        description.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        val text = TextView(context)
        text.text = if (source.kind == RuleKind.SUFFIX) {
            getString(R.string.domain_checker_allow_source_rule_format, label, "||${source.host}^")
        } else {
            label
        }
        text.textSize = 14f
        description.addView(text)
        val action = if (source.type == ListType.REDIRECTED) {
            getString(R.string.domain_checker_redirect_rule, source.redirection.orEmpty())
        } else {
            getString(R.string.domain_checker_block_rule)
        }
        val detail = if (source.overridden) getString(R.string.domain_checker_overridden, action) else action
        description.addView(TextView(context).apply { this.text = detail })
        row.addView(description)
        if (source.canDelete()) {
            val button = MaterialButton(context, null, com.google.android.material.R.attr.borderlessButtonStyle)
            button.setText(R.string.domain_checker_delete_rule)
            button.contentDescription = getString(R.string.domain_checker_delete_action, detail, source.host)
            button.textSize = 12f
            button.setOnClickListener { delete() }
            row.addView(button)
        }
        return row
    }

    private fun setMutationControlsEnabled(view: View, enabled: Boolean) {
        if (view is MaterialButton) view.isEnabled = enabled
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) setMutationControlsEnabled(view.getChildAt(i), enabled)
        }
    }

    private fun applyTopInsets(view: View) {
        val left = view.paddingLeft
        val top = view.paddingTop
        val right = view.paddingRight
        val bottom = view.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(view) { v, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(left, top + systemBars.top, right, bottom)
            insets
        }
        ViewCompat.requestApplyInsets(view)
    }
}
