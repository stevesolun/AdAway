package org.adaway.ui.hosts

import android.content.Context
import android.graphics.Color
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.CompoundButton
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import org.adaway.R
import org.adaway.db.entity.HostsSource
import java.time.Duration
import java.time.ZonedDateTime

/**
 * [RecyclerView.Adapter] for the hosts sources view.
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
open class HostsSourcesAdapter(private val viewCallback: HostsSourcesViewCallback) :
    ListAdapter<HostsSource, HostsSourcesAdapter.ViewHolder>(DIFF_CALLBACK) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.hosts_sources_card, parent, false)
        return ViewHolder(view)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val source = getItem(position)
        holder.enabledCheckBox.isChecked = source.isEnabled()
        holder.enabledCheckBox.setOnClickListener {
            viewCallback.setEnabled(source, holder.enabledCheckBox.isChecked)
        }
        holder.labelTextView.text = source.getLabel()
        holder.urlTextView.text = source.getUrl()
        holder.updateTextView.text = getUpdateText(source)
        holder.sizeTextView.text = getHostCount(source)
        val syncedEmpty = source.isEnabled() && source.getSize() == 0 && source.getLocalModificationDate() != null
        holder.sizeTextView.setTextColor(if (syncedEmpty) Color.rgb(255, 140, 0) else Color.GRAY)

        val error = source.getLastDownloadError()
        if (!error.isNullOrEmpty()) {
            holder.errorTextView.text = error.take(80)
            holder.errorTextView.visibility = View.VISIBLE
        } else {
            holder.errorTextView.visibility = View.GONE
        }
        holder.itemView.setOnClickListener { viewCallback.edit(source) }
    }

    private fun getUpdateText(source: HostsSource): String {
        val context = checkNotNull(viewCallback.getContext())
        if (!source.isEnabled()) return context.getString(R.string.hosts_source_disabled)

        val online = source.getOnlineModificationDate()
        val local = source.getLocalModificationDate()
        if (local == null && source.getSize() > 0) return context.getString(R.string.filter_update_available)
        if (online != null) {
            val status = when {
                local == null -> R.string.hosts_source_last_update
                online.isAfter(local) -> R.string.hosts_source_need_update
                else -> R.string.hosts_source_up_to_date
            }
            return context.getString(status, getApproximateDelay(context, online))
        }
        return if (local != null) {
            context.getString(R.string.hosts_source_installed, getApproximateDelay(context, local))
        } else {
            context.getString(R.string.hosts_source_unknown_status)
        }
    }

    private fun getHostCount(source: HostsSource): String {
        if (!source.isEnabled()) return ""
        var size = source.getSize()
        if (size == 0) {
            if (source.getLocalModificationDate() == null) return ""
            return checkNotNull(viewCallback.getContext()).getString(R.string.source_status_zero_domains)
        }

        // Preserve the original card's thresholds, including exact powers of ten.
        var length = 1
        while (size > 10) {
            size /= 10
            length++
        }
        val prefixIndex = ((length - 1) / 3 - 1).coerceAtMost(QUANTITY_PREFIXES.lastIndex)
        val context = checkNotNull(viewCallback.getContext())
        size = source.getSize()
        if (prefixIndex < 0) return context.getString(R.string.hosts_count, size.toString())
        val count = Math.round(size / Math.pow(10.0, (prefixIndex + 1) * 3.0))
        return context.getString(R.string.hosts_count, count.toString() + QUANTITY_PREFIXES[prefixIndex])
    }

    /**
     * View holder for the hosts sources view.
     *
     * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
     */
    open class ViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        @JvmField val enabledCheckBox: CompoundButton = itemView.findViewById(R.id.sourceEnabledCheckBox)
        @JvmField val labelTextView: TextView = itemView.findViewById(R.id.sourceLabelTextView)
        @JvmField val urlTextView: TextView = itemView.findViewById(R.id.sourceUrlTextView)
        @JvmField val updateTextView: TextView = itemView.findViewById(R.id.sourceUpdateTextView)
        @JvmField val errorTextView: TextView = itemView.findViewById(R.id.sourceErrorTextView)
        @JvmField val sizeTextView: TextView = itemView.findViewById(R.id.sourceSizeTextView)
    }

    private companion object {
        val DIFF_CALLBACK = object : DiffUtil.ItemCallback<HostsSource>() {
            override fun areItemsTheSame(oldSource: HostsSource, newSource: HostsSource): Boolean =
                oldSource.getUrl() == newSource.getUrl()

            override fun areContentsTheSame(oldSource: HostsSource, newSource: HostsSource): Boolean =
                oldSource == newSource
        }
        val QUANTITY_PREFIXES = arrayOf("k", "M", "G")

        @JvmStatic
        private fun getApproximateDelay(context: Context, from: ZonedDateTime): String {
            val resources = context.resources
            val minutes = Duration.between(from, ZonedDateTime.now()).toMinutes()
            if (minutes < 60) return resources.getString(R.string.hosts_source_few_minutes)
            val hours = minutes / 60
            if (hours < 24) {
                return resources.getQuantityString(R.plurals.hosts_source_hours, hours.toInt(), hours.toInt())
            }
            val days = hours / 24
            if (days < 30) {
                return resources.getQuantityString(R.plurals.hosts_source_days, days.toInt(), days.toInt())
            }
            val months = days.toInt() / 30
            return resources.getQuantityString(R.plurals.hosts_source_months, months, months)
        }
    }
}
