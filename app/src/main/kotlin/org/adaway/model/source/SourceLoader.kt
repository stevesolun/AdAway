package org.adaway.model.source

import android.os.SystemClock
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteStatement
import org.adaway.db.dao.HostListItemDao
import org.adaway.db.entity.HostListItem
import org.adaway.db.entity.HostsSource
import org.adaway.db.entity.ListType
import org.adaway.db.entity.ListType.ALLOWED
import org.adaway.db.entity.ListType.BLOCKED
import org.adaway.db.entity.ListType.REDIRECTED
import org.adaway.db.entity.RuleKind
import org.adaway.db.entity.RuleKind.EXACT
import org.adaway.db.entity.RuleKind.SUFFIX
import org.adaway.util.Constants.BOGUS_IPV4
import org.adaway.util.Constants.LOCALHOST_HOSTNAME
import org.adaway.util.Constants.LOCALHOST_IPV4
import org.adaway.util.Constants.LOCALHOST_IPV6
import org.adaway.util.RegexUtils
import timber.log.Timber
import java.io.BufferedReader
import java.io.IOException
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.function.LongConsumer
import java.util.regex.Pattern

/**
 * Parses a [HostsSource] into a single import generation.
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
internal class SourceLoader @JvmOverloads constructor(
    private val source: HostsSource,
    private val generation: Int = 0,
) {
    class ExtractedRule(@JvmField val host: String, @JvmField val kind: RuleKind)

    @JvmOverloads
    fun parse(
        reader: BufferedReader,
        hostListItemDao: HostListItemDao,
        onBatchInserted: LongConsumer? = null,
    ): Int = parse(reader, hostListItemDao, null, onBatchInserted, null)

    /**
     * Returns skipped source lines. Progress counts accepted rows, before SQL deduplication.
     * A supplied database enables a compiled insert and a transaction spanning the source.
     */
    fun parse(
        reader: BufferedReader,
        hostListItemDao: HostListItemDao,
        db: SupportSQLiteDatabase?,
        onBatchInserted: LongConsumer?,
        sqlDeduper: SqlUpdateDeduper?,
    ): Int {
        val sourceId = source.id
        fun clearImport() {
            hostListItemDao.clearSourceHostsForGeneration(sourceId, generation)
            if (db != null) SqlUpdateDeduper.clearRootExportStage(db, sourceId, generation)
        }

        clearImport()
        val pipeline = Pipeline()
        val executor = Executors.newFixedThreadPool(PARSER_COUNT + 2) { task ->
            Thread(task, TAG).apply { priority = Thread.NORM_PRIORITY - 1 }
        }
        var succeeded = false
        var interrupted = false
        try {
            executor.execute(SourceReader(reader, pipeline))
            repeat(PARSER_COUNT) { executor.execute(HostListItemParser(source, pipeline)) }
            val writer = ItemInserter(
                pipeline, hostListItemDao, db, sourceId, generation, onBatchInserted, sqlDeduper,
            )
            val inserted = executor.submit(writer).get()
            val skipped = pipeline.skippedLines.get()
            if (inserted == 0 && skipped > 0) throw UnsupportedRulesException()
            if (skipped > 0) {
                Timber.w("Source %d: %d lines skipped (malformed or unrecognized format)", sourceId, skipped)
            }
            Timber.i("Source %d: %d host list items inserted, %d lines skipped.", sourceId, inserted, skipped)
            succeeded = true
            return skipped
        } catch (e: ExecutionException) {
            Timber.w("Failed to parse source %d.", sourceId)
            throw IllegalStateException("Failed to parse hosts source.", e)
        } catch (e: InterruptedException) {
            // A progress callback can consume the writer's interrupt. Keep the cancellation
            // visible until the transaction has either committed or rolled back.
            pipeline.failure.compareAndSet(null, e)
            Timber.w("Interrupted while parsing source %d.", sourceId)
            interrupted = true
            throw IllegalStateException("Interrupted while parsing hosts source.", e)
        } finally {
            executor.shutdownNow()
            // Even on cancellation, wait for the last possible writer before clearing its rows.
            while (!executor.isTerminated) {
                try {
                    executor.awaitTermination(1, TimeUnit.SECONDS)
                } catch (_: InterruptedException) {
                    interrupted = true
                }
            }
            try {
                if (!succeeded) clearImport()
            } finally {
                if (interrupted) Thread.currentThread().interrupt()
            }
        }
    }

    /** Bounded queues apply backpressure independently to the reader and parser workers. */
    private class Pipeline {
        val lines = LinkedBlockingQueue<String>(QUEUE_CAPACITY)
        val items = LinkedBlockingQueue<HostListItem>(QUEUE_CAPACITY)
        val skippedLines = AtomicInteger()
        val failure = AtomicReference<Throwable>()
        val endItem = HostListItem()
    }

    private class SourceReader(
        private val reader: BufferedReader,
        private val pipeline: Pipeline,
    ) : Runnable {
        private var conditionalDepth = 0

        override fun run() {
            try {
                readLines()
                // On failure the writer cancels all workers. Never block on a full queue then.
                repeat(PARSER_COUNT) { pipeline.lines.put(END_OF_QUEUE_MARKER) }
            } catch (t: Throwable) {
                pipeline.failure.compareAndSet(null, t)
                if (t is InterruptedException) Thread.currentThread().interrupt()
                Timber.w("Failed to read hosts source: %s", t.javaClass.simpleName)
            }
        }

        // Cap the line as it is read; BufferedReader.readLine() could allocate an unbounded string.
        private fun readLines() {
            val buffer = CharArray(8192)
            val line = StringBuilder()
            var firstCharacter = true
            val thread = Thread.currentThread()
            while (true) {
                val count = reader.read(buffer)
                if (count == -1) break
                for (i in 0 until count) {
                    if (thread.isInterrupted) throw InterruptedException()
                    val c = buffer[i]
                    if (firstCharacter) {
                        firstCharacter = false
                        if (c == '\ufeff') continue
                    }
                    if (c == '\n' || c == '\r') {
                        if (line.isNotEmpty()) {
                            emitLine(line.toString())
                            line.setLength(0)
                        }
                    } else {
                        if (line.length >= MAX_LINE_LENGTH) {
                            throw IOException("Hosts source line exceeds $MAX_LINE_LENGTH characters")
                        }
                        line.append(c)
                    }
                }
            }
            if (line.isNotEmpty()) emitLine(line.toString())
            if (conditionalDepth != 0) throw IOException("Unclosed filter conditional")
        }

        // Directives must be interpreted in file order, before parallel line parsing.
        private fun emitLine(line: String) {
            val first = line[0]
            if (conditionalDepth == 0 && first > ' ' && first != '!' && first != '#') {
                pipeline.lines.put(line)
                return
            }
            val text = line.trimLine()
            if (text.startsWith("!#")) {
                val directive = CONDITIONAL_DIRECTIVE.matcher(text)
                if (directive.matches()) {
                    val keyword = directive.group(1)
                    when {
                        keyword == "if" -> conditionalDepth++
                        conditionalDepth == 0 -> throw IOException("Unmatched filter conditional directive")
                        keyword == "endif" -> conditionalDepth--
                    }
                    return
                }
            }
            when {
                text.isEmpty() || text.startsWith('!') -> return
                text.startsWith('#') -> {
                    if (GLOBAL_COSMETIC_RULE.matcher(text).find()) pipeline.skippedLines.incrementAndGet()
                }
                conditionalDepth != 0 -> pipeline.skippedLines.incrementAndGet()
                else -> pipeline.lines.put(line)
            }
        }
    }

    private class HostListItemParser(
        private val source: HostsSource,
        private val pipeline: Pipeline,
    ) : Runnable {
        override fun run() {
            try {
                val allowList = source.isAllowEnabled
                while (true) {
                    val line = pipeline.lines.take()
                    if (line === END_OF_QUEUE_MARKER) {
                        pipeline.items.put(pipeline.endItem)
                        return
                    }
                    val valid = if (allowList) {
                        enqueueRule(parseAllowRule(line), ALLOWED)
                    } else {
                        parseHostListItems(line)
                    }
                    if (!valid) pipeline.skippedLines.incrementAndGet()
                }
            } catch (t: Throwable) {
                pipeline.failure.compareAndSet(null, t)
                if (t is InterruptedException) {
                    Thread.currentThread().interrupt()
                    Timber.w("Interrupted while parsing hosts list item.")
                }
            }
        }

        private fun parseHostListItems(line: String): Boolean {
            val matcher = HOSTS_PARSER_PATTERN.matcher(line)
            if (!matcher.matches()) return enqueueRule(extractRuleFromNonHostsSyntax(line), BLOCKED)

            val ip = matcher.group(1) ?: return false
            val type = when {
                ip == LOCALHOST_IPV4 || ip == BOGUS_IPV4 || ip == LOCALHOST_IPV6 -> BLOCKED
                source.isRedirectEnabled && RegexUtils.isValidIP(ip) -> {
                    // All aliases share this target. Never redirect them to a private or reserved IP.
                    if (RegexUtils.isPrivateOrReservedIp(ip)) return false
                    REDIRECTED
                }
                // Multi-token formats such as RPZ retain their own semantics.
                else -> return enqueueRule(extractRuleFromNonHostsSyntax(line), BLOCKED)
            }

            val start = matcher.start(2)
            val comment = line.indexOf('#', start)
            val aliases = HOSTS_ALIAS_PATTERN.matcher(line)
            aliases.region(start, if (comment < 0) line.length else comment)
            val target = if (type == REDIRECTED) ip else null
            var valid = true
            while (aliases.find()) {
                val hostname = aliases.group()
                // Count a partially malformed record once, but still process later aliases.
                if (hostname == LOCALHOST_HOSTNAME || !enqueue(hostname, type, EXACT, target)) valid = false
            }
            return valid
        }

        private fun parseAllowRule(line: String): ExtractedRule? {
            extractRuleFromNonHostsSyntax(line)?.let { return it }
            val rule = withoutInlineComment(line.trimLine()) ?: return null
            if (('*' !in rule && '?' !in rule) || !RegexUtils.isValidWildcardHostname(rule)) return null
            return ExtractedRule(rule, EXACT)
        }

        private fun enqueueRule(rule: ExtractedRule?, type: ListType): Boolean =
            rule != null && enqueue(rule.host, type, rule.kind, null)

        private fun enqueue(hostname: String, type: ListType, kind: RuleKind, target: String?): Boolean {
            val item = HostListItem()
            item.host = hostname
            val host = item.host
            if (type != ALLOWED) {
                if ('?' in host || '*' in host || !RegexUtils.isValidHostname(host)) return false
            } else if (!RegexUtils.isValidWildcardHostname(host)) {
                return false
            }
            item.type = type
            item.kind = kind
            item.isEnabled = true
            item.redirection = target
            item.sourceId = source.id
            pipeline.items.put(item)
            return true
        }
    }

    private class ItemInserter(
        private val pipeline: Pipeline,
        private val dao: HostListItemDao,
        private val db: SupportSQLiteDatabase?,
        private val sourceId: Int,
        private val generation: Int,
        private val onBatchInserted: LongConsumer?,
        sqlDeduper: SqlUpdateDeduper?,
    ) : Callable<Int> {
        private val deduper = if (db == null) null else sqlDeduper
        private var pendingRows = 0
        private var publishedRows = 0

        override fun call(): Int {
            val stats = if (Timber.forest().isNotEmpty()) InsertStats() else null
            if (db == null) return consumeBatches(null, true, stats)

            val insert = deduper?.compilePendingInsertStatement() ?: db.compileStatement(
                """INSERT INTO hosts_lists
                    (host, reverse_host, type, kind, enabled, redirection, source_id, generation)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?)"""
            )
            return insert.use {
                db.beginTransaction()
                try {
                    // A toggle during download must run wholly before or after the import.
                    val enabled = db.query(
                        "SELECT enabled FROM hosts_sources WHERE id = ?", arrayOf(sourceId),
                    ).use { cursor -> cursor.moveToFirst() && cursor.getInt(0) != 0 }
                    val inserted = consumeBatches(insert, enabled, stats)
                    pipeline.failure.get()?.let { throw IllegalStateException("Hosts source worker failed.", it) }
                    db.setTransactionSuccessful()
                    inserted
                } finally {
                    db.endTransaction()
                }
            }
        }

        private fun nextItem(): HostListItem {
            while (true) {
                pipeline.failure.get()?.let { throw IllegalStateException("Hosts source worker failed.", it) }
                try {
                    return pipeline.items.poll(100, TimeUnit.MILLISECONDS) ?: continue
                } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw IllegalStateException("Hosts source insert interrupted.", e)
                }
            }
        }

        private fun consumeBatches(
            statement: SupportSQLiteStatement?,
            sourceEnabled: Boolean,
            stats: InsertStats?,
        ): Int {
            // Both Room and the compiled statements consume synchronously, including a short tail.
            // Reuse this list directly; no array spread, slicing or copying of batches.
            val batch = ArrayList<HostListItem>(INSERT_BATCH_SIZE)
            var stopped = 0
            var accepted = 0
            while (stopped < PARSER_COUNT) {
                val item = nextItem()
                if (item === pipeline.endItem) {
                    stopped++
                    continue
                }
                batch.add(item)
                if (batch.size < INSERT_BATCH_SIZE) continue

                val start = stats?.startBatch() ?: 0L
                insertBatch(batch, statement, sourceEnabled)
                accepted += batch.size
                if (deduper != null) {
                    // Bound SQLite scratch space without committing any part of the source.
                    pendingRows += batch.size
                    if (pendingRows >= STAGED_FLUSH_ROWS) {
                        publishedRows += deduper.flushPendingRowsToHostsLists()
                        pendingRows = 0
                    }
                }
                stats?.recordBatch(start, batch.size, accepted)
                onBatchInserted?.accept(batch.size.toLong())
                batch.clear()
            }

            val start = stats?.startBatch() ?: 0L
            if (batch.isNotEmpty()) {
                insertBatch(batch, statement, sourceEnabled)
                accepted += batch.size
                stats?.recordTime(start)
            }
            pipeline.failure.get()?.let { throw IllegalStateException("Failed to read hosts source.", it) }
            val inserted = finishStaging(accepted, stats)
            if (batch.isNotEmpty()) onBatchInserted?.accept(batch.size.toLong())
            stats?.finish(inserted)
            return inserted
        }

        private fun insertBatch(
            batch: List<HostListItem>,
            statement: SupportSQLiteStatement?,
            sourceEnabled: Boolean,
        ) {
            if (statement == null) {
                for (i in batch.indices) batch[i].generation = generation
                dao.insert(batch)
                return
            }
            for (i in batch.indices) {
                val item = batch[i]
                item.isEnabled = item.isEnabled && sourceEnabled
                if (deduper != null) {
                    SqlUpdateDeduper.stagePending(statement, item, generation)
                } else {
                    insertDirect(statement, item)
                }
            }
        }

        private fun insertDirect(statement: SupportSQLiteStatement, item: HostListItem) {
            statement.clearBindings()
            statement.bindString(1, item.host)
            statement.bindString(2, item.reverseHost)
            statement.bindLong(3, item.type.value.toLong())
            statement.bindLong(4, item.kind.value.toLong())
            statement.bindLong(5, if (item.isEnabled) 1L else 0L)
            val redirection = item.redirection
            if (redirection == null) statement.bindNull(6) else statement.bindString(6, redirection)
            statement.bindLong(7, item.sourceId.toLong())
            statement.bindLong(8, generation.toLong())
            statement.executeInsert()
        }

        private fun finishStaging(accepted: Int, stats: InsertStats?): Int {
            if (db == null) return accepted
            val start = stats?.startBatch() ?: 0L
            if (deduper != null) {
                val flushed = publishedRows + deduper.flushPendingRowsToHostsLists()
                stats?.recordFlush(start, "staged import", flushed, accepted)
                return flushed
            }
            val staged = SqlUpdateDeduper.stageRootExportCandidates(db, sourceId, generation)
            stats?.recordFlush(start, "root-export stage", staged, accepted)
            return accepted
        }
    }

    /** Time only when logging is enabled. Rate-limit progress logs to one per two seconds. */
    private class InsertStats {
        private val startMs = SystemClock.elapsedRealtime()
        private var lastLogMs = startMs
        private var rowsSinceLog = 0
        private var totalDbMs = 0L

        fun startBatch(): Long = SystemClock.elapsedRealtimeNanos()

        fun recordTime(startNs: Long): Long {
            val elapsedMs = (SystemClock.elapsedRealtimeNanos() - startNs) / 1_000_000L
            totalDbMs += elapsedMs
            return elapsedMs
        }

        fun recordBatch(startNs: Long, count: Int, accepted: Int) {
            val batchMs = recordTime(startNs)
            rowsSinceLog += count
            val now = SystemClock.elapsedRealtime()
            if (now - lastLogMs < 2_000L) return
            Timber.i(
                "DB insert perf: win=%.0f rows/s, batch=%.0f rows/s " +
                    "(batchSize=%d, lastBatchMs=%d), totalInserted=%d, elapsed=%ds",
                rate(rowsSinceLog, now - lastLogMs), rate(count, batchMs),
                count, batchMs, accepted, (now - startMs) / 1000,
            )
            rowsSinceLog = 0
            lastLogMs = now
        }

        fun recordFlush(startNs: Long, label: String, flushed: Int, accepted: Int) {
            Timber.i("DB %s flush: rows=%d accepted=%d flushMs=%d", label, flushed, accepted, recordTime(startNs))
        }

        fun finish(inserted: Int) {
            val elapsedMs = maxOf(1L, SystemClock.elapsedRealtime() - startMs)
            Timber.i(
                "DB insert perf done: overall=%.0f rows/s, dbOnly=%.0f rows/s " +
                    "(totalInserted=%d, dbInsertMs=%d, elapsed=%ds)",
                rate(inserted, elapsedMs), rate(inserted, totalDbMs), inserted, totalDbMs, elapsedMs / 1000,
            )
        }

        private fun rate(rows: Int, ms: Long): Double = if (ms > 0) rows * 1000.0 / ms else 0.0
    }

    internal class UnsupportedRulesException : IllegalStateException(UNSUPPORTED_RULES_MESSAGE)

    companion object {
        internal const val UNSUPPORTED_RULES_MESSAGE = "Hosts source contains no supported rules"
        private const val TAG = "SourceLoader"
        const val MAX_LINE_LENGTH = 64 * 1024
        private const val INSERT_BATCH_SIZE = 2_000
        private const val STAGED_FLUSH_ROWS = INSERT_BATCH_SIZE * 8
        private const val QUEUE_CAPACITY = 20_000
        private const val PARSER_COUNT = SourceModel.PARSER_THREADS_PER_SOURCE

        // A separate identity, never a value comparison against untrusted text.
        private val END_OF_QUEUE_MARKER = String("#endofqueuemarker".toCharArray())

        @JvmField val HOSTS_PARSER_PATTERN = Pattern.compile("^\\s*([^#\\s]+)\\s+([^#\\s]+).*$")
        private val HOSTS_ALIAS_PATTERN = Pattern.compile("[^#\\s]+")
        private val CONDITIONAL_DIRECTIVE = Pattern.compile("!#(if|else|endif)(?:\\s.*)?")
        private val GLOBAL_COSMETIC_RULE = Pattern.compile("^#[@$%?^]*#\\s*\\S")
        @JvmField val ADBLOCK_DOUBLE_PIPE = Pattern.compile("^\\|\\|([^\\^/$|\\s]+)\\^?$")
        @JvmField val URL_HOST = Pattern.compile("^\\|?https?://([^/\\^$]+).*$")
        private val DNSMASQ_ADDRESS = Pattern.compile("^address=/([^/\\s#]+)/([^\\s]*)\\s*(?:#.*)?$")
        private val DNSMASQ_LOCAL = Pattern.compile("^local=/([^/\\s#]+)/?\\s*(?:#.*)?$")
        private val DNSMASQ_SERVER = Pattern.compile("^server=/([^/]+)/.*$")
        @JvmField val UNBOUND_LOCAL_ZONE = Pattern.compile("^\\s*local-zone:\\s*\"([^\"]+)\"\\s+([A-Za-z_]+).*$")
        @JvmField
        val UNBOUND_LOCAL_DATA = Pattern.compile(
            "^\\s*local-data:\\s*\"([^\\s\"]+)\\s+([A-Za-z]+)\\s+([^\\s\"]+)\".*$"
        )
        @JvmField
        val RPZ_CNAME_DOT = Pattern.compile(
            "^([a-zA-Z0-9][a-zA-Z0-9._-]{0,252})\\s+(?:\\d+\\s+)?(?:IN\\s+)?CNAME\\s+\\..*$"
        )
        @JvmField
        val SURGE_DOMAIN_RULE = Pattern.compile(
            "^DOMAIN(?:-FULL)?,([a-zA-Z0-9][a-zA-Z0-9._-]{1,252})" +
                "(?:,([^#\\s]+))?\\s*(?:#.*)?$"
        )
        @JvmField
        val SURGE_DOMAIN_SUFFIX_RULE = Pattern.compile(
            "^DOMAIN-SUFFIX,([a-zA-Z0-9][a-zA-Z0-9._-]{1,252})" +
                "(?:,([^#\\s]+))?\\s*(?:#.*)?$"
        )
        @JvmField val BIND_ZONE_STMT = Pattern.compile("^\\s*zone\\s+\"([^\"]+)\"\\s*\\{.*$")

        @JvmStatic
        fun extractHostnameFromNonHostsSyntax(rawLine: String?): String? =
            extractRuleFromNonHostsSyntax(rawLine)?.host

        @JvmStatic
        fun extractRuleKindFromNonHostsSyntax(rawLine: String?): RuleKind? =
            extractRuleFromNonHostsSyntax(rawLine)?.kind

        /** Extract only rules whose target can be represented without browser context. */
        @JvmStatic
        fun extractRuleFromNonHostsSyntax(rawLine: String?): ExtractedRule? {
            var line = rawLine?.trimLine() ?: return null
            if (line.isEmpty() || line.startsWith('[') || line.startsWith("@@")) return null

            // The '#' in a dnsmasq null address is a target, not an inline comment.
            if (line.startsWith("address=/")) {
                val address = DNSMASQ_ADDRESS.matcher(line)
                if (address.matches()) {
                    return when (address.group(2)) {
                        BOGUS_IPV4, "::", "#" -> rule(address.group(1), SUFFIX)
                        else -> null
                    }
                }
            }
            line = withoutInlineComment(line) ?: return null
            if (line.startsWith("local=/")) {
                val local = DNSMASQ_LOCAL.matcher(line)
                if (local.matches()) return rule(local.group(1), SUFFIX)
            }
            if (line.startsWith("server=/") && DNSMASQ_SERVER.matcher(line).matches()) return null

            // Only a whole-domain ABP anchor is representable, never URL paths or $options.
            if (line.startsWith('|')) {
                val anchor = ADBLOCK_DOUBLE_PIPE.matcher(line)
                return if (anchor.matches()) rule(anchor.group(1), SUFFIX) else null
            }

            val zone = UNBOUND_LOCAL_ZONE.matcher(line)
            if (zone.matches()) {
                return when (zone.group(2)?.lowercase(Locale.ROOT)) {
                    "always_refuse", "always_nxdomain", "always_nodata", "always_deny", "always_null" ->
                        rule(zone.group(1), EXACT)
                    else -> null
                }
            }
            val data = UNBOUND_LOCAL_DATA.matcher(line)
            if (data.matches()) {
                val target = data.group(3)
                val blocks = when (data.group(2)?.uppercase(Locale.ROOT)) {
                    "A" -> target == BOGUS_IPV4 || target == LOCALHOST_IPV4
                    "AAAA" -> target == "::" || target == LOCALHOST_IPV6
                    else -> false
                }
                return if (blocks) rule(data.group(1), EXACT) else null
            }

            // Only an explicit RPZ CNAME . is block-safe, not a generic BIND zone.
            val rpz = RPZ_CNAME_DOT.matcher(line)
            if (rpz.matches()) return rule(rpz.group(1), EXACT)
            if (BIND_ZONE_STMT.matcher(line).matches()) return null

            if (line.startsWith("DOMAIN")) {
                val suffix = SURGE_DOMAIN_SUFFIX_RULE.matcher(line)
                if (suffix.matches()) {
                    return if (isSurgeBlockAction(suffix.group(2))) rule(suffix.group(1), SUFFIX) else null
                }
                val exact = SURGE_DOMAIN_RULE.matcher(line)
                if (exact.matches()) {
                    return if (isSurgeBlockAction(exact.group(2))) rule(exact.group(1), EXACT) else null
                }
            }

            if ('/' in line || '$' in line || '^' in line) return null
            return rule(line, EXACT)
        }

        // On non-HOSTS lines an attached fragment such as site.example#%# is not
        // a comment. Dropping it would turn a browser instruction into a DNS rule.
        private fun withoutInlineComment(line: String): String? {
            val hash = line.indexOf('#')
            if (hash < 0) return line
            if (hash == 0) return null
            if (hash < line.lastIndex && !line[hash - 1].isWhitespace() && !line[hash + 1].isWhitespace()) {
                return null
            }
            if (GLOBAL_COSMETIC_RULE.matcher(line).region(hash, line.length).lookingAt()) return null
            return line.substring(0, hash).trimLine()
        }

        private fun rule(rawHost: String?, kind: RuleKind): ExtractedRule? =
            sanitizeHostname(rawHost)?.let { ExtractedRule(it, kind) }

        private fun isSurgeBlockAction(action: String?): Boolean {
            if (action.isNullOrEmpty()) return true
            return when (action.substringBefore(',').trimLine().uppercase(Locale.ROOT)) {
                "REJECT", "REJECT-DROP" -> true
                else -> false
            }
        }

        /** Match Java String.trim() rather than stripping additional Unicode whitespace. */
        private fun String.trimLine(): String = trim { it <= ' ' }

        @JvmStatic
        fun sanitizeHostname(raw: String?): String? {
            var host = raw?.trimLine()?.trimStart { it == '.' || it == '|' } ?: return null
            if (host.length > 1 && host.last() == '.') host = host.dropLast(1)

            var end = host.length
            val caret = host.indexOf('^')
            val dollar = host.indexOf('$')
            val slash = host.indexOf('/')
            if (caret >= 0) end = caret
            if (dollar >= 0) end = minOf(end, dollar)
            if (slash >= 0) end = minOf(end, slash)
            if (end < host.length) host = host.substring(0, end)
            host = host.trimLine()
            if (host.isEmpty() || '*' in host || '?' in host || '%' in host || ' ' in host || '\t' in host) {
                return null
            }
            if (RegexUtils.isValidIP(host)) return null
            return host.takeIf { RegexUtils.isValidHostname(it) }
        }
    }
}
