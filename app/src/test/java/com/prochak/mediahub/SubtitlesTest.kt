package com.prochak.mediahub

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SubtitlesTest {
    private fun track(language: String?, label: String? = null, forced: Boolean = false) =
        SubtitleTrack(language, label, forced)

    @Test fun englishComesFirstThenTheOriginalLanguage() {
        val wanted = Subtitles.wanted("", "fr")
        assertEquals(listOf("en", "fr"), wanted)
        assertEquals(2, Subtitles.existing(listOf(track("fre"), track("en", forced = true), track("eng", "SDH")), wanted))
        assertEquals(1, Subtitles.existing(listOf(track("de"), track("fr")), wanted))
        assertEquals(1, Subtitles.existing(listOf(track("de"), track(null)), wanted))
        assertNull(Subtitles.existing(listOf(track("de"), track("en", "Signs and songs")), wanted))
    }

    @Test fun rememberedTrackIsFoundAgain() {
        val tracks = listOf(track("en"), track("en", "SDH"), track("fr"))
        assertEquals(1, Subtitles.match(tracks, track("en", "SDH")))
        assertEquals(2, Subtitles.match(tracks, track("fr", "Full")))
        assertNull(Subtitles.match(tracks, track("it")))
    }

    @Test fun hashAddsSizeAndBothEnds() {
        val first = ByteArray(65536).also { it[0] = 1; it[9] = 1 }
        assertEquals("%016x".format(1000000L + 1 + 256), Subtitles.hash(1000000, first, ByteArray(65536)))
    }

    @Test fun rankingPrefersTheSameReleaseAndRejectsOtherEpisodes() {
        fun result(id: Int, language: String, release: String, episode: Int) =
            """{"attributes":{"language":"$language","release":"$release","download_count":10,
            "feature_details":{"parent_tmdb_id":5,"season_number":1,"episode_number":$episode},
            "files":[{"file_id":$id,"file_name":"$release.srt"}]}}"""
        val results = JSONArray(
            "[" + listOf(
                result(1, "fr", "Show.S01E02.1080p.WEB-DL-GRP", 2),
                result(2, "en", "Show.S01E02.720p.BluRay-ABC", 2),
                result(3, "en", "Show.S01E02.1080p.WEB-DL-GRP", 2),
                result(4, "en", "Show.S01E03.1080p.WEB-DL-GRP", 3),
            ).joinToString(",") + "]",
        )
        val request = SubtitleRequest("u", "Show.S01E02.1080p.WEB-DL-GRP.mkv", 5, 1, 2, "en", -1f, emptySet())
        assertEquals(listOf(3L, 2L, 1L), Subtitles.rank(results, listOf("en", "fr"), request).map { it.fileId })
    }
}
