package org.adaway.ui.lists.type

import android.content.Context
import android.content.res.Configuration
import android.text.BidiFormatter
import android.text.TextDirectionHeuristics
import android.view.ContextThemeWrapper
import android.view.View.MeasureSpec
import android.widget.FrameLayout
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.paging.PagingData
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.adaway.R
import org.adaway.db.entity.HostListItem
import org.adaway.db.entity.ListType
import org.adaway.db.entity.RuleKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class ListsAdapterAccessibilityInstrumentedTest {
    @Test
    fun interruptedRefreshBindsTheFinalRuleAndItsSwitch() {
        val source = rule(1, ListType.BLOCKED, "beta-source.invalid")
        val added = rule(2, ListType.BLOCKED, "beta-new.invalid")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val initial = CountDownLatch(1)
        val filtered = CountDownLatch(1)
        lateinit var owner: RowOwner
        lateinit var adapter: ListsAdapter
        lateinit var list: RecyclerView

        fun visibleRow(): ListsAdapter.ViewHolder {
            val size = MeasureSpec.makeMeasureSpec(1080, MeasureSpec.EXACTLY)
            list.measure(size, size)
            list.layout(0, 0, 1080, 1080)
            return list.findViewHolderForAdapterPosition(0) as ListsAdapter.ViewHolder
        }

        instrumentation.runOnMainSync {
            val app = ApplicationProvider.getApplicationContext<Context>()
            val context = ContextThemeWrapper(app, R.style.Theme_AdAway)
            owner = RowOwner()
            owner.lifecycle.currentState = Lifecycle.State.STARTED
            adapter = ListsAdapter(BlockedHostsFragment(), false)
            list = RecyclerView(context)
            list.layoutManager = LinearLayoutManager(context)
            list.itemAnimator = null
            list.adapter = adapter
            adapter.addOnPagesUpdatedListener { initial.countDown() }
            adapter.submitData(owner.lifecycle, PagingData.from(listOf(source)))
        }
        try {
            assertTrue(initial.await(5, TimeUnit.SECONDS))
            instrumentation.runOnMainSync {
                assertTrue(visibleRow().hostTextView.text.contains(source.host))
                adapter.addOnPagesUpdatedListener { filtered.countDown() }
                // A Room insert starts a diff. Hide downloaded rules before it can dispatch.
                adapter.submitData(owner.lifecycle, PagingData.from(listOf(added, source)))
                adapter.submitData(owner.lifecycle, PagingData.from(listOf(added)))
            }
            assertTrue(filtered.await(5, TimeUnit.SECONDS))
            instrumentation.runOnMainSync {
                assertEquals(listOf(added), adapter.snapshot().items)
                val row = visibleRow()
                assertTrue("Stale rule label: " + row.hostTextView.text, row.hostTextView.text.contains(added.host))
                val description = row.enabledCheckBox.contentDescription
                assertTrue("Stale switch description: $description", description.contains(added.host))
            }
        } finally {
            instrumentation.runOnMainSync {
                list.adapter = null
                owner.lifecycle.currentState = Lifecycle.State.DESTROYED
            }
        }
    }

    @Test
    fun switchRebindReplacesDomainAndRuleTypeInEnglishAndHebrew() {
        val block = rule(1, ListType.BLOCKED, "0.0.0.0.example.invalid")
        val allow = rule(2, ListType.ALLOWED, "*.allowed.invalid")
        checkLabels(
            false,
            listOf(block, allow),
            listOf(R.string.lists_block_rule_label, R.string.lists_allow_rule_label),
        )
    }

    @Test
    fun sameHostAndTypeHaveDistinctExactAndSuffixLabelsOnRebind() {
        val exact = rule(4, ListType.BLOCKED, "same.invalid")
        val suffix = rule(5, ListType.BLOCKED, exact.host).apply { kind = RuleKind.SUFFIX }
        checkLabels(
            false,
            listOf(exact, suffix, rule(6, ListType.BLOCKED, exact.host)),
            List(3) { R.string.lists_block_rule_label },
        )
    }

    @Test
    fun redirectCheckboxNamesTheHostAndClearsBothRowsWhenRecycled() {
        val redirect = rule(3, ListType.REDIRECTED, "redirect.invalid")
        redirect.setRedirection("8.8.4.4")
        checkLabels(true, listOf(redirect), listOf(R.string.lists_redirect_rule_label))
    }

    private fun checkLabels(twoRows: Boolean, items: List<HostListItem>, labels: List<Int>) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val loaded = CountDownLatch(1)
        lateinit var owner: RowOwner
        lateinit var adapter: ListsAdapter
        instrumentation.runOnMainSync {
            owner = RowOwner()
            owner.lifecycle.currentState = Lifecycle.State.STARTED
            adapter = ListsAdapter(BlockedHostsFragment(), twoRows)
            adapter.addOnPagesUpdatedListener { loaded.countDown() }
            adapter.submitData(owner.lifecycle, PagingData.from(items))
        }
        try {
            assertTrue("Paging did not present the test rows", loaded.await(5, TimeUnit.SECONDS))
            instrumentation.runOnMainSync {
                val app = ApplicationProvider.getApplicationContext<Context>()
                for (locale in listOf(Locale.US, Locale.forLanguageTag("he-IL"))) {
                    val configuration = Configuration(app.resources.configuration).apply {
                        setLocale(locale)
                        fontScale = 1.5f
                    }
                    val context = ContextThemeWrapper(
                        app.createConfigurationContext(configuration), R.style.Theme_AdAway,
                    )
                    val holder = adapter.onCreateViewHolder(FrameLayout(context), 0)
                    val checkbox = holder.enabledCheckBox
                    for ((position, item) in items.withIndex()) {
                        adapter.onBindViewHolder(holder, position)
                        val name = checkbox.contentDescription.toString()
                        val domain = BidiFormatter.getInstance(locale)
                            .unicodeWrap(item.getHost(), TextDirectionHeuristics.LTR)
                        val suffix = item.kind == RuleKind.SUFFIX
                        val scope = if (suffix) context.getString(R.string.rule_suffix_scope, domain) else domain
                        assertEquals(context.getString(labels[position], scope), name)
                        assertTrue(name.contains(item.getHost()))
                        assertEquals(if (suffix) scope else item.host, holder.hostTextView.text.toString())
                        if (suffix) {
                            assertFalse(name == context.getString(labels[position], domain))
                            assertFalse(holder.hostTextView.text.toString() == item.host)
                        }
                        if (twoRows) {
                            assertEquals(item.getRedirection(), holder.redirectionTextView?.text.toString())
                        }
                        assertTrue(checkbox.isEnabled && checkbox.isClickable)
                        assertTrue(holder.itemView.isClickable && holder.itemView.isLongClickable)
                    }
                    adapter.onViewRecycled(holder)
                    assertNull(checkbox.contentDescription)
                    assertFalse(checkbox.isEnabled)
                    assertFalse(checkbox.isClickable)
                    assertFalse(holder.itemView.isClickable)
                    assertFalse(holder.itemView.isLongClickable)
                    assertTrue(holder.hostTextView.text.isEmpty())
                    assertTrue(holder.redirectionTextView?.text.isNullOrEmpty())
                    adapter.onBindViewHolder(holder, 0)
                    assertTrue(checkbox.contentDescription.toString().contains(items.first().getHost()))
                    assertTrue(checkbox.isEnabled && checkbox.isClickable)
                    assertTrue(holder.itemView.isClickable && holder.itemView.isLongClickable)
                }
            }
        } finally {
            instrumentation.runOnMainSync { owner.lifecycle.currentState = Lifecycle.State.DESTROYED }
        }
    }

    private class RowOwner : LifecycleOwner {
        override val lifecycle = LifecycleRegistry(this)
    }

    private fun rule(id: Int, type: ListType, host: String) = HostListItem().apply {
        setId(id)
        setType(type)
        setHost(host)
        setEnabled(true)
    }
}
