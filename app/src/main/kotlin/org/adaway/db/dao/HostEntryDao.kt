package org.adaway.db.dao

import android.database.Cursor
import android.os.SystemClock

import androidx.lifecycle.LiveData
import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import androidx.sqlite.db.SupportSQLiteDatabase

import org.adaway.db.ActiveRootHostsCursor
import org.adaway.db.entity.HostEntry
import org.adaway.db.entity.ListType
import org.adaway.util.Hostnames

import java.util.Locale
import java.util.regex.Pattern

import timber.log.Timber

import org.adaway.db.entity.ListType.ALLOWED
import org.adaway.db.entity.RuleKind.EXACT
import org.adaway.db.entity.RuleKind.SUFFIX

/**
 * This interface is the DAO for [HostEntry] records.
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
@Dao
@JvmSuppressWildcards
interface HostEntryDao {
    companion object {
        const val ROOT_EXPORT_INDEX_NAME = "index_host_entries_kind_host"
        const val ROOT_EXPORT_INDEX_SQL = "CREATE INDEX IF NOT EXISTS `" + ROOT_EXPORT_INDEX_NAME +
                "` ON `host_entries` (`kind`, `host`, `type`, `redirection`)"
        const val ROOT_EXPORT_REVERSE_INDEX_NAME = "index_root_host_entries_reverse_host"
        const val ROOT_EXPORT_REVERSE_INDEX_SQL = "CREATE INDEX IF NOT EXISTS `" +
                ROOT_EXPORT_REVERSE_INDEX_NAME +
                "` ON `root_host_entries` (`reverse_host`, `host`)"
        const val ROOT_EXPORT_REVERSE_LOOKUP_INDEX_SQL = "CREATE INDEX IF NOT EXISTS `" +
                ROOT_EXPORT_REVERSE_INDEX_NAME + "` ON `root_host_entries` (`reverse_host`)"
        const val ROOT_EXPORT_HOST_INDEX_NAME = "index_root_host_entries_host"
        const val ROOT_EXPORT_HOST_INDEX_SQL = "CREATE INDEX IF NOT EXISTS `" +
                ROOT_EXPORT_HOST_INDEX_NAME + "` ON `root_host_entries` (`host`)"
        const val RUNTIME_SUFFIX_INDEX_NAME = "index_host_entries_kind_reverse_host"
        const val RUNTIME_SUFFIX_INDEX_SQL = "CREATE INDEX IF NOT EXISTS `" + RUNTIME_SUFFIX_INDEX_NAME +
                "` ON `host_entries` (`kind`, `reverse_host`, `host`)"
        const val ACTIVE_GENERATION_IMPORT_INDEX_NAME =
                "index_hosts_lists_active_generation_kind_host"
        const val ROOT_EXPORT_STAGE_TABLE = "root_host_entries_stage"
        const val ROOT_EXPORT_STAGE_SOURCE_GENERATION_INDEX_NAME =
                "index_root_host_entries_stage_source_generation"
        const val ROOT_EXPORT_STAGE_GENERATION_SOURCE_INDEX_NAME =
                "index_root_host_entries_stage_generation_source"
        const val ROOT_EXPORT_STAGE_REVERSE_HOST_INDEX_NAME =
                "index_root_host_entries_stage_reverse_host"
        const val RUNTIME_REBUILD_CACHE_SIZE_SQL = "PRAGMA cache_size=-65536"
        const val RUNTIME_REBUILD_TEMP_STORE_SQL = "PRAGMA temp_store=MEMORY"
        const val MATERIALIZED_RUNTIME_CACHE_MAX_ROWS = 500_000L
        const val SUFFIX_ALLOW_DELETE_BATCH_SIZE = 50_000
        const val TEMP_SUFFIX_ALLOW_DELETE_HOSTS = "suffix_allow_delete_hosts"
        const val TEMP_ROOT_EXPORT_SKIP_STAGE_IDS = "root_export_skip_stage_ids"
        const val TEMP_ROOT_EXPORT_REDIRECT_STAGE_CANDIDATES =
                "root_export_redirect_stage_candidates"
        const val TEMP_ROOT_EXPORT_REDIRECT_STAGE_CONFLICT_HOSTS =
                "root_export_redirect_stage_conflict_hosts"
        const val TEMP_ROOT_EXPORT_REDIRECT_STAGE_WINNER_IDS =
                "root_export_redirect_stage_winner_ids"
        const val TEMP_ROOT_EXPORT_REDIRECT_STAGE_WINNER_HOST_INDEX =
                "index_root_export_redirect_stage_winner_host"
        const val ROOT_STAGE_ACTIVE_SOURCE_WHERE = "(`entry`.`source_id` = 1 OR " +
                "(`entry`.`generation` = :activeGeneration AND `entry`.`source_id` != 1 " +
                "AND EXISTS (SELECT 1 FROM `hosts_sources` AS `source` " +
                "WHERE `source`.`id` = `entry`.`source_id` AND `source`.`enabled` = 1)))"
        // Stage rows survive source selection changes and source deletion.
        const val ROOT_STAGE_MATERIALIZED_SOURCE_WHERE = ROOT_STAGE_ACTIVE_SOURCE_WHERE
        const val ROOT_STAGE_SKIP_WHERE = "NOT EXISTS (SELECT 1 FROM `" +
                TEMP_ROOT_EXPORT_SKIP_STAGE_IDS + "` AS `skipped` " +
                "WHERE `skipped`.`id` = `entry`.`id`)"
        const val ACTIVE_RULES_CTE = "WITH `active_rules` AS (" +
                "SELECT LOWER(`host`) AS `host`, `reverse_host`, `kind`, `type`, " +
                "`redirection`, `source_id`, " +
                "CASE WHEN `source_id` = 1 THEN 0 ELSE 1 END AS `source_priority` " +
                "FROM `hosts_lists` WHERE `enabled` = 1 AND " +
                "(`source_id` = 1 OR (`generation` = " +
                "(SELECT `active_generation` FROM `hosts_meta` WHERE `id` = 0) " +
                "AND `source_id` != 1)))"
        const val ACTIVE_GENERATION_SQL =
                "(SELECT `active_generation` FROM `hosts_meta` WHERE `id` = 0)"
        // Publication cannot depend on an executor surviving process death. Replacing this
        // one row both publishes the source totals and revokes copied and stage-backed exports.
        const val PUBLISH_SOURCE_TOTALS = "INSERT OR REPLACE INTO hosts_stats " +
                "(id, blocked_count, blocked_exact_count, allowed_count, redirected_count, " +
                "active_rule_count, root_export_materialized, root_export_stage_materialized) " +
                "SELECT 0, COALESCE(SUM(blocked_count), 0), COALESCE(SUM(blocked_exact_count), 0), " +
                "COALESCE(SUM(allowed_count), 0), COALESCE(SUM(redirected_count), 0), " +
                "COALESCE(SUM(active_rule_count), 0), 0, 0 FROM hosts_sources WHERE enabled = 1 OR id = 1"
        const val ROOT_EXPORT_BUILD_WHERE = "id = 0 AND root_export_materialized = 0 " +
                "AND root_export_stage_materialized = 1 AND " + ACTIVE_GENERATION_SQL + " = :activeGeneration"
        const val ACTIVE_STATS_ROWS_SQL = "(" +
                "SELECT `type`, `kind` FROM `hosts_lists` " +
                "WHERE `enabled` = 1 AND (`source_id` = 1 OR (`generation` = " +
                ACTIVE_GENERATION_SQL + " AND `source_id` != 1)))"
        // Escape literal LIKE metacharacters before translating rule wildcards (*, ?, legacy %).
        const val EXACT_ALLOW_LIKE = " LIKE REPLACE(REPLACE(REPLACE(REPLACE(LOWER(allowed.`host`), " +
                "'^', '^^'), '_', '^_'), '*', '%'), '?', '_') ESCAPE '^'"
        const val SUFFIX_ALLOW_LIKE = " LIKE '%.' || REPLACE(REPLACE(REPLACE(LOWER(allowed.`host`), " +
                "'^', '^^'), '_', '^_'), '%', '^%') ESCAPE '^'"
        const val ACTIVE_ALLOW_NOT_EXISTS = "NOT EXISTS (" +
                "SELECT 1 FROM `active_rules` AS `allowed` WHERE `allowed`.`type` = 1 " +
                "AND ((`allowed`.`kind` = 0 AND `entry`.`host`" + EXACT_ALLOW_LIKE + ") " +
                "OR (`allowed`.`kind` = 1 AND (`entry`.`host` = `allowed`.`host` " +
                "OR `entry`.`host`" + SUFFIX_ALLOW_LIKE + "))))"
        const val ROOT_EXPORT_CANDIDATES_CTE = ACTIVE_RULES_CTE + ", `root_candidates` AS (" +
                "SELECT `entry`.`host`, `entry`.`reverse_host`, `entry`.`type`, " +
                "`entry`.`redirection`, " +
                "CASE WHEN `entry`.`type` = 2 THEN 0 ELSE 1 END AS `precedence`, " +
                "`entry`.`source_priority`, `entry`.`source_id` " +
                "FROM `active_rules` AS `entry` WHERE `entry`.`kind` = 0 " +
                "AND `entry`.`type` IN (0, 2) " +
                "AND (`entry`.`type` = 2 OR " + ACTIVE_ALLOW_NOT_EXISTS + ") " +
                "UNION ALL SELECT `entry`.`host`, `entry`.`reverse_host`, 0 AS `type`, " +
                "`entry`.`redirection`, " +
                "2 AS `precedence`, `entry`.`source_priority`, `entry`.`source_id` " +
                "FROM `active_rules` AS `entry` WHERE `entry`.`kind` = 1 " +
                "AND `entry`.`type` = 0 AND " + ACTIVE_ALLOW_NOT_EXISTS + " " +
                "AND NOT EXISTS (SELECT 1 FROM `active_rules` AS `exact` " +
                "WHERE `exact`.`host` = `entry`.`host` AND `exact`.`kind` = 0 " +
                "AND `exact`.`type` IN (0, 2))) "
        const val ROOT_EXPORT_BEST_CANDIDATES_WHERE =
                "WHERE NOT EXISTS (SELECT 1 FROM `root_candidates` AS `better` " +
                "WHERE `better`.`host` = `candidate`.`host` AND " +
                "(`better`.`precedence` < `candidate`.`precedence` " +
                "OR (`better`.`precedence` = `candidate`.`precedence` " +
                "AND `better`.`source_priority` < `candidate`.`source_priority`) " +
                "OR (`better`.`precedence` = `candidate`.`precedence` " +
                "AND `better`.`source_priority` = `candidate`.`source_priority` " +
                "AND `better`.`source_id` < `candidate`.`source_id`) " +
                "OR (`better`.`precedence` = `candidate`.`precedence` " +
                "AND `better`.`source_priority` = `candidate`.`source_priority` " +
                "AND `better`.`source_id` = `candidate`.`source_id` " +
                "AND COALESCE(`better`.`redirection`, '') < " +
                "COALESCE(`candidate`.`redirection`, ''))))"
        const val ROOT_EXPORT_ACTIVE_QUERY = ROOT_EXPORT_CANDIDATES_CTE +
                "SELECT DISTINCT `candidate`.`host`, `candidate`.`reverse_host`, " +
                "0 AS `kind`, `candidate`.`type`, " +
                "`candidate`.`redirection` FROM `root_candidates` AS `candidate` " +
                ROOT_EXPORT_BEST_CANDIDATES_WHERE + " " +
                "ORDER BY `candidate`.`host`"
        const val ROOT_EXPORT_ACTIVE_INSERT_SQL = ROOT_EXPORT_CANDIDATES_CTE +
                "INSERT OR REPLACE INTO `root_host_entries` " +
                "(`host`, `reverse_host`, `kind`, `type`, `redirection`) " +
                "SELECT DISTINCT `candidate`.`host`, `candidate`.`reverse_host`, 0 AS `kind`, " +
                "`candidate`.`type`, `candidate`.`redirection` " +
                "FROM `root_candidates` AS `candidate` " +
                ROOT_EXPORT_BEST_CANDIDATES_WHERE + " " +
                "ORDER BY `candidate`.`host`"
        const val ACTIVE_RULES_WITH_GENERATION_PARAM =
                "`enabled` = 1 AND (`source_id` = 1 OR (`generation` = :activeGeneration " +
                        "AND `source_id` != 1))"
        const val ACTIVE_EXACT_RULE_NOT_EXISTS =
                "AND NOT EXISTS (SELECT 1 FROM `hosts_lists` AS `exact` " +
                        "WHERE `exact`.`host` = `entry`.`host` " +
                        "AND `exact`.`kind` = 0 AND `exact`.`type` IN (0, 2) " +
                        "AND `exact`.`enabled` = 1 AND (`exact`.`source_id` = 1 " +
                        "OR (`exact`.`generation` = :activeGeneration " +
                        "AND `exact`.`source_id` != 1)))"
        const val ROOT_EXPORT_ACTIVE_CANDIDATE_QUERY =
                "SELECT LOWER(`host`) AS `host`, `type`, `redirection` " +
                        "FROM `hosts_lists` WHERE `type` IN (0, 2) AND " +
                        ACTIVE_RULES_WITH_GENERATION_PARAM + " " +
                        "AND (`type` = 2 OR `kind` IN (0, 1)) " +
                        "ORDER BY LOWER(`host`) ASC, " +
                        "CASE WHEN `type` = 2 THEN 0 WHEN `kind` = 0 THEN 1 ELSE 2 END ASC, " +
                        "CASE WHEN `source_id` = 1 THEN 0 ELSE 1 END ASC, " +
                        "`source_id` ASC, COALESCE(`redirection`, '') ASC"
        const val MATCHING_ALLOW_ROWS = " FROM hosts_lists AS allowed WHERE type = 1 AND enabled = 1 AND " +
                "(source_id == 1 OR generation = (SELECT active_generation FROM hosts_meta WHERE id = 0)) " +
                "AND ((kind = 0 AND :host" + EXACT_ALLOW_LIKE + ") " +
                "OR (kind = 1 AND (:host = LOWER(host) OR :host" + SUFFIX_ALLOW_LIKE + ")))"

        fun createAllowedEntry(host: String): HostEntry = HostEntry().apply {
            setHost(host)
            setKind(EXACT)
            setType(ALLOWED)
        }
    }

    @Query("DELETE FROM `host_entries`")
    fun clear()

    @Query("DELETE FROM `root_host_entries`")
    fun clearRootExport()

    @Query("UPDATE `hosts_stats` SET `root_export_materialized` = :materialized, " +
            "`root_export_stage_materialized` = 0 " +
            "WHERE `id` = 0")
    fun setRootExportMaterialized(materialized: Boolean)

    @Query("UPDATE `hosts_stats` SET `root_export_materialized` = :materialized, " +
            "`root_export_stage_materialized` = :materialized WHERE `id` = 0")
    fun setRootExportStageMaterialized(materialized: Boolean)

    // The two flags encode invalid (0,0), building (0,1), copied (1,0) and stage-backed
    // (1,1). Only the latter two are readable. Both publication and selection revoke a
    // build by writing (0,0), including targeted changes that keep the same generation.
    @Query("UPDATE hosts_stats SET root_export_materialized = 0, root_export_stage_materialized = 1 " +
            "WHERE id = 0")
    fun markRootExportBuilding()

    @Transaction
    fun beginRuntimeRebuild(): Int {
        refreshStatsFromActiveGeneration()
        markRootExportBuilding()
        return getActiveGeneration()
    }

    @Query("SELECT EXISTS(SELECT 1 FROM hosts_stats WHERE " + ROOT_EXPORT_BUILD_WHERE + ")")
    fun isRootExportBuildCurrent(activeGeneration: Int): Boolean

    @Query("UPDATE hosts_stats SET root_export_materialized = 1, root_export_stage_materialized = :stageBacked " +
            "WHERE " + ROOT_EXPORT_BUILD_WHERE)
    fun publishRootExportIfCurrent(activeGeneration: Int, stageBacked: Boolean): Int

    fun invalidateMaterializedRuntimeCaches() {
        clear()
        invalidateRootExportMaterializedCache()
    }

    @Transaction
    fun invalidateRootExportMaterializedCache() {
        refreshStatsFromSourceMetadata()
        clearRootExport()
    }

    @Query("UPDATE `hosts_sources` SET " +
            "`size` = (SELECT COUNT(`id`) FROM `hosts_lists` WHERE `source_id` = 1), " +
            "`active_rule_count` = (SELECT COUNT(`id`) FROM `hosts_lists` " +
            "WHERE `source_id` = 1 AND `enabled` = 1), " +
            "`blocked_count` = (SELECT COUNT(`id`) FROM `hosts_lists` " +
            "WHERE `source_id` = 1 AND `enabled` = 1 AND `type` = 0), " +
            "`blocked_exact_count` = (SELECT COUNT(`id`) FROM `hosts_lists` " +
            "WHERE `source_id` = 1 AND `enabled` = 1 AND `type` = 0 AND `kind` = 0), " +
            "`allowed_count` = (SELECT COUNT(`id`) FROM `hosts_lists` " +
            "WHERE `source_id` = 1 AND `enabled` = 1 AND `type` = 1), " +
            "`redirected_count` = (SELECT COUNT(`id`) FROM `hosts_lists` " +
            "WHERE `source_id` = 1 AND `enabled` = 1 AND `type` = 2) " +
            "WHERE `id` = 1")
    fun refreshUserSourceStats()

    @Query(PUBLISH_SOURCE_TOTALS)
    fun refreshStatsFromSourceMetadata()

    @Query("INSERT OR REPLACE INTO `hosts_stats` " +
            "(`id`, `blocked_count`, `blocked_exact_count`, `allowed_count`, " +
            "`redirected_count`, `active_rule_count`) SELECT 0, " +
            "COALESCE(SUM(CASE WHEN `type` = 0 THEN 1 ELSE 0 END), 0), " +
            "COALESCE(SUM(CASE WHEN `type` = 0 AND `kind` = 0 THEN 1 ELSE 0 END), 0), " +
            "COALESCE(SUM(CASE WHEN `type` = 1 THEN 1 ELSE 0 END), 0), " +
            "COALESCE(SUM(CASE WHEN `type` = 2 THEN 1 ELSE 0 END), 0), " +
            "COUNT(*) FROM " + ACTIVE_STATS_ROWS_SQL)
    fun refreshStatsFromActiveRows()

    @Query("UPDATE `hosts_stats` SET " +
            "`blocked_count` = (SELECT COUNT(*) FROM `host_entries` WHERE `type` = 0), " +
            "`blocked_exact_count` = (SELECT COUNT(*) FROM `host_entries` " +
            "WHERE `type` = 0 AND `kind` = 0), " +
            "`redirected_count` = (SELECT COUNT(*) FROM `host_entries` WHERE `type` = 2) " +
            "WHERE `id` = 0")
    fun refreshStatsFromMaterializedRuntime()

    @Query("SELECT EXISTS(SELECT 1 FROM `hosts_lists` WHERE `enabled` = 1 AND " +
            "(`source_id` = 1 OR (`generation` = " +
            "(SELECT `active_generation` FROM `hosts_meta` WHERE `id` = 0) " +
            "AND `source_id` != 1)) LIMIT 1)")
    fun hasActiveRuntimeRows(): Boolean

    @Transaction
    fun refreshStatsFromActiveGeneration() {
        refreshUserSourceStats()
        refreshStatsFromSourceMetadata()
        if (getActiveRuntimeRuleCountNow() == 0 && hasActiveRuntimeRows()) {
            refreshStatsFromActiveRows()
        }
    }

    @Query("SELECT `blocked_count` FROM `hosts_stats` WHERE `id` = 0")
    fun getBlockedEntryCount(): LiveData<Int>

    @Query("SELECT `blocked_count` FROM `hosts_stats` WHERE `id` = 0")
    fun getBlockedEntryCountNow(): Int

    @Query("SELECT `blocked_exact_count` FROM `hosts_stats` WHERE `id` = 0")
    fun getBlockedExactEntryCount(): LiveData<Int>

    @Query("SELECT `blocked_exact_count` FROM `hosts_stats` WHERE `id` = 0")
    fun getBlockedExactEntryCountNow(): Int

    @Query("SELECT `active_rule_count` FROM `hosts_stats` WHERE `id` = 0")
    fun getActiveRuntimeRuleCountNow(): Int

    @Query("SELECT `redirected_count` FROM `hosts_stats` WHERE `id` = 0")
    fun getRedirectedEntryCountNow(): Int

    @Query("SELECT EXISTS(SELECT 1 FROM `hosts_lists` WHERE `type` = 1 AND `enabled` = 1 " +
            "AND (`source_id` == 1 OR `generation` = " +
            "(SELECT active_generation FROM hosts_meta WHERE id = 0)) LIMIT 1)")
    fun hasActiveAllowedRules(): Boolean

    @Query("SELECT active_generation FROM hosts_meta WHERE id = 0 LIMIT 1")
    fun getActiveGeneration(): Int

    @Query("SELECT COUNT(*) FROM `hosts_lists` WHERE `enabled` = 1 AND " +
            "(`source_id` = 1 OR (`generation` = " +
            "(SELECT `active_generation` FROM `hosts_meta` WHERE `id` = 0) " +
            "AND `source_id` != 1))")
    fun countActiveRuntimeRuleRows(): Long

    @Query("SELECT EXISTS(SELECT 1 FROM `hosts_lists` WHERE `type` = 1 AND `enabled` = 1 " +
            "AND `source_id` == 1 LIMIT 1)")
    fun hasUserAllowedRules(): Boolean

    @Query("SELECT EXISTS(SELECT 1 FROM `hosts_lists` WHERE `type` = 1 AND `enabled` = 1 " +
            "AND `generation` = :activeGeneration AND `source_id` != 1 LIMIT 1)")
    fun hasSourceAllowedRules(activeGeneration: Int): Boolean

    fun hasActiveWildcardExactAllowedRules(activeGeneration: Int): Boolean {
        return hasUserWildcardExactAllowedRules() ||
                hasSourceWildcardExactAllowedRules(activeGeneration)
    }

    @Query("SELECT EXISTS(SELECT 1 FROM `hosts_lists` " +
            "INDEXED BY `index_hosts_lists_active_allow_source_kind_host` " +
            "WHERE `type` = 1 AND `enabled` = 1 AND `kind` = 0 AND `source_id` = 1 " +
            "AND (instr(`host`, '*') > 0 OR instr(`host`, '?') > 0 " +
            "OR instr(`host`, '%') > 0) LIMIT 1)")
    fun hasUserWildcardExactAllowedRules(): Boolean

    @Query("SELECT EXISTS(SELECT 1 FROM `hosts_lists` " +
            "INDEXED BY `index_hosts_lists_active_allow_generation_source_kind_host` " +
            "WHERE `type` = 1 AND `enabled` = 1 AND `kind` = 0 " +
            "AND `generation` = :activeGeneration AND `source_id` != 1 " +
            "AND (instr(`host`, '*') > 0 OR instr(`host`, '?') > 0 " +
            "OR instr(`host`, '%') > 0) LIMIT 1)")
    fun hasSourceWildcardExactAllowedRules(activeGeneration: Int): Boolean

    @Query("INSERT OR IGNORE INTO `host_entries` " +
            "(`host`, `reverse_host`, `kind`, `type`, `redirection`) " +
            "SELECT `host`, `reverse_host`, `kind`, 0, MIN(`redirection`) " +
            "FROM `hosts_lists` WHERE `type` = 0 AND `enabled` = 1 AND " +
            "(source_id == 1 OR generation = (SELECT active_generation FROM hosts_meta WHERE id = 0)) " +
            "GROUP BY `host`, `reverse_host`, `kind` ORDER BY `host`, `kind`")
    fun importBlocked()

    @Query("INSERT OR IGNORE INTO `host_entries` " +
            "(`host`, `reverse_host`, `kind`, `type`, `redirection`) " +
            "SELECT `host`, `reverse_host`, `kind`, 0, MIN(`redirection`) " +
            "FROM `hosts_lists` INDEXED BY `index_hosts_lists_type_enabled_source_id` " +
            "WHERE `type` = 0 AND `enabled` = 1 AND `source_id` == 1 " +
            "GROUP BY `host`, `reverse_host`, `kind` ORDER BY `host`, `kind`")
    fun importBlockedUser()

    @Query("INSERT OR IGNORE INTO `host_entries` " +
            "(`host`, `reverse_host`, `kind`, `type`, `redirection`) " +
            "SELECT `host`, `reverse_host`, `kind`, 0, MIN(`redirection`) " +
            "FROM `hosts_lists` INDEXED BY `index_hosts_lists_type_enabled_generation` " +
            "WHERE `type` = 0 AND `enabled` = 1 " +
            "AND `generation` = :activeGeneration AND `source_id` != 1 " +
            "GROUP BY `host`, `reverse_host`, `kind` ORDER BY `host`, `kind`")
    fun importBlockedSources(activeGeneration: Int)

    @Query("INSERT OR IGNORE INTO `host_entries` " +
            "(`host`, `reverse_host`, `kind`, `type`, `redirection`) " +
            "SELECT `host`, `reverse_host`, 0, 0, `redirection` " +
            "FROM `hosts_lists` INDEXED BY `index_hosts_lists_active_generation_kind_host` " +
            "WHERE `kind` = 0 AND `type` = 0 AND `enabled` = 1 " +
            "AND `generation` = :activeGeneration AND `source_id` != 1 " +
            "ORDER BY `host`")
    fun importBlockedExactSources(activeGeneration: Int)

    @Query("INSERT OR IGNORE INTO `host_entries` " +
            "(`host`, `reverse_host`, `kind`, `type`, `redirection`) " +
            "SELECT `host`, `reverse_host`, 1, 0, `redirection` " +
            "FROM `hosts_lists` INDEXED BY `index_hosts_lists_active_generation_kind_host` " +
            "WHERE `kind` = 1 AND `type` = 0 AND `enabled` = 1 " +
            "AND `generation` = :activeGeneration AND `source_id` != 1 " +
            "ORDER BY `host`")
    fun importBlockedSuffixSources(activeGeneration: Int)


    @Query("SELECT EXISTS(SELECT 1" + MATCHING_ALLOW_ROWS + " LIMIT 1)")
    fun isAllowedByActiveRule(host: String): Boolean

    @Query("DELETE FROM `host_entries` WHERE `kind` = 0 AND `host` IN (" +
            "SELECT allowed.`host` FROM `hosts_lists` AS allowed WHERE allowed.`type` = 1 " +
            "AND allowed.`enabled` = 1 AND allowed.`kind` = 0 " +
            "AND (allowed.`source_id` == 1 OR (allowed.`generation` = :activeGeneration " +
            "AND allowed.`source_id` != 1)) " +
            "AND instr(allowed.`host`, '*') = 0 AND instr(allowed.`host`, '?') = 0 " +
            "AND instr(allowed.`host`, '%') = 0)")
    fun deleteExactRowsAllowedByActiveLiteralRules(activeGeneration: Int)

    @Query("DELETE FROM `host_entries` WHERE `kind` = 0 AND EXISTS (" +
            "SELECT 1 FROM `hosts_lists` AS allowed WHERE allowed.`type` = 1 " +
            "AND allowed.`enabled` = 1 " +
            "AND allowed.`kind` = 0 " +
            "AND (allowed.`source_id` == 1 OR (allowed.`generation` = :activeGeneration " +
            "AND allowed.`source_id` != 1)) " +
            "AND (instr(allowed.`host`, '*') > 0 OR instr(allowed.`host`, '?') > 0 " +
            "OR instr(allowed.`host`, '%') > 0) " +
            "AND `host_entries`.`host`" + EXACT_ALLOW_LIKE + " LIMIT 1)")
    fun deleteExactRowsAllowedByActiveWildcardRules(activeGeneration: Int)

    @Query("WITH RECURSIVE `exact_suffixes`(`host`, `suffix`) AS (" +
            "SELECT `host`, `host` FROM `host_entries` WHERE `kind` = 0 " +
            "AND `host` > :afterHost " +
            "AND (:upperHost IS NULL OR `host` <= :upperHost) " +
            "UNION ALL SELECT `host`, substr(`suffix`, instr(`suffix`, '.') + 1) " +
            "FROM `exact_suffixes` WHERE instr(`suffix`, '.') > 0) " +
            "DELETE FROM `host_entries` WHERE `kind` = 0 AND `host` IN (" +
            "SELECT suffixes.`host` FROM `exact_suffixes` AS suffixes " +
            "JOIN `hosts_lists` AS allowed ON allowed.`host` = suffixes.`suffix` " +
            "WHERE allowed.`type` = 1 AND allowed.`enabled` = 1 " +
            "AND allowed.`kind` = 1 " +
            "AND (allowed.`source_id` == 1 OR (allowed.`generation` = :activeGeneration " +
            "AND allowed.`source_id` != 1)))")
    fun deleteExactRowsAllowedByActiveSuffixRulesBatch(
        activeGeneration: Int,
        afterHost: String,
        upperHost: String?
    ): Int

    @Query("WITH RECURSIVE `blocked_suffixes`(`host`, `suffix`) AS (" +
            "SELECT `host`, `host` FROM `host_entries` WHERE `kind` = 1 " +
            "AND `host` > :afterHost " +
            "AND (:upperHost IS NULL OR `host` <= :upperHost) " +
            "UNION ALL SELECT `host`, substr(`suffix`, instr(`suffix`, '.') + 1) " +
            "FROM `blocked_suffixes` WHERE instr(`suffix`, '.') > 0) " +
            "DELETE FROM `host_entries` WHERE `kind` = 1 AND `host` IN (" +
            "SELECT suffixes.`host` FROM `blocked_suffixes` AS suffixes " +
            "JOIN `hosts_lists` AS allowed ON allowed.`host` = suffixes.`suffix` " +
            "WHERE allowed.`type` = 1 AND allowed.`enabled` = 1 " +
            "AND allowed.`kind` = 1 " +
            "AND (allowed.`source_id` == 1 OR (allowed.`generation` = :activeGeneration " +
            "AND allowed.`source_id` != 1)))")
    fun deleteSuffixRowsAllowedByActiveSuffixRulesBatch(
        activeGeneration: Int,
        afterHost: String,
        upperHost: String?
    ): Int

    @Query("SELECT `host` FROM `host_entries` WHERE `kind` = :kind AND `host` > :afterHost " +
            "ORDER BY `host` LIMIT 1 OFFSET :offset")
    fun getHostEntryBatchUpperBound(kind: Int, afterHost: String, offset: Int): String?

    @Query("INSERT OR REPLACE INTO `host_entries` " +
            "(`host`, `reverse_host`, `kind`, `type`, `redirection`) " +
            "SELECT LOWER(`host`), `reverse_host`, 0, `type`, `redirection` " +
            "FROM `hosts_lists` " +
            "WHERE `type` = 2 AND `enabled` = 1 AND " +
            "(`source_id` == 1 OR `generation` = " +
            "(SELECT active_generation FROM hosts_meta WHERE id = 0)) " +
            "ORDER BY `host` ASC, `source_id` DESC, COALESCE(`redirection`, '') DESC")
    fun importRedirected()

    @Query("INSERT OR REPLACE INTO `host_entries` " +
            "(`host`, `reverse_host`, `kind`, `type`, `redirection`) " +
            "SELECT LOWER(`host`), `reverse_host`, 0, `type`, `redirection` " +
            "FROM `hosts_lists` " +
            "WHERE `type` = 2 AND `enabled` = 1 " +
            "AND `generation` = :activeGeneration AND `source_id` != 1 " +
            "ORDER BY `host` ASC, `source_id` DESC, COALESCE(`redirection`, '') DESC")
    fun importRedirectedSources(activeGeneration: Int)

    @Query("INSERT OR REPLACE INTO `host_entries` " +
            "(`host`, `reverse_host`, `kind`, `type`, `redirection`) " +
            "SELECT LOWER(`host`), `reverse_host`, 0, `type`, `redirection` " +
            "FROM `hosts_lists` " +
            "WHERE `type` = 2 AND `enabled` = 1 AND `source_id` == 1 " +
            "ORDER BY `host` ASC, COALESCE(`redirection`, '') DESC")
    fun importRedirectedUser()

    @Query("INSERT INTO `root_host_entries` " +
            "(`host`, `reverse_host`, `kind`, `type`, `redirection`) " +
            "SELECT `host`, `reverse_host`, 0, `type`, `redirection` " +
            "FROM `host_entries` WHERE `kind` = 0")
    fun materializeRootExactRows()

    @Query(ROOT_EXPORT_ACTIVE_INSERT_SQL)
    fun materializeRootExportFromActiveRulesFallback()

    @Query("INSERT INTO `root_host_entries` " +
            "(`host`, `reverse_host`, `kind`, `type`, `redirection`) " +
            "SELECT entry.`host`, entry.`reverse_host`, 0, entry.`type`, entry.`redirection` " +
            "FROM `host_entries` AS entry WHERE entry.`kind` = 1 AND entry.`type` = 0 " +
            "AND NOT EXISTS (SELECT 1 FROM `host_entries` AS exact " +
            "WHERE exact.`kind` = 0 AND exact.`host` = entry.`host`)")
    fun materializeRootSuffixRowsWithoutAllowRules()

    @Query("INSERT INTO `root_host_entries` " +
            "(`host`, `reverse_host`, `kind`, `type`, `redirection`) " +
            "SELECT entry.`host`, entry.`reverse_host`, 0, entry.`type`, entry.`redirection` " +
            "FROM `host_entries` AS entry WHERE entry.`kind` = 1 AND entry.`type` = 0 " +
            "AND NOT EXISTS (SELECT 1 FROM `host_entries` AS exact " +
            "WHERE exact.`kind` = 0 AND exact.`host` = entry.`host`) " +
            "AND NOT EXISTS (" +
            "SELECT 1 FROM `hosts_lists` AS allowed WHERE allowed.`type` = 1 " +
            "AND allowed.`enabled` = 1 " +
            "AND (allowed.`source_id` == 1 OR (allowed.`generation` = :activeGeneration " +
            "AND allowed.`source_id` != 1)) " +
            "AND ((allowed.`kind` = 0 AND entry.`host`" + EXACT_ALLOW_LIKE + ") " +
            "OR (allowed.`kind` = 1 AND (entry.`host` = LOWER(allowed.`host`) " +
            "OR entry.`host`" + SUFFIX_ALLOW_LIKE + "))) LIMIT 1)")
    fun materializeRootSuffixRowsWithAllowRules(activeGeneration: Int)

    @Query("INSERT INTO `root_host_entries` " +
            "(`host`, `reverse_host`, `kind`, `type`, `redirection`) " +
            "SELECT entry.`host`, entry.`reverse_host`, 0, entry.`type`, entry.`redirection` " +
            "FROM `host_entries` AS entry WHERE entry.`kind` = 1 AND entry.`type` = 0 " +
            "AND NOT EXISTS (SELECT 1 FROM `host_entries` AS exact " +
            "WHERE exact.`kind` = 0 AND exact.`host` = entry.`host`) " +
            "AND entry.`host` NOT IN (" +
            "SELECT allowed.`host` FROM `hosts_lists` AS allowed WHERE allowed.`type` = 1 " +
            "AND allowed.`enabled` = 1 AND allowed.`kind` = 0 " +
            "AND (allowed.`source_id` == 1 OR (allowed.`generation` = :activeGeneration " +
            "AND allowed.`source_id` != 1)) " +
            "AND instr(allowed.`host`, '*') = 0 AND instr(allowed.`host`, '?') = 0 " +
            "AND instr(allowed.`host`, '%') = 0)")
    fun materializeRootSuffixRowsWithIndexedAllowRules(activeGeneration: Int)

    fun materializeRootExport(
        db: SupportSQLiteDatabase?,
        hasAllowRules: Boolean,
        hasWildcardExactAllowRules: Boolean,
        activeGeneration: Int
    ) {
        if (db != null) {
            dropRootExportIndexes(db)
        }
        clearRootExport()
        materializeRootExactRows()
        if (hasAllowRules) {
            if (hasWildcardExactAllowRules) {
                materializeRootSuffixRowsWithAllowRules(activeGeneration)
            } else {
                materializeRootSuffixRowsWithIndexedAllowRules(activeGeneration)
            }
        } else {
            materializeRootSuffixRowsWithoutAllowRules()
        }
        publishRootExportIfCurrent(activeGeneration, false)
    }

    fun materializeRootExportFromActiveRules(
        db: SupportSQLiteDatabase?,
        hasAllowRules: Boolean,
        hasWildcardExactAllowRules: Boolean,
        hasRedirectRules: Boolean,
        activeGeneration: Int
    ) {
        if (db == null) {
            clearRootExport()
            materializeRootExportFromActiveRulesFallback()
            publishRootExportIfCurrent(activeGeneration, false)
            return
        }

        val startedMs = SystemClock.elapsedRealtime()
        dropRootExportIndexes(db)
        val indexDropMs = SystemClock.elapsedRealtime()
        clearRootExport()
        val clearMs = SystemClock.elapsedRealtime()
        insertRootExportBlockedRows(db, true, EXACT.getValue(), SUFFIX.getValue(),
                activeGeneration)
        insertRootExportBlockedRows(db, false, EXACT.getValue(), SUFFIX.getValue(),
                activeGeneration)
        val blockedMs = SystemClock.elapsedRealtime()
        val indexCreateMs = SystemClock.elapsedRealtime()
        if (hasAllowRules) {
            deleteRootExportRowsAllowedByLiteralExactRules(db, activeGeneration)
            if (hasWildcardExactAllowRules) {
                deleteRootExportRowsAllowedByWildcardExactRules(db, activeGeneration)
            }
            deleteRootExportRowsAllowedBySuffixRules(db, activeGeneration)
        }
        val allowMs = SystemClock.elapsedRealtime()
        val redirectShadowMs = allowMs
        if (hasRedirectRules) {
            insertRootExportRedirectedRows(db, false, activeGeneration)
            insertRootExportRedirectedRows(db, true, activeGeneration)
        }
        val redirectedMs = SystemClock.elapsedRealtime()
        dedupeRootExportRows(db, hasRedirectRules)
        val dedupeMs = SystemClock.elapsedRealtime()
        publishRootExportIfCurrent(activeGeneration, false)
        val finishedMs = SystemClock.elapsedRealtime()
        Timber.i("HostEntryDao.root-export-direct perf: indexDropMs=%d clearMs=%d " +
                        "blockedMs=%d indexCreateMs=%d allowMs=%d redirectShadowMs=%d " +
                        "redirectedMs=%d dedupeMs=%d finishMs=%d totalMs=%d allowRules=%s " +
                        "wildcardExactAllowRules=%s",
                indexDropMs - startedMs,
                clearMs - indexDropMs,
                blockedMs - clearMs,
                indexCreateMs - blockedMs,
                allowMs - indexCreateMs,
                redirectShadowMs - allowMs,
                redirectedMs - redirectShadowMs,
                dedupeMs - redirectedMs,
                finishedMs - dedupeMs,
                finishedMs - startedMs,
                hasAllowRules,
                hasWildcardExactAllowRules)
    }

    fun materializeRootExportFromStagedCandidates(
        db: SupportSQLiteDatabase,
        hasAllowRules: Boolean,
        hasWildcardExactAllowRules: Boolean,
        hasRedirectRules: Boolean,
        activeGeneration: Int,
        stagedCandidateRows: Long
    ) {
        val startedMs = SystemClock.elapsedRealtime()
        // This helper also supports direct calls inside a caller-owned transaction. Only
        // that transaction can safely claim here, after the candidate probes have run.
        if (db.inTransaction()) markRootExportBuilding()
        dropRootExportIndexes(db)
        val indexDropMs = SystemClock.elapsedRealtime()
        clearRootExport()
        val clearMs = SystemClock.elapsedRealtime()
        val useStageBackedRootExport = shouldUseStageBackedRootExport(
                stagedCandidateRows, hasWildcardExactAllowRules)
        if (hasAllowRules) {
            prepareRootExportSkippedStageRows(db, activeGeneration)
        } else if (useStageBackedRootExport) {
            createRootExportSkippedStageRowsTable(db)
        }
        if (useStageBackedRootExport && hasRedirectRules) {
            prepareRootExportRedirectSkippedStageRows(db, activeGeneration)
        }
        if (useStageBackedRootExport) {
            prepareRootExportDuplicateSkippedStageRows(db, activeGeneration)
        }
        if (useStageBackedRootExport) {
            val stageBackedMs = SystemClock.elapsedRealtime()
            publishRootExportIfCurrent(activeGeneration, true)
            val finishedMs = SystemClock.elapsedRealtime()
            Timber.i("HostEntryDao.root-export-stage perf: indexDropMs=%d clearMs=%d " +
                            "blockedMs=%d indexCreateMs=0 allowMs=0 redirectShadowMs=0 " +
                            "redirectedMs=0 dedupeMs=0 finishMs=%d totalMs=%d " +
                            "allowRules=%s wildcardExactAllowRules=%s stageBacked=true",
                    indexDropMs - startedMs,
                    clearMs - indexDropMs,
                    stageBackedMs - clearMs,
                    finishedMs - stageBackedMs,
                    finishedMs - startedMs,
                    hasAllowRules,
                    hasWildcardExactAllowRules)
            return
        }
        insertRootExportStagedBlockedRows(db, true, activeGeneration)
        insertRootExportStagedBlockedRows(db, false, activeGeneration)
        if (hasAllowRules) {
            deleteRootExportSkippedStageRows(db)
        }
        val blockedMs = SystemClock.elapsedRealtime()
        val indexCreateMs = SystemClock.elapsedRealtime()
        if (hasAllowRules) {
            if (hasWildcardExactAllowRules) {
                deleteRootExportRowsAllowedByWildcardExactRules(db, activeGeneration)
            }
            clearRootExportSkippedStageRows(db)
        }
        val allowMs = SystemClock.elapsedRealtime()
        val redirectShadowMs = allowMs
        if (hasRedirectRules) {
            insertRootExportStagedRedirectedRows(db, false, activeGeneration)
            insertRootExportStagedRedirectedRows(db, true, activeGeneration)
        }
        val redirectedMs = SystemClock.elapsedRealtime()
        dedupeRootExportRows(db, hasRedirectRules)
        val dedupeMs = SystemClock.elapsedRealtime()
        publishRootExportIfCurrent(activeGeneration, false)
        val finishedMs = SystemClock.elapsedRealtime()
        Timber.i("HostEntryDao.root-export-stage perf: indexDropMs=%d clearMs=%d " +
                        "blockedMs=%d indexCreateMs=%d allowMs=%d redirectShadowMs=%d " +
                        "redirectedMs=%d dedupeMs=%d finishMs=%d totalMs=%d allowRules=%s " +
                        "wildcardExactAllowRules=%s",
                indexDropMs - startedMs,
                clearMs - indexDropMs,
                blockedMs - clearMs,
                indexCreateMs - blockedMs,
                allowMs - indexCreateMs,
                redirectShadowMs - allowMs,
                redirectedMs - redirectShadowMs,
                dedupeMs - redirectedMs,
                finishedMs - dedupeMs,
                finishedMs - startedMs,
                hasAllowRules,
                hasWildcardExactAllowRules)
    }

    private fun shouldUseStageBackedRootExport(
        stagedCandidateRows: Long,
        hasWildcardExactAllowRules: Boolean
    ): Boolean {
        return stagedCandidateRows > MATERIALIZED_RUNTIME_CACHE_MAX_ROWS &&
                !hasWildcardExactAllowRules
    }

    /**
     * Rebuild host_entries based on the current active hosts_lists truth.
     *
     * This method has no side effects outside SQLite, so SourceModel can call it inside a larger
     * transaction that also changes source generation state. Call [sync] for standalone
     * runtime rebuilds.
     */
    fun rebuildFromActiveGeneration() {
        rebuildFromActiveGeneration(null)
    }

    fun rebuildFromActiveGeneration(db: SupportSQLiteDatabase?) {
        val startedMs = SystemClock.elapsedRealtime()
        val activeGeneration = beginRuntimeRebuild()
        val initialStatsMs = SystemClock.elapsedRealtime()
        val stagedCandidateRows = if (db == null) 0L else getCompleteRootExportStageRows(db, activeGeneration)
        val activeRuleRows = maxOf(getActiveRuntimeRuleCountNow().toLong(), stagedCandidateRows)
        val stageCheckMs = SystemClock.elapsedRealtime()
        if (activeRuleRows > MATERIALIZED_RUNTIME_CACHE_MAX_ROWS) {
            val hasAllowRules = hasUserAllowedRules() ||
                    hasSourceAllowedRules(activeGeneration)
            val allowProbeMs = SystemClock.elapsedRealtime()
            val hasWildcardExactAllowRules = hasAllowRules &&
                hasActiveWildcardExactAllowedRules(activeGeneration)
            val wildcardAllowProbeMs = SystemClock.elapsedRealtime()
            val hasRedirectRules = getRedirectedEntryCountNow() > 0
            val redirectProbeMs = SystemClock.elapsedRealtime()
            clear()
            val clearMs = SystemClock.elapsedRealtime()
            if (db != null && stagedCandidateRows > 0) {
                materializeRootExportFromStagedCandidates(
                        db, hasAllowRules, hasWildcardExactAllowRules, hasRedirectRules,
                        activeGeneration, stagedCandidateRows)
            } else {
                materializeRootExportFromActiveRules(
                        db, hasAllowRules, hasWildcardExactAllowRules, hasRedirectRules,
                        activeGeneration)
            }
            val rootExportMs = SystemClock.elapsedRealtime()
            Timber.i("HostEntryDao.sync skipped materialized runtime cache and rebuilt root " +
                            "export: activeRuleRows=%d maxRows=%d statsMs=%d stageCheckMs=%d " +
                            "allowProbeMs=%d wildcardAllowProbeMs=%d " +
                            "redirectProbeMs=%d clearMs=%d rootExportMs=%d totalMs=%d",
                    activeRuleRows,
                    MATERIALIZED_RUNTIME_CACHE_MAX_ROWS,
                    initialStatsMs - startedMs,
                    stageCheckMs - initialStatsMs,
                    allowProbeMs - stageCheckMs,
                    wildcardAllowProbeMs - allowProbeMs,
                    redirectProbeMs - wildcardAllowProbeMs,
                    clearMs - redirectProbeMs,
                    rootExportMs - clearMs,
                    rootExportMs - startedMs)
            return
        }
        rebuildMaterializedRuntime(db, activeGeneration, startedMs, exportForRoot = true)
    }

    // VPN reads hosts_lists directly. Preserve the small effective-count cache, but
    // never scan the root stage, build skip sets or copy millions of rows for a tunnel.
    @Transaction
    fun rebuildVpnRuntime(db: SupportSQLiteDatabase) {
        val startedMs = SystemClock.elapsedRealtime()
        refreshStatsFromActiveGeneration()
        clearRootExport()
        if (getActiveRuntimeRuleCountNow() > MATERIALIZED_RUNTIME_CACHE_MAX_ROWS) {
            clear()
            return
        }
        markRootExportBuilding()
        rebuildMaterializedRuntime(db, getActiveGeneration(), startedMs, exportForRoot = false)
    }

    // Keep index replacement and the small runtime cache atomic, without holding the writer
    // across large stage probes or the streaming export above.
    @Transaction
    fun rebuildMaterializedRuntime(
        db: SupportSQLiteDatabase?,
        activeGeneration: Int,
        startedMs: Long,
        exportForRoot: Boolean
    ) {
        if (!isRootExportBuildCurrent(activeGeneration)) return
        val hasAllowRules = hasUserAllowedRules() || hasSourceAllowedRules(activeGeneration)
        val hasWildcardExactAllowRules = hasAllowRules &&
                hasActiveWildcardExactAllowedRules(activeGeneration)
        if (db != null) {
            tuneRuntimeRebuildStorage(db)
        }
        // Changing the schema closes idle VPN readers, stalling DNS while they reopen.
        if (exportForRoot && db != null) {
            db.execSQL("DROP INDEX IF EXISTS `" + ROOT_EXPORT_INDEX_NAME + "`")
            db.execSQL("DROP INDEX IF EXISTS `" + RUNTIME_SUFFIX_INDEX_NAME + "`")
        }
        val indexDropMs = SystemClock.elapsedRealtime()
        clear()
        val clearMs = SystemClock.elapsedRealtime()
        Timber.i("HostEntryDao.sync phase=clear ms=%d", clearMs - indexDropMs)
        importBlockedRules(activeGeneration)
        val blockedMs = SystemClock.elapsedRealtime()
        Timber.i("HostEntryDao.sync phase=import-blocked ms=%d",
                blockedMs - clearMs)
        if (db != null && (exportForRoot || !runtimeIndexExists(db, RUNTIME_SUFFIX_INDEX_NAME))) {
            db.execSQL(RUNTIME_SUFFIX_INDEX_SQL)
        }
        val suffixIndexCreateMs = SystemClock.elapsedRealtime()
        Timber.i("HostEntryDao.sync phase=suffix-index-create ms=%d",
                suffixIndexCreateMs - blockedMs)
        if (hasAllowRules) {
            deleteExactRowsAllowedByActiveLiteralRules(activeGeneration)
            if (hasWildcardExactAllowRules) {
                deleteExactRowsAllowedByActiveWildcardRules(activeGeneration)
            }
            deleteRowsAllowedByActiveSuffixRules(activeGeneration, db)
        }
        val allowMs = SystemClock.elapsedRealtime()
        Timber.i("HostEntryDao.sync phase=allow-filter ms=%d",
                allowMs - suffixIndexCreateMs)
        importRedirectedSources(activeGeneration)
        importRedirectedUser()
        val redirectedMs = SystemClock.elapsedRealtime()
        Timber.i("HostEntryDao.sync phase=import-redirected ms=%d",
                redirectedMs - allowMs)
        if (db != null && (exportForRoot || !runtimeIndexExists(db, ROOT_EXPORT_INDEX_NAME))) {
            db.execSQL(ROOT_EXPORT_INDEX_SQL)
        }
        val indexCreateMs = SystemClock.elapsedRealtime()
        Timber.i("HostEntryDao.sync phase=index-create ms=%d",
                indexCreateMs - redirectedMs)
        if (exportForRoot) {
            materializeRootExport(db, hasAllowRules, hasWildcardExactAllowRules, activeGeneration)
        } else {
            setRootExportMaterialized(false)
        }
        val rootExportMs = SystemClock.elapsedRealtime()
        Timber.i("HostEntryDao.sync phase=root-export ms=%d",
                rootExportMs - indexCreateMs)
        refreshStatsFromMaterializedRuntime()
        val statsMs = SystemClock.elapsedRealtime()
        Timber.i("HostEntryDao.sync phase=stats-refresh ms=%d", statsMs - rootExportMs)
        Timber.i("HostEntryDao.sync perf: allowRules=%s clearMs=%d importBlockedMs=%d " +
                        "suffixIndexCreateMs=%d allowMs=%d importRedirectedMs=%d " +
                        "indexDropMs=%d indexCreateMs=%d rootExportMs=%d statsMs=%d " +
                        "totalMs=%d wildcardExactAllowRules=%s",
                hasAllowRules,
                clearMs - indexDropMs,
                blockedMs - clearMs,
                suffixIndexCreateMs - blockedMs,
                allowMs - suffixIndexCreateMs,
                redirectedMs - allowMs,
                indexDropMs - startedMs,
                indexCreateMs - redirectedMs,
                rootExportMs - indexCreateMs,
                statsMs - rootExportMs,
                statsMs - startedMs,
                hasWildcardExactAllowRules)
    }

    private fun runtimeIndexExists(db: SupportSQLiteDatabase, name: String): Boolean {
        return db.query(
            "SELECT 1 FROM sqlite_master WHERE type = 'index' AND tbl_name = 'host_entries' AND name = ?",
            arrayOf(name)
        ).use { it.moveToFirst() }
    }

    private fun importBlockedRules(activeGeneration: Int) {
        importBlockedUser()
        importBlockedExactSources(activeGeneration)
        importBlockedSuffixSources(activeGeneration)
    }

    fun deleteExactRowsAllowedByActiveSuffixRules(activeGeneration: Int) {
        deleteExactRowsAllowedByActiveSuffixRules(activeGeneration, null)
    }

    fun deleteExactRowsAllowedByActiveSuffixRules(
        activeGeneration: Int,
        db: SupportSQLiteDatabase?
    ) {
        deleteRowsAllowedByActiveSuffixRules(
                activeGeneration,
                EXACT.getValue(),
                db,
                this::deleteExactRowsAllowedByActiveSuffixRulesBatch)
    }

    fun deleteSuffixRowsAllowedByActiveSuffixRules(activeGeneration: Int) {
        deleteSuffixRowsAllowedByActiveSuffixRules(activeGeneration, null)
    }

    fun deleteSuffixRowsAllowedByActiveSuffixRules(
        activeGeneration: Int,
        db: SupportSQLiteDatabase?
    ) {
        deleteRowsAllowedByActiveSuffixRules(
                activeGeneration,
                SUFFIX.getValue(),
                db,
                this::deleteSuffixRowsAllowedByActiveSuffixRulesBatch)
    }

    private fun deleteRowsAllowedByActiveSuffixRules(
        activeGeneration: Int,
        kind: Int,
        db: SupportSQLiteDatabase?,
        fallbackSqlBatchDeleter: SuffixAllowSqlBatchDeleter
    ) {
        var afterHost = ""
        val offset = SUFFIX_ALLOW_DELETE_BATCH_SIZE - 1
        while (true) {
            val upperHost = getHostEntryBatchUpperBound(kind, afterHost, offset)
            fallbackSqlBatchDeleter.delete(activeGeneration, afterHost, upperHost)
            if (upperHost == null) {
                return
            }
            afterHost = upperHost
        }
    }

    private fun deleteRowsAllowedByActiveSuffixRules(activeGeneration: Int, db: SupportSQLiteDatabase?) {
        if (db != null && db.inTransaction()) {
            deleteRowsAllowedByActiveSuffixRulesWithTempTable(activeGeneration, db)
            return
        }

        deleteExactRowsAllowedByActiveSuffixRules(activeGeneration)
        deleteSuffixRowsAllowedByActiveSuffixRules(activeGeneration)
    }

    private fun deleteRowsAllowedByActiveSuffixRulesWithTempTable(
        activeGeneration: Int,
        db: SupportSQLiteDatabase
    ) {
        val startedMs = SystemClock.elapsedRealtime()

        db.execSQL("CREATE TEMP TABLE IF NOT EXISTS `" + TEMP_SUFFIX_ALLOW_DELETE_HOSTS +
                "` (`kind` INTEGER NOT NULL, `host` TEXT NOT NULL, " +
                "PRIMARY KEY(`kind`, `host`)) WITHOUT ROWID")
        db.execSQL("DELETE FROM `" + TEMP_SUFFIX_ALLOW_DELETE_HOSTS + "`")

        val exactMatches = insertSuffixAllowedDeleteRows(
                activeGeneration, EXACT.getValue(), db)
        val suffixMatches = insertSuffixAllowedDeleteRows(
                activeGeneration, SUFFIX.getValue(), db)

        db.compileStatement(
                "DELETE FROM `host_entries` WHERE `kind` = ? AND `host` IN " +
                        "(SELECT `host` FROM `" + TEMP_SUFFIX_ALLOW_DELETE_HOSTS +
                        "` WHERE `kind` = ?)").use { statement ->
            for (kind in listOf(EXACT, SUFFIX)) {
                val value = kind.getValue().toLong()
                statement.bindLong(1, value)
                statement.bindLong(2, value)
                statement.executeUpdateDelete()
            }
        }
        db.execSQL("DELETE FROM `" + TEMP_SUFFIX_ALLOW_DELETE_HOSTS + "`")

        Timber.i("HostEntryDao.sync phase=suffix-allow-index kind=%d matched=%d",
                EXACT.getValue(), exactMatches)
        Timber.i("HostEntryDao.sync phase=suffix-allow-index kind=%d matched=%d",
                SUFFIX.getValue(),
                suffixMatches)
        Timber.i("HostEntryDao.sync phase=suffix-allow-delete ms=%d",
                SystemClock.elapsedRealtime() - startedMs)
    }

    private fun insertSuffixAllowedDeleteRows(activeGeneration: Int, kind: Int, db: SupportSQLiteDatabase): Int {
        return db.compileStatement(
                "INSERT OR IGNORE INTO `" + TEMP_SUFFIX_ALLOW_DELETE_HOSTS +
                        "` (`kind`, `host`) " +
                        "WITH `active_suffix_allow`(`reverse_host`) AS (" +
                        "SELECT `reverse_host` FROM `hosts_lists` " +
                        "INDEXED BY `index_hosts_lists_active_allow_source_kind_reverse_host` " +
                        "WHERE `type` = 1 AND `enabled` = 1 AND `kind` = 1 " +
                        "AND `source_id` = 1 " +
                        "UNION ALL SELECT `reverse_host` FROM `hosts_lists` " +
                        "INDEXED BY " +
                        "`index_hosts_lists_active_allow_generation_kind_reverse_host` " +
                        "WHERE `type` = 1 AND `enabled` = 1 AND `kind` = 1 " +
                        "AND `generation` = ? AND `source_id` != 1) " +
                        "SELECT ?, entry.`host` FROM `active_suffix_allow` AS allowed " +
                        "JOIN `host_entries` AS entry " +
                        "INDEXED BY `index_host_entries_kind_reverse_host` " +
                        "ON entry.`kind` = ? " +
                        "AND entry.`reverse_host` = allowed.`reverse_host` " +
                        "UNION ALL SELECT ?, entry.`host` " +
                        "FROM `active_suffix_allow` AS allowed " +
                        "JOIN `host_entries` AS entry " +
                        "INDEXED BY `index_host_entries_kind_reverse_host` " +
                        "ON entry.`kind` = ? " +
                        "AND entry.`reverse_host` >= allowed.`reverse_host` || '.' " +
                        "AND entry.`reverse_host` < allowed.`reverse_host` || '/'").use { statement ->
            statement.bindLong(1, activeGeneration.toLong())
            for (index in 2..5) statement.bindLong(index, kind.toLong())
            statement.executeUpdateDelete()
        }
    }

    private fun dropRootExportReverseIndex(db: SupportSQLiteDatabase) {
        db.execSQL("DROP INDEX IF EXISTS `" + ROOT_EXPORT_REVERSE_INDEX_NAME + "`")
    }

    private fun dropRootExportHostIndex(db: SupportSQLiteDatabase) {
        db.execSQL("DROP INDEX IF EXISTS `" + ROOT_EXPORT_HOST_INDEX_NAME + "`")
    }

    private fun dropRootExportIndexes(db: SupportSQLiteDatabase) {
        dropRootExportReverseIndex(db)
        dropRootExportHostIndex(db)
    }

    private fun tuneRuntimeRebuildStorage(db: SupportSQLiteDatabase?) {
        if (db == null) {
            return
        }
        db.execSQL(RUNTIME_REBUILD_CACHE_SIZE_SQL)
        db.execSQL(RUNTIME_REBUILD_TEMP_STORE_SQL)
    }

    private fun insertRootExportBlockedRows(
        db: SupportSQLiteDatabase,
        userRules: Boolean,
        minKind: Int,
        maxKind: Int,
        activeGeneration: Int
    ) {
        val sourceWhere = if (userRules)
                "entry.`source_id` = 1"
            else
                "entry.`generation` = " + activeGeneration + " AND entry.`source_id` != 1"
        val scan = if (userRules)
                "INDEXED BY `index_hosts_lists_type_enabled_source_id`"
            else
                "INDEXED BY `index_hosts_lists_active_generation_kind_host`"
        val kindWhere = if (minKind == maxKind)
                "entry.`kind` = " + minKind
            else
                "entry.`kind` >= " + minKind + " AND entry.`kind` <= " + maxKind
        db.execSQL("INSERT INTO `root_host_entries` " +
                "(`host`, `reverse_host`, `kind`, `type`, `redirection`) " +
                "SELECT entry.`host`, entry.`reverse_host`, 0, 0, NULL " +
                "FROM `hosts_lists` AS entry " + scan + " " +
                "WHERE " + kindWhere + " AND entry.`type` = 0 " +
                "AND entry.`enabled` = 1 AND " + sourceWhere)
    }

    private fun getCompleteRootExportStageRows(db: SupportSQLiteDatabase, activeGeneration: Int): Long {
        val userCandidateRows = queryLong(db,
                "SELECT COUNT(*) FROM `hosts_lists` WHERE `source_id` = 1 " +
                        "AND `enabled` = 1 AND `type` IN (0, 2)")
        if (userCandidateRows > 0) {
            Timber.i("Root export stage incomplete: userCandidates=%d",
                    userCandidateRows)
            return 0L
        }
        val stagedRows = queryLong(db,
                "SELECT COUNT(*) FROM `" + ROOT_EXPORT_STAGE_TABLE + "` AS stage " +
                        "JOIN `hosts_sources` AS source ON source.`id` = stage.`source_id` " +
                        "WHERE source.`enabled` = 1 AND stage.`source_id` != 1 " +
                        "AND stage.`generation` = " + activeGeneration)
        if (stagedRows <= 0) {
            return 0L
        }
        val expectedStageRows = queryLong(db,
                "SELECT COALESCE(SUM(source.`blocked_count` + source.`redirected_count`), 0) " +
                        "FROM `hosts_sources` AS source WHERE source.`enabled` = 1 " +
                        "AND source.`id` != 1")
        if (stagedRows != expectedStageRows) {
            Timber.i("Root export stage incomplete: stagedRows=%d expectedStageRows=%d",
                    stagedRows, expectedStageRows)
            return 0L
        }
        val enabledExternalSources = queryLong(db,
                "SELECT COUNT(*) FROM `hosts_sources` AS source " +
                        "WHERE source.`enabled` = 1 AND source.`id` != 1")
        if (enabledExternalSources <= 1) {
            return stagedRows
        }
        val mismatchSources = queryLong(db,
                "SELECT COUNT(*) FROM `hosts_sources` AS source " +
                        "WHERE source.`enabled` = 1 AND source.`id` != 1 " +
                        "AND (source.`blocked_count` + source.`redirected_count`) != " +
                        "(SELECT COUNT(*) FROM `" + ROOT_EXPORT_STAGE_TABLE + "` AS stage " +
                        "INDEXED BY `" + ROOT_EXPORT_STAGE_SOURCE_GENERATION_INDEX_NAME + "` " +
                        "WHERE stage.`source_id` = source.`id` " +
                        "AND stage.`generation` = " + activeGeneration + ")")
        if (mismatchSources > 0) {
            Timber.i("Root export stage incomplete: perSourceMismatches=%d", mismatchSources)
            return 0L
        }
        return stagedRows
    }

    private fun queryLong(db: SupportSQLiteDatabase, sql: String): Long {
        return db.query(sql).use { cursor ->
            if (cursor.moveToFirst()) cursor.getLong(0) else 0L
        }
    }

    private fun insertRootExportStagedBlockedRows(
        db: SupportSQLiteDatabase,
        userRules: Boolean,
        activeGeneration: Int
    ) {
        val sourceWhere = if (userRules)
                "entry.`source_id` = 1"
            else
                "entry.`generation` = " + activeGeneration + " AND entry.`source_id` != 1 " +
                        "AND EXISTS (SELECT 1 FROM `hosts_sources` AS source " +
                        "WHERE source.`id` = entry.`source_id` AND source.`enabled` = 1)"
        val scan = if (userRules)
                "INDEXED BY `" + ROOT_EXPORT_STAGE_SOURCE_GENERATION_INDEX_NAME + "`"
            else
                "NOT INDEXED"
        db.execSQL("INSERT INTO `root_host_entries` " +
                "(`id`, `host`, `reverse_host`, `kind`, `type`, `redirection`) " +
                "SELECT entry.`id`, entry.`host`, '', 0, 0, NULL " +
                "FROM `" + ROOT_EXPORT_STAGE_TABLE + "` AS entry " + scan + " " +
                "WHERE entry.`type` = 0 AND " + sourceWhere)
    }

    private fun prepareRootExportSkippedStageRows(db: SupportSQLiteDatabase, activeGeneration: Int) {
        val startedMs = SystemClock.elapsedRealtime()
        createRootExportSkippedStageRowsTable(db)
        db.execSQL("WITH `active_exact_allow`(`reverse_host`) AS (" +
                "SELECT `reverse_host` FROM `hosts_lists` " +
                "INDEXED BY `index_hosts_lists_active_allow_source_kind_reverse_host` " +
                "WHERE `type` = 1 AND `enabled` = 1 AND `kind` = 0 " +
                "AND `source_id` = 1 " +
                "AND instr(`host`, '*') = 0 AND instr(`host`, '?') = 0 " +
                "AND instr(`host`, '%') = 0 " +
                "UNION ALL SELECT `reverse_host` FROM `hosts_lists` " +
                "INDEXED BY `index_hosts_lists_active_allow_generation_kind_reverse_host` " +
                "WHERE `type` = 1 AND `enabled` = 1 AND `kind` = 0 " +
                "AND `generation` = " + activeGeneration + " AND `source_id` != 1 " +
                "AND instr(`host`, '*') = 0 AND instr(`host`, '?') = 0 " +
                "AND instr(`host`, '%') = 0) " +
                "INSERT OR IGNORE INTO `" + TEMP_ROOT_EXPORT_SKIP_STAGE_IDS + "` " +
                "SELECT entry.`id` FROM `active_exact_allow` AS allowed " +
                "JOIN `" + ROOT_EXPORT_STAGE_TABLE + "` AS entry " +
                "INDEXED BY `" + ROOT_EXPORT_STAGE_REVERSE_HOST_INDEX_NAME + "` " +
                "ON entry.`reverse_host` = allowed.`reverse_host` " +
                "WHERE entry.`type` = 0 AND " + activeStageSourceWhere(activeGeneration))
        val exactMs = SystemClock.elapsedRealtime()
        db.execSQL("WITH `active_suffix_allow`(`reverse_host`) AS (" +
                "SELECT `reverse_host` FROM `hosts_lists` " +
                "INDEXED BY `index_hosts_lists_active_allow_source_kind_reverse_host` " +
                "WHERE `type` = 1 AND `enabled` = 1 AND `kind` = 1 " +
                "AND `source_id` = 1 " +
                "UNION ALL SELECT `reverse_host` FROM `hosts_lists` " +
                "INDEXED BY `index_hosts_lists_active_allow_generation_kind_reverse_host` " +
                "WHERE `type` = 1 AND `enabled` = 1 AND `kind` = 1 " +
                "AND `generation` = " + activeGeneration + " AND `source_id` != 1) " +
                "INSERT OR IGNORE INTO `" + TEMP_ROOT_EXPORT_SKIP_STAGE_IDS + "` " +
                "SELECT entry.`id` FROM `active_suffix_allow` AS allowed " +
                "JOIN `" + ROOT_EXPORT_STAGE_TABLE + "` AS entry " +
                "INDEXED BY `" + ROOT_EXPORT_STAGE_REVERSE_HOST_INDEX_NAME + "` " +
                "ON entry.`reverse_host` = allowed.`reverse_host` " +
                "WHERE entry.`type` = 0 AND " + activeStageSourceWhere(activeGeneration) +
                " UNION ALL SELECT entry.`id` " +
                "FROM `active_suffix_allow` AS allowed " +
                "JOIN `" + ROOT_EXPORT_STAGE_TABLE + "` AS entry " +
                "INDEXED BY `" + ROOT_EXPORT_STAGE_REVERSE_HOST_INDEX_NAME + "` " +
                "ON entry.`reverse_host` >= allowed.`reverse_host` || '.' " +
                "AND entry.`reverse_host` < allowed.`reverse_host` || '/' " +
                "WHERE entry.`type` = 0 AND " + activeStageSourceWhere(activeGeneration))
        val suffixMs = SystemClock.elapsedRealtime()
        val skippedRows = queryLong(db,
                "SELECT COUNT(*) FROM `" + TEMP_ROOT_EXPORT_SKIP_STAGE_IDS + "`")
        Timber.i("HostEntryDao.root-export-stage allow-skip exactMs=%d suffixMs=%d " +
                        "skippedRows=%d totalMs=%d",
                exactMs - startedMs,
                suffixMs - exactMs,
                skippedRows,
                suffixMs - startedMs)
    }

    private fun createRootExportSkippedStageRowsTable(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS `" + TEMP_ROOT_EXPORT_SKIP_STAGE_IDS +
                "` (`id` INTEGER NOT NULL, PRIMARY KEY(`id`))")
        db.execSQL("DELETE FROM `" + TEMP_ROOT_EXPORT_SKIP_STAGE_IDS + "`")
    }

    private fun activeStageSourceWhere(activeGeneration: Int): String {
        return activeStageSourceWhere("entry", activeGeneration)
    }

    private fun activeStageSourceWhere(alias: String, activeGeneration: Int): String {
        return "(" + alias + ".`source_id` = 1 OR (" + alias + ".`generation` = " +
                activeGeneration + " AND " + alias + ".`source_id` != 1 AND EXISTS (" +
                "SELECT 1 FROM `hosts_sources` AS source WHERE source.`id` = " + alias +
                ".`source_id` AND source.`enabled` = 1)))"
    }

    private fun prepareRootExportRedirectSkippedStageRows(
        db: SupportSQLiteDatabase,
        activeGeneration: Int
    ) {
        val startedMs = SystemClock.elapsedRealtime()
        val existingSkippedRows = queryLong(db,
                "SELECT COUNT(*) FROM `" + TEMP_ROOT_EXPORT_SKIP_STAGE_IDS + "`")
        db.execSQL("CREATE TABLE IF NOT EXISTS `" +
                TEMP_ROOT_EXPORT_REDIRECT_STAGE_CONFLICT_HOSTS + "` (" +
                "`reverse_host` TEXT NOT NULL, PRIMARY KEY(`reverse_host`)) WITHOUT ROWID")
        db.execSQL("DELETE FROM `" + TEMP_ROOT_EXPORT_REDIRECT_STAGE_CONFLICT_HOSTS + "`")
        db.execSQL("INSERT INTO `" + TEMP_ROOT_EXPORT_REDIRECT_STAGE_CONFLICT_HOSTS + "` " +
                "(`reverse_host`) SELECT entry.`reverse_host` FROM `" +
                ROOT_EXPORT_STAGE_TABLE + "` AS entry INDEXED BY `" +
                ROOT_EXPORT_STAGE_REVERSE_HOST_INDEX_NAME + "` " +
                "WHERE entry.`type` IN (0, 2) AND " +
                activeStageSourceWhere(activeGeneration) + " GROUP BY entry.`reverse_host` " +
                "HAVING COUNT(*) > 1 AND SUM(CASE WHEN entry.`type` = 2 " +
                "THEN 1 ELSE 0 END) > 0")
        val conflictMs = SystemClock.elapsedRealtime()
        val conflictHostRows = queryLong(db,
                "SELECT COUNT(*) FROM `" + TEMP_ROOT_EXPORT_REDIRECT_STAGE_CONFLICT_HOSTS +
                        "`")
        if (conflictHostRows == 0L) {
            db.execSQL("DROP TABLE `" + TEMP_ROOT_EXPORT_REDIRECT_STAGE_CONFLICT_HOSTS + "`")
            val finishedMs = SystemClock.elapsedRealtime()
            Timber.i("HostEntryDao.root-export-stage redirect-skip conflicts=0 " +
                            "conflictMs=%d cleanupMs=%d totalMs=%d",
                    conflictMs - startedMs,
                    finishedMs - conflictMs,
                    finishedMs - startedMs)
            return
        }
        db.execSQL("CREATE TABLE IF NOT EXISTS `" +
                TEMP_ROOT_EXPORT_REDIRECT_STAGE_CANDIDATES + "` (" +
                "`host` TEXT NOT NULL, `id` INTEGER NOT NULL, " +
                "`source_priority` INTEGER NOT NULL, `source_id` INTEGER NOT NULL, " +
                "`redirection` TEXT NOT NULL, PRIMARY KEY(`host`, `source_priority`, " +
                "`source_id`, `redirection`, `id`)) WITHOUT ROWID")
        db.execSQL("DELETE FROM `" + TEMP_ROOT_EXPORT_REDIRECT_STAGE_CANDIDATES + "`")
        db.execSQL("INSERT INTO `" + TEMP_ROOT_EXPORT_REDIRECT_STAGE_CANDIDATES + "` " +
                "(`host`, `id`, `source_priority`, `source_id`, `redirection`) " +
                "SELECT entry.`host`, entry.`id`, " +
                "CASE WHEN entry.`source_id` = 1 THEN 0 ELSE 1 END, " +
                "entry.`source_id`, COALESCE(entry.`redirection`, '') " +
                "FROM `" + TEMP_ROOT_EXPORT_REDIRECT_STAGE_CONFLICT_HOSTS +
                "` AS conflict JOIN `" + ROOT_EXPORT_STAGE_TABLE +
                "` AS entry INDEXED BY `" + ROOT_EXPORT_STAGE_REVERSE_HOST_INDEX_NAME + "` " +
                "ON entry.`reverse_host` = conflict.`reverse_host` " +
                "WHERE entry.`type` = 2 AND " + activeStageSourceWhere(activeGeneration))
        val candidateMs = SystemClock.elapsedRealtime()
        val redirectCandidateRows = queryLong(db,
                "SELECT COUNT(*) FROM `" + TEMP_ROOT_EXPORT_REDIRECT_STAGE_CANDIDATES + "`")
        db.execSQL("CREATE TABLE IF NOT EXISTS `" +
                TEMP_ROOT_EXPORT_REDIRECT_STAGE_WINNER_IDS + "` (" +
                "`id` INTEGER NOT NULL, `host` TEXT NOT NULL, PRIMARY KEY(`id`))")
        db.execSQL("DELETE FROM `" + TEMP_ROOT_EXPORT_REDIRECT_STAGE_WINNER_IDS + "`")
        db.execSQL("INSERT INTO `" + TEMP_ROOT_EXPORT_REDIRECT_STAGE_WINNER_IDS + "` " +
                "(`id`, `host`) SELECT candidate.`id`, candidate.`host` " +
                "FROM `" + TEMP_ROOT_EXPORT_REDIRECT_STAGE_CANDIDATES +
                "` AS candidate WHERE NOT EXISTS (" +
                "SELECT 1 FROM `" + TEMP_ROOT_EXPORT_REDIRECT_STAGE_CANDIDATES +
                "` AS better WHERE better.`host` = candidate.`host` AND (" +
                "better.`source_priority` < candidate.`source_priority` OR " +
                "(better.`source_priority` = candidate.`source_priority` " +
                "AND better.`source_id` < candidate.`source_id`) OR " +
                "(better.`source_priority` = candidate.`source_priority` " +
                "AND better.`source_id` = candidate.`source_id` " +
                "AND better.`redirection` < candidate.`redirection`) OR " +
                "(better.`source_priority` = candidate.`source_priority` " +
                "AND better.`source_id` = candidate.`source_id` " +
                "AND better.`redirection` = candidate.`redirection` " +
                "AND better.`id` < candidate.`id`)))")
        db.execSQL("CREATE INDEX IF NOT EXISTS `" +
                TEMP_ROOT_EXPORT_REDIRECT_STAGE_WINNER_HOST_INDEX + "` ON `" +
                TEMP_ROOT_EXPORT_REDIRECT_STAGE_WINNER_IDS + "` (`host`)")
        val winnerMs = SystemClock.elapsedRealtime()
        val redirectWinnerRows = queryLong(db,
                "SELECT COUNT(*) FROM `" + TEMP_ROOT_EXPORT_REDIRECT_STAGE_WINNER_IDS + "`")
        if (redirectCandidateRows != redirectWinnerRows) {
            db.execSQL("INSERT OR IGNORE INTO `" + TEMP_ROOT_EXPORT_SKIP_STAGE_IDS + "` " +
                    "SELECT candidate.`id` FROM `" +
                    TEMP_ROOT_EXPORT_REDIRECT_STAGE_CANDIDATES + "` AS candidate " +
                    "WHERE NOT EXISTS (SELECT 1 FROM `" +
                    TEMP_ROOT_EXPORT_REDIRECT_STAGE_WINNER_IDS + "` AS winner " +
                    "WHERE winner.`id` = candidate.`id`)")
        }
        val loserMs = SystemClock.elapsedRealtime()
        db.execSQL("INSERT OR IGNORE INTO `" + TEMP_ROOT_EXPORT_SKIP_STAGE_IDS + "` " +
                "SELECT entry.`id` FROM `" +
                TEMP_ROOT_EXPORT_REDIRECT_STAGE_CONFLICT_HOSTS + "` AS conflict " +
                "JOIN `" + ROOT_EXPORT_STAGE_TABLE + "` AS entry INDEXED BY `" +
                ROOT_EXPORT_STAGE_REVERSE_HOST_INDEX_NAME + "` " +
                "ON entry.`reverse_host` = conflict.`reverse_host` " +
                "WHERE entry.`type` = 0 AND " + activeStageSourceWhere(activeGeneration) +
                " AND EXISTS (" +
                "SELECT 1 FROM `" + TEMP_ROOT_EXPORT_REDIRECT_STAGE_WINNER_IDS +
                "` AS winner WHERE winner.`host` = entry.`host`)")
        val shadowMs = SystemClock.elapsedRealtime()
        val totalSkippedRows = queryLong(db,
                "SELECT COUNT(*) FROM `" + TEMP_ROOT_EXPORT_SKIP_STAGE_IDS + "`")
        db.execSQL("DROP INDEX IF EXISTS `" +
                TEMP_ROOT_EXPORT_REDIRECT_STAGE_WINNER_HOST_INDEX + "`")
        db.execSQL("DROP TABLE `" + TEMP_ROOT_EXPORT_REDIRECT_STAGE_WINNER_IDS + "`")
        db.execSQL("DROP TABLE `" + TEMP_ROOT_EXPORT_REDIRECT_STAGE_CANDIDATES + "`")
        db.execSQL("DROP TABLE `" + TEMP_ROOT_EXPORT_REDIRECT_STAGE_CONFLICT_HOSTS + "`")
        val finishedMs = SystemClock.elapsedRealtime()
        Timber.i("HostEntryDao.root-export-stage redirect-skip conflicts=%d " +
                        "candidates=%d winners=%d addedSkippedRows=%d " +
                        "totalSkippedRows=%d conflictMs=%d candidateMs=%d winnerMs=%d " +
                        "loserMs=%d shadowMs=%d cleanupMs=%d totalMs=%d",
                conflictHostRows,
                redirectCandidateRows,
                redirectWinnerRows,
                totalSkippedRows - existingSkippedRows,
                totalSkippedRows,
                conflictMs - startedMs,
                candidateMs - conflictMs,
                winnerMs - candidateMs,
                loserMs - winnerMs,
                shadowMs - loserMs,
                finishedMs - shadowMs,
                finishedMs - startedMs)
    }

    private fun prepareRootExportDuplicateSkippedStageRows(
        db: SupportSQLiteDatabase,
        activeGeneration: Int
    ) {
        val startedMs = SystemClock.elapsedRealtime()
        val existingSkippedRows = queryLong(db,
                "SELECT COUNT(*) FROM `" + TEMP_ROOT_EXPORT_SKIP_STAGE_IDS + "`")
        db.execSQL("INSERT OR IGNORE INTO `" + TEMP_ROOT_EXPORT_SKIP_STAGE_IDS + "` " +
                "SELECT entry.`id` FROM `" + ROOT_EXPORT_STAGE_TABLE + "` AS entry " +
                "INDEXED BY `" + ROOT_EXPORT_STAGE_REVERSE_HOST_INDEX_NAME + "` " +
                "WHERE entry.`type` = 0 AND " + activeStageSourceWhere(activeGeneration) +
                " AND EXISTS (SELECT 1 FROM `" + ROOT_EXPORT_STAGE_TABLE + "` AS better " +
                "INDEXED BY `" + ROOT_EXPORT_STAGE_REVERSE_HOST_INDEX_NAME + "` " +
                "WHERE better.`reverse_host` = entry.`reverse_host` " +
                "AND better.`type` = 0 AND better.`id` < entry.`id` AND " +
                activeStageSourceWhere("better", activeGeneration) + ")")
        val totalSkippedRows = queryLong(db,
                "SELECT COUNT(*) FROM `" + TEMP_ROOT_EXPORT_SKIP_STAGE_IDS + "`")
        val finishedMs = SystemClock.elapsedRealtime()
        Timber.i("HostEntryDao.root-export-stage duplicate-skip addedSkippedRows=%d " +
                        "totalSkippedRows=%d totalMs=%d",
                totalSkippedRows - existingSkippedRows,
                totalSkippedRows,
                finishedMs - startedMs)
    }

    private fun clearRootExportSkippedStageRows(db: SupportSQLiteDatabase) {
        db.execSQL("DELETE FROM `" + TEMP_ROOT_EXPORT_SKIP_STAGE_IDS + "`")
    }

    private fun deleteRootExportSkippedStageRows(db: SupportSQLiteDatabase) {
        if (!tableExists(db, TEMP_ROOT_EXPORT_SKIP_STAGE_IDS)) {
            return
        }
        val startedMs = SystemClock.elapsedRealtime()
        val deletedRows = db.compileStatement(
                "DELETE FROM `root_host_entries` WHERE `id` IN (" +
                        "SELECT `id` FROM `" + TEMP_ROOT_EXPORT_SKIP_STAGE_IDS + "`)").use { it.executeUpdateDelete() }
        val finishedMs = SystemClock.elapsedRealtime()
        Timber.i("HostEntryDao.root-export-stage skip-delete rows=%d totalMs=%d",
                deletedRows,
                finishedMs - startedMs)
    }

    private fun tableExists(db: SupportSQLiteDatabase, tableName: String): Boolean {
        return queryLong(db,
                "SELECT COUNT(*) FROM sqlite_master WHERE type = 'table' " +
                        "AND name = '" + tableName + "'") > 0
    }

    private fun deleteRootExportRowsAllowedByLiteralExactRules(
        db: SupportSQLiteDatabase,
        activeGeneration: Int
    ) {
        db.execSQL("DELETE FROM `root_host_entries` WHERE `host` IN (" +
                "SELECT LOWER(allowed.`host`) FROM `hosts_lists` AS allowed " +
                "WHERE allowed.`type` = 1 AND allowed.`enabled` = 1 " +
                "AND allowed.`kind` = 0 " +
                "AND (allowed.`source_id` = 1 OR (allowed.`generation` = " +
                activeGeneration + " AND allowed.`source_id` != 1)) " +
                "AND instr(allowed.`host`, '*') = 0 AND instr(allowed.`host`, '?') = 0 " +
                "AND instr(allowed.`host`, '%') = 0)")
    }

    private fun deleteRootExportRowsAllowedByWildcardExactRules(
        db: SupportSQLiteDatabase,
        activeGeneration: Int
    ) {
        db.execSQL("DELETE FROM `root_host_entries` WHERE EXISTS (" +
                "SELECT 1 FROM `hosts_lists` AS allowed WHERE allowed.`type` = 1 " +
                "AND allowed.`enabled` = 1 AND allowed.`kind` = 0 " +
                "AND (allowed.`source_id` = 1 OR (allowed.`generation` = " +
                activeGeneration + " AND allowed.`source_id` != 1)) " +
                "AND (instr(allowed.`host`, '*') > 0 OR instr(allowed.`host`, '?') > 0 " +
                "OR instr(allowed.`host`, '%') > 0) " +
                "AND `root_host_entries`.`host`" + EXACT_ALLOW_LIKE + " LIMIT 1)")
    }

    private fun deleteRootExportRowsAllowedBySuffixRules(
        db: SupportSQLiteDatabase,
        activeGeneration: Int
    ) {
        val startedMs = SystemClock.elapsedRealtime()
        db.execSQL(ROOT_EXPORT_REVERSE_LOOKUP_INDEX_SQL)
        val indexMs = SystemClock.elapsedRealtime()
        db.execSQL("WITH `active_suffix_allow`(`reverse_host`) AS (" +
                "SELECT `reverse_host` FROM `hosts_lists` " +
                "INDEXED BY `index_hosts_lists_active_allow_source_kind_reverse_host` " +
                "WHERE `type` = 1 AND `enabled` = 1 AND `kind` = 1 " +
                "AND `source_id` = 1 " +
                "UNION ALL SELECT `reverse_host` FROM `hosts_lists` " +
                "INDEXED BY `index_hosts_lists_active_allow_generation_kind_reverse_host` " +
                "WHERE `type` = 1 AND `enabled` = 1 AND `kind` = 1 " +
                "AND `generation` = " + activeGeneration + " AND `source_id` != 1) " +
                "DELETE FROM `root_host_entries` WHERE `id` IN (" +
                "SELECT entry.`id` FROM `active_suffix_allow` AS allowed " +
                "JOIN `root_host_entries` AS entry " +
                "INDEXED BY `" + ROOT_EXPORT_REVERSE_INDEX_NAME + "` " +
                "ON entry.`reverse_host` = allowed.`reverse_host` " +
                "UNION ALL SELECT entry.`id` " +
                "FROM `active_suffix_allow` AS allowed " +
                "JOIN `root_host_entries` AS entry " +
                "INDEXED BY `" + ROOT_EXPORT_REVERSE_INDEX_NAME + "` " +
                "ON entry.`reverse_host` >= allowed.`reverse_host` || '.' " +
                "AND entry.`reverse_host` < allowed.`reverse_host` || '/')")
        val deleteMs = SystemClock.elapsedRealtime()
        dropRootExportReverseIndex(db)
        val dropMs = SystemClock.elapsedRealtime()
        Timber.i("HostEntryDao.root-export suffix-allow-delete reverseIndexMs=%d " +
                        "deleteMs=%d dropIndexMs=%d totalMs=%d",
                indexMs - startedMs,
                deleteMs - indexMs,
                dropMs - deleteMs,
                dropMs - startedMs)
    }

    private fun dedupeRootExportRows(db: SupportSQLiteDatabase, hasRedirectRules: Boolean) {
        if (hasRedirectRules) {
            dedupeRootExportRowsByPrecedence(db)
        } else if (shouldDedupeRootExportBlockedRows(db) &&
                hasDuplicateRootExportBlockedRows(db)) {
            dedupeRootExportBlockedRowsByFirstId(db)
        }
    }

    private fun shouldDedupeRootExportBlockedRows(db: SupportSQLiteDatabase): Boolean {
        val rootRows = queryLong(db, "SELECT COUNT(*) FROM `root_host_entries`")
        if (rootRows > MATERIALIZED_RUNTIME_CACHE_MAX_ROWS) {
            Timber.i("HostEntryDao.root-export skipped duplicate cleanup: rootRows=%d " +
                    "maxRows=%d redirects=false", rootRows, MATERIALIZED_RUNTIME_CACHE_MAX_ROWS)
            return false
        }
        return true
    }

    private fun hasDuplicateRootExportBlockedRows(db: SupportSQLiteDatabase): Boolean {
        return queryLong(db,
                "SELECT EXISTS(SELECT 1 FROM (" +
                        "SELECT `host` FROM `root_host_entries` " +
                        "GROUP BY `host` HAVING COUNT(*) > 1 LIMIT 1))") > 0
    }

    private fun dedupeRootExportBlockedRowsByFirstId(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE TEMP TABLE IF NOT EXISTS `root_export_keep_ids` " +
                "(`id` INTEGER PRIMARY KEY) WITHOUT ROWID")
        db.execSQL("DELETE FROM `root_export_keep_ids`")
        db.execSQL("INSERT INTO `root_export_keep_ids` " +
                "SELECT MIN(`id`) FROM `root_host_entries` GROUP BY `host`")
        db.execSQL("DELETE FROM `root_host_entries` WHERE NOT EXISTS (" +
                "SELECT 1 FROM `root_export_keep_ids` AS keep " +
                "WHERE keep.`id` = `root_host_entries`.`id`)")
        db.execSQL("DROP TABLE `root_export_keep_ids`")
    }

    private fun dedupeRootExportRowsByPrecedence(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE TEMP TABLE IF NOT EXISTS `root_export_keep_ids` " +
                "(`id` INTEGER PRIMARY KEY) WITHOUT ROWID")
        db.execSQL("DELETE FROM `root_export_keep_ids`")
        db.execSQL("WITH `ranked` AS (" +
                "SELECT `id`, `host`, CASE WHEN `type` = 2 THEN 0 ELSE 1 END AS `precedence` " +
                "FROM `root_host_entries`), " +
                "`best_precedence` AS (" +
                "SELECT `host`, MIN(`precedence`) AS `precedence` " +
                "FROM `ranked` GROUP BY `host`) " +
                "INSERT INTO `root_export_keep_ids` " +
                "SELECT MIN(ranked.`id`) FROM `ranked` " +
                "JOIN `best_precedence` AS best ON best.`host` = ranked.`host` " +
                "AND best.`precedence` = ranked.`precedence` GROUP BY ranked.`host`")
        db.execSQL("DELETE FROM `root_host_entries` WHERE NOT EXISTS (" +
                "SELECT 1 FROM `root_export_keep_ids` AS keep " +
                "WHERE keep.`id` = `root_host_entries`.`id`)")
        db.execSQL("DROP TABLE `root_export_keep_ids`")
    }

    private fun insertRootExportRedirectedRows(
        db: SupportSQLiteDatabase,
        userRules: Boolean,
        activeGeneration: Int
    ) {
        val sourceWhere = if (userRules)
                "entry.`source_id` = 1"
            else
                "entry.`generation` = " + activeGeneration + " AND entry.`source_id` != 1 " +
                        "AND NOT EXISTS (SELECT 1 FROM `hosts_lists` AS user_entry " +
                        "WHERE user_entry.`host` = entry.`host` " +
                        "AND user_entry.`type` = 2 AND user_entry.`enabled` = 1 " +
                        "AND user_entry.`source_id` = 1)"
        db.execSQL("INSERT INTO `root_host_entries` " +
                "(`host`, `reverse_host`, `kind`, `type`, `redirection`) " +
                "SELECT entry.`host`, entry.`reverse_host`, 0, 2, entry.`redirection` " +
                "FROM `hosts_lists` AS entry " +
                "WHERE entry.`type` = 2 AND entry.`enabled` = 1 AND " + sourceWhere + " " +
                "ORDER BY entry.`host`, CASE WHEN entry.`source_id` = 1 THEN 0 ELSE 1 END, " +
                "entry.`source_id`, COALESCE(entry.`redirection`, '')")
    }

    private fun insertRootExportStagedRedirectedRows(
        db: SupportSQLiteDatabase,
        userRules: Boolean,
        activeGeneration: Int
    ) {
        val sourceWhere = if (userRules)
                "entry.`source_id` = 1"
            else
                "entry.`generation` = " + activeGeneration + " AND entry.`source_id` != 1 " +
                        "AND EXISTS (SELECT 1 FROM `hosts_sources` AS source " +
                        "WHERE source.`id` = entry.`source_id` AND source.`enabled` = 1) " +
                        "AND NOT EXISTS (SELECT 1 FROM `" + ROOT_EXPORT_STAGE_TABLE +
                        "` AS user_entry WHERE user_entry.`host` = entry.`host` " +
                        "AND user_entry.`type` = 2 AND user_entry.`source_id` = 1)"
        // Dedupe keeps MIN(id): assign export IDs in priority order, not import order.
        // Only blocked copies need their stage IDs for the earlier allow-skip deletion.
        db.execSQL("INSERT INTO `root_host_entries` " +
                "(`host`, `reverse_host`, `kind`, `type`, `redirection`) " +
                "SELECT entry.`host`, '', 0, 2, entry.`redirection` " +
                "FROM `" + ROOT_EXPORT_STAGE_TABLE + "` AS entry " +
                "WHERE entry.`type` = 2 AND " + sourceWhere + " " +
                "ORDER BY entry.`host`, CASE WHEN entry.`source_id` = 1 THEN 0 ELSE 1 END, " +
                "entry.`source_id`, COALESCE(entry.`redirection`, ''), entry.`id`")
    }

    fun interface SuffixAllowSqlBatchDeleter {
        fun delete(activeGeneration: Int, afterHost: String, upperHost: String?): Int
    }

    /**
     * Synchronize the host entries based on the current hosts lists table records.
     * Wrapped in @Transaction to ensure all operations commit atomically,
     * dramatically reducing disk I/O overhead.
     */
    @Transaction
    fun sync() {
        rebuildFromActiveGeneration()
    }

    @Query("SELECT * FROM `host_entries` ORDER BY `host`, `kind`")
    fun getAll(): List<HostEntry>

    @Query("SELECT * FROM `host_entries` WHERE `kind` = 0 ORDER BY `host`")
    fun getAllExact(): List<HostEntry>

    @Query("SELECT `host`, `reverse_host`, `kind`, `type`, `redirection` " +
            "FROM `root_host_entries` " +
            "ORDER BY `host`, `kind`")
    fun getAllForRootHostsFileMaterialized(): List<HostEntry>

    @Query("SELECT `entry`.`host`, '' AS `reverse_host`, 0 AS `kind`, `entry`.`type`, " +
            "`entry`.`redirection` FROM `root_host_entries_stage` AS `entry` NOT INDEXED " +
            "WHERE `entry`.`type` IN (0, 2) AND " + ROOT_STAGE_MATERIALIZED_SOURCE_WHERE +
            " AND " + ROOT_STAGE_SKIP_WHERE + " ORDER BY `entry`.`host`")
    fun getAllForRootHostsFileStageMaterialized(activeGeneration: Int): List<HostEntry>

    @Query("SELECT `host`, `type`, `redirection` FROM `root_host_entries`")
    fun getRootHostsFileCursorMaterialized(): Cursor

    @Query("SELECT `entry`.`host`, `entry`.`type`, `entry`.`redirection` " +
            "FROM `root_host_entries_stage` AS `entry` NOT INDEXED " +
            "WHERE `entry`.`type` IN (0, 2) AND " + ROOT_STAGE_MATERIALIZED_SOURCE_WHERE +
            " AND " + ROOT_STAGE_SKIP_WHERE + " ORDER BY `entry`.`id`")
    fun getRootHostsFileCursorStageMaterialized(activeGeneration: Int): Cursor

    @Query("SELECT GROUP_CONCAT(`line`, :lineSeparator) AS `lines`, " +
            "MAX(`id`) AS `last_id`, COUNT(*) AS `row_count` FROM (" +
            "SELECT `id`, CASE WHEN `type` = 2 THEN COALESCE(`redirection`, '') " +
            "ELSE :redirectionIpv4 END || ' ' || `host` AS `line` " +
            "FROM `root_host_entries` WHERE `id` > :afterId ORDER BY `id` LIMIT :limit)")
    fun getRootHostsFileChunkCursorMaterialized(
        redirectionIpv4: String,
        lineSeparator: String,
        afterId: Long,
        limit: Int
    ): Cursor

    @Query("SELECT GROUP_CONCAT(`line`, :lineSeparator) AS `lines`, " +
            "MAX(`id`) AS `last_id`, COUNT(*) AS `row_count` FROM (" +
            "SELECT `entry`.`id`, CASE WHEN `entry`.`type` = 2 THEN " +
            "COALESCE(`entry`.`redirection`, '') ELSE :redirectionIpv4 END || ' ' || " +
            "`entry`.`host` AS `line` FROM `root_host_entries_stage` AS `entry` NOT INDEXED " +
            "WHERE `entry`.`id` > :afterId AND `entry`.`type` IN (0, 2) AND " +
            ROOT_STAGE_MATERIALIZED_SOURCE_WHERE + " AND " + ROOT_STAGE_SKIP_WHERE +
            " ORDER BY `entry`.`id` LIMIT :limit)")
    fun getRootHostsFileChunkCursorStageMaterialized(
        redirectionIpv4: String,
        lineSeparator: String,
        afterId: Long,
        limit: Int,
        activeGeneration: Int
    ): Cursor

    @Query("SELECT GROUP_CONCAT(`line`, :lineSeparator) AS `lines`, " +
            "MAX(`id`) AS `last_id`, COUNT(*) AS `row_count` FROM (" +
            "SELECT `id`, CASE WHEN `type` = 2 THEN COALESCE(`redirection`, '') || ' ' || " +
            "`host` ELSE :redirectionIpv4 || ' ' || `host` || :lineSeparator || " +
            ":redirectionIpv6 || ' ' || `host` END AS `line` " +
            "FROM `root_host_entries` WHERE `id` > :afterId ORDER BY `id` LIMIT :limit)")
    fun getRootHostsFileChunkCursorMaterializedIpv6(
        redirectionIpv4: String,
        redirectionIpv6: String,
        lineSeparator: String,
        afterId: Long,
        limit: Int
    ): Cursor

    @Query("SELECT GROUP_CONCAT(`line`, :lineSeparator) AS `lines`, " +
            "MAX(`id`) AS `last_id`, COUNT(*) AS `row_count` FROM (" +
            "SELECT `entry`.`id`, CASE WHEN `entry`.`type` = 2 THEN " +
            "COALESCE(`entry`.`redirection`, '') || ' ' || `entry`.`host` ELSE " +
            ":redirectionIpv4 || ' ' || `entry`.`host` || :lineSeparator || " +
            ":redirectionIpv6 || ' ' || `entry`.`host` END AS `line` " +
            "FROM `root_host_entries_stage` AS `entry` NOT INDEXED " +
            "WHERE `entry`.`id` > :afterId AND `entry`.`type` IN (0, 2) AND " +
            ROOT_STAGE_MATERIALIZED_SOURCE_WHERE +
            " AND " + ROOT_STAGE_SKIP_WHERE +
            " ORDER BY `entry`.`id` LIMIT :limit)")
    fun getRootHostsFileChunkCursorStageMaterializedIpv6(
        redirectionIpv4: String,
        redirectionIpv6: String,
        lineSeparator: String,
        afterId: Long,
        limit: Int,
        activeGeneration: Int
    ): Cursor

    @Query(ROOT_EXPORT_ACTIVE_QUERY)
    fun getAllForRootHostsFileActive(): List<HostEntry>

    @Query(ROOT_EXPORT_ACTIVE_QUERY)
    fun getRootHostsFileCursorActive(): Cursor

    @Query(ROOT_EXPORT_ACTIVE_CANDIDATE_QUERY)
    fun getRootHostsFileCandidateCursorActive(activeGeneration: Int): Cursor

    @Query("SELECT LOWER(`host`) AS `host`, `type`, `redirection` FROM `hosts_lists` " +
            "WHERE `type` = 2 AND `enabled` = 1 AND `source_id` = 1 " +
            "ORDER BY COALESCE(`redirection`, '') ASC")
    fun getRootRedirectedUserCursorActive(): Cursor

    @Query("SELECT LOWER(`host`) AS `host`, `type`, `redirection` FROM `hosts_lists` " +
            "WHERE `type` = 2 AND `enabled` = 1 " +
            "AND `generation` = :activeGeneration AND `source_id` != 1 " +
            "ORDER BY `source_id` ASC, COALESCE(`redirection`, '') ASC")
    fun getRootRedirectedSourceCursorActive(activeGeneration: Int): Cursor

    @Query("SELECT LOWER(`host`) AS `host`, `type`, `redirection` FROM `hosts_lists` " +
            "INDEXED BY `index_hosts_lists_type_enabled_source_id` " +
            "WHERE `type` = 0 AND `kind` = 0 AND `enabled` = 1 AND `source_id` = 1")
    fun getRootExactBlockedUserCursorActive(): Cursor

    @Query("SELECT LOWER(`host`) AS `host`, `type`, `redirection` FROM `hosts_lists` " +
            "INDEXED BY `index_hosts_lists_active_generation_kind_host` " +
            "WHERE `type` = 0 AND `kind` = 0 AND `enabled` = 1 " +
            "AND `generation` = :activeGeneration AND `source_id` != 1")
    fun getRootExactBlockedSourceCursorActive(activeGeneration: Int): Cursor

    @Query("SELECT LOWER(`entry`.`host`) AS `host`, `entry`.`type`, `entry`.`redirection` " +
            "FROM `hosts_lists` AS `entry` " +
            "INDEXED BY `index_hosts_lists_type_enabled_source_id` " +
            "WHERE `entry`.`type` = 0 AND `entry`.`kind` = 1 " +
            "AND `entry`.`enabled` = 1 AND `entry`.`source_id` = 1 " +
            ACTIVE_EXACT_RULE_NOT_EXISTS)
    fun getRootSuffixBlockedUserCursorActive(activeGeneration: Int): Cursor

    @Query("SELECT LOWER(`entry`.`host`) AS `host`, `entry`.`type`, `entry`.`redirection` " +
            "FROM `hosts_lists` AS `entry` " +
            "INDEXED BY `index_hosts_lists_active_generation_kind_host` " +
            "WHERE `entry`.`type` = 0 AND `entry`.`kind` = 1 " +
            "AND `entry`.`enabled` = 1 " +
            "AND `entry`.`generation` = :activeGeneration AND `entry`.`source_id` != 1 " +
            ACTIVE_EXACT_RULE_NOT_EXISTS)
    fun getRootSuffixBlockedSourceCursorActive(activeGeneration: Int): Cursor

    @Query("SELECT LOWER(`host`) FROM `hosts_lists` WHERE `type` = 1 AND `kind` = 0 " +
            "AND " + ACTIVE_RULES_WITH_GENERATION_PARAM + " " +
            "AND instr(`host`, '*') = 0 AND instr(`host`, '?') = 0 " +
            "AND instr(`host`, '%') = 0")
    fun getActiveLiteralExactAllowedHosts(activeGeneration: Int): List<String>

    @Query("SELECT LOWER(`host`) FROM `hosts_lists` WHERE `type` = 1 AND `kind` = 0 " +
            "AND " + ACTIVE_RULES_WITH_GENERATION_PARAM + " " +
            "AND (instr(`host`, '*') > 0 OR instr(`host`, '?') > 0 " +
            "OR instr(`host`, '%') > 0)")
    fun getActiveWildcardExactAllowedHosts(activeGeneration: Int): List<String>

    @Query("SELECT LOWER(`host`) FROM `hosts_lists` WHERE `type` = 1 AND `kind` = 1 " +
            "AND " + ACTIVE_RULES_WITH_GENERATION_PARAM)
    fun getActiveSuffixAllowedHosts(activeGeneration: Int): List<String>

    @Query("SELECT `root_export_materialized` FROM `hosts_stats` WHERE `id` = 0")
    fun hasMaterializedRootExportRows(): Boolean

    @Query("SELECT root_export_materialized = 1 AND root_export_stage_materialized = 1 " +
            "FROM hosts_stats WHERE id = 0")
    fun hasStageMaterializedRootExportRows(): Boolean

    data class RootExportSnapshot(
        val generation: Int,
        val materialized: Boolean,
        val stageBacked: Boolean,
        val enabledSources: String?
    )

    // Read both flags in the same statement. A revoked stage is never a copied export.
    // Include the small selection, since toggles need not advance active_generation.
    @Query("SELECT COALESCE(" + ACTIVE_GENERATION_SQL + ", 0) AS generation, " +
            "COALESCE((SELECT root_export_materialized FROM hosts_stats WHERE id = 0), 0) AS materialized, " +
            "COALESCE((SELECT root_export_materialized AND root_export_stage_materialized " +
            "FROM hosts_stats WHERE id = 0), 0) AS stageBacked, " +
            "(SELECT GROUP_CONCAT(id) FROM (SELECT id FROM hosts_sources WHERE enabled = 1 ORDER BY id)) " +
            "AS enabledSources")
    fun getRootExportSnapshot(): RootExportSnapshot

    @Query("SELECT COUNT(*) FROM `root_host_entries`")
    fun getRootExportEntryCountNow(): Long

    @Query("SELECT COUNT(*) FROM `root_host_entries_stage` AS `entry` " +
            "WHERE `entry`.`type` IN (0, 2) AND " + ROOT_STAGE_MATERIALIZED_SOURCE_WHERE +
            " AND " + ROOT_STAGE_SKIP_WHERE)
    fun getRootExportStageBackedEntryCountNow(activeGeneration: Int): Long

    fun getMaterializedRootExportEntryCountNow(): Long =
        if (hasStageMaterializedRootExportRows()) {
            getRootExportStageBackedEntryCountNow(getActiveGeneration())
        } else {
            getRootExportEntryCountNow()
        }

    fun getAllForRootHostsFile(): List<HostEntry> {
        val snapshot = getRootExportSnapshot()
        if (snapshot.materialized) {
            return if (snapshot.stageBacked) {
                getAllForRootHostsFileStageMaterialized(snapshot.generation)
            } else {
                getAllForRootHostsFileMaterialized()
            }
        }

        val entries = ArrayList<HostEntry>()
        getActiveRootHostsFileCursor().use { cursor ->
            val host = cursor.getColumnIndexOrThrow("host")
            val type = cursor.getColumnIndexOrThrow("type")
            val redirect = cursor.getColumnIndexOrThrow("redirection")
            while (cursor.moveToNext()) {
                entries.add(HostEntry().apply {
                    setHost(cursor.getString(host))
                    setKind(EXACT)
                    setType(ListType.fromValue(cursor.getInt(type)))
                    setRedirection(cursor.getString(redirect))
                })
            }
        }
        return entries
    }

    fun getRootHostsFileCursor(): Cursor {
        val snapshot = getRootExportSnapshot()
        return when {
            !snapshot.materialized -> getActiveRootHostsFileCursor()
            snapshot.stageBacked -> getRootHostsFileCursorStageMaterialized(snapshot.generation)
            else -> getRootHostsFileCursorMaterialized()
        }
    }

    fun getActiveRootHostsFileCursor(): Cursor {
        val generation = getActiveGeneration()
        val cursors = ArrayList<Cursor>(6)
        try {
            cursors.add(getRootRedirectedUserCursorActive())
            cursors.add(getRootRedirectedSourceCursorActive(generation))
            cursors.add(getRootExactBlockedUserCursorActive())
            cursors.add(getRootExactBlockedSourceCursorActive(generation))
            cursors.add(getRootSuffixBlockedUserCursorActive(generation))
            cursors.add(getRootSuffixBlockedSourceCursorActive(generation))
            return ActiveRootHostsCursor(
                cursors,
                listOf(true, true, true, false, true, false),
                getActiveLiteralExactAllowedHosts(generation),
                getActiveSuffixAllowedHosts(generation),
                getActiveWildcardExactAllowedHosts(generation).map {
                    Pattern.compile(toWildcardRegex(Hostnames.normalize(it)))
                }
            )
        } catch (failure: Throwable) {
            // Ownership transfers to the composite cursor only after all six reads succeed.
            for (cursor in cursors) {
                runCatching { cursor.close() }.onFailure(failure::addSuppressed)
            }
            throw failure
        }
    }

    private fun toWildcardRegex(host: String): String = buildString(host.length + 8) {
        append('^')
        for (c in host) {
            when (c) {
                '*', '%' -> append(".*")
                '?' -> append('.')
                else -> {
                    if (c in "\\.[]{}()+-^$|") append('\\')
                    append(c)
                }
            }
        }
        append('$')
    }

    @Query("SELECT * FROM `host_entries` WHERE `kind` = 1 ORDER BY `host`")
    fun getAllSuffix(): List<HostEntry>

    @Query("SELECT `type` FROM `host_entries` WHERE `host` == :host AND `kind` == 0 LIMIT 1")
    fun getTypeOfHost(host: String): ListType?

    fun getTypeForHost(host: String): ListType {
        return resolveEntry(host).getType()
    }

    fun getRootTypeForHost(host: String): ListType {
        return resolveRootEntry(host).getType()
    }

    @Query("SELECT * FROM `host_entries` WHERE `host` == :host AND `kind` == 0 LIMIT 1")
    fun getEntry(host: String): HostEntry?

    @Query("SELECT * FROM `host_entries` WHERE `host` == :host AND `kind` == 1 LIMIT 1")
    fun getSuffixEntry(host: String): HostEntry?

    // A targeted refresh replaces rules without changing active_generation. Resolve all
    // candidates and exceptions in one WAL read snapshot, never a Room writer transaction.
    @Query("SELECT host, reverse_host, kind, type, redirection FROM hosts_lists " +
            "INDEXED BY index_hosts_lists_kind_host " +
            "WHERE kind IN (0, 1) AND host IN (:candidates) AND type IN (0, 2) AND enabled = 1 " +
            "AND (source_id = 1 OR generation = " + ACTIVE_GENERATION_SQL + ") " +
            "AND ((kind = 0 AND host = :host) OR (kind = 1 AND type = 0)) " +
            "AND (type = 2 OR NOT EXISTS (SELECT 1" + MATCHING_ALLOW_ROWS + ")) " +
            "ORDER BY type DESC, kind ASC, length(host) DESC, " +
            "CASE WHEN source_id = 1 THEN 0 ELSE 1 END, source_id, COALESCE(redirection, '') LIMIT 1")
    fun getActiveWinner(host: String, candidates: List<String>): HostEntry?

    fun resolveEntry(host: String): HostEntry = resolveHost(host, includeParents = true)

    fun resolveRootEntry(host: String): HostEntry = resolveHost(host, includeParents = false)

    private fun resolveHost(host: String, includeParents: Boolean): HostEntry {
        val normalized = host.lowercase(Locale.ROOT)
        val candidates = buildList {
            add(normalized)
            if (includeParents) {
                var dot = normalized.indexOf('.')
                while (dot >= 0 && dot < normalized.lastIndex) {
                    add(normalized.substring(dot + 1))
                    dot = normalized.indexOf('.', dot + 1)
                }
            }
        }
        return getActiveWinner(normalized, candidates) ?: createAllowedEntry(normalized)
    }
}
