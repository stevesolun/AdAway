package org.adaway.db.converter

import androidx.room.TypeConverter
import java.time.LocalDateTime
import java.time.ZoneOffset.UTC
import java.time.ZonedDateTime

/**
 * Room converter for [ZonedDateTime], stored as Unix epoch seconds.
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
object ZonedDateTimeConverter {
    @JvmStatic
    @TypeConverter
    fun fromTimestamp(value: Long?): ZonedDateTime? = value?.let {
        ZonedDateTime.of(LocalDateTime.ofEpochSecond(it, 0, UTC), UTC)
    }

    @JvmStatic
    @TypeConverter
    fun toTimestamp(zonedDateTime: ZonedDateTime?): Long? = zonedDateTime?.toEpochSecond()
}
