package org.adaway.db.dao

import androidx.lifecycle.LiveData
import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update

import org.adaway.db.entity.HostsSource

import java.time.ZonedDateTime
import java.util.Optional

/**
 * This interface is the DAO for [HostsSource] entities.
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
@Dao
@JvmSuppressWildcards
interface HostsSourceDao {
    companion object {
        const val SOURCE_ACTIVE_ROWS =
            "`source_id` = :id AND (:id = 1 OR `generation` = " +
                    "(SELECT `active_generation` FROM `hosts_meta` WHERE `id` = 0))"
        const val SOURCE_ACTIVE_ENABLED_ROWS = SOURCE_ACTIVE_ROWS + " AND `enabled` = 1"
    }

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    fun insert(source: HostsSource)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    fun insertAll(sources: List<HostsSource>)

    @Update
    fun update(source: HostsSource)

    @Delete
    fun delete(source: HostsSource)

    @Query("SELECT * FROM hosts_sources WHERE enabled = 1 AND id != 1 ORDER BY url ASC")
    fun getEnabled(): List<HostsSource>

    @Query("SELECT * FROM hosts_sources WHERE enabled = 1 AND id != 1 AND id > :afterId " +
            "ORDER BY id LIMIT :limit")
    fun getEnabledAfter(afterId: Int, limit: Int): List<HostsSource>

    @Query("UPDATE hosts_sources SET last_modified_online = :observed " +
            "WHERE id = :id AND enabled = 1 AND url = :url AND entityTag IS :tag " +
            "AND last_modified_local IS :local AND last_modified_online IS :online")
    fun publishStartupMetadata(
        id: Int,
        url: String,
        tag: String?,
        local: ZonedDateTime?,
        online: ZonedDateTime?,
        observed: ZonedDateTime?
    ): Int

    fun toggleEnabled(source: HostsSource) {
        val id = source.getId()
        val enabled = !source.isEnabled()
        applySourceSelection(id, enabled)
        source.setEnabled(enabled)
    }

    // A selection can change the winners in both copied and stage-backed exports, even
    // when every subsequent download returns 304. Do not delete millions of cached rows here.
    @Query(HostEntryDao.PUBLISH_SOURCE_TOTALS)
    fun invalidateRootExportForSelection()

    @Query("UPDATE hosts_sources SET enabled = :enabled WHERE id = :id AND enabled != :enabled")
    fun changeSelectionIfNeeded(id: Int, enabled: Boolean): Int

    // The source_id index orders matching rows by rowid. Advance past each batch instead
    // of repeatedly scanning the already updated prefix of a multi-million-rule source.
    @Query("SELECT MAX(id) FROM (SELECT id FROM hosts_lists " +
            "WHERE source_id = :id AND id > :after AND enabled != :enabled " +
            "ORDER BY id LIMIT $RULE_WRITE_BATCH)")
    fun nextSelectionBatchEnd(id: Int, enabled: Boolean, after: Long): Long?

    @Query("UPDATE hosts_lists SET enabled = :enabled WHERE source_id = :id " +
            "AND id > :after AND id <= :through AND enabled != :enabled")
    fun changeSourceItemsBatch(id: Int, enabled: Boolean, after: Long, through: Long): Int

    @Transaction
    fun changeSourceItemsIfNeeded(id: Int, enabled: Boolean): Int {
        var after = Long.MIN_VALUE
        var changed = 0
        while (true) {
            val through = nextSelectionBatchEnd(id, enabled, after) ?: return changed
            changed += changeSourceItemsBatch(id, enabled, after, through)
            after = through
        }
    }

    @Transaction
    fun setSourceEnabled(id: Int, enabled: Boolean) {
        if (changeSelectionIfNeeded(id, enabled) != 0) invalidateRootExportForSelection()
    }

    @Transaction
    fun setSourceItemsEnabled(id: Int, enabled: Boolean) {
        if (changeItemsAndRepairCounts(id, enabled)) invalidateRootExportForSelection()
    }

    // Older imports can have disabled rows but zero enabled counts and no stage coverage.
    // Recount just that source's active generation so an incomplete stage falls back to live rules.
    private fun changeItemsAndRepairCounts(id: Int, enabled: Boolean): Boolean {
        if (changeSourceItemsIfNeeded(id, enabled) == 0) return false
        if (enabled) {
            val source = getById(id).orElse(null)
            if (source != null && (source.size == 0 || source.activeRuleCount != source.size)) {
                updateSizeForGeneration(id, getActiveGeneration())
            }
        }
        return true
    }

    @Query("SELECT active_generation FROM hosts_meta WHERE id = 0")
    fun getActiveGeneration(): Int

    @Transaction
    fun applySourceSelection(id: Int, enabled: Boolean) {
        val changed = changeSelectionIfNeeded(id, enabled)
        if (changeItemsAndRepairCounts(id, enabled) || changed != 0) {
            invalidateRootExportForSelection()
        }
    }

    @Transaction
    fun applyGroupSelection(ids: List<Int>, enabled: Boolean) {
        var changed = false
        for (id in ids) {
            if (changeSelectedSource(id, enabled)) changed = true
        }
        if (changed) invalidateRootExportForSelection()
    }

    @Transaction
    fun applySourceSelections(enabledUrls: Set<String>) {
        var changed = false
        for (source in getAll()) {
            val shouldEnable = source.url in enabledUrls
            if (source.isEnabled != shouldEnable && changeSelectedSource(source.id, shouldEnable)) {
                changed = true
            }
        }
        if (changed) invalidateRootExportForSelection()
    }

    private fun changeSelectedSource(id: Int, enabled: Boolean): Boolean {
        if (changeSelectionIfNeeded(id, enabled) == 0) return false
        changeItemsAndRepairCounts(id, enabled)
        return true
    }

    @Query("SELECT * FROM hosts_sources WHERE id = :id")
    fun getById(id: Int): Optional<HostsSource>

    @Query("SELECT * FROM hosts_sources WHERE url = :url LIMIT 1")
    fun getByUrl(url: String): Optional<HostsSource>

    @Query("SELECT * FROM hosts_sources WHERE id != 1 ORDER BY label ASC")
    fun getAll(): List<HostsSource>

    @Query("SELECT * FROM hosts_sources WHERE id != 1 ORDER BY label ASC")
    fun loadAll(): LiveData<List<HostsSource>>

    @Query("UPDATE hosts_sources SET last_modified_online = :dateTime WHERE id = :id")
    fun updateOnlineModificationDate(id: Int, dateTime: ZonedDateTime?)

    @Query("UPDATE hosts_sources SET last_modified_local = :localModificationDate, last_modified_online = :onlineModificationDate WHERE id = :id")
    fun updateModificationDates(
        id: Int,
        localModificationDate: ZonedDateTime?,
        onlineModificationDate: ZonedDateTime?
    )

    @Query("UPDATE hosts_sources SET entityTag = :entityTag WHERE id = :id")
    fun updateEntityTag(id: Int, entityTag: String?)

    @Query("UPDATE hosts_sources SET " +
            "size = (SELECT count(id) FROM hosts_lists WHERE source_id = :id), " +
            "active_rule_count = (SELECT count(id) FROM hosts_lists " +
            "WHERE source_id = :id AND enabled = 1), " +
            "blocked_count = (SELECT count(id) FROM hosts_lists " +
            "WHERE source_id = :id AND enabled = 1 AND type = 0), " +
            "blocked_exact_count = (SELECT count(id) FROM hosts_lists " +
            "WHERE source_id = :id AND enabled = 1 AND type = 0 AND kind = 0), " +
            "allowed_count = (SELECT count(id) FROM hosts_lists " +
            "WHERE source_id = :id AND enabled = 1 AND type = 1), " +
            "redirected_count = (SELECT count(id) FROM hosts_lists " +
            "WHERE source_id = :id AND enabled = 1 AND type = 2) " +
            "WHERE id = :id")
    fun updateSize(id: Int)

    @Query("WITH stats AS (" +
            "SELECT COUNT(id) AS size, " +
            "COALESCE(SUM(CASE WHEN enabled = 1 THEN 1 ELSE 0 END), 0) " +
            "AS active_rule_count, " +
            "COALESCE(SUM(CASE WHEN enabled = 1 AND type = 0 THEN 1 ELSE 0 END), 0) " +
            "AS blocked_count, " +
            "COALESCE(SUM(CASE WHEN enabled = 1 AND type = 0 AND kind = 0 " +
            "THEN 1 ELSE 0 END), 0) AS blocked_exact_count, " +
            "COALESCE(SUM(CASE WHEN enabled = 1 AND type = 1 THEN 1 ELSE 0 END), 0) " +
            "AS allowed_count, " +
            "COALESCE(SUM(CASE WHEN enabled = 1 AND type = 2 THEN 1 ELSE 0 END), 0) " +
            "AS redirected_count " +
            "FROM hosts_lists WHERE source_id = :id AND generation = :generation) " +
            "UPDATE hosts_sources SET " +
            "size = (SELECT size FROM stats), " +
            "active_rule_count = (SELECT active_rule_count FROM stats), " +
            "blocked_count = (SELECT blocked_count FROM stats), " +
            "blocked_exact_count = (SELECT blocked_exact_count FROM stats), " +
            "allowed_count = (SELECT allowed_count FROM stats), " +
            "redirected_count = (SELECT redirected_count FROM stats) " +
            "WHERE id = :id")
    fun updateSizeForGeneration(id: Int, generation: Int)

    @Query("UPDATE hosts_sources SET " +
            "size = (SELECT count(id) FROM hosts_lists WHERE " + SOURCE_ACTIVE_ROWS + "), " +
            "active_rule_count = (SELECT count(id) FROM hosts_lists WHERE " +
            SOURCE_ACTIVE_ENABLED_ROWS + "), " +
            "blocked_count = (SELECT count(id) FROM hosts_lists WHERE " +
            SOURCE_ACTIVE_ENABLED_ROWS + " AND type = 0), " +
            "blocked_exact_count = (SELECT count(id) FROM hosts_lists WHERE " +
            SOURCE_ACTIVE_ENABLED_ROWS + " AND type = 0 AND kind = 0), " +
            "allowed_count = (SELECT count(id) FROM hosts_lists WHERE " +
            SOURCE_ACTIVE_ENABLED_ROWS + " AND type = 1), " +
            "redirected_count = (SELECT count(id) FROM hosts_lists WHERE " +
            SOURCE_ACTIVE_ENABLED_ROWS + " AND type = 2) " +
            "WHERE id = :id")
    fun recountActiveRules(id: Int)

    @Transaction
    fun updateActiveRuleStats(id: Int) {
        recountActiveRules(id)
        invalidateRootExportForSelection()
    }

    @Query("UPDATE hosts_sources SET size = :size, active_rule_count = :activeRuleCount, " +
            "blocked_count = :blockedCount, blocked_exact_count = :blockedExactCount, " +
            "allowed_count = :allowedCount, redirected_count = :redirectedCount " +
            "WHERE id = :id")
    fun updateRuleStats(
        id: Int,
        size: Int,
        activeRuleCount: Int,
        blockedCount: Int,
        blockedExactCount: Int,
        allowedCount: Int,
        redirectedCount: Int
    )

    // An enabled subscription needs an update until its first successful download.
    @Query("SELECT count(id) FROM hosts_sources WHERE enabled = 1 AND id != 1 " +
            "AND (last_modified_local IS NULL OR last_modified_online > last_modified_local)")
    fun countOutdated(): LiveData<Int>

    @Query("SELECT count(id) FROM hosts_sources WHERE enabled = 1 AND id != 1 " +
            "AND last_modified_online <= last_modified_local")
    fun countUpToDate(): LiveData<Int>

    @Query("UPDATE hosts_sources SET last_modified_local = NULL, last_modified_online = NULL, " +
            "entityTag = NULL, size = 0, active_rule_count = 0, blocked_count = 0, " +
            "blocked_exact_count = 0, allowed_count = 0, redirected_count = 0 " +
            "WHERE id = :id")
    fun clearProperties(id: Int)

    @Query("UPDATE hosts_sources SET skipped_count = :skippedCount WHERE id = :id")
    fun updateSkippedCount(id: Int, skippedCount: Int)

    @Query("UPDATE hosts_sources SET last_download_error = :error WHERE id = :id")
    fun updateDownloadError(id: Int, error: String?)

    @Query("UPDATE hosts_sources SET last_download_error = NULL WHERE id = :id")
    fun clearDownloadError(id: Int)

    @Query("DELETE FROM hosts_sources WHERE id != 1")
    fun deleteAll()
}
