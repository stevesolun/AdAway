package org.adaway.ui.lists.type

import android.content.Context
import android.graphics.Color
import android.text.BidiFormatter
import android.text.TextDirectionHeuristics
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.CompoundButton
import android.widget.TextView
import androidx.paging.PagingDataAdapter
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import org.adaway.R
import org.adaway.db.entity.HostListItem
import org.adaway.db.entity.HostsSource
import org.adaway.db.entity.ListType
import org.adaway.db.entity.RuleKind
import org.adaway.ui.lists.ListsViewCallback
import org.adaway.ui.lists.RuleInput

internal fun HostListItem.scopeLabel(context: Context): String {
    val bidi = BidiFormatter.getInstance(context.resources.configuration.locales[0])
    val name = bidi.unicodeWrap(host, TextDirectionHeuristics.LTR) ?: host
    return if (kind == RuleKind.SUFFIX) context.getString(R.string.rule_suffix_scope, name) else name
}

/**
 * [RecyclerView.Adapter] for the paged host rules.
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
internal open class ListsAdapter(
    private val viewCallback: ListsViewCallback,
    private val twoRows: Boolean,
) : PagingDataAdapter<HostListItem, ListsAdapter.ViewHolder>(DIFF_CALLBACK) {
    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val layout = if (twoRows) R.layout.checkbox_list_two_entries else R.layout.checkbox_list_entry
        return ViewHolder(LayoutInflater.from(parent.context).inflate(layout, parent, false))
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val item = getItem(position) ?: return holder.clear()
        val checkbox = holder.enabledCheckBox
        val label = when (item.getType()) {
            ListType.BLOCKED -> R.string.lists_block_rule_label
            ListType.ALLOWED -> R.string.lists_allow_rule_label
            ListType.REDIRECTED -> R.string.lists_redirect_rule_label
        }
        val context = checkbox.context
        val scope = item.scopeLabel(context)
        val needsReview = item.sourceId == HostsSource.USER_SOURCE_ID &&
            RuleInput.validatedHost(item.type, item.kind, item.host, item.redirection) != item.host
        val description = context.getString(label, scope)
        checkbox.contentDescription = if (needsReview) context.getString(R.string.rule_needs_review, description)
            else description
        checkbox.setOnCheckedChangeListener(null)
        checkbox.isEnabled = true
        checkbox.isClickable = true
        checkbox.isChecked = item.isEnabled()
        checkbox.setOnCheckedChangeListener { _, checked ->
            if (!isBound(holder, item)) return@setOnCheckedChangeListener
            // A downloaded rule can prompt for confirmation and never commit the change.
            if (item.getSourceId() != HostsSource.USER_SOURCE_ID) checkbox.isChecked = item.isEnabled()
            viewCallback.onToggleListItem(item, checked)
        }
        val visibleName = if (item.kind == RuleKind.SUFFIX) scope else item.host
        holder.hostTextView.text = if (needsReview) context.getString(R.string.rule_needs_review, visibleName)
            else visibleName
        holder.redirectionTextView?.text = item.getRedirection()
        holder.itemView.setOnClickListener { checkbox.performClick() }
        holder.itemView.setOnLongClickListener {
            isBound(holder, item) && viewCallback.startAction(item, holder.itemView)
        }
    }

    private fun isBound(holder: ViewHolder, item: HostListItem): Boolean {
        val position = holder.bindingAdapterPosition
        return holder.bindingAdapter === this && position in 0 until itemCount &&
            peek(position)?.getId() == item.getId()
    }

    override fun onViewRecycled(holder: ViewHolder) {
        holder.clear()
        super.onViewRecycled(holder)
    }

    /**
     * Host rule row, with optional redirect subtext.
     *
     * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
     */
    open class ViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        @JvmField
        val enabledCheckBox: CompoundButton = itemView.findViewById(R.id.checkbox_list_checkbox)

        @JvmField
        val hostTextView: TextView = itemView.findViewById(R.id.checkbox_list_text)

        @JvmField
        val redirectionTextView: TextView? = itemView.findViewById(R.id.checkbox_list_subtext)

        open fun clear() {
            enabledCheckBox.setOnCheckedChangeListener(null)
            enabledCheckBox.isEnabled = false
            enabledCheckBox.contentDescription = null
            enabledCheckBox.isChecked = true
            enabledCheckBox.isClickable = false
            hostTextView.text = ""
            redirectionTextView?.text = ""
            itemView.setOnClickListener(null)
            itemView.setOnLongClickListener(null)
            itemView.isClickable = false
            itemView.isLongClickable = false
            itemView.setBackgroundColor(Color.TRANSPARENT)
        }
    }

    private companion object {
        val DIFF_CALLBACK = object : DiffUtil.ItemCallback<HostListItem>() {
            override fun areItemsTheSame(oldItem: HostListItem, newItem: HostListItem): Boolean =
                oldItem.getId() == newItem.getId()

            override fun areContentsTheSame(oldItem: HostListItem, newItem: HostListItem): Boolean =
                oldItem == newItem
        }
    }
}
