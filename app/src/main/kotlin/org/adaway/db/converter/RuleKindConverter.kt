package org.adaway.db.converter

import androidx.room.TypeConverter
import org.adaway.db.entity.RuleKind

/** Room converter for [RuleKind]. */
object RuleKindConverter {
    @JvmStatic
    @TypeConverter
    fun fromValue(value: Int?): RuleKind? = value?.let { RuleKind.fromValue(it) }

    @JvmStatic
    @TypeConverter
    fun kindToValue(kind: RuleKind?): Int? = kind?.value
}
