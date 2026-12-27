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
import org.json.JSONArray
import org.json.JSONObject

data class Title(
    val id: Int, val tv: Boolean, val name: String, val year: String,
    val rating: Double, val poster: String?, val language: String,
)

data class Season(val number: Int, val name: String, val episodes: Int)

data class Episode(val number: Int, val name: String, val aired: String) {
    val available: Boolean get() = aired.isNotEmpty() && aired <= LocalDate.now().toString()
}

/** Network calls. They block, so run them through [load]. Errors never include links or keys. */
object Api {
    private val pool = Executors.newFixedThreadPool(6)
    private val main = Handler(Looper.getMainLooper())

    fun <T> load(work: () -> T, done: (Result<T>) -> Unit) {
        pool.execute {
            val result = runCatching(work)
            main.post { done(result) }
        }
    }

    private fun get(url: String, auth: String? = null, timeout: Int = 30_000): JSONObject {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 15_000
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

    private fun encode(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    private fun tmdb(context: Context, path: String): JSONObject {
        val key = Settings.get(context, "tmdb_api_key")
        if (key.isEmpty()) throw IOException("Add your TMDB key in Settings")
        val url = "https://api.themoviedb.org/3$path"
        return if (key.length == 32) get(url + (if ('?' in url) "&" else "?") + "api_key=$key")
        else get(url, "Bearer $key")
    }

    private fun objects(a: JSONArray?) = (0 until (a?.length() ?: 0)).map { a!!.getJSONObject(it) }

    private fun text(o: JSONObject, key: String) = if (o.isNull(key)) "" else o.optString(key)

    fun search(context: Context, query: String): List<Title> {
        // "alien 1979" narrows by year
        val m = Regex("^(.*?)\\s+\\(?((19|20)\\d\\d)\\)?$").find(query)
        val name = m?.groupValues?.get(1) ?: query
        val year = m?.groupValues?.get(2)
        val reply = tmdb(context, "/search/multi?include_adult=false&query=" + encode(name))
        val all = objects(reply.optJSONArray("results")).mapNotNull {
            val type = it.optString("media_type")
            if (type != "movie" && type != "tv") return@mapNotNull null
            Title(
                id = it.getInt("id"), tv = type == "tv",
                name = text(it, if (type == "tv") "name" else "title"),
                year = text(it, if (type == "tv") "first_air_date" else "release_date").take(4),
                rating = it.optDouble("vote_average", 0.0),
                poster = text(it, "poster_path").ifEmpty { null },
                language = text(it, "original_language").ifEmpty { "en" },
            )
        }
        return all.filter { it.year == year }.ifEmpty { all }
    }

    fun seasons(context: Context, show: Int): List<Season> =
        objects(tmdb(context, "/tv/$show").optJSONArray("seasons"))
            .map { Season(it.getInt("season_number"), text(it, "name"), it.optInt("episode_count")) }
            .filter { it.episodes > 0 }
            .sortedBy { if (it.number == 0) Int.MAX_VALUE else it.number } // specials last

    fun episodes(context: Context, show: Int, season: Int): List<Episode> =
        objects(tmdb(context, "/tv/$show/season/$season").optJSONArray("episodes"))
            .map { Episode(it.getInt("episode_number"), text(it, "name"), text(it, "air_date")) }

    fun imdbId(context: Context, tv: Boolean, id: Int): String {
        val reply = tmdb(context, "/${if (tv) "tv" else "movie"}/$id/external_ids")
        return text(reply, "imdb_id").ifEmpty { throw IOException("No IMDb ID for this title") }
    }

    fun torrentio(context: Context, type: String, id: String): List<JSONObject> {
        val key = Settings.get(context, "torbox_key")
        if (key.isEmpty()) throw IOException("Add your TorBox key in Settings")
        val reply = get("https://torrentio.strem.fun/torbox=$key/stream/$type/$id.json")
        return objects(reply.optJSONArray("streams"))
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
            if (results != null) return Streams.fromAioSearch(results)
        }
        return objects(get("$base/stream/$type/$id.json", timeout = 90_000).optJSONArray("streams"))
    }
}
