package org.adaway.model.source

import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteStatement
import org.adaway.db.dao.RULE_WRITE_BATCH
import org.adaway.db.dao.drainRuleBatches
import org.adaway.db.entity.HostListItem

/**
 * One serialized update owns these tables. They cannot be TEMP: Room may move work between
 * connections in Android's SQLite pool, and temporary tables are connection-local.
 */
internal class SqlUpdateDeduper @JvmOverloads constructor(
    private val db: SupportSQLiteDatabase,
    private val stageForRoot: Boolean = true
) {
    init {
        db.execSQL("DROP TABLE IF EXISTS $TABLE")
        db.execSQL("DROP TABLE IF EXISTS $PENDING_TABLE")
        db.execSQL(
            """CREATE TABLE $TABLE (
                source_id INTEGER NOT NULL,
                type INTEGER NOT NULL,
                kind INTEGER NOT NULL,
                host TEXT NOT NULL,
                redirection_is_null INTEGER NOT NULL,
                redirection_value TEXT NOT NULL,
                PRIMARY KEY($KEY_COLUMNS)
            ) WITHOUT ROWID"""
        )
        db.execSQL(
            """CREATE TABLE $PENDING_TABLE (
                source_id INTEGER NOT NULL,
                host TEXT NOT NULL,
                reverse_host TEXT NOT NULL,
                type INTEGER NOT NULL,
                kind INTEGER NOT NULL,
                enabled INTEGER NOT NULL,
                redirection TEXT,
                redirection_is_null INTEGER NOT NULL,
                redirection_value TEXT NOT NULL,
                generation INTEGER NOT NULL,
                PRIMARY KEY($KEY_COLUMNS)
            ) WITHOUT ROWID"""
        )
        if (!stageForRoot) {
            // Android closes idle readers after schema changes. Open one before the
            // writer grows the WAL, or the first VPN lookup can block on a checkpoint.
            db.query("SELECT 1 FROM $PENDING_TABLE LIMIT 1").use { it.moveToFirst() }
        }
    }

    fun compilePendingInsertStatement(): SupportSQLiteStatement = db.compileStatement(
        """INSERT OR IGNORE INTO $PENDING_TABLE
            (source_id, host, reverse_host, type, kind, enabled, redirection,
             redirection_is_null, redirection_value, generation)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)"""
    )

    fun count(): Long = countRows(TABLE)

    fun pendingCount(): Long = countRows(PENDING_TABLE)

    private fun countRows(table: String): Long =
        db.query("SELECT COUNT(*) FROM $table").use { if (it.moveToFirst()) it.getLong(0) else 0L }

    /**
     * Runs inside the source writer's transaction. Both inserts must see the same unseen rows;
     * mark their keys only after staging the enabled root-export candidates.
     */
    fun flushPendingRowsToHostsLists(): Int {
        val inserted = db.compileStatement(
            """INSERT INTO hosts_lists
                (host, reverse_host, type, kind, enabled, redirection, source_id, generation)
                SELECT pending.host, pending.reverse_host, pending.type, pending.kind,
                       pending.enabled, pending.redirection, pending.source_id, pending.generation
                FROM $PENDING_TABLE AS pending
                WHERE $UNSEEN_PENDING"""
        ).use { it.executeUpdateDelete() }
        if (stageForRoot) {
            db.compileStatement(
                """INSERT INTO $ROOT_EXPORT_STAGE_TABLE
                    (host, reverse_host, type, redirection, source_id, generation)
                    SELECT pending.host, pending.reverse_host, pending.type,
                           pending.redirection, pending.source_id, pending.generation
                    FROM $PENDING_TABLE AS pending
                    WHERE pending.enabled = 1 AND pending.type IN (0, 2)
                      AND $UNSEEN_PENDING"""
            ).use { it.executeUpdateDelete() }
        }
        db.compileStatement(
            "INSERT OR IGNORE INTO $TABLE ($KEY_COLUMNS) SELECT $KEY_COLUMNS FROM $PENDING_TABLE"
        ).use { it.executeUpdateDelete() }
        db.execSQL("DELETE FROM $PENDING_TABLE")
        return inserted
    }

    /** Copy canonical rows without moving or clearing their currently active generation. */
    fun copyUnseenSourceGeneration(sourceId: Int, oldGeneration: Int, newGeneration: Int): Int {
        db.beginTransaction()
        try {
            db.deleteBatches("hosts_lists", "source_id = ? AND generation = ?", sourceId, newGeneration)
            clearRootExportStage(db, sourceId, newGeneration)
            val copied = db.compileStatement(
                """WITH canonical AS (
                    SELECT MIN(id) AS id FROM hosts_lists
                    WHERE source_id = ? AND generation = ?
                    GROUP BY source_id, generation, type, kind, host,
                             CASE WHEN redirection IS NULL THEN 1 ELSE 0 END,
                             COALESCE(redirection, '')
                )
                INSERT INTO hosts_lists
                    (host, reverse_host, type, kind, enabled, redirection, source_id, generation)
                SELECT src.host, src.reverse_host, src.type, src.kind,
                       src.enabled, src.redirection, src.source_id, ?
                FROM hosts_lists AS src
                JOIN canonical ON canonical.id = src.id
                WHERE NOT EXISTS (
                    SELECT 1 FROM $TABLE AS seen
                    WHERE seen.source_id = src.source_id
                      AND seen.type = src.type
                      AND seen.kind = src.kind
                      AND seen.host = src.host
                      AND ((seen.redirection_is_null = 1 AND src.redirection IS NULL)
                        OR (seen.redirection_is_null = 0 AND src.redirection IS NOT NULL
                            AND seen.redirection_value = src.redirection))
                )"""
            ).use { statement ->
                statement.bindLong(1, sourceId.toLong())
                statement.bindLong(2, oldGeneration.toLong())
                statement.bindLong(3, newGeneration.toLong())
                statement.executeUpdateDelete()
            }
            if (stageForRoot) stageRootExportCandidates(db, sourceId, newGeneration)
            db.executeForGeneration(
                """INSERT OR IGNORE INTO $TABLE ($KEY_COLUMNS)
                    SELECT source_id, type, kind, host,
                           CASE WHEN redirection IS NULL THEN 1 ELSE 0 END,
                           COALESCE(redirection, '')
                    FROM hosts_lists WHERE source_id = ? AND generation = ?
                    GROUP BY source_id, type, kind, host,
                             CASE WHEN redirection IS NULL THEN 1 ELSE 0 END,
                             COALESCE(redirection, '')""",
                sourceId, newGeneration,
            )
            db.setTransactionSuccessful()
            return copied
        } finally {
            db.endTransaction()
        }
    }

    fun drop() {
        db.execSQL("DROP TABLE IF EXISTS $PENDING_TABLE")
        db.execSQL("DROP TABLE IF EXISTS $TABLE")
    }

    companion object {
        private const val TABLE = "update_seen_hosts"
        private const val PENDING_TABLE = "update_pending_hosts"
        private const val ROOT_EXPORT_STAGE_TABLE = "root_host_entries_stage"
        private const val KEY_COLUMNS = "source_id, type, kind, host, redirection_is_null, redirection_value"
        private const val UNSEEN_PENDING = """NOT EXISTS (
            SELECT 1 FROM $TABLE AS seen
            WHERE seen.source_id = pending.source_id
              AND seen.type = pending.type
              AND seen.kind = pending.kind
              AND seen.host = pending.host
              AND seen.redirection_is_null = pending.redirection_is_null
              AND seen.redirection_value = pending.redirection_value
        )"""

        @JvmStatic
        fun stagePending(statement: SupportSQLiteStatement, item: HostListItem, generation: Int) {
            statement.clearBindings()
            statement.bindLong(1, item.sourceId.toLong())
            statement.bindString(2, item.host)
            statement.bindString(3, item.reverseHost)
            statement.bindLong(4, item.type.value.toLong())
            statement.bindLong(5, item.kind.value.toLong())
            statement.bindLong(6, if (item.isEnabled) 1L else 0L)
            val redirection = item.redirection
            if (redirection == null) statement.bindNull(7) else statement.bindString(7, redirection)
            // A null redirect and an empty redirect must remain distinct in the non-null key.
            statement.bindLong(8, if (redirection == null) 1L else 0L)
            statement.bindString(9, redirection.orEmpty())
            statement.bindLong(10, generation.toLong())
            statement.executeInsert()
        }

        fun clearGeneration(db: SupportSQLiteDatabase, generation: Int) {
            // Seek past personal rules in the (generation, source_id) index on every batch.
            for (table in listOf("hosts_lists", ROOT_EXPORT_STAGE_TABLE)) {
                db.deleteBatches(table, "generation = ? AND source_id > 1", generation)
                db.deleteBatches(table, "generation = ? AND source_id < 1", generation)
            }
        }

        fun clearRootExportStage(db: SupportSQLiteDatabase, sourceId: Int, generation: Int? = null) {
            if (generation == null) {
                db.deleteBatches(ROOT_EXPORT_STAGE_TABLE, "source_id = ?", sourceId)
            } else {
                db.deleteBatches(ROOT_EXPORT_STAGE_TABLE, "source_id = ? AND generation = ?", sourceId, generation)
            }
        }

        private fun SupportSQLiteDatabase.deleteBatches(table: String, where: String, vararg args: Int) {
            compileStatement(
                "DELETE FROM $table WHERE id IN (SELECT id FROM $table WHERE $where LIMIT $RULE_WRITE_BATCH)"
            ).use { statement ->
                args.forEachIndexed { index, arg -> statement.bindLong(index + 1, arg.toLong()) }
                drainRuleBatches { statement.executeUpdateDelete() }
            }
        }

        fun stageRootExportCandidates(db: SupportSQLiteDatabase, sourceId: Int, generation: Int): Int =
            db.executeForGeneration(
                """INSERT INTO $ROOT_EXPORT_STAGE_TABLE
                    (host, reverse_host, type, redirection, source_id, generation)
                    SELECT host, reverse_host, type, redirection, source_id, generation
                    FROM hosts_lists WHERE source_id = ? AND generation = ?
                      AND enabled = 1 AND type IN (0, 2)""",
                sourceId, generation,
            )

        private fun SupportSQLiteDatabase.executeForGeneration(sql: String, sourceId: Int, generation: Int): Int =
            compileStatement(sql).use { statement ->
                statement.bindLong(1, sourceId.toLong())
                statement.bindLong(2, generation.toLong())
                statement.executeUpdateDelete()
            }
    }
}
