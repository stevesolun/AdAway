package org.adaway.db

import android.database.AbstractCursor
import android.database.Cursor
import android.os.SystemClock
import org.adaway.db.entity.ListType.REDIRECTED
import org.adaway.util.Hostnames
import timber.log.Timber
import java.util.regex.Pattern

/**
 * Forward-only root hosts cursor over priority-ordered active host scans.
 * Large syncs can stream an export without materializing a second million-row table.
 */
class ActiveRootHostsCursor(
    private val cursors: List<Cursor>,
    private val trackResolvedHosts: List<Boolean>,
    exactAllowedHosts: Collection<String>,
    suffixAllowedHosts: Collection<String>,
    private val wildcardAllowedHosts: List<Pattern>
) : AbstractCursor() {
    private val resolved = HashSet<String>()
    private val exact = exactAllowedHosts.mapTo(HashSet(exactAllowedHosts.size), Hostnames::normalize)
    private val suffixes = suffixAllowedHosts.takeIf { it.isNotEmpty() }?.let(::SuffixAllowMatcher)
    private var cursorIndex = 0
    private var readCount = 0
    private var emittedCount = 0
    private var duplicateCount = 0
    private var allowedCount = 0
    private var totalEmitted = 0
    private var startedAt = SystemClock.elapsedRealtime()
    private var exhausted = false
    private var host: String? = null
    private var type = 0
    private var redirection: String? = null

    init {
        require(cursors.size == trackResolvedHosts.size)
    }

    override fun getCount(): Int = if (exhausted) totalEmitted else Int.MAX_VALUE

    override fun getColumnNames(): Array<String> = arrayOf("host", "type", "redirection")

    override fun onMove(oldPosition: Int, newPosition: Int): Boolean {
        if (newPosition < oldPosition) return false
        for (position in oldPosition until newPosition) {
            if (!moveForwardOneRow()) return false
        }
        return true
    }

    override fun getString(columnIndex: Int): String? = when (columnIndex) {
        0 -> host
        2 -> redirection
        else -> type.toString()
    }

    override fun getInt(columnIndex: Int): Int =
        if (columnIndex == 1) type else Integer.parseInt(getString(columnIndex))

    override fun getShort(columnIndex: Int): Short = getInt(columnIndex).toShort()
    override fun getLong(columnIndex: Int): Long = getInt(columnIndex).toLong()
    override fun getFloat(columnIndex: Int): Float = getInt(columnIndex).toFloat()
    override fun getDouble(columnIndex: Int): Double = getInt(columnIndex).toDouble()
    override fun isNull(columnIndex: Int): Boolean = columnIndex == 2 && redirection == null

    override fun close() {
        if (isClosed) return
        var failure: Throwable? = null
        try {
            for (cursor in cursors) {
                try {
                    cursor.close()
                } catch (error: RuntimeException) {
                    if (failure == null) failure = error else failure.addSuppressed(error)
                }
            }
        } finally {
            super.close()
        }
        if (failure != null) throw failure
    }

    private fun moveForwardOneRow(): Boolean {
        while (cursorIndex < cursors.size) {
            val cursor = cursors[cursorIndex]
            val track = trackResolvedHosts[cursorIndex]
            while (cursor.moveToNext()) {
                readCount++
                val candidate = cursor.getString(0)
                if (resolved.isNotEmpty() && candidate in resolved) {
                    duplicateCount++
                    continue
                }

                val rule = cursor.getInt(1)
                if (track) resolved.add(candidate)
                if (rule != REDIRECTED.getValue() && isAllowed(candidate)) {
                    allowedCount++
                    continue
                }

                host = candidate
                type = rule
                redirection = cursor.getString(2)
                emittedCount++
                totalEmitted++
                return true
            }

            Timber.i(
                "ActiveRootHostsCursor phase=%d read=%d emitted=%d duplicateSkipped=%d " +
                    "allowedSkipped=%d resolvedHosts=%d ms=%d",
                cursorIndex, readCount, emittedCount, duplicateCount, allowedCount,
                resolved.size, SystemClock.elapsedRealtime() - startedAt
            )
            cursorIndex++
            startedAt = SystemClock.elapsedRealtime()
            readCount = 0
            emittedCount = 0
            duplicateCount = 0
            allowedCount = 0
        }

        host = null
        redirection = null
        exhausted = true
        return false
    }

    private fun isAllowed(host: String): Boolean =
        host in exact || suffixes?.matches(host) == true || wildcardAllowedHosts.any { it.matcher(host).matches() }

    private class SuffixAllowMatcher(suffixes: Collection<String>) {
        private class Node {
            val children = HashMap<String, Node>()
            var terminal = false
        }

        private val root = Node()

        init {
            for (raw in suffixes) {
                val suffix = Hostnames.normalize(raw)
                var node = root
                var end = suffix.length
                while (end > 0) {
                    val dot = suffix.lastIndexOf('.', end - 1)
                    val label = suffix.substring(dot + 1, end)
                    node = node.children.getOrPut(label) { Node() }
                    end = dot
                }
                node.terminal = true
            }
        }

        fun matches(host: String): Boolean {
            var node = root
            var end = host.length
            while (end > 0) {
                val dot = host.lastIndexOf('.', end - 1)
                node = node.children[host.substring(dot + 1, end)] ?: return false
                if (node.terminal) return true
                end = dot
            }
            return false
        }
    }
}
