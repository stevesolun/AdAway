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

package org.adaway.model.root

import android.content.Context
import androidx.annotation.WorkerThread
import com.topjohnwu.superuser.Shell
import com.topjohnwu.superuser.ShellUtils.escapedString
import org.adaway.model.root.ShellUtils.isBundledExecutableRunning
import org.adaway.model.root.ShellUtils.killBundledExecutable
import org.adaway.model.root.ShellUtils.mergeAllLines
import org.adaway.model.root.ShellUtils.runBundledExecutable
import timber.log.Timber
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.util.regex.Pattern

internal object TcpdumpUtils {
    const val TCPDUMP_CAPTURE_ENABLED = false
    private const val TCPDUMP_EXECUTABLE = "tcpdump"
    private const val TCPDUMP_LOG = "dns_log.txt"
    private const val TCPDUMP_HOSTNAME_REGEX = """(?:A\?|AAAA\?)\s(\S+)\.\s"""
    private val TCPDUMP_HOSTNAME_PATTERN = Pattern.compile(TCPDUMP_HOSTNAME_REGEX)

    /** @return `true` if tcpdump is running. */
    @JvmStatic
    fun isTcpdumpRunning(): Boolean =
        TCPDUMP_CAPTURE_ENABLED && isBundledExecutableRunning(TCPDUMP_EXECUTABLE)

    /**
     * Start tcpdump.
     *
     * @param context The application context. Not required while capture is disabled.
     * @return `true` if starting worked.
     */
    @JvmStatic
    fun startTcpdump(context: Context?): Boolean {
        if (!TCPDUMP_CAPTURE_ENABLED) {
            Timber.w("Root tcpdump DNS logging is disabled pending a maintained native capture path.")
            return false
        }
        stopTcpdump()
        clearLogFile(context!!)

        val file = getLogFile(context)
        try {
            if (!file.exists() && !file.createNewFile()) return false
        } catch (e: IOException) {
            Timber.e(e, "Problem while getting cache directory!")
            return false
        }

        // All interfaces, non-promiscuous, line-buffered verbose output without timestamps.
        val parameters = "-i any -p -l -v -t -s 512 'udp dst port 53' >> ${escapedString(file.absolutePath)} 2>&1"
        return runBundledExecutable(context, TCPDUMP_EXECUTABLE, parameters)
    }

    /** Stop tcpdump. */
    @JvmStatic
    fun stopTcpdump() {
        if (!TCPDUMP_CAPTURE_ENABLED) return
        killBundledExecutable(TCPDUMP_EXECUTABLE)
    }

    /** Stop an old installation's capture process during background model initialization. */
    @WorkerThread
    @JvmStatic
    fun cleanupLegacyTcpdump() {
        killBundledExecutable(TCPDUMP_EXECUTABLE)
    }

    /** Check if the system includes a tcpdump binary. */
    @JvmStatic
    fun checkSystemTcpdump() {
        try {
            val result = Shell.cmd("tcpdump --version").exec()
            val status = if (result.code == 0) "present" else "missing (${result.code})"
            Timber.i("Tcpdump $status\n${mergeAllLines(result.out)}")
        } catch (exception: Exception) {
            Timber.w(exception, "Failed to check system tcpdump binary.")
        }
    }

    /**
     * @param context The application context.
     * @return The tcpdump log file.
     */
    @JvmStatic
    fun getLogFile(context: Context): File = File(context.cacheDir, TCPDUMP_LOG)

    /**
     * @param context The application context. Not required while capture is disabled.
     * @return The distinct hostnames in the tcpdump log, in order of first appearance.
     */
    @JvmStatic
    fun getLogs(context: Context?): List<String> {
        if (!TCPDUMP_CAPTURE_ENABLED) return emptyList()
        val logPath = getLogFile(context!!).toPath()
        if (!Files.exists(logPath)) return emptyList()
        return try {
            Files.lines(logPath).use { lines ->
                lines.iterator().asSequence().mapNotNull(::getTcpdumpHostname).distinct().toMutableList()
            }
        } catch (exception: IOException) {
            Timber.e(exception, "Can not get cache directory.")
            emptyList()
        }
    }

    /**
     * Truncate an existing tcpdump log file.
     *
     * @param context The application context.
     */
    @JvmStatic
    fun clearLogFile(context: Context): Boolean {
        val file = getLogFile(context)
        if (!file.exists()) return true
        return try {
            FileOutputStream(file, false).use { /* Opening the stream truncates the file. */ }
            true
        } catch (exception: IOException) {
            Timber.e(exception, "Error while truncating the tcpdump file!")
            false
        }
    }

    /**
     * @param input One line from the DNS log.
     * @return A hostname or `null` if there is no DNS query in the input.
     */
    @JvmStatic
    private fun getTcpdumpHostname(input: String): String? {
        val matcher = TCPDUMP_HOSTNAME_PATTERN.matcher(input)
        if (matcher.find()) return matcher.group(1)
        Timber.d("Does not find: %s.", input)
        return null
    }
}
