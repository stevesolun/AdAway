package org.adaway.db.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/** Small active-truth counter table for dashboard reads. */
@Entity(tableName = "hosts_stats")
class HostsStats {
    @JvmField
    @PrimaryKey
    var id: Int = 0

    @JvmField
    @ColumnInfo(name = "blocked_count")
    var blockedCount: Int = 0

    @JvmField
    @ColumnInfo(name = "blocked_exact_count")
    var blockedExactCount: Int = 0

    @JvmField
    @ColumnInfo(name = "allowed_count")
    var allowedCount: Int = 0

    @JvmField
    @ColumnInfo(name = "redirected_count")
    var redirectedCount: Int = 0

    @JvmField
    @ColumnInfo(name = "active_rule_count")
    var activeRuleCount: Int = 0

    @JvmField
    @ColumnInfo(name = "root_export_materialized", defaultValue = "0")
    var rootExportMaterialized: Boolean = false

    @JvmField
    @ColumnInfo(name = "root_export_stage_materialized", defaultValue = "0")
    var rootExportStageMaterialized: Boolean = false
}
