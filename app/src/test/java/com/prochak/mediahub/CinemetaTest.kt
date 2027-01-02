package com.prochak.mediahub

import java.io.IOException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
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
        "api.tmdb.org" in url -> {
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

    @Test fun noTmdbKeyStillAllowsSearchAndCatalogue() {
        Settings.set(app, "tmdb_api_key", "")
        assertFalse(Api.checkTmdb(app))
        assertEquals("Alien", Api.search(app, "alien").first().name)
        assertTrue(Api.list(app, "/catalog/movie/top.json", false).isNotEmpty())
        assertEquals(0, asked)
    }

    @Test fun ispRefusalAndRateLimitUseCinemeta() {
        for (status in listOf(401, 403, 429, 451, 503)) {
            Api.reset()
            Api.fake = { url ->
                if ("api.tmdb.org" in url) throw IOException("HTTP $status")
                reply(url)
            }
            assertFalse(Api.checkTmdb(app))
            assertTrue(Api.tmdbDown)
            assertEquals("Alien", Api.search(app, "alien").first().name)
        }
    }

    @Test fun htmlAndUnexpectedJsonUseCinemeta() {
        for (body in listOf("<html>Access denied</html>", """{"blocked":true}""")) {
            Api.reset()
            Api.fake = { url -> if ("api.tmdb.org" in url) body else reply(url) }
            assertEquals("Alien", Api.search(app, "alien").first().name)
            assertTrue(Api.tmdbDown)
        }
    }

    @Test fun hungConnectionHasAnOverallDeadline() {
        Api.fake = { url ->
            if ("api.tmdb.org" in url) {
                Thread.sleep(20_000)
                null
            } else reply(url)
        }
        val started = System.nanoTime()
        assertEquals("Alien", Api.search(app, "alien").first().name)
        val millis = (System.nanoTime() - started) / 1_000_000
        assertTrue("Fallback took $millis ms", millis < 10_000)
        assertTrue(Api.tmdbDown)
    }

    @Test fun oneFailedCinemetaCatalogueDoesNotHideTheOther() {
        Api.fake = { url ->
            if ("/catalog/movie/" in url) throw IOException("Network error")
            reply(url)
        }
        val titles = Api.search(app, "alien")
        assertEquals(1, titles.size)
        assertTrue(titles.single().tv)
    }

    @Test fun retryCanRecoverTmdb() {
        assertFalse(Api.checkTmdb(app))
        assertTrue(Api.tmdbDown)
        Api.fake = { "{}" }
        Api.retryTmdb()
        assertTrue(Api.checkTmdb(app))
        assertFalse(Api.tmdbDown)
    }

    @Test fun smartSearchFindsCastAndPlotKeywords() {
        Api.fake = { url ->
            when {
                "/search/multi" in url -> """{"results":[]}"""
                "/search/person" in url -> """{"results":[{"id":42,"name":"Ada Moreno"}]}"""
                "/search/keyword" in url -> """{"results":[{"id":77,"name":"time loop"}]}"""
                "/discover/movie" in url -> """{"results":[{"id":501,"title":"Loop Harbour","release_date":"2022-01-01",
                    "vote_average":7.5,"poster_path":"/loop.jpg","original_language":"en","overview":"A time loop mystery."}]}"""
                "/discover/tv" in url -> """{"results":[]}"""
                else -> reply(url)
            }
        }
        val found = Api.search(app, "films about time loops with Ada Moreno")
        assertTrue(found.any { it.id == 501 && !it.tv && it.name == "Loop Harbour" })
    }

    /** Cinemeta gives no language, so asking for one must not empty the results. */
    @Test fun languageWordsDoNotHideCinemetaResults() {
        val found = Api.search(app, "korean movies")
        assertEquals(3, found.size)
        assertTrue(Api.languageUnchecked("korean movies", found))
        assertTrue(!Api.languageUnchecked("alien", found))
    }

    /** With TMDB blocked and the plot index out of allowance, the model's suggestions still show. */
    @Test fun suggestedTitlesSurviveTmdbAndIndexFailures() {
        Settings.set(app, "llm_endpoint", "https://worker.test")
        Api.fake = { url ->
            when {
                url.endsWith("#interpret") -> """{"originalLanguage":"ko","suggestedTitles":[
                    {"title":"Alien","year":"1979","type":"movie"},{"title":"Made Up","year":"2001","type":"movie"}]}"""
                "#" in url -> null
                else -> reply(url)
            }
        }
        assertEquals(listOf("Alien"), Api.search(app, "korean movie about something").map { it.name })
        Settings.set(app, "llm_endpoint", "")
    }

    /** Finds are handed over before ranking, then returned again in ranked order. */
    @Test fun candidatesShowBeforeRanking() {
        Settings.set(app, "llm_endpoint", "https://worker.test")
        var early = emptyList<String>()
        var ranked = false
        Api.fake = { url ->
            when {
                url.endsWith("#interpret") -> """{"searchMode":"broad"}"""
                url.endsWith("#semantic") -> """{"results":[
                    {"id":11,"type":"movie","title":"First Find","language":"en"},
                    {"id":12,"type":"movie","title":"Second Find","language":"en"}]}"""
                url.endsWith("#rank") -> {
                    ranked = true
                    """{"ranked":[{"id":12,"type":"movie"},{"id":11,"type":"movie"}]}"""
                }
                else -> reply(url)
            }
        }
        val found = Api.search(app, "a story about something lost") { titles ->
            assertFalse(ranked)
            early = titles.map { it.name }
        }
        assertEquals(listOf("First Find", "Second Find"), early.take(2))
        assertEquals(listOf("Second Find", "First Find"), found.map { it.name }.take(2))
        Settings.set(app, "llm_endpoint", "")
    }

    @Test fun titleSearchIgnoresOptionalArticlesAndMatchesNumberWordsAndSequels() {
        Settings.set(app, "ai_search", "false")
        Api.fake = { url ->
            when {
                "/search/multi" in url && ("query=matrix" in url || "query=the%20matrix" in url) -> """{"results":[
                    {"id":603,"media_type":"movie","title":"The Matrix","release_date":"1999-03-30","original_language":"en"},
                    {"id":604,"media_type":"movie","title":"The Matrix Reloaded","release_date":"2003-05-15","original_language":"en"},
                    {"id":605,"media_type":"movie","title":"The Matrix Revolutions","release_date":"2003-11-05","original_language":"en"},
                    {"id":624860,"media_type":"movie","title":"The Matrix Resurrections","release_date":"2021-12-22","original_language":"en"}]}"""
                "/search/multi" in url && "query=seven" in url -> """{"results":[
                    {"id":110,"media_type":"movie","title":"Seven","release_date":"1995-09-22","original_language":"en"}]}"""
                "/search/multi" in url && "query=7" in url -> """{"results":[
                    {"id":110,"media_type":"movie","title":"Seven","release_date":"1995-09-22","original_language":"en"}]}"""
                else -> reply(url)
            }
        }
        assertEquals(
            listOf("The Matrix", "The Matrix Reloaded", "The Matrix Revolutions", "The Matrix Resurrections"),
            Api.search(app, "matrix").map { it.name }
        )
        assertEquals("The Matrix", Api.search(app, "the matrix").first().name)
        assertEquals(listOf("Seven"), Api.search(app, "7").map { it.name })
        assertEquals(listOf("Seven"), Api.search(app, "seven").map { it.name })
        assertTrue(Cinemeta.same("The Matrix", "Matrix"))
        assertTrue(Cinemeta.same("Seven Samurai", "7 Samurai"))
        assertTrue(Cinemeta.same("Twenty One Pilots", "21 Pilots"))
        assertTrue(Cinemeta.same("One Hundred and Five Dalmatians", "105 Dalmatians"))
        assertTrue(Cinemeta.same("Two Thousand and One", "2001"))
        assertTrue(Cinemeta.same("Three Million", "3000000"))
        assertTrue(Cinemeta.same("Pulp Fiction", "Pulp-Fiction"))
        assertTrue(Cinemeta.same("A Beautiful Mind", "Beautiful Mind"))
        assertTrue(Cinemeta.same("An Education", "Education"))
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
