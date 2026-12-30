package com.prochak.mediahub

import java.time.LocalDate
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReleaseTest {
    private val today = LocalDate.parse("2026-12-30")

    private fun dates(vararg entries: Pair<Int, String>) = JSONObject(
        """{"results":[{"release_dates":[${entries.joinToString(",") {
            """{"type":${it.first},"release_date":"${it.second}T00:00:00.000Z"}"""
        }}]}]}""",
    )

    @Test fun noticeFromAioStreams() {
        val streams = listOf(
            JSONObject("""{"name":"4K","url":"https://x.test/a"}"""),
            JSONObject().put("name", "📅 Digital Release Filter")
                .put("description", "⚠️ \"Film\" no digital release yet\nmore"),
        )
        assertEquals("\"Film\" no digital release yet", Release.notice(streams))
        assertNull(Release.notice(streams.take(1)))
    }

    @Test fun filmsFromReleaseDates() {
        assertEquals("No digital release yet", Release.fromDates(dates(3 to "2026-12-01"), today))
        assertEquals("No digital release yet: due 2027-02-01", Release.fromDates(dates(3 to "2026-12-01", 4 to "2027-02-01"), today))
        assertEquals("Not released yet: due 2027-05-01", Release.fromDates(dates(3 to "2027-05-01"), today))
        assertNull(Release.fromDates(dates(3 to "2026-06-01", 4 to "2026-08-01"), today))
        assertNull(Release.fromDates(dates(3 to "2020-06-01"), today))
        assertNull(Release.fromDates(dates(), today))
    }
}
