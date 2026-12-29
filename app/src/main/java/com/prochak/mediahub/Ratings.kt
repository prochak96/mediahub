package com.prochak.mediahub

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.util.concurrent.Executors

/**
 * Looks ratings up once each and remembers them while the app runs. Call from the
 * main thread. A failed lookup still answers (so the TMDB fallback shows) but is
 * not remembered, so it is tried again next time.
 */
object Ratings {
    private class Answer<T>(val value: T, val keep: Boolean)

    private val pool = Executors.newFixedThreadPool(4)
    private val main = Handler(Looper.getMainLooper())
    private val known = HashMap<String, Any>()
    private val waiting = HashMap<String, MutableList<(Any) -> Unit>>()

    @Suppress("UNCHECKED_CAST")
    private fun <T : Any> once(key: String, work: () -> Answer<T>, empty: T, done: (T) -> Unit) {
        known[key]?.let { return done(it as T) }
        val callback: (Any) -> Unit = { done(it as T) }
        waiting[key]?.let { it.add(callback); return }
        waiting[key] = mutableListOf(callback)
        pool.execute {
            val answer = runCatching(work).getOrElse { Answer(empty, false) }
            main.post {
                if (answer.keep) known[key] = answer.value
                waiting.remove(key)?.forEach { it(answer.value) }
            }
        }
    }

    fun title(context: Context, tv: Boolean, id: Int, done: (Scores) -> Unit) {
        val app = context.applicationContext
        once("$tv:$id", {
            val key = Settings.get(app, "mdblist_api_key")
            val first = if (key.isEmpty()) null else runCatching { Api.mdblist(key, tv, id) }
            var scores = first?.getOrNull() ?: Scores()
            var ok = first?.isFailure != true
            if (scores.imdb == null) {
                val fallback = runCatching { Api.cinemeta(tv, Api.imdbId(app, tv, id)) }
                scores = scores.copy(imdb = fallback.getOrNull()?.let { Scores.fromCinemeta(it) })
                ok = ok && fallback.isSuccess
            }
            Answer(scores, ok)
        }, Scores(), done)
    }

    /** IMDb ratings for one season: OMDb first, Cinemeta for whatever it lacks. */
    fun season(context: Context, show: Int, season: Int, done: (Map<Int, Double>) -> Unit) {
        val app = context.applicationContext
        once("season:$show:$season", {
            val imdb = Api.imdbId(app, true, show)
            val key = Settings.get(app, "omdb_api_key")
            val omdb = if (key.isEmpty()) null else runCatching { Api.omdbSeason(key, imdb, season) }
            val cine = runCatching { Api.cinemeta(true, imdb) }
            val found = HashMap<Int, Double>()
            cine.getOrNull()?.let { found.putAll(Scores.cinemetaEpisodes(it, season)) }
            omdb?.getOrNull()?.let { found.putAll(Scores.omdbEpisodes(it)) }
            Answer<Map<Int, Double>>(found, cine.isSuccess && omdb?.isFailure != true)
        }, emptyMap(), done)
    }
}
