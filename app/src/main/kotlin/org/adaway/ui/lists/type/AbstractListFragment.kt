package org.adaway.ui.lists.type

import android.graphics.Color
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.ActionMode
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.LiveData
import androidx.lifecycle.ViewModelProvider
import androidx.paging.CombinedLoadStates
import androidx.paging.LoadState
import androidx.paging.PagingData
import androidx.recyclerview.widget.LinearLayoutManager
import org.adaway.R
import org.adaway.databinding.HostsListsFragmentBinding
import org.adaway.db.entity.HostListItem
import org.adaway.db.entity.HostsSource
import org.adaway.db.entity.ListType.REDIRECTED
import org.adaway.ui.lists.ListsViewCallback
import org.adaway.ui.lists.ListsViewModel
import org.adaway.util.Clipboard

/**
 * Displays and manages one tab of [org.adaway.ui.lists.ListsActivity].
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
abstract class AbstractListFragment : Fragment(), ListsViewCallback {
    @JvmField
    protected var mViewModel: ListsViewModel? = null

    @JvmField
    protected var mActivity: FragmentActivity? = null

    private var binding: HostsListsFragmentBinding? = null
    private var releaseList: (() -> Unit)? = null
    private var searchWatcher: TextWatcher? = null
    private var mListLoading = true
    private var mListLoadFailed = false
    private var mActionMode: ActionMode? = null
    private var mActionCallback: ActionMode.Callback? = null
    private var mActionItem: HostListItem? = null
    private var mActionSourceView: View? = null
    private var activeDialog: AlertDialog? = null

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        val host = requireActivity()
        mActivity = host
        mViewModel = ViewModelProvider(host)[ListsViewModel::class.java]
        val views = HostsListsFragmentBinding.inflate(inflater, container, false)
        binding = views
        views.hostsSearchEditText.isSaveEnabled = false
        mListLoading = true
        mListLoadFailed = false
        val adapter = ListsAdapter(this, isTwoRowsItem())
        views.hostsListsList.setHasFixedSize(true)
        views.hostsListsList.layoutManager = LinearLayoutManager(host)
        views.hostsListsList.adapter = adapter
        views.hostsListsStateRetryButton.setOnClickListener { adapter.retry() }

        val pagesUpdated: () -> Unit = {
            if (binding === views) updateListState(views, adapter)
        }
        val loadStateChanged: (CombinedLoadStates) -> Unit = { states ->
            if (binding === views) {
                mListLoading = states.refresh is LoadState.Loading
                mListLoadFailed = states.refresh is LoadState.Error
                updateListState(views, adapter)
            }
        }
        adapter.addLoadStateListener(loadStateChanged)
        adapter.addOnPagesUpdatedListener(pagesUpdated)
        releaseList = {
            adapter.removeLoadStateListener(loadStateChanged)
            adapter.removeOnPagesUpdatedListener(pagesUpdated)
            views.hostsListsStateRetryButton.setOnClickListener(null)
            views.hostsListsList.adapter = null
        }
        val owner = viewLifecycleOwner
        mViewModel?.writeFailure?.observe(owner) { failure ->
            // A rolled-back transaction does not invalidate Room's paging source.
            if (failure != null) adapter.notifyItemRangeChanged(0, adapter.itemCount)
        }
        getData().observe(owner) { data -> adapter.submitData(owner.lifecycle, data) }
        return views.root
    }

    override fun onViewStateRestored(savedInstanceState: Bundle?) {
        super.onViewStateRestored(savedInstanceState)
        val views = binding ?: return
        val model = mViewModel ?: return
        val adapter = views.hostsListsList.adapter as ListsAdapter
        val editor = views.hostsSearchEditText
        // The shared query wins over any older tab-local hierarchy state.
        editor.setText(model.getSearchQuery())
        var updatingFromModel = false
        val watcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit

            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                if (!updatingFromModel && binding === views) model.search(s?.toString().orEmpty())
            }

            override fun afterTextChanged(s: Editable?) = Unit
        }
        searchWatcher = watcher
        editor.addTextChangedListener(watcher)
        model.getSearchQueryData().observe(viewLifecycleOwner) { query ->
            if (!query.contentEquals(editor.text)) {
                updatingFromModel = true
                try {
                    editor.setText(query)
                    editor.setSelection(query.length)
                } finally {
                    updatingFromModel = false
                }
            }
            updateListState(views, adapter)
        }
    }

    override fun onDestroyView() {
        ensureActionModeCanceled()
        activeDialog?.dismiss()
        activeDialog = null
        binding?.hostsSearchEditText?.removeTextChangedListener(searchWatcher)
        searchWatcher = null
        binding = null
        releaseList?.invoke()
        releaseList = null
        mViewModel = null
        mActivity = null
        super.onDestroyView()
    }

    private fun updateListState(views: HostsListsFragmentBinding, adapter: ListsAdapter) {
        val state = ListsUiState.resolve(
            mListLoading, mListLoadFailed, adapter.itemCount, mViewModel?.isSearching() == true,
        )
        val visible = state != ListsUiState.HIDDEN
        views.hostsListsStateContainer.visibility = if (visible) View.VISIBLE else View.GONE
        views.hostsListsList.visibility = if (visible) View.GONE else View.VISIBLE
        views.hostsListsStateProgress.visibility =
            if (state == ListsUiState.LOADING) View.VISIBLE else View.GONE
        views.hostsListsStateRetryButton.visibility =
            if (state == ListsUiState.LOAD_FAILED) View.VISIBLE else View.GONE

        val title = views.hostsListsStateTitle
        val message = views.hostsListsStateMessage
        when (state) {
            ListsUiState.LOADING -> {
                title.setText(R.string.lists_state_loading_title)
                message.setText(R.string.lists_state_loading_message)
            }
            ListsUiState.LOAD_FAILED -> {
                title.setText(R.string.lists_state_load_failed_title)
                message.setText(R.string.lists_state_load_failed_message)
            }
            ListsUiState.NO_RULES -> {
                title.setText(R.string.lists_state_no_rules_title)
                message.setText(R.string.lists_state_no_rules_message)
            }
            ListsUiState.NO_MATCHES -> {
                title.setText(R.string.lists_state_no_matches_title)
                message.setText(R.string.lists_state_no_matches_message)
            }
        }
    }

    override fun startAction(item: HostListItem, sourceView: View): Boolean {
        val host = mActivity ?: return false
        if (mActionMode != null || sourceView.parent !== binding?.hostsListsList) return false
        if (item.getSourceId() != HostsSource.USER_SOURCE_ID && !ListsViewModel.canMoveListItem(item)) return false
        mActionItem = item
        mActionSourceView = sourceView
        sourceView.setBackgroundColor(resources.getColor(R.color.selected_background, null))
        val callback = ItemActionCallback()
        mActionCallback = callback
        mActionMode = host.startActionMode(callback)
        if (mActionMode != null) return true
        clearAction()
        return false
    }

    // Each selection owns its callback. A deferred destroy must not clear a newer selection.
    private inner class ItemActionCallback : ActionMode.Callback {
        override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
            if (mActionCallback !== this) return false
            mode.setTitle(R.string.checkbox_list_context_title)
            mode.menuInflater.inflate(R.menu.checkbox_list_context, menu)
            return true
        }

        override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean {
            if (mActionCallback !== this) return false
            val item = mActionItem ?: return false
            val editable = item.getSourceId() == HostsSource.USER_SOURCE_ID
            menu.findItem(R.id.edit_action).isVisible = editable
            menu.findItem(R.id.delete_action).isVisible = editable
            menu.findItem(R.id.move_action).isVisible = ListsViewModel.canMoveListItem(item)
            return true
        }

        override fun onActionItemClicked(mode: ActionMode, menuItem: MenuItem): Boolean {
            if (mActionCallback !== this) return false
            val item = mActionItem ?: return false
            val model = mViewModel ?: return false
            when (menuItem.itemId) {
                R.id.edit_action -> {
                    if (item.getSourceId() != HostsSource.USER_SOURCE_ID) return false
                    editItem(item)
                }
                R.id.move_action -> model.moveListItem(item)
                R.id.delete_action -> {
                    if (item.getSourceId() != HostsSource.USER_SOURCE_ID) return false
                    deleteItem(item)
                }
                else -> return false
            }
            ensureActionModeCanceled()
            return true
        }

        override fun onDestroyActionMode(mode: ActionMode) {
            if (mActionCallback === this) clearAction()
        }
    }

    open fun ensureActionModeCanceled() {
        val mode = mActionMode ?: return
        mode.finish()
        if (mActionMode === mode) clearAction()
    }

    private fun clearAction() {
        mActionSourceView?.setBackgroundColor(Color.TRANSPARENT)
        mActionItem = null
        mActionSourceView = null
        mActionCallback = null
        mActionMode = null
    }

    override fun copyHostToClipboard(item: HostListItem): Boolean {
        val host = mActivity ?: return false
        Clipboard.copyHostToClipboard(host, item.getHost())
        return true
    }

    override fun onToggleListItem(item: HostListItem, isChecked: Boolean) {
        val host = mActivity ?: return
        // A downloaded wildcard allow has no valid block override. Toggle only that row.
        if (item.getSourceId() == HostsSource.USER_SOURCE_ID || isChecked || !ListsViewModel.canMoveListItem(item)) {
            mViewModel?.setItemEnabled(item, isChecked)
            return
        }
        val message = if (item.getType() == REDIRECTED) {
            R.string.checkbox_list_override_redirect_message
        } else {
            R.string.checkbox_list_override_downloaded_message
        }
        val builder = AlertDialog.Builder(host)
            .setTitle(R.string.checkbox_list_context_move)
            .setMessage(message)
            .setNegativeButton(android.R.string.no, null)
        showRuleDialog(builder, android.R.string.yes) { it.moveListItem(item) }
    }

    protected abstract fun getData(): LiveData<PagingData<HostListItem>>

    protected open fun isTwoRowsItem(): Boolean = false

    abstract fun addItem()

    protected abstract fun editItem(item: HostListItem)

    protected open fun deleteItem(item: HostListItem) {
        val host = mActivity ?: return
        val builder = AlertDialog.Builder(host)
            .setTitle(R.string.list_delete_confirm_title)
            .setMessage(getString(R.string.list_delete_confirm_message, item.scopeLabel(host)))
            .setNegativeButton(R.string.button_cancel, null)
        showRuleDialog(builder, R.string.list_delete_confirm_action) { it.removeListItem(item) }
    }

    protected fun showRuleDialog(
        builder: AlertDialog.Builder,
        @StringRes positiveButton: Int,
        onConfirm: (ListsViewModel) -> Unit,
    ): AlertDialog? {
        val host = mActivity ?: return null
        if (host.isFinishing || host.isDestroyed) return null
        activeDialog?.dismiss()
        val dialog = builder.setPositiveButton(positiveButton) { clicked, _ ->
            // Button events can be queued when the old view or dialog is dismissed.
            val model = mViewModel ?: return@setPositiveButton
            if (clicked !== activeDialog || activeDialog?.isShowing != true) return@setPositiveButton
            if (host.isFinishing || host.isDestroyed) return@setPositiveButton
            clicked.dismiss()
            onConfirm(model)
        }.create()
        activeDialog = dialog
        dialog.setOnDismissListener {
            if (activeDialog === dialog) activeDialog = null
        }
        dialog.show()
        return dialog
    }
}
