package org.adaway.ui.home

import android.view.View
import android.widget.TextView
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import org.adaway.R
import org.adaway.vpn.VpnSession
import java.text.NumberFormat

/** Sample only while the screen is visible; packet handling never wakes the UI. */
internal class VpnSessionSummary(private val label: TextView) : DefaultLifecycleObserver, Runnable {
    private val format = NumberFormat.getIntegerInstance(label.resources.configuration.locales[0])
    private var started = false
    private var connected = false
    private var displayed = -1L

    override fun onStart(owner: LifecycleOwner) {
        started = true
        run()
    }

    override fun onStop(owner: LifecycleOwner) {
        started = false
        label.removeCallbacks(this)
    }

    fun setConnected(value: Boolean) {
        connected = value
        run()
    }

    override fun run() {
        label.removeCallbacks(this)
        if (!started) return
        val session = VpnSession.current
        if (!connected || session == null) {
            label.visibility = View.GONE
            return
        }
        val count = session.blockedRequests
        if (count != displayed) {
            label.text = label.context.getString(R.string.home_session_blocks, format.format(count))
            displayed = count
        }
        label.visibility = View.VISIBLE
        label.postDelayed(this, 1_000)
    }
}
