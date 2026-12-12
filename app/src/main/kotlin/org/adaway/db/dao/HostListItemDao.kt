package org.adaway.db.dao

import androidx.lifecycle.LiveData
import androidx.paging.PagingSource
import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update

import org.adaway.db.entity.HostListItem
import org.adaway.db.entity.RuleKind
import java.util.Optional

// Bound SQLite's per-statement journal, not the surrounding publication transaction.
internal const val RULE_WRITE_BATCH = 2048

internal inline fun drainRuleBatches(write: () -> Int) {
    do {
        val changed = write()
    } while (changed == RULE_WRITE_BATCH)
}

/**
 * This interface is the DAO for [HostListItem] entities.
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
@Dao
@JvmSuppressWildcards
interface HostListItemDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun insert(item: HostListItem)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun insert(items: Array<HostListItem>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun insert(items: List<HostListItem>)

    @Update
    fun update(item: HostListItem)

    @Delete
    fun delete(item: HostListItem)

    @Query("DELETE FROM hosts_lists WHERE source_id = 1 AND host = :host")
    fun deleteUserFromHost(host: String)

    @Query("DELETE FROM hosts_lists WHERE source_id = 1 AND host = :host AND kind = 0")
    fun deleteExactUserRules(host: String)

    @Query("SELECT * FROM hosts_lists " +
            "WHERE type = :type AND host LIKE :query AND (" +
            "(:includeSources == 0 AND source_id == 1) OR " +
            "(:includeSources == 1 AND (source_id == 1 OR generation = (SELECT active_generation FROM hosts_meta WHERE id = 0)))" +
            ") ORDER BY host ASC")
    fun loadList(type: Int, includeSources: Boolean, query: String): PagingSource<Int, HostListItem>

    @Query("SELECT * FROM hosts_lists WHERE (source_id == 1 OR generation = (SELECT active_generation FROM hosts_meta WHERE id = 0)) ORDER BY host ASC")
    fun getAll(): List<HostListItem>

    @Query("SELECT * FROM hosts_lists WHERE source_id = 1")
    fun getUserList(): List<HostListItem>

    @Query("SELECT id FROM hosts_lists WHERE host = :host AND source_id = 1 LIMIT 1")
    fun getHostId(host: String): Optional<Int>

    @Query("SELECT id FROM hosts_lists WHERE source_id = 1 AND host = :host AND kind = :kind ORDER BY id LIMIT 1")
    fun getUserRuleId(host: String, kind: RuleKind): Optional<Int>

    @Query("SELECT * FROM hosts_lists WHERE id = :id")
    fun getById(id: Int): HostListItem?

    @Query("SELECT COUNT(DISTINCT host) FROM hosts_lists WHERE type = 0 AND enabled = 1 AND (source_id == 1 OR generation = (SELECT active_generation FROM hosts_meta WHERE id = 0))")
    fun getBlockedHostCount(): LiveData<Int>

    @Query("SELECT COUNT(DISTINCT host) FROM hosts_lists WHERE type = 1 AND enabled = 1 AND (source_id == 1 OR generation = (SELECT active_generation FROM hosts_meta WHERE id = 0))")
    fun getAllowedHostCount(): LiveData<Int>

    @Query("SELECT COUNT(DISTINCT host) FROM hosts_lists WHERE type = 2 AND enabled = 1 AND (source_id == 1 OR generation = (SELECT active_generation FROM hosts_meta WHERE id = 0))")
    fun getRedirectHostCount(): LiveData<Int>

    // One-shot counts (used to prime UI during import without keeping a LiveData observer attached).
    @Query("SELECT COUNT(DISTINCT host) FROM hosts_lists WHERE type = 0 AND enabled = 1 AND (source_id == 1 OR generation = (SELECT active_generation FROM hosts_meta WHERE id = 0))")
    fun getBlockedHostCountNow(): Int

    @Query("SELECT COUNT(DISTINCT host) FROM hosts_lists WHERE type = 1 AND enabled = 1 AND (source_id == 1 OR generation = (SELECT active_generation FROM hosts_meta WHERE id = 0))")
    fun getAllowedHostCountNow(): Int

    @Query("SELECT COUNT(DISTINCT host) FROM hosts_lists WHERE type = 2 AND enabled = 1 AND (source_id == 1 OR generation = (SELECT active_generation FROM hosts_meta WHERE id = 0))")
    fun getRedirectHostCountNow(): Int

    @Query("SELECT COUNT(*) FROM hosts_lists WHERE source_id = :sourceId AND generation = :generation")
    fun countSourceHostsForGeneration(sourceId: Int, generation: Int): Int

    @Query("DELETE FROM hosts_lists WHERE id IN " +
        "(SELECT id FROM hosts_lists WHERE source_id = :sourceId LIMIT $RULE_WRITE_BATCH)")
    fun clearSourceBatch(sourceId: Int): Int

    @Transaction
    fun clearSourceHosts(sourceId: Int) {
        drainRuleBatches { clearSourceBatch(sourceId) }
    }

    @Query("DELETE FROM hosts_lists WHERE id IN " +
        "(SELECT id FROM hosts_lists WHERE source_id = :sourceId AND generation = :generation LIMIT $RULE_WRITE_BATCH)")
    fun clearSourceGenerationBatch(sourceId: Int, generation: Int): Int

    @Transaction
    fun clearSourceHostsForGeneration(sourceId: Int, generation: Int) {
        drainRuleBatches { clearSourceGenerationBatch(sourceId, generation) }
    }

    /**
     * Re-tag a source's existing hosts_lists rows from oldGeneration to newGeneration.
     * Used when a source returns HTTP 304 (not modified): its content hasn't changed but
     * cleanupNonActiveGenerations() would otherwise delete it because its rows still carry
     * the previous generation number.
     */
    @Transaction
    fun migrateSourceGeneration(sourceId: Int, oldGeneration: Int, newGeneration: Int) {
        if (oldGeneration == newGeneration) return
        drainRuleBatches { migrateSourceBatch(sourceId, oldGeneration, newGeneration) }
    }

    @Query("UPDATE hosts_lists SET generation = :newGeneration WHERE id IN " +
        "(SELECT id FROM hosts_lists WHERE source_id = :sourceId AND generation = :oldGeneration LIMIT $RULE_WRITE_BATCH)")
    fun migrateSourceBatch(sourceId: Int, oldGeneration: Int, newGeneration: Int): Int

    /**
     * Copy a source's active rows into a new import generation without moving the old rows.
     * Used for failed or unchanged sources during atomic full updates: the previous active
     * generation must remain valid until the final generation flip succeeds.
     */
    @Query("INSERT INTO hosts_lists " +
            "(host, reverse_host, type, kind, enabled, redirection, source_id, generation) " +
            "SELECT host, reverse_host, type, kind, enabled, redirection, source_id, " +
            ":newGeneration " +
            "FROM hosts_lists WHERE source_id = :sourceId AND generation = :oldGeneration")
    fun copySourceGeneration(sourceId: Int, oldGeneration: Int, newGeneration: Int)

    @Transaction
    fun copySourceGenerationReplacingTarget(sourceId: Int, oldGeneration: Int, newGeneration: Int) {
        clearSourceHostsForGeneration(sourceId, newGeneration)
        copySourceGeneration(sourceId, oldGeneration, newGeneration)
    }

    @Transaction
    fun replaceSourceGeneration(sourceId: Int, oldGeneration: Int, newGeneration: Int) {
        clearSourceHostsForGeneration(sourceId, newGeneration)
        migrateSourceGeneration(sourceId, oldGeneration, newGeneration)
    }

    @Query("SELECT * FROM hosts_lists WHERE host = :host AND kind = 0 AND " +
           "(source_id == 1 OR generation = (SELECT active_generation FROM hosts_meta WHERE id = 0))")
    fun getExactEntriesForHost(host: String): List<HostListItem>

    @Query("SELECT * FROM hosts_lists WHERE host = :host AND kind = 1 AND " +
           "(source_id == 1 OR generation = (SELECT active_generation FROM hosts_meta WHERE id = 0))")
    fun getSuffixEntriesForHost(host: String): List<HostListItem>

    class AllowMatch(
        @JvmField val sourceId: Int,
        @JvmField val host: String,
        @JvmField val kind: RuleKind
    )

    @Query("SELECT DISTINCT source_id AS sourceId, host, kind" + HostEntryDao.MATCHING_ALLOW_ROWS +
            " ORDER BY source_id, host, kind")
    fun getMatchingAllowRules(host: String): List<AllowMatch>

    @Query("DELETE FROM hosts_lists WHERE source_id = 1 AND type = 1 AND enabled = 1 " +
            "AND kind = 0 AND LOWER(host) = :host")
    fun removeExactUserAllow(host: String)

    @Transaction
    fun getEntriesForHost(host: String): List<HostListItem> {
        val entries = getExactEntriesForHost(host).toMutableList()
        var candidate = host
        while (candidate.isNotEmpty()) {
            entries.addAll(getSuffixEntriesForHost(candidate))
            candidate = candidate.substringAfter('.', "")
        }
        return entries
    }

    @Transaction
    fun getRootEntriesForHost(host: String): List<HostListItem> {
        return getExactEntriesForHost(host) + getSuffixEntriesForHost(host)
    }

    @Query("DELETE FROM hosts_lists WHERE id = :id")
    fun deleteById(id: Int)
}
