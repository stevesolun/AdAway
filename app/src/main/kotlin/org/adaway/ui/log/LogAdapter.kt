package org.adaway.ui.log

import android.graphics.PorterDuff.Mode.MULTIPLY
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.ImageView
import androidx.annotation.StringRes
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import org.adaway.R
import org.adaway.databinding.LogEntryBinding
import org.adaway.db.entity.ListType
import org.adaway.db.entity.ListType.ALLOWED
import org.adaway.db.entity.ListType.BLOCKED
import org.adaway.db.entity.ListType.REDIRECTED
import org.adaway.ui.lists.RuleInput

/**
 * Adapter for the DNS request log.
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
open class LogAdapter(private val callback: LogViewCallback) :
    ListAdapter<LogEntry, LogAdapter.ViewHolder>(DIFF_CALLBACK) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return ViewHolder(LogEntryBinding.inflate(inflater, parent, false))
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val entry = getItem(position)
        val binding = holder.binding
        binding.hostnameTextView.text = entry.getHost()
        binding.hostnameTextView.setOnClickListener { callback.openHostInBrowser(entry.getHost()) }
        binding.hostnameTextView.setOnLongClickListener {
            callback.copyHostToClipboard(entry.getHost())
            true
        }
        val canAdd = RuleInput.hostname(entry.getHost()) != null
        bindImageView(binding.blockImageView, BLOCKED, entry, canAdd)
        bindImageView(binding.allowImageView, ALLOWED, entry, canAdd)
        bindImageView(binding.redirectionImageView, REDIRECTED, entry, canAdd)
    }

    private fun bindImageView(image: ImageView, type: ListType, entry: LogEntry, canAdd: Boolean) {
        val selected = type == entry.getType()
        // Legacy invalid rows must remain removable even when no new rule is valid.
        val readOnly = if (selected) !entry.isRemovable() else !canAdd
        val label = if (!selected && !canAdd) {
            R.string.log_invalid_rule
        } else if (readOnly) {
            when (type) {
                BLOCKED -> R.string.blocked_hosts_label
                ALLOWED -> R.string.allowed_hosts_label
                REDIRECTED -> R.string.redirect_hosts_label
            }
        } else {
            getActionDescription(type, selected)
        }
        image.contentDescription = image.context.getString(label)
        image.isEnabled = !readOnly
        if (selected) image.setColorFilter(callback.getColor(R.color.primary), MULTIPLY)
        else image.clearColorFilter()
        when {
            readOnly -> image.setOnClickListener(null)
            selected -> image.setOnClickListener { callback.removeListItem(entry.getHost(), type) }
            else -> image.setOnClickListener { callback.addListItem(entry.getHost(), type) }
        }
        image.isClickable = !readOnly
    }

    /**
     * View holder for a log entry.
     *
     * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
     */
    open class ViewHolder(@JvmField val binding: LogEntryBinding) : RecyclerView.ViewHolder(binding.root)

    companion object {
        private val DIFF_CALLBACK = object : DiffUtil.ItemCallback<LogEntry>() {
            override fun areItemsTheSame(oldItem: LogEntry, newItem: LogEntry): Boolean =
                oldItem.getHost() == newItem.getHost()

            override fun areContentsTheSame(oldItem: LogEntry, newItem: LogEntry): Boolean =
                oldItem == newItem
        }

        @JvmStatic
        @StringRes
        fun getActionDescription(type: ListType, selected: Boolean): Int = when (type) {
            BLOCKED -> if (selected) R.string.log_remove_blocked_entry else R.string.tcpdump_entry_add_blacklist
            ALLOWED -> if (selected) R.string.log_remove_allowed_entry else R.string.tcpdump_entry_add_whitelist
            REDIRECTED -> if (selected) R.string.log_remove_redirected_entry else R.string.tcpdump_entry_add_redirect
        }
    }
}
