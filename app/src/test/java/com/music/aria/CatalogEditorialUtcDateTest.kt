package com.music.aria

import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Test

class CatalogEditorialUtcDateTest {
    @Test fun editorialDateChangesAtUtcMidnight() {
        assertEquals("2026-12-07", catalogEditorialUtcDate(Instant.parse("2026-12-07T23:59:59Z").toEpochMilli()))
        assertEquals("2026-12-08", catalogEditorialUtcDate(Instant.parse("2026-12-08T00:00:00Z").toEpochMilli()))
        assertEquals("2026-12-08", catalogEditorialUtcDate(Instant.parse("2026-12-07T21:00:00-03:00").toEpochMilli()))
    }
}
