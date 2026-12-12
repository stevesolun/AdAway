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

package org.adaway.ui.lists.type

/**
 * Validate the entire multiline add before queuing any writes.
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
internal fun parseHostnames(input: String, validate: (String) -> Boolean): List<String>? {
    val hosts = mutableListOf<String>()
    for (line in input.splitToSequence('\n')) {
        // Match Java String.trim(), including the CR of a Windows line ending.
        val host = line.trim { it <= ' ' }
        if (host.isEmpty()) continue
        if (!validate(host)) return null
        hosts.add(host)
    }
    return hosts.takeIf { it.isNotEmpty() }
}
