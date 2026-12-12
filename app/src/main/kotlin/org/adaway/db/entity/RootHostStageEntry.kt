package org.adaway.db.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import org.adaway.util.Hostnames

/** Import-time candidate row for the root hosts-file export. */
@Entity(
    tableName = "root_host_entries_stage",
    indices = [
        Index(
            value = ["source_id", "generation"],
            name = "index_root_host_entries_stage_source_generation"
        ),
        Index(
            value = ["generation", "source_id"],
            name = "index_root_host_entries_stage_generation_source"
        ),
        Index(
            value = ["reverse_host", "type", "source_id", "generation"],
            name = "index_root_host_entries_stage_reverse_host"
        )
    ]
)
class RootHostStageEntry {
    @PrimaryKey(autoGenerate = true)
    var id: Long = 0

    var host: String = ""
        set(value) {
            field = Hostnames.normalize(value)
            reverseHost = Hostnames.reverseLabels(field)
        }

    @ColumnInfo(name = "reverse_host", defaultValue = "''")
    var reverseHost: String = ""

    lateinit var type: ListType
    var redirection: String? = null

    @ColumnInfo(name = "source_id")
    var sourceId: Int = 0

    @ColumnInfo(name = "generation")
    var generation: Int = 0
}
