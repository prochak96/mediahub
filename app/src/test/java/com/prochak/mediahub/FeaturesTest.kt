package com.prochak.mediahub

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FeaturesTest {
    @Test fun detectsOriginalLanguageAcrossTheIsoLanguageSet() {
        assertEquals("fr", Api.requestedLanguage("French thriller movies"))
        assertEquals("ja", Api.requestedLanguage("Japanese anime series"))
        assertEquals("bn", Api.requestedLanguage("Bangla films"))
        assertEquals("gu", Api.requestedLanguage("Gujarati comedy"))
        assertEquals("sw", Api.requestedLanguage("Swahili drama"))
        assertNull(Api.requestedLanguage("The French Connection"))
    }

    @Test fun readsMdblistAndFallsBackToTmdb() {
        val scores = Scores.fromMdblist(
            JSONObject("""{"ratings":[{"source":"imdb","value":8.7},{"source":"tomatoes","value":83},{"source":"tmdb","value":11}]}"""),
        )
        assertEquals("IMDb ★ 8.7   RT 83%", scores.label(5.0))
        val none = Scores.fromMdblist(JSONObject("""{"ratings":[{"source":"imdb","value":null}]}"""))
        assertEquals("TMDB ★ 5.0", none.label(5.0))
        assertEquals("", none.label(0.0))
    }

    @Test fun readsEpisodeRatings() {
        val cine = JSONObject("""{"meta":{"videos":[{"season":1,"episode":1,"rating":"8.4"},{"season":1,"number":2,"rating":7},{"season":2,"episode":1,"rating":"9"},{"season":1,"episode":3,"rating":"0"}]}}""")
        assertEquals(mapOf(1 to 8.4, 2 to 7.0), Scores.cinemetaEpisodes(cine, 1))
        val omdb = JSONObject("""{"Episodes":[{"Episode":"1","imdbRating":"9.1"},{"Episode":"2","imdbRating":"N/A"}]}""")
        assertEquals(mapOf(1 to 9.1), Scores.omdbEpisodes(omdb))
    }

    @Test fun readsSegments() {
        val list = Playback.segments(
            JSONObject("""{"credits":[{"start_ms":1200000,"end_ms":null}],"intro":[{"start_ms":null,"end_ms":30000}],"recap":[{"start_ms":0,"end_ms":0}]}"""),
        )
        assertEquals(listOf("intro", "credits"), list.map { it.kind })
        assertTrue(list[0].contains(0))
        assertTrue(list[1].contains(1_300_000))
        assertEquals("Skip Intro", list[0].button)
    }

    @Test fun showsUpNextAtCreditsOrTenSecondsBeforeTheEnd() {
        assertEquals(1_200_000L, Playback.upNextAt(1_320_000, listOf(Segment("credits", 1_200_000, null))))
        assertEquals(1_310_000L, Playback.upNextAt(1_320_000, emptyList()))
    }

    @Test fun picksTheClosestNextStream() {
        fun s(file: String) = Stream("https://x.test/$file", file, "", "", 1080, 0.0)
        val list = listOf(s("Show.S01E02.2160p-OTHER.mkv"), s("Show.S01E02.1080p-GRP.mkv"))
        val chosen = Playback.closest(list, "https://x.test/a", "Show.S01E01.1080p-GRP.mkv")
        assertEquals("Show.S01E02.1080p-GRP.mkv", chosen?.file)
        assertNull(Playback.closest(emptyList(), "u", "f"))
    }

    @Test fun asksForTitlesInTheChosenLanguage() {
        val info = JSONObject("""{"genres":[{"id":18},{"id":80}],"keywords":{"results":[{"id":5}]}}""")
        val queries = Similar.queries("tv", info, "ko")
        assertEquals(listOf(0, 2, 4), queries.map { it.second })
        assertTrue(queries[0].first.contains("with_original_language=ko"))
        assertTrue(queries[0].first.contains("with_genres=18%7C80"))
    }

    @Test fun ranksSharedGenresFirstAndLeavesOutTheTitleItself() {
        fun m(id: Int, vararg genres: Int) = JSONObject().put("id", id).put("genre_ids", org.json.JSONArray(genres.toList()))
        val ranked = Similar.rank(listOf(0 to listOf(m(1), m(2, 18), m(9, 18))), setOf(18), 9)
        assertEquals(listOf(2, 1), ranked.map { it.getInt("id") })
    }
}
