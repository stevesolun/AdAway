package org.adaway.db.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/** Single-row table storing the active generation for atomic hosts updates. */
@Entity(tableName = "hosts_meta")
class HostsMeta {
    /** Always 0 (single-row table). */
    @JvmField
    @PrimaryKey
    var id: Int = 0

    @JvmField
    @ColumnInfo(name = "active_generation")
    var activeGeneration: Int = 0
}
