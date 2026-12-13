package org.adaway.ui

import android.content.Context
import android.content.res.Configuration
import android.text.Layout
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.View.MeasureSpec
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.adaway.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale
import kotlin.math.roundToInt

@RunWith(AndroidJUnit4::class)
class VpnLayoutInstrumentedTest {
    @Test
    fun discoverSwitchesHaveSeparateTargetsAtLargeText() = inBothDirections { context, rtl ->
        val view = LayoutInflater.from(context).inflate(R.layout.fragment_discover_filterlists, null)
        val compatible = view.findViewById<TextView>(R.id.filterlistsCompatibleOnlySwitch)
        val subscribed = view.findViewById<TextView>(R.id.filterlistsShowSubscribedSwitch)
        val density = context.resources.displayMetrics.density
        for (width in listOf(320, 412)) {
            view.measureAtWidth(width)
            val gap = if (rtl) compatible.left - subscribed.right else subscribed.left - compatible.right
            assertTrue("Adjacent filter switches have only ${gap / density}dp between them", gap >= 8 * density - 1)
            for (switch in listOf(compatible, subscribed)) {
                assertTrue(switch.isClickable && switch.height >= 48 * density - 1)
                val text = requireNotNull(switch.layout)
                assertEquals(switch.text.length, text.getLineEnd(text.lineCount - 1))
                assertTrue(text.height <= switch.height - switch.compoundPaddingTop - switch.compoundPaddingBottom)
                for (line in 0 until text.lineCount) {
                    assertEquals(0, text.getEllipsisCount(line))
                    assertTrue(text.getLineMax(line) <= text.width + 1)
                }
            }
        }
    }

    @Test
    fun dnsWarningsAndActionsFollowTheVpnStatusDirection() = inBothDirections { context, rtl ->
        val view = LayoutInflater.from(context).inflate(R.layout.home_content, null)
        val detail = view.findViewById<TextView>(R.id.leakStatusDetailTextView)
        val direction = if (rtl) Layout.DIR_RIGHT_TO_LEFT else Layout.DIR_LEFT_TO_RIGHT
        detail.text = listOf(
            context.getString(R.string.leak_status_mode_vpn_running),
            context.getString(R.string.leak_status_private_dns_off),
            context.getString(R.string.leak_status_private_dns_auto),
            context.getString(R.string.leak_status_private_dns_unknown),
            context.getString(R.string.leak_status_private_dns_provider, "dns.example.org"),
            context.getString(R.string.leak_status_doh_limited),
            context.getString(R.string.leak_status_doh_risk),
        ).joinToString("\n")
        view.findViewById<View>(R.id.leakStatusActions).visibility = View.VISIBLE
        val settings = view.findViewById<TextView>(R.id.leakPrivateDnsButton)
        settings.visibility = View.VISIBLE
        view.findViewById<View>(R.id.leakVpnSettingsButton).visibility = View.VISIBLE
        view.measureAtWidth(360)
        for (label in listOf(detail, settings)) {
            val text = requireNotNull(label.layout)
            for (line in 0 until text.lineCount) {
                assertEquals("Wrong reading direction on line $line", direction, text.getParagraphDirection(line))
                assertEquals(0, text.getEllipsisCount(line))
            }
        }
    }

    private fun inBothDirections(check: (Context, Boolean) -> Unit) {
        val app = ApplicationProvider.getApplicationContext<Context>()
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            for (locale in listOf(Locale.US, Locale.forLanguageTag("he-IL"))) {
                val config = Configuration(app.resources.configuration).apply {
                    setLocale(locale)
                    fontScale = 1.6f
                }
                val context = ContextThemeWrapper(
                    app.createConfigurationContext(config), R.style.Theme_AdAway_NoActionBar_Content,
                )
                check(context, config.layoutDirection == View.LAYOUT_DIRECTION_RTL)
            }
        }
    }

    private fun View.measureAtWidth(dp: Int) {
        layoutDirection = resources.configuration.layoutDirection
        val width = (dp * resources.displayMetrics.density).roundToInt()
        measure(
            MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
        )
        layout(0, 0, width, measuredHeight)
    }
}
