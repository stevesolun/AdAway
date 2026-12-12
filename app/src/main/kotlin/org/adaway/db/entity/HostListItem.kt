package org.adaway.db.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Ignore
import androidx.room.Index
import androidx.room.PrimaryKey
import org.adaway.util.Hostnames

/**
 * A blocked, allowed or redirected list item.
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
@Entity(
    tableName = "hosts_lists",
    indices = [
        Index(value = ["host"]),
        Index(value = ["source_id"]),
        Index(value = ["generation"]),
        Index(value = ["generation", "source_id"]),
        Index(
            name = "index_hosts_lists_kind_host",
            value = [
                "kind", "host", "type", "enabled",
                "generation", "source_id", "redirection", "reverse_host"
            ]
        ),
        Index(
            name = "index_hosts_lists_active_generation_kind_host",
            value = [
                "type", "enabled", "generation", "kind", "host",
                "source_id", "reverse_host", "redirection"
            ]
        ),
        // Speed up Home screen counter queries (type=0/1/2 + enabled + generation/source_id).
        Index(value = ["type", "enabled"]),
        Index(value = ["type", "enabled", "source_id"]),
        Index(value = ["type", "enabled", "generation"]),
        Index(
            name = "index_hosts_lists_active_allow_source_kind_host",
            value = ["type", "enabled", "kind", "source_id", "host"]
        ),
        Index(
            name = "index_hosts_lists_active_allow_generation_source_kind_host",
            value = ["type", "enabled", "kind", "generation", "source_id", "host"]
        ),
        Index(
            name = "index_hosts_lists_active_allow_source_kind_reverse_host",
            value = ["type", "enabled", "kind", "source_id", "reverse_host"]
        ),
        Index(
            name = "index_hosts_lists_active_allow_generation_kind_reverse_host",
            value = ["type", "enabled", "kind", "generation", "source_id", "reverse_host"]
        )
    ],
    foreignKeys = [
        ForeignKey(
            entity = HostsSource::class,
            parentColumns = ["id"],
            childColumns = ["source_id"],
            onUpdate = ForeignKey.CASCADE,
            onDelete = ForeignKey.CASCADE
        )
    ]
)
class HostListItem {
    @PrimaryKey(autoGenerate = true)
    var id: Int = 0

    var host: String = ""
        set(value) {
            field = Hostnames.normalize(value)
            reverseHost = Hostnames.reverseLabels(field)
        }

    @ColumnInfo(name = "reverse_host", defaultValue = "''")
    var reverseHost: String = ""

    lateinit var type: ListType
    var kind: RuleKind = RuleKind.EXACT
    private var enabled: Boolean = false
    var redirection: String? = null

    @ColumnInfo(name = "source_id")
    var sourceId: Int = 0

    /** Only the active generation and the user source participate in atomic updates. */
    @ColumnInfo(name = "generation")
    var generation: Int = 0

    // Preserve the v32 field path "enabled" and Kotlin's Java-style property spelling.
    var isEnabled: Boolean
        get() = enabled
        set(value) { enabled = value }

    // Kotlin still calls these methods explicitly. Only the property accessors belong to Java and Room.
    @Ignore @JvmSynthetic @JvmName("getIdCompat")
    fun getId() = id
    @Ignore @JvmSynthetic @JvmName("setIdCompat")
    fun setId(value: Int) { id = value }

    @Ignore @JvmSynthetic @JvmName("getHostCompat")
    fun getHost() = host
    @Ignore @JvmSynthetic @JvmName("setHostCompat")
    fun setHost(value: String) { host = value }

    @Ignore @JvmSynthetic @JvmName("getReverseHostCompat")
    fun getReverseHost() = reverseHost
    @Ignore @JvmSynthetic @JvmName("setReverseHostCompat")
    fun setReverseHost(value: String) { reverseHost = value }

    @Ignore @JvmSynthetic @JvmName("getTypeCompat")
    fun getType() = type
    @Ignore @JvmSynthetic @JvmName("setTypeCompat")
    fun setType(value: ListType) { type = value }

    @Ignore @JvmSynthetic @JvmName("getKindCompat")
    fun getKind() = kind
    @Ignore @JvmSynthetic @JvmName("setKindCompat")
    fun setKind(value: RuleKind) { kind = value }

    @Ignore @JvmSynthetic @JvmName("isEnabledCompat")
    fun isEnabled() = isEnabled
    @Ignore @JvmSynthetic @JvmName("setEnabledCompat")
    fun setEnabled(value: Boolean) { isEnabled = value }

    @Ignore @JvmSynthetic @JvmName("getRedirectionCompat")
    fun getRedirection() = redirection
    @Ignore @JvmSynthetic @JvmName("setRedirectionCompat")
    fun setRedirection(value: String?) { redirection = value }

    @Ignore @JvmSynthetic @JvmName("getSourceIdCompat")
    fun getSourceId() = sourceId
    @Ignore @JvmSynthetic @JvmName("setSourceIdCompat")
    fun setSourceId(value: Int) { sourceId = value }

    @Ignore @JvmSynthetic @JvmName("getGenerationCompat")
    fun getGeneration() = generation
    @Ignore @JvmSynthetic @JvmName("setGenerationCompat")
    fun setGeneration(value: Int) { generation = value }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is HostListItem) return false
        return id == other.id && enabled == other.enabled &&
            sourceId == other.sourceId && generation == other.generation &&
            host == other.host && reverseHost == other.reverseHost &&
            type == other.type && kind == other.kind && redirection == other.redirection
    }

    override fun hashCode(): Int {
        var result = id
        result = 31 * result + host.hashCode()
        result = 31 * result + reverseHost.hashCode()
        result = 31 * result + type.hashCode()
        result = 31 * result + kind.hashCode()
        result = 31 * result + if (enabled) 1 else 0
        result = 31 * result + redirection.hashCode()
        result = 31 * result + sourceId
        result = 31 * result + generation
        return result
    }
}
