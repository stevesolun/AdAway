package org.adaway.ui.prefs.exclusion

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import org.adaway.databinding.VpnExcludedAppEntryBinding

/**
 * [RecyclerView.Adapter] for [PrefsVpnExcludedAppsActivity].
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
internal open class UserAppRecycleViewAdapter(
    private val controller: ExcludedAppController,
) : RecyclerView.Adapter<UserAppRecycleViewAdapter.ViewHolder>() {
    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return ViewHolder(VpnExcludedAppEntryBinding.inflate(inflater, parent, false))
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val application = controller.getUserApplications().getOrNull(position) ?: return
        val binding = holder.binding
        binding.rowLayout.setOnClickListener { binding.excludedSwitch.toggle() }
        binding.iconImageView.setImageDrawable(application.icon)
        binding.nameTextView.text = application.name
        binding.packageTextView.text = application.packageName
        binding.excludedSwitch.apply {
            // Do not write the new row's state through the previous row's listener.
            setOnCheckedChangeListener(null)
            isChecked = application.excluded
            setOnCheckedChangeListener { _, checked ->
                if (checked) {
                    controller.excludeApplications(application)
                } else {
                    controller.includeApplications(application)
                }
            }
        }
    }

    override fun getItemCount(): Int = controller.getUserApplications().size

    /**
     * View holder for a user application row.
     *
     * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
     */
    open class ViewHolder(
        @JvmField val binding: VpnExcludedAppEntryBinding,
    ) : RecyclerView.ViewHolder(binding.root)
}
