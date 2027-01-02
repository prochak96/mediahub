package com.prochak.mediahub

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Base64
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.LocalDate
import java.util.concurrent.Executors
import java.util.concurrent.ExecutionException
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import org.json.JSONException
import org.json.JSONArray
import org.json.JSONObject

data class Title(
    val id: Int, val tv: Boolean, val name: String, val year: String,
    val rating: Double, val poster: String?, val language: String,
    val backdrop: String? = null, val overview: String = "",
)

/** What the details page shows beyond the title itself. */
data class Detail(val title: Title, val runtime: Int, val genres: List<String>, val cast: List<String>)

data class Season(val number: Int, val name: String, val episodes: Int)

data class Episode(
    val number: Int, val name: String, val aired: String, val rating: Double = 0.0,
    val overview: String = "", val still: String? = null, val runtime: Int = 0,
) {
    val available: Boolean get() = aired.isNotEmpty() && aired <= LocalDate.now().toString()
}

/** TMDB didn't answer at all, as when an ISP blocks it. */
class TmdbUnreachable : IOException("TMDB can't be reached")

/** Network calls. They block, so run them through [load]. Errors never include links or keys. */
object Api {
    private val pool = Executors.newFixedThreadPool(8)
    private val main = Handler(Looper.getMainLooper())

    // DNS and TLS may block longer than HttpURLConnection's socket timeouts.
    // Isolate each metadata provider and bound the wait, including DNS/queue time.
    private fun metadataPool(workers: Int = 8) = ThreadPoolExecutor(
        0, workers, 30L, TimeUnit.SECONDS, SynchronousQueue<Runnable>()
    )
    private val tmdbPool = metadataPool()
    private val cinePool = metadataPool()
    // six fan-out lookups plus the two search threads themselves
    private val searchTmdbPool = metadataPool(8)
    private val searchFanoutPool = Executors.newFixedThreadPool(6)
    private val searchAiPool = Executors.newFixedThreadPool(4)
    private val searchCinePool = metadataPool(4)
    // Do not queue interactive searches behind shelves, ratings or stream requests.
    // Keep only the newest pending query if both search workers are occupied.
    private val searchPool = ThreadPoolExecutor(
        2, 2, 0L, TimeUnit.MILLISECONDS, LinkedBlockingDeque<Runnable>(1),
        ThreadPoolExecutor.DiscardOldestPolicy()
    )

    private fun <T> bounded(executor: ThreadPoolExecutor, millis: Long, work: () -> T): T {
        val future = try {
            executor.submit<T> { work() }
        } catch (e: RejectedExecutionException) {
            throw IOException("Metadata service busy")
        }
        try {
            return future.get(millis, TimeUnit.MILLISECONDS)
        } catch (e: TimeoutException) {
            future.cancel(true)
            throw IOException("Metadata request timed out")
        } catch (e: InterruptedException) {
            future.cancel(true)
            Thread.currentThread().interrupt()
            throw IOException("Metadata request interrupted")
        } catch (e: ExecutionException) {
            when (val cause = e.cause) {
                is IOException -> throw cause
                is JSONException -> throw IOException("Invalid metadata response")
                else -> throw IOException("Metadata request failed")
            }
        }
    }

    /** [draft] gets the AI search's finds before they are ranked; [done] gets the final list. */
    fun loadSearch(context: Context, words: String, draft: (List<Title>) -> Unit = {},
                   done: (Result<List<Title>>) -> Unit): java.util.concurrent.Future<*> {
        searchPool.purge()
        return searchPool.submit(Runnable {
            val result = runCatching {
                search(context, words) { early ->
                    if (!Thread.currentThread().isInterrupted) main.post { draft(early) }
                }
            }
            if (!Thread.currentThread().isInterrupted) main.post { done(result) }
        })
    }

    /** Screenshot tests answer requests here instead of going to the network. */
    @Volatile var fake: ((String) -> String?)? = null

    fun <T> load(work: () -> T, done: (Result<T>) -> Unit) {
        pool.execute {
            val result = runCatching(work)
            main.post { done(result) }
        }
    }

    /** After a failure TMDB is left alone for a while, so nothing sits waiting on it. */
    @Volatile private var downUntil = 0L
    val tmdbDown: Boolean get() = System.currentTimeMillis() < downUntil

    /** A manual retry or changed credentials can probe immediately. */
    fun retryTmdb() { downUntil = 0L }

    /** Names of titles seen, for finding one on Cinemeta by name. */
    private val names = java.util.concurrent.ConcurrentHashMap<String, Pair<String, String>>()
    private val metas = android.util.LruCache<String, JSONObject>(8)

    fun know(t: Title) {
        if (t.name.isNotEmpty()) names["${t.tv}:${t.id}"] = t.name to t.year
    }

    /** Forgets everything held in memory. For tests. */
    fun reset() {
        downUntil = 0
        names.clear()
        metas.evictAll()
    }

    fun get(url: String, auth: String? = null, timeout: Int = 30_000, connect: Int = 15_000): JSONObject {
        fake?.let { return JSONObject(it(url) ?: throw IOException("HTTP 404")) }
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = connect
            c.readTimeout = timeout
            c.setRequestProperty("User-Agent", "Mozilla/5.0")
            if (auth != null) c.setRequestProperty("Authorization", auth)
            if (c.responseCode !in 200..299) throw IOException("HTTP ${c.responseCode}")
            return JSONObject(c.inputStream.bufferedReader().use { it.readText() })
        } catch (e: IOException) {
            val message = e.message?.takeIf { it.startsWith("HTTP ") }
            throw IOException(message ?: "Network error (${e.javaClass.simpleName})")
        } finally {
            c.disconnect()
        }
    }

    fun encode(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    fun tmdb(context: Context, path: String, interactive: Boolean = false): JSONObject {
        val key = Settings.get(context, "tmdb_api_key")
        if (key.isEmpty()) throw TmdbUnreachable()
        // A Cinemeta title has no TMDB number.
        if (Regex("/(movie|tv)/-\\d").containsMatchIn(path)) throw IOException("This needs TMDB")
        if (tmdbDown) throw TmdbUnreachable()
        val url = "https://api.tmdb.org/3$path"
        try {
            return bounded(if (interactive) searchTmdbPool else tmdbPool, 3_500) {
                val reply = if (key.length == 32) get(url + (if ('?' in url) "&" else "?") + "api_key=$key", timeout = 3_000, connect = 2_500)
                else get(url, "Bearer $key", 3_000, 2_500)
                if (!reply.optBoolean("success", true)) throw IOException("TMDB refused the request")
                reply
            }
        } catch (e: IOException) {
            if (Thread.currentThread().isInterrupted) throw e
            // A blocked ISP may return an HTML body, 403/451, or stall indefinitely.
            // Missing individual resources aren't evidence that the whole service is down.
            if (e.message == "HTTP 404" || e.message == "HTTP 400") throw e
            downUntil = System.currentTimeMillis() + 3 * 60_000
            throw TmdbUnreachable()
        }
    }

    /** Whether the service actually answered successfully, not just refused the request. */
    fun checkTmdb(context: Context): Boolean =
        runCatching { tmdb(context, "/configuration") }.isSuccess

    /** TMDB for its own titles, Cinemeta for the rest or when TMDB is out of reach. */
    private fun <T> either(context: Context, tv: Boolean, id: Int, tmdb: () -> T, other: (String) -> T): T {
        if (id >= 0) {
            try {
                return tmdb()
            } catch (e: IOException) {
                // on to Cinemeta
            }
        }
        return other(imdbId(context, tv, id))
    }

    private fun meta(tv: Boolean, imdb: String): JSONObject =
        cinemeta(tv, imdb).optJSONObject("meta") ?: throw IOException("Cinemeta has no details for this")

    /** The TMDB number of a Cinemeta title, for what only TMDB can do. */
    fun tmdbId(tv: Boolean, id: Int): Int = if (id >= 0) id else
        meta(tv, Cinemeta.imdb(id)).optInt("moviedb_id").takeIf { it > 0 } ?: throw IOException("This needs TMDB")

    private fun imdbIds(context: Context) = context.getSharedPreferences("imdb", Context.MODE_PRIVATE)

    /** Keeps a title's own TMDB number if it was seen before, so progress and My list still match. */
    private fun familiar(context: Context, titles: List<Title>): List<Title> {
        val seen = imdbIds(context).all.entries.associate { it.value to it.key }
        return titles.map { t ->
            val known = seen[Cinemeta.imdb(t.id)]?.split(":")
            if (known == null || known[0] != t.tv.toString()) t else t.copy(id = known[1].toInt())
        }
    }

    private fun cineGet(path: String, interactive: Boolean = false): JSONObject =
        bounded(if (interactive) searchCinePool else cinePool, 5_000) {
            get(Cinemeta.BASE + path, timeout = 4_000, connect = 3_000)
        }

    private fun catalog(context: Context, path: String, tv: Boolean, interactive: Boolean = false): List<Title> {
        val reply = cineGet(path, interactive)
        if (reply.optJSONArray("metas") == null) throw IOException("Cinemeta catalogue unavailable")
        return familiar(context, Cinemeta.titles(reply, tv))
    }

    private fun objects(a: JSONArray?) = (0 until (a?.length() ?: 0)).map { a!!.getJSONObject(it) }

    private fun text(o: JSONObject, key: String) = if (o.isNull(key)) "" else o.optString(key)

    fun title(o: JSONObject, type: String) = Title(
        id = o.getInt("id"), tv = type == "tv",
        name = text(o, if (type == "tv") "name" else "title"),
        year = text(o, if (type == "tv") "first_air_date" else "release_date").take(4),
        rating = o.optDouble("vote_average", 0.0),
        poster = text(o, "poster_path").ifEmpty { null },
        language = text(o, "original_language").ifEmpty { "en" },
        backdrop = text(o, "backdrop_path").ifEmpty { null },
        overview = text(o, "overview"),
    )

    private fun tmdbResults(reply: JSONObject): JSONArray =
        reply.optJSONArray("results") ?: run {
            downUntil = System.currentTimeMillis() + 3 * 60_000
            throw TmdbUnreachable()
        }

    /** A home row, such as "/trending/movie/week". */
    fun list(context: Context, path: String, tv: Boolean): List<Title> =
        if (path.startsWith("/catalog/")) catalog(context, path, tv)
        else {
            val reply = tmdb(context, path)
            val items = tmdbResults(reply)
            objects(items).map { title(it, kind(tv)) }
        }

    fun detail(context: Context, tv: Boolean, id: Int): Detail =
        either(context, tv, id, { tmdbDetail(context, tv, id) }) {
            val detail = Cinemeta.detail(meta(tv, it), tv)
            detail.copy(title = detail.title.copy(id = id))
        }

    private fun tmdbDetail(context: Context, tv: Boolean, id: Int): Detail {
        val o = tmdb(context, "/${kind(tv)}/$id?append_to_response=credits")
        val runtime = if (tv) o.optJSONArray("episode_run_time")?.optInt(0) ?: 0 else o.optInt("runtime")
        return Detail(
            title(o, kind(tv)), runtime,
            objects(o.optJSONArray("genres")).map { text(it, "name") }.take(3),
            objects(o.optJSONObject("credits")?.optJSONArray("cast")).map { text(it, "name") }.take(5),
        )
    }

    private fun kind(tv: Boolean) = if (tv) "tv" else "movie"

    /** TMDB's usual recommendations, or "similar" when it has none. */
    fun recommendations(context: Context, tv: Boolean, id: Int): List<Title> =
        either(context, tv, id, { tmdbRecommendations(context, tv, id) }) { imdb ->
            // Cinemeta has no recommendations: the popular ones of the same genre will do
            val genre = Cinemeta.detail(meta(tv, imdb), tv).genres.firstOrNull() ?: return@either emptyList()
            val type = if (tv) "series" else "movie"
            catalog(context, "/catalog/$type/top/genre=${encode(genre)}.json", tv)
                .filter { it.id != id && it.id != Cinemeta.id(imdb) }.take(20)
        }

    private fun tmdbRecommendations(context: Context, tv: Boolean, id: Int): List<Title> {
        val first = objects(tmdb(context, "/${kind(tv)}/$id/recommendations").optJSONArray("results"))
        val list = first.ifEmpty { objects(tmdb(context, "/${kind(tv)}/$id/similar").optJSONArray("results")) }
        return list.map { title(it, kind(tv)) }
    }

    /** TMDB's recommendations rarely cross languages, so this goes by genres and themes. */
    fun similarIn(context: Context, tv: Boolean, title: Int, code: String): List<Title> {
        val id = tmdbId(tv, title)
        val info = tmdb(context, "/${kind(tv)}/$id?append_to_response=keywords")
        val replies = Similar.queries(kind(tv), info, code).map { (path, bonus) ->
            bonus to runCatching { objects(tmdb(context, path).optJSONArray("results")) }
        }
        if (replies.all { it.second.isFailure }) replies.first().second.getOrThrow()
        val found = replies.map { it.first to (it.second.getOrNull() ?: emptyList()) }
        return Similar.rank(found, Similar.genreIds(info), id).map { title(it, kind(tv)) }
    }

    fun mdblist(key: String, tv: Boolean, id: Int): Scores {
        val which = if (id < 0) "imdb" else "tmdb"
        val number = if (id < 0) Cinemeta.imdb(id) else id.toString()
        val reply = get("https://api.mdblist.com/$which/${if (tv) "show" else "movie"}/$number?apikey=${encode(key)}", timeout = 15_000)
        if (reply.optJSONArray("ratings") == null) throw IOException("No ratings in reply")
        return Scores.fromMdblist(reply)
    }

    fun cinemeta(tv: Boolean, imdb: String): JSONObject {
        val path = "/meta/${if (tv) "series" else "movie"}/$imdb.json"
        return metas.get(path) ?: cineGet(path)
            .also { if (it.has("meta")) metas.put(path, it) }
    }

    fun omdbSeason(key: String, imdb: String, season: Int): JSONObject {
        val reply = get("https://www.omdbapi.com/?i=$imdb&Season=$season&apikey=${encode(key)}", timeout = 15_000)
        if (reply.optString("Response") != "True") throw IOException("OMDb request failed")
        return reply
    }

    fun segments(context: Context, id: Int, season: Int?, episode: Int?, duration: Long): List<Segment> {
        var url = "https://api.theintrodb.org/v4/media?" +
            if (id < 0) "imdb_id=${Cinemeta.imdb(id)}" else "tmdb_id=$id"
        if (season != null && episode != null) url += "&season=$season&episode=$episode"
        if (duration > 0) url += "&duration_ms=$duration"
        val key = Settings.get(context, "theintrodb_api_key")
        return Playback.segments(get(url, if (key.isEmpty()) null else "Bearer $key", 10_000))
    }

    /** The next aired episode: later in this season, else the first of the next one. */
    fun nextEpisode(context: Context, show: Int, season: Int, episode: Int): Pair<Int, Episode>? {
        episodes(context, show, season).filter { it.number > episode }.minByOrNull { it.number }
            ?.let { return if (it.available) season to it else null }
        if (season == 0 || seasons(context, show).none { it.number == season + 1 }) return null
        val first = episodes(context, show, season + 1).minByOrNull { it.number }
        return first?.takeIf { it.available }?.let { season + 1 to it }
    }

    private fun postJson(url: String, body: JSONObject, token: String = ""): JSONObject {
        fake?.let { return JSONObject(it("$url#${body.optString("action")}") ?: throw IOException("AI search unavailable")) }
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 5_000
            connection.readTimeout = 25_000
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            connection.setRequestProperty("Accept", "application/json")
            if (token.isNotBlank()) connection.setRequestProperty("Authorization", "Bearer $token")
            connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            if (connection.responseCode !in 200..299) throw IOException("AI search unavailable")
            return JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
        } catch (e: IOException) {
            throw IOException("AI search unavailable")
        } finally {
            connection.disconnect()
        }
    }

    /** Detect TMDB original-language constraints without relying on the AI service. */
    internal fun requestedLanguage(query: String): String? {
        val normalized = query.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()
        if (normalized.isEmpty()) return null
        val aliases = linkedMapOf(
            "mandarin" to "zh", "cantonese" to "zh", "chinese" to "zh",
            "farsi" to "fa", "persian" to "fa", "tagalog" to "tl", "filipino" to "tl",
            "bangla" to "bn", "bangladeshi" to "bn", "oriya" to "or",
            "bollywood" to "hi", "kollywood" to "ta", "tollywood" to "te",
            "mollywood" to "ml", "sandalwood" to "kn", "japanese" to "ja",
            "korean" to "ko", "hindi" to "hi", "english" to "en"
        )
        val languages = linkedMapOf<String, String>()
        java.util.Locale.getISOLanguages().forEach { code ->
            val name = java.util.Locale(code).getDisplayLanguage(java.util.Locale.ENGLISH)
                .lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()
            if (name.isNotEmpty() && name != code) languages[name] = code
        }
        languages.putAll(aliases)
        val languageName = languages.keys.sortedByDescending { it.length }.firstOrNull { name ->
            normalized.split(' ').windowed(name.split(' ').size).any { it.joinToString(" ") == name }
        } ?: return null
        val markers = setOf(
            "movie", "movies", "film", "films", "cinema", "drama", "dramas", "show", "shows",
            "series", "anime", "language", "thriller", "thrillers", "comedy", "comedies",
            "horror", "romance", "action", "documentary", "documentaries", "crime", "mystery",
            "war", "animation", "adventure", "fantasy", "western", "biography", "history",
            "family", "musical", "in", "from", "only", "language"
        )
        val words = normalized.split(' ').toSet()
        if (words.none { it in markers } && languageName != "bollywood") return null
        return languages[languageName]
    }

    /** Whether the search asked for a language that these results couldn't be held to. */
    fun languageUnchecked(query: String, titles: List<Title>): Boolean =
        requestedLanguage(query) != null && titles.any { it.id < 0 }

    /** LLM interprets intent and reranks real TMDB candidates; it never invents catalogue entries. */
    private fun llmSearch(context: Context, query: String, draft: (List<Title>) -> Unit): List<Title>? {
        val endpoint = Settings.get(context, "llm_endpoint").trim().trimEnd('/')
        if (!endpoint.startsWith("https://")) return null
        val token = Settings.get(context, "llm_access_token")
        fun semantic(language: String) = runCatching {
            postJson("$endpoint/search", JSONObject()
                .put("action", "semantic")
                .put("query", query)
                .put("originalLanguage", language)
                .put("limit", 50), token)
        }.getOrNull()
        // Plot matching needs only the words typed, so it starts alongside interpretation.
        val typedLanguage = requestedLanguage(query)
        val semanticFuture = searchAiPool.submit<JSONObject?> { semantic(typedLanguage ?: "") }
        // A failed step is no reason to give up: plot matching may still work without it.
        val interpreted = runCatching {
            postJson("$endpoint/search", JSONObject()
                .put("action", "interpret").put("query", query), token)
        }.getOrNull()
        val plan = interpreted ?: JSONObject()
        val titleQuery = plan.optString("titleQuery").ifBlank { query }
        val personQuery = plan.optString("personQuery")
        val keywordQueries = mutableListOf<String>()
        plan.optJSONArray("keywordQueries")?.let { concepts ->
            for (i in 0 until concepts.length()) {
                val concept = concepts.optString(i).trim()
                if (concept.isNotEmpty() && concept !in keywordQueries) keywordQueries += concept
                if (keywordQueries.size >= 6) break
            }
        }
        if (keywordQueries.isEmpty()) {
            plan.optString("keywordQuery").trim().takeIf { it.isNotEmpty() }?.let(keywordQueries::add)
        }
        // only a year the person typed may narrow the results; the model can make one up
        val year = plan.optString("year").takeIf { it.isNotEmpty() && it in query }.orEmpty()
        val specificSearch = plan.optString("searchMode") == "specific"
        val resultLimit = if (specificSearch) 8 else 40
        // "Bollywood" is a hard Hindi-language/Indian-origin constraint. Do not
        // let a broad title/person search or the ranker reintroduce other industries.
        val interpretedLanguage = plan.optString("originalLanguage").lowercase()
            .takeIf { Regex("^[a-z]{2}$").matches(it) }
        val languageConstraint = requestedLanguage(query) ?: interpretedLanguage
        val mediaType = plan.optString("mediaType").takeIf { it == "movie" || it == "tv" }
        val suggestedTasks = suggestedTitles(context, plan.optJSONArray("suggestedTitles"))
        val candidates = linkedMapOf<String, Title>()
        val semanticCandidates = linkedMapOf<String, Title>()
        fun add(items: List<Title>) {
            for (item in items) {
                if (languageConstraint != null && item.language != languageConstraint) continue
                if (mediaType != null && (if (item.tv) "tv" else "movie") != mediaType) continue
                candidates["${item.tv}:${item.id}"] = item
                if (candidates.size >= 80) break
            }
        }
        val isBollywood = Regex("(?i)\\bbollywood\\b").containsMatchIn(query)
        val languageParams = if (isBollywood) "&with_original_language=hi&with_origin_country=IN"
            else if (languageConstraint != null) "&with_original_language=$languageConstraint" else ""
        // every catalogue lookup starts now; none waits for another
        val titleTask = searchFanoutPool.submit<List<Title>> { tmdbSearch(context, titleQuery) }
        val discoverTypes = mediaType?.let(::listOf) ?: listOf("movie", "tv")
        // Independent person and keyword lookups run concurrently. Keep a modest
        // fan-out (four concepts plus one person lookup) to avoid hammering TMDB.
        val retrievalTasks = mutableListOf<java.util.concurrent.Future<List<Title>>>()
        if (personQuery.isNotBlank()) {
            retrievalTasks += searchFanoutPool.submit<List<Title>> {
                val found = mutableListOf<Title>()
                val people = runCatching {
                    objects(tmdb(context, "/search/person?include_adult=false&query=${encode(personQuery)}", interactive = true)
                        .optJSONArray("results")).take(3)
                }.getOrDefault(emptyList())
                for (person in people) {
                    val id = person.optInt("id")
                    if (id <= 0) continue
                    for (type in discoverTypes) {
                        runCatching {
                            found += searchTitles(tmdb(context,
                                "/discover/$type?include_adult=false&with_people=$id$languageParams&sort_by=popularity.desc",
                                interactive = true), type)
                        }
                    }
                }
                found
            }
        }
        for (concept in keywordQueries.take(4)) {
            retrievalTasks += searchFanoutPool.submit<List<Title>> {
                val found = mutableListOf<Title>()
                val keywords = runCatching {
                    objects(tmdb(context, "/search/keyword?query=${encode(concept)}", interactive = true)
                        .optJSONArray("results")).take(8)
                }.getOrDefault(emptyList())
                val ids = keywords.map { it.optInt("id") }.filter { it > 0 }
                if (ids.isNotEmpty()) for (type in discoverTypes) {
                    runCatching {
                        found += searchTitles(tmdb(context,
                            "/discover/$type?include_adult=false&with_keywords=${ids.joinToString("|")}$languageParams&sort_by=popularity.desc",
                            interactive = true), type)
                    }
                }
                found
            }
        }
        add(runCatching { titleTask.get(12, TimeUnit.SECONDS) }.getOrDefault(emptyList()))
        retrievalTasks.forEach { task ->
            val found = runCatching { task.get(12, TimeUnit.SECONDS) }.getOrDefault(emptyList())
            add(found)
        }
        val suggested = suggestedTasks
            .mapNotNull { task -> runCatching { task.get(9, TimeUnit.SECONDS) }.getOrNull() }
            .filter { (mediaType == null || (if (it.tv) "tv" else "movie") == mediaType) &&
                (languageConstraint == null || it.id < 0 || it.language == languageConstraint) }
        // Plot matching remains optional: its failure must not break title search.
        var semanticReply = runCatching { semanticFuture.get(27, TimeUnit.SECONDS) }.getOrNull()
        // Interpretation can infer a language the words didn't name. If too few of the
        // unfiltered matches are in it, ask again for that language alone.
        if (typedLanguage == null && languageConstraint != null && semanticReply != null &&
            objects(semanticReply.optJSONArray("results")).count { it.optString("language") == languageConstraint } < 10) {
            semanticReply = semantic(languageConstraint) ?: semanticReply
        }
        objects(semanticReply?.optJSONArray("results")).forEach { item ->
            val id = item.optInt("id")
            val type = item.optString("type")
            if (id > 0 && (type == "movie" || type == "tv")) {
                val semanticTitle = Title(
                    id = id,
                    tv = type == "tv",
                    name = item.optString("title"),
                    year = item.optString("year"),
                    rating = item.optDouble("rating", 0.0),
                    poster = item.optString("posterPath").ifEmpty { null },
                    language = item.optString("language").ifEmpty { "en" },
                    backdrop = item.optString("backdropPath").ifEmpty { null },
                    overview = item.optString("overview"),
                )
                if ((languageConstraint == null || semanticTitle.language == languageConstraint) &&
                    (mediaType == null || type == mediaType)) {
                    semanticCandidates["${semanticTitle.tv}:${semanticTitle.id}"] = semanticTitle
                }
            }
        }
        // neither AI step answered: leave it to the ordinary search
        if (interpreted == null && semanticReply == null) return null
        val pool = (suggested + semanticCandidates.values + candidates.values)
            .distinctBy { it.tv to it.id }
            .filter { year.isBlank() || it.year == year }
        if (pool.isEmpty()) return null
        val rows = JSONArray()
        // Only 30 go to be ranked, so plot matches and catalogue finds take turns;
        // otherwise plot matches alone could fill every place.
        val plot = semanticCandidates.values.toList()
        val catalogue = candidates.values.toList()
        val turns = (0 until maxOf(plot.size, catalogue.size))
            .flatMap { listOfNotNull(plot.getOrNull(it), catalogue.getOrNull(it)) }
        (suggested + turns)
            .distinctBy { it.tv to it.id }
            .filter { it.id > 0 && (year.isBlank() || it.year == year) }
            .take(30)
            .forEach { t ->
                rows.put(JSONObject().put("id", t.id).put("type", if (t.tv) "tv" else "movie")
                    .put("title", t.name).put("year", t.year).put("overview", t.overview.take(150)))
            }
        // ranking only tidies the order, so failing at it mustn't lose what was found
        if (rows.length() == 0) return pool.take(resultLimit)
        draft(pool.take(resultLimit))
        val ranked = runCatching {
            postJson("$endpoint/search", JSONObject()
                .put("action", "rank").put("query", query).put("candidates", rows), token)
                .optJSONArray("ranked")
        }.getOrNull() ?: return pool.take(resultLimit)
        val byId = pool.associateBy { "${it.tv}:${it.id}" }
        val ordered = mutableListOf<Title>()
        for (i in 0 until ranked.length()) {
            val item = ranked.optJSONObject(i) ?: continue
            val tv = item.optString("type") == "tv"
            val title = byId["$tv:${item.optInt("id")}"] ?: continue
            if (ordered.none { it.tv == title.tv && it.id == title.id }) ordered += title
        }
        // Specific identifying queries should not be padded with weak tail matches.
        // The ranker may trim weak matches, but not lose titles that were named for this search.
        return if (specificSearch) (ordered + suggested).distinctBy { it.tv to it.id }
            .ifEmpty { pool }.take(resultLimit)
        else (ordered + pool.filter { candidate -> ordered.none { it.tv == candidate.tv && it.id == candidate.id } })
            .distinctBy { it.tv to it.id }.take(resultLimit)
    }

    /** Titles the model named, kept only if the catalogue has them. */
    private fun suggestedTitles(context: Context, list: JSONArray?): List<java.util.concurrent.Future<Title?>> {
        val wanted = (0 until minOf(list?.length() ?: 0, 8)).mapNotNull { i ->
            list!!.optJSONObject(i)?.let { item ->
                val name = item.optString("title").trim()
                if (name.isEmpty()) null else Triple(name, item.optString("year").toIntOrNull(), item.optString("type") == "tv")
            }
        }
        // Each suggested title is an independent catalogue lookup. Resolve them
        // concurrently while preserving the model's original ordering.
        return wanted.map { (name, year, tv) ->
            searchFanoutPool.submit<Title?> {
                val found = runCatching {
                    try {
                        tmdbSearch(context, name)
                    } catch (e: IOException) {
                        if (Thread.currentThread().isInterrupted) throw e
                        val type = if (tv) "series" else "movie"
                        catalog(context, "/catalog/$type/top/search=${encode(name)}.json", tv, interactive = true)
                    }
                }.getOrDefault(emptyList())
                fun fits(t: Title) = t.tv == tv &&
                    (year == null || t.year.toIntOrNull()?.let { kotlin.math.abs(it - year) <= 1 } == true)
                found.firstOrNull { fits(it) && Cinemeta.same(it.name, name) }
                    ?: found.filter { year != null && it.id > 0 && fits(it) }.take(3)
                        .firstOrNull { knownAs(context, it, name) }
            }
        }
    }

    private fun knownAs(context: Context, title: Title, name: String): Boolean = runCatching {
        val type = if (title.tv) "tv" else "movie"
        val reply = tmdb(context, "/$type/${title.id}?append_to_response=alternative_titles", interactive = true)
        val other = reply.optJSONObject("alternative_titles")
        // films list these under "titles", shows under "results"
        val alternatives = objects(other?.optJSONArray(if (title.tv) "results" else "titles"))
            .map { it.optString("title") }
        (alternatives + reply.optString(if (title.tv) "original_name" else "original_title"))
            .any { it.isNotEmpty() && Cinemeta.same(it, name) }
    }.getOrDefault(false)

    fun search(context: Context, query: String, draft: (List<Title>) -> Unit = {}): List<Title> {
        val languageConstraint = requestedLanguage(query)
        val aiMode = Settings.on(context, "ai_search")
        val llmAvailable = aiMode && Settings.get(context, "llm_endpoint").isNotBlank()
        val m = Regex("^(.*?)\\s+\\(?((19|20)\\d\\d)\\)?$").find(query)
        val name = m?.groupValues?.get(1) ?: query
        val year = m?.groupValues?.get(2)

        // Always try ordinary title search first. Exact matches must not wait for AI.
        var tmdbSearchSucceeded = true
        val titleHits = try {
            tmdbSearch(context, name)
        } catch (e: IOException) {
            if (Thread.currentThread().isInterrupted) throw e
            tmdbSearchSucceeded = false
            fun of(type: String) = runCatching {
                catalog(context, "/catalog/$type/top/search=${encode(name)}.json", type == "series", interactive = true)
            }
            val films = of("movie")
            val shows = of("series")
            if (films.isFailure && shows.isFailure) films.getOrThrow()
            Cinemeta.merge(films.getOrDefault(emptyList()), shows.getOrDefault(emptyList()), name)
        }

        val directMatches = titleHits.filter {
            Cinemeta.matchesSearch(it.name, name) &&
                (year == null || it.year == year) &&
                (languageConstraint == null || it.id < 0 || it.language == languageConstraint)
        }
        // When TMDB is healthy, an exact title can return immediately. If TMDB is
        // unavailable, keep the full Cinemeta fallback list (including related hits).
        if (tmdbSearchSucceeded && directMatches.isNotEmpty()) return directMatches

        // Natural-language queries still use AI interpretation when configured.
        if (llmAvailable) {
            fun inLanguage(found: List<Title>) =
                found.filter { languageConstraint == null || it.id < 0 || it.language == languageConstraint }
            val aiResults = runCatching {
                llmSearch(context, query) { early -> inLanguage(early).takeIf { it.isNotEmpty() }?.let(draft) }
            }.getOrNull()
            aiResults?.let(::inLanguage)
                ?.takeIf { it.isNotEmpty() }?.let { return it }
        }

        // Keep AI-mode people/keyword discovery even when no LLM endpoint is configured.
        val combined = if (aiMode) {
            (titleHits + smartSearch(context, query, languageConstraint)).distinctBy { it.tv to it.id }
        } else titleHits
        return combined.filter { (year == null || it.year == year) &&
            (languageConstraint == null || it.id < 0 || it.language == languageConstraint) }
    }
    private fun tmdbSearch(context: Context, name: String): List<Title> {
        val reply = tmdb(context, "/search/multi?include_adult=false&query=" + encode(name), interactive = true)
        return searchTitles(reply)
    }

    private fun searchTitles(reply: JSONObject, forcedType: String? = null): List<Title> =
        objects(tmdbResults(reply)).mapNotNull {
            val type = forcedType ?: it.optString("media_type")
            if (type != "movie" && type != "tv") return@mapNotNull null
            title(it, type)
        }

    private fun smartSearch(context: Context, query: String, languageConstraint: String? = null): List<Title> {
        val languageParams = languageConstraint?.let { "&with_original_language=$it" } ?: ""
        val personTerm = Regex("(?i)\\b(?:with|starring|featuring|cast of|actor|actress|directed by|director)\\s+(.+)$")
            .find(query)?.groupValues?.get(1)?.trim()
            ?: query.trim().takeIf { it.split(Regex("\\s+")).size >= 2 }
        val keywordTerm = query
            .replace(Regex("(?i)\\b(?:with|starring|featuring|cast of|actor|actress|directed by|director)\\s+.+$"), " ")
            .replace(Regex("(?i)\\b(?:find|show me|recommend|movies?|films?|shows?|series|about|plot|story|based on|involving|where|whose|that|which|the|a|an)\\b"), " ")
            .replace(Regex("[^\\p{L}\\p{N} ]"), " ")
            .replace(Regex("\\s+"), " ").trim()
        val found = mutableListOf<Title>()

        if (!personTerm.isNullOrBlank()) {
            runCatching {
                val people = objects(tmdb(context, "/search/person?include_adult=false&query=${encode(personTerm)}", interactive = true)
                    .optJSONArray("results")).take(3)
                for (person in people) {
                    val id = person.optInt("id")
                    if (id <= 0) continue
                    for (type in listOf("movie", "tv")) {
                        val path = "/discover/$type?include_adult=false&with_people=$id$languageParams&sort_by=popularity.desc"
                        runCatching { searchTitles(tmdb(context, path, interactive = true), type) }
                            .getOrNull()?.let(found::addAll)
                    }
                }
            }
        }

        if (keywordTerm.length >= 3) {
            runCatching {
                val keywords = objects(tmdb(context, "/search/keyword?query=${encode(keywordTerm)}", interactive = true)
                    .optJSONArray("results")).take(5)
                val ids = keywords.map { it.optInt("id") }.filter { it > 0 }
                if (ids.isNotEmpty()) for (type in listOf("movie", "tv")) {
                    val path = "/discover/$type?include_adult=false&with_keywords=${ids.joinToString("|")}$languageParams&sort_by=popularity.desc"
                    runCatching {
                        val reply = tmdb(context, path, interactive = true)
                        searchTitles(reply, type)
                    }.getOrNull()?.let(found::addAll)
                }
            }
        }
        return found.distinctBy { it.tv to it.id }.take(40)
    }

    fun seasons(context: Context, show: Int): List<Season> =
        either(context, true, show, { tmdbSeasons(context, show) }) { Cinemeta.seasons(meta(true, it)) }

    private fun tmdbSeasons(context: Context, show: Int): List<Season> =
        objects(tmdb(context, "/tv/$show").optJSONArray("seasons"))
            .map { Season(it.getInt("season_number"), text(it, "name"), it.optInt("episode_count")) }
            .filter { it.episodes > 0 }
            .sortedBy { if (it.number == 0) Int.MAX_VALUE else it.number } // specials last

    fun episodes(context: Context, show: Int, season: Int): List<Episode> =
        either(context, true, show, { tmdbEpisodes(context, show, season) }) { Cinemeta.episodes(meta(true, it), season) }

    private fun tmdbEpisodes(context: Context, show: Int, season: Int): List<Episode> =
        objects(tmdb(context, "/tv/$show/season/$season").optJSONArray("episodes"))
            .map {
                Episode(
                    it.getInt("episode_number"), text(it, "name"), text(it, "air_date"),
                    it.optDouble("vote_average", 0.0), text(it, "overview"),
                    text(it, "still_path").ifEmpty { null }, it.optInt("runtime"),
                )
            }

    fun imdbId(context: Context, tv: Boolean, id: Int): String {
        if (id < 0) return Cinemeta.imdb(id)
        val saved = imdbIds(context)
        saved.getString("$tv:$id", null)?.let { return it }
        val found = try {
            val reply = tmdb(context, "/${kind(tv)}/$id/external_ids")
            text(reply, "imdb_id").ifEmpty { throw IOException("No IMDb ID for this title") }
        } catch (e: IOException) {
            findByName(tv, id) ?: throw e
        }
        saved.edit().putString("$tv:$id", found).apply()
        return found
    }

    /** For something saved before TMDB stopped answering: the same name and year. */
    private fun findByName(tv: Boolean, id: Int): String? {
        val (name, year) = names["$tv:$id"] ?: return null
        val type = if (tv) "series" else "movie"
        val reply = cineGet("/catalog/$type/top/search=${encode(name)}.json")
        val match = Cinemeta.titles(reply, tv).firstOrNull {
            Cinemeta.same(it.name, name) && (year.isEmpty() || it.year == year)
        }
        return match?.let { Cinemeta.imdb(it.id) }
    }

    fun torrentio(context: Context, type: String, id: String): List<JSONObject> {
        val key = Settings.get(context, "torbox_key")
        if (key.isEmpty()) throw IOException("Add your TorBox key in Settings")
        val reply = get("https://torrentio.strem.fun/torbox=$key/stream/$type/$id.json")
        return objects(reply.optJSONArray("streams"))
    }

    fun releaseDates(context: Context, film: Int): JSONObject = tmdb(context, "/movie/$film/release_dates")

    fun torboxLibrary(context: Context): JSONObject {
        val key = Settings.get(context, "torbox_key")
        if (key.isEmpty()) throw IOException("Add your TorBox key in Settings")
        val reply = get("https://api.torbox.app/v1/api/torrents/mylist?bypass_cache=true", "Bearer $key", 60_000)
        if (!reply.optBoolean("success", true)) throw IOException("Couldn't read your TorBox library")
        return reply
    }

    fun aioStreams(context: Context, type: String, id: String): List<JSONObject> {
        val base = Streams.aioBase(Settings.get(context, "aiostreams"))
        if (!base.startsWith("http")) throw IOException("Add your AIOStreams manifest URL in Settings")
        Streams.aioLogin(base)?.let { (root, user, password) ->
            val login = Base64.encodeToString("$user:$password".toByteArray(), Base64.NO_WRAP)
            val reply = runCatching {
                get("$root/api/v1/search?type=$type&id=${encode(id)}", "Basic $login", 90_000)
            }.getOrNull()
            val results = reply?.takeIf { it.optBoolean("success") }?.optJSONObject("data")?.optJSONArray("results")
            if (results != null) {
                // its notices come apart from the results; kept as entries with no link
                val notes = objects(reply.optJSONObject("data")?.optJSONArray("statistics"))
                    .map { JSONObject().put("name", it.optString("title")).put("description", it.optString("description")) }
                return Streams.fromAioSearch(results) + notes
            }
        }
        return objects(get("$base/stream/$type/$id.json", timeout = 90_000).optJSONArray("streams"))
    }
}
