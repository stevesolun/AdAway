package org.adaway.db.entity

import androidx.room.Entity
import androidx.room.PrimaryKey

/** Stage row ID excluded from a stage-backed root hosts-file export. */
@Entity(tableName = "root_export_skip_stage_ids")
class RootHostSkipEntry {
    @PrimaryKey
    var id: Long = 0
}
