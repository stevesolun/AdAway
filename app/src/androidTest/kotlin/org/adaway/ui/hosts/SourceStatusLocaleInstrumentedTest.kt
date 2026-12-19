package org.adaway.ui.hosts

import android.content.Context
import android.content.res.Configuration
import android.view.ContextThemeWrapper
import android.widget.FrameLayout
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.adaway.R
import org.adaway.db.entity.HostsSource
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.time.ZonedDateTime
import java.util.Locale

@RunWith(AndroidJUnit4::class)
class SourceStatusLocaleInstrumentedTest {
    @Test
    fun englishUpdateAgesIncludeTheElapsedTimePhrase() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        for (locale in listOf(Locale.US, Locale.UK)) {
            val config = Configuration(app.resources.configuration).apply { setLocale(locale) }
            val context = app.createConfigurationContext(config)
            val recent = context.getString(R.string.hosts_source_few_minutes)
            val hours = context.resources.getQuantityString(R.plurals.hosts_source_hours, 2, 2)
            assertEquals("Updated less than an hour ago", context.getString(R.string.filter_last_updated, recent))
            assertEquals("Updated 2 hours ago", context.getString(R.string.filter_last_updated, hours))
        }
    }

    @Test
    fun sourceAgeUsesTheTranslatedTemplateWhenTheDurationIncludesAgo() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val config = Configuration(app.resources.configuration).apply { setLocale(Locale.JAPAN) }
        val context = app.createConfigurationContext(config)
        val recent = context.getString(R.string.hosts_source_few_minutes)
        assertEquals("最後の更新 数分前", context.getString(R.string.filter_last_updated, recent))
    }

    @Test
    fun hebrewRowLocalizesBothStatusLinesAndRebindsWithoutChangingSelection() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val configuration = Configuration(app.resources.configuration).apply {
            setLocale(Locale.forLanguageTag("he-IL"))
            fontScale = 1.5f
        }
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val context = ContextThemeWrapper(app.createConfigurationContext(configuration), R.style.Theme_AdAway)
            val callback = object : HostsSourcesViewCallback {
                override fun getContext(): Context = app
                override fun setEnabled(source: HostsSource, enabled: Boolean) = error("Unexpected toggle")
                override fun setGroupEnabled(sourceIds: List<Int>, enabled: Boolean) = error("Unexpected group change")
                override fun updateSource(source: HostsSource) = error("Unexpected update")
                override fun updateAllSources() = error("Unexpected update")
                override fun requestAddCustomSource() = error("Unexpected add")
                override fun edit(source: HostsSource) = error("Unexpected edit")
            }
            val adapter = CategorizedSourcesAdapter(callback, SourceCategoryViewState(SavedStateHandle()))
            val source = HostsSource().apply {
                setId(42)
                setLabel("Example")
                setUrl("https://example.invalid/hosts")
                setEnabled(true)
                setLocalModificationDate(ZonedDateTime.now().minusMinutes(2))
                setSkippedCount(2)
            }
            adapter.updateSources(listOf(source))
            val holder = adapter.onCreateViewHolder(FrameLayout(context), adapter.getItemViewType(1))
                as CategorizedSourcesAdapter.SourceViewHolder
            adapter.onBindViewHolder(holder, 1)
            assertEquals("עודכן לפני כמה דקות\nהושמטו 2 שורות", holder.status.text.toString())

            source.setEnabled(false)
            source.setSkippedCount(1)
            source.setFilterListId(7)
            adapter.updateSources(listOf(source))
            adapter.onBindViewHolder(holder, 1)
            assertEquals(
                "לא פעיל\nFilterLists.com \u2022 תמיכה מוגבלת: תחביר לא מוכר \u2022 שורה אחת הושמטה",
                holder.status.text.toString(),
            )

            source.setEnabled(true)
            source.setOnlineModificationDate(ZonedDateTime.now())
            source.setSkippedCount(0)
            source.setFilterListId(null)
            source.setFilterListCompatibility("Domain extraction only")
            adapter.updateSources(listOf(source))
            adapter.onBindViewHolder(holder, 1)
            assertEquals("עדכון זמין\nFilterLists.com \u2022 חילוץ שמות מתחם בלבד", holder.status.text.toString())

            source.setFilterListCompatibility(null)
            source.setLocalModificationDate(null)
            adapter.updateSources(listOf(source))
            adapter.onBindViewHolder(holder, 1)
            assertEquals("טרם עודכן", holder.status.text.toString())

            source.setSize(42)
            adapter.updateSources(listOf(source))
            adapter.onBindViewHolder(holder, 1)
            assertEquals(context.getString(R.string.filter_update_available), holder.status.text.toString())

            source.setLastDownloadError("Hosts source contains no supported rules")
            adapter.updateSources(listOf(source))
            adapter.onBindViewHolder(holder, 1)
            assertEquals(context.getString(R.string.filter_source_previous_rules), holder.error.text.toString())
            assertEquals(Int.MAX_VALUE, holder.error.maxLines)
            source.setSize(0)
            adapter.updateSources(listOf(source))
            adapter.onBindViewHolder(holder, 1)
            assertEquals(context.getString(R.string.filter_source_no_dns_rules), holder.error.text.toString())

            source.setLastDownloadError("HTTP 503")
            adapter.updateSources(listOf(source))
            adapter.onBindViewHolder(holder, 1)
            assertEquals(context.getString(R.string.filter_source_download_error, "HTTP 503"), holder.error.text.toString())
            assertEquals(holder.defaultErrorMaxLines, holder.error.maxLines)
        }
    }
}
