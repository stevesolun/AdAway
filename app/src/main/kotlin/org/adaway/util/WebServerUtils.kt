/*
 * Copyright (C) 2011-2012 Dominik Schürmann <dominik@dominikschuermann.de>
 *
 * This file is part of AdAway.
 *
 * AdAway is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * AdAway is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with AdAway.  If not, see <http://www.gnu.org/licenses/>.
 *
 */

package org.adaway.util

import android.content.Context
import androidx.annotation.StringRes
import androidx.annotation.WorkerThread
import okhttp3.OkHttpClient
import okhttp3.Request
import org.adaway.R
import org.adaway.model.root.ShellUtils.isBundledExecutableRunning
import org.adaway.model.root.ShellUtils.killBundledExecutable
import timber.log.Timber
import java.io.IOException
import java.net.ConnectException
import javax.net.ssl.SSLHandshakeException

/**
 * Utilities to control web server execution.
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
object WebServerUtils {
    const val TEST_URL = "https://localhost/internal-test"
    private const val WEB_SERVER_ENABLED = false
    private const val WEB_SERVER_EXECUTABLE = "webserver"

    /**
     * Retained entry point for callers; the bundled web server is unavailable.
     *
     * @param context The application context.
     */
    @JvmStatic
    fun startWebServer(context: Context?) {
        if (!isWebServerAvailable(context)) {
            Timber.w("Bundled web server executable is not available.")
            return
        }
        Timber.d("Starting web server…")
    }

    /** Stop the web server only when enabled; legacy cleanup uses [cleanupLegacyWebServer]. */
    @JvmStatic
    fun stopWebServer() {
        if (!WEB_SERVER_ENABLED) return
        killBundledExecutable(WEB_SERVER_EXECUTABLE)
    }

    /** Stop an old installation's server during background model initialization. */
    @JvmStatic
    @WorkerThread
    fun cleanupLegacyWebServer() {
        killBundledExecutable(WEB_SERVER_EXECUTABLE)
    }

    /** @return `true` if the web server is running, `false` otherwise. */
    @JvmStatic
    fun isWebServerRunning(): Boolean =
        WEB_SERVER_ENABLED && isBundledExecutableRunning(WEB_SERVER_EXECUTABLE)

    @JvmStatic
    fun isWebServerAvailable(context: Context?): Boolean = WEB_SERVER_ENABLED

    /** @return The web server state description. */
    @JvmStatic
    @StringRes
    fun getWebServerState(): Int {
        if (!WEB_SERVER_ENABLED) return R.string.pref_webserver_state_unavailable
        val client = OkHttpClient()
        val request = Request.Builder().url(TEST_URL).build()
        return try {
            client.newCall(request).execute().use { response ->
                if (response.isSuccessful) {
                    R.string.pref_webserver_state_running_and_installed
                } else {
                    R.string.pref_webserver_state_not_running
                }
            }
        } catch (_: SSLHandshakeException) {
            R.string.pref_webserver_state_running_not_installed
        } catch (_: ConnectException) {
            R.string.pref_webserver_state_not_running
        } catch (e: IOException) {
            Timber.w(e, "Failed to test web server.")
            R.string.pref_webserver_state_not_running
        }
    }
}
