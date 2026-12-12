package org.adaway.db.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Ignore
import androidx.room.Index
import org.adaway.util.Hostnames

/**
 * An entry of the built hosts file.
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
@Entity(
    tableName = "host_entries",
    primaryKeys = ["host", "kind"],
    indices = [
        Index(
            name = "index_host_entries_kind_host",
            value = ["kind", "host", "type", "redirection"]
        ),
        Index(
            name = "index_host_entries_kind_reverse_host",
            value = ["kind", "reverse_host", "host"]
        )
    ]
)
class HostEntry {
    var host: String = ""
        set(value) {
            field = Hostnames.normalize(value)
            reverseHost = Hostnames.reverseLabels(field)
        }

    @ColumnInfo(name = "reverse_host", defaultValue = "''")
    var reverseHost: String = ""

    var kind: RuleKind = RuleKind.EXACT
    lateinit var type: ListType
    var redirection: String? = null

    // Kotlin still calls these methods explicitly. Only the property accessors belong to Java and Room.
    @Ignore @JvmSynthetic @JvmName("getHostCompat")
    fun getHost() = host
    @Ignore @JvmSynthetic @JvmName("setHostCompat")
    fun setHost(value: String) { host = value }

    @Ignore @JvmSynthetic @JvmName("getReverseHostCompat")
    fun getReverseHost() = reverseHost
    @Ignore @JvmSynthetic @JvmName("setReverseHostCompat")
    fun setReverseHost(value: String) { reverseHost = value }

    @Ignore @JvmSynthetic @JvmName("getKindCompat")
    fun getKind() = kind
    @Ignore @JvmSynthetic @JvmName("setKindCompat")
    fun setKind(value: RuleKind) { kind = value }

    @Ignore @JvmSynthetic @JvmName("getTypeCompat")
    fun getType() = type
    @Ignore @JvmSynthetic @JvmName("setTypeCompat")
    fun setType(value: ListType) { type = value }

    @Ignore @JvmSynthetic @JvmName("getRedirectionCompat")
    fun getRedirection() = redirection
    @Ignore @JvmSynthetic @JvmName("setRedirectionCompat")
    fun setRedirection(value: String?) { redirection = value }
}
