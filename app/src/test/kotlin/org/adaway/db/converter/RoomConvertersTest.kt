package org.adaway.db.converter

import org.adaway.db.entity.ListType
import org.adaway.db.entity.RuleKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.time.ZonedDateTime

class RoomConvertersTest {
    @Test
    fun storedCodesRemainIndependentOfEnumOrdering() {
        for ((code, type) in listOf(0 to ListType.BLOCKED, 1 to ListType.ALLOWED, 2 to ListType.REDIRECTED)) {
            assertEquals(type, ListTypeConverter.fromValue(code))
            assertEquals(code, ListTypeConverter.typeToValue(type))
            assertEquals(code, type.getValue())
        }
        for ((code, kind) in listOf(0 to RuleKind.EXACT, 1 to RuleKind.SUFFIX)) {
            assertEquals(kind, RuleKindConverter.fromValue(code))
            assertEquals(code, RuleKindConverter.kindToValue(kind))
            assertEquals(code, kind.getValue())
        }
    }

    @Test
    fun unknownCodesAreRejectedRatherThanMappedToValidRules() {
        val typeError = assertThrows(IllegalArgumentException::class.java) {
            ListTypeConverter.fromValue(-1)
        }
        assertEquals("Invalid value for list type: -1", typeError.message)
        val kindError = assertThrows(IllegalArgumentException::class.java) {
            RuleKindConverter.fromValue(2)
        }
        assertEquals("Invalid value for rule kind: 2", kindError.message)
    }

    @Test
    fun nullsSurviveBothConversionDirections() {
        assertNull(ListTypeConverter.fromValue(null))
        assertNull(ListTypeConverter.typeToValue(null))
        assertNull(RuleKindConverter.fromValue(null))
        assertNull(RuleKindConverter.kindToValue(null))
        assertNull(ZonedDateTimeConverter.fromTimestamp(null))
        assertNull(ZonedDateTimeConverter.toTimestamp(null))
    }

    @Test
    fun timestampsUseWholeEpochSecondsAndReadBackInUtc() {
        val date = ZonedDateTime.parse("1970-01-01T01:59:59.750+02:00")
        val stored = ZonedDateTimeConverter.toTimestamp(date)
        assertEquals(-1L, stored)
        assertEquals(ZonedDateTime.parse("1969-12-31T23:59:59Z"), ZonedDateTimeConverter.fromTimestamp(stored))
    }
}
