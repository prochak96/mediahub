package com.prochak.mediahub

import java.io.IOException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** What happens when TMDB can't be reached. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CinemetaTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private var asked = 0

    private fun reply(url: String): String? = when {
        "themoviedb" in url -> {
            asked++
            throw IOException("Network error (SocketTimeoutException)")
        }
        "/catalog/movie/" in url -> """{"metas":[{"id":"tt0000009","name":"Alien Nation","releaseInfo":"1988"},
            {"id":"tt0078748","name":"Alien","releaseInfo":"1979"}]}"""
        "/catalog/series/" in url -> """{"metas":[{"id":"tt13623632","name":"Alien: Earth","releaseInfo":"2025–"}]}"""
        "/meta/series/" in url -> """{"meta":{"id":"tt0000005","name":"Show","releaseInfo":"2020–2022","videos":[
            {"season":0,"episode":1,"name":"Special","released":"2020-01-01T00:00:00.000Z"},
            {"season":1,"episode":2,"name":"Two","released":"2020-02-08T00:00:00.000Z"},
            {"season":1,"episode":1,"name":"One","released":"2020-02-01T00:00:00.000Z"}]}}"""
        else -> null
    }

    @Before fun setUp() {
        Api.reset()
        Api.fake = ::reply
        Settings.set(app, "tmdb_api_key", "0123456789012345678901234567890x")
    }

    @After fun tearDown() {
        Api.reset()
        Api.fake = null
    }

    @Test fun searchFallsBackAndStopsAskingTmdb() {
        val found = Api.search(app, "alien")
        assertEquals("Alien", found.first().name)
        assertEquals(-78748, found.first().id)
        assertEquals(3, found.size)
        assertEquals("1979", Api.search(app, "alien 1979").single().year)
        assertEquals(1, asked)
        assertEquals("tt0078748", Api.imdbId(app, false, -78748))
    }

    @Test fun seasonsAndEpisodesComeFromCinemeta() {
        assertEquals(listOf(1, 0), Api.seasons(app, -5).map { it.number })
        val episodes = Api.episodes(app, -5, 1)
        assertEquals(listOf("One", "Two"), episodes.map { it.name })
        assertEquals("2020-02-01", episodes.first().aired)
        assertEquals(2, Api.nextEpisode(app, -5, 1, 1)!!.second.number)
    }

    /** Something saved while TMDB worked is found again by its name. */
    @Test fun savedTitlesAreMatchedByName() {
        Api.know(Title(348, false, "Alien", "1979", 8.2, null, "en"))
        assertEquals("tt0078748", Api.imdbId(app, false, 348))
        // and it keeps its own number in later searches, so progress still matches
        assertTrue(Api.search(app, "alien").any { it.id == 348 })
    }
}
