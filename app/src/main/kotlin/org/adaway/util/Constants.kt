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

object Constants {
    const val PREFS_NAME = "preferences"
    const val PREFS_FILTER_SETS = "filter_sets"
    const val PREFS_SOURCE_SCHEDULES = "source_schedules"
    const val PREFS_PENDING_SOURCE_APPLY = "pending_source_apply"

    const val LOCALHOST_IPV4 = "127.0.0.1"
    const val LOCALHOST_IPV6 = "::1"
    const val BOGUS_IPV4 = "0.0.0.0"
    const val LOCALHOST_HOSTNAME = "localhost"

    const val HOSTS_FILENAME = "hosts"
    const val DEFAULT_HOSTS_FILENAME = "default_hosts"
    @JvmField val LINE_SEPARATOR: String = System.getProperty("line.separator") ?: "\n"

    const val COMMAND_CHOWN = "chown 0:0"
    const val COMMAND_CHMOD_644 = "chmod 644"

    const val ANDROID_SYSTEM_ETC_HOSTS = "/system/etc/" + HOSTS_FILENAME
}
