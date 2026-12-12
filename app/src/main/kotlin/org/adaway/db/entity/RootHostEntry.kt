package org.adaway.db.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey
import java.util.Locale

/** Materialized row for root hosts-file export. */
@Entity(tableName = "root_host_entries")
class RootHostEntry {
    @PrimaryKey
    var id: Long = 0

    var host: String = ""
        set(value) {
            field = value.lowercase(Locale.ROOT)
        }

    @ColumnInfo(name = "reverse_host", defaultValue = "''")
    var reverseHost: String = ""
        set(value) {
            field = value.lowercase(Locale.ROOT)
        }

    var kind: RuleKind = RuleKind.EXACT
    lateinit var type: ListType
    var redirection: String? = null
}
