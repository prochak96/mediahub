package com.prochak.mediahub

import android.content.Context
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import kotlin.math.abs
import org.json.JSONArray
import org.json.JSONObject

/** Automatic subtitles, ported from mediahub.lua. */
data class SubtitleTrack(val language: String?, val label: String?, val forced: Boolean)

/** What was picked for a film or episode. A path means a downloaded file, for that release only. */
data class SubtitleChoice(
    val off: Boolean = false, val language: String? = null, val label: String? = null,
    val forced: Boolean = false, val path: String? = null, val video: String? = null,
)

data class SubtitleRequest(
    val url: String, val video: String, val id: Int, val season: Int, val episode: Int,
    val original: String?, val fps: Float, val tried: Set<Long>,
)

data class SubtitleFile(val fileId: Long, val path: String, val language: String, val fit: String)

/** One search result worth trying. */
data class Candidate(val fileId: Long, val language: String, val order: Int, val score: Double, val fit: String)

object SubtitleMemory {
    private fun prefs(context: Context) = context.getSharedPreferences("subtitles", Context.MODE_PRIVATE)

    fun get(context: Context, key: String): SubtitleChoice? = prefs(context).getString(key, null)?.let {
        val o = JSONObject(it)
        fun text(name: String) = o.optString(name).ifEmpty { null }
        SubtitleChoice(o.optBoolean("off"), text("language"), text("label"), o.optBoolean("forced"), text("path"), text("video"))
    }

    fun set(context: Context, key: String, c: SubtitleChoice) {
        val o = JSONObject().put("off", c.off).put("language", c.language ?: "").put("label", c.label ?: "")
            .put("forced", c.forced).put("path", c.path ?: "").put("video", c.video ?: "")
        prefs(context).edit().putString(key, o.toString()).apply()
    }
}

object Subtitles {
    const val LABEL = "MediaHub"
    private const val API = "https://api.opensubtitles.com/api/v1"
    private const val AGENT = "mediahub v1.0"
    private const val CHUNK = 65536

    // ---------------------------------------------------------------- languages

    private val long: Map<String, String> = Locale.getISOLanguages()
        .mapNotNull { short -> runCatching { Locale(short).isO3Language to short }.getOrNull() }.toMap() +
        mapOf("fre" to "fr", "ger" to "de", "chi" to "zh", "dut" to "nl", "gre" to "el",
            "cze" to "cs", "rum" to "ro", "pob" to "pt")

    /** "eng", "en-US", "English" -> "en"; null when unknown or untagged. */
    fun code(tag: String?): String? {
        val t = tag?.lowercase()?.trim()?.substringBefore('-')?.substringBefore('_') ?: return null
        if (t.isEmpty() || t == "und") return null
        // OpenSubtitles and TMDB use "cn" for Cantonese
        if (t == "cn") return "zh"
        return long[t] ?: Locale.getISOLanguages().firstOrNull { languageName(it).lowercase() == t } ?: t
    }

    fun languageName(code: String?): String =
        if (code == null) "Unknown" else Locale(code).getDisplayLanguage(Locale.ENGLISH).ifEmpty { code }

    /** The wanted languages, best first; "native" is the title's original language. */
    fun wanted(setting: String, original: String?): List<String> = setting.ifEmpty { "en,native" }
        .split(',', ' ').filter { it.isNotEmpty() }
        .mapNotNull { if (it == "native") code(original) else code(it) }
        .distinct()

    private fun partial(t: SubtitleTrack): Boolean {
        val label = t.label?.lowercase() ?: ""
        return t.forced || "forced" in label || "signs" in label
    }

    private fun languageOf(t: SubtitleTrack): String? = code(t.language)
        ?: t.label?.lowercase()?.let { label ->
            Locale.getISOLanguages().firstOrNull { languageName(it).lowercase() in label.split(Regex("[^a-z]+")) }
        }

    /** The track to show from those in the file: a wanted language, else an unlabelled one. */
    fun existing(tracks: List<SubtitleTrack>, wanted: List<String>): Int? {
        for (want in wanted) {
            // a plain track is preferred to one for the hard of hearing
            val matches = tracks.indices.filter { !partial(tracks[it]) && languageOf(tracks[it]) == want }
            matches.firstOrNull { "sdh" !in (tracks[it].label?.lowercase() ?: "") }?.let { return it }
            matches.firstOrNull()?.let { return it }
        }
        return tracks.indices.firstOrNull { !partial(tracks[it]) && languageOf(tracks[it]) == null }
    }

    /** The same track as last time, or the nearest in another release. */
    fun match(tracks: List<SubtitleTrack>, saved: SubtitleTrack): Int? {
        val same = tracks.indexOfFirst {
            code(it.language) == code(saved.language) && it.label == saved.label && it.forced == saved.forced
        }
        if (same >= 0) return same
        if (code(saved.language) == null) return null
        return tracks.indices.firstOrNull {
            code(tracks[it].language) == code(saved.language) && tracks[it].forced == saved.forced
        }
    }

    // ----------------------------------------------------------------- matching

    /** The OpenSubtitles hash: size plus the 64-bit sums of the first and last 64 KB. */
    fun hash(size: Long, first: ByteArray, last: ByteArray): String {
        var sum = size
        for (data in listOf(first, last)) {
            val words = java.nio.ByteBuffer.wrap(data).order(java.nio.ByteOrder.LITTLE_ENDIAN).asLongBuffer()
            while (words.hasRemaining()) sum += words.get()
        }
        return "%016x".format(sum)
    }

    private fun sourceOf(name: String): String? {
        val n = name.lowercase()
        return when {
            Regex("web[ ._-]?dl|webrip|[ ._-]web[ ._-]").containsMatchIn(n) -> "web"
            Regex("blu[ ._-]?ray|bdrip|brrip|remux").containsMatchIn(n) -> "bluray"
            "hdtv" in n -> "hdtv"
            "dvdrip" in n -> "dvd"
            else -> null
        }
    }

    private fun groupOf(name: String): String? {
        val n = name.lowercase().replace(Regex("\\.(srt|mkv|mp4)$"), "").replace(Regex("\\[[^\\]]*\\]\\s*$"), "")
        return Regex("-([a-z0-9]+)\\s*$").find(n)?.groupValues?.get(1)
    }

    /** Best first: wanted language, then how likely the timing is to match the file. */
    fun rank(results: JSONArray, wanted: List<String>, r: SubtitleRequest): List<Candidate> {
        val source = sourceOf(r.video)
        val group = groupOf(r.video)
        val res = Regex("2160p|1080p|720p").find(r.video.lowercase())?.value
        return (0 until results.length()).mapNotNull { i ->
            val a = results.getJSONObject(i).optJSONObject("attributes") ?: return@mapNotNull null
            val d = a.optJSONObject("feature_details") ?: JSONObject()
            val file = a.optJSONArray("files")?.optJSONObject(0) ?: return@mapNotNull null
            val language = code(a.optString("language")) ?: return@mapNotNull null
            val order = wanted.indexOf(language)
            fun differs(key: String, value: Int) = d.optInt(key, 0).let { it != 0 && it != value }
            val wrong = when {
                r.id != 0 && r.season >= 0 ->
                    differs(if (r.id > 0) "parent_tmdb_id" else "parent_imdb_id", abs(r.id)) ||
                        differs("season_number", r.season) || differs("episode_number", r.episode)
                r.id != 0 -> differs(if (r.id > 0) "tmdb_id" else "imdb_id", abs(r.id))
                // unidentified: only an exact file match
                else -> !a.optBoolean("moviehash_match")
            }
            val id = file.optLong("file_id")
            if (order < 0 || wrong || id == 0L || a.optBoolean("foreign_parts_only") ||
                a.optBoolean("machine_translated") || a.optBoolean("ai_translated")
            ) return@mapNotNull null

            val release = if (a.isNull("release")) "" else a.optString("release")
            val name = file.optString("file_name")
            var score = 0.0
            var fit = "timing may be off"
            if (a.optBoolean("moviehash_match")) {
                score = 1000.0
                fit = "made for this file"
            } else {
                val s = sourceOf("$release $name")
                if (source != null && s != null) score += if (s == source) 40 else -40
                if (group != null && (groupOf(release) ?: groupOf(name)) == group) score += 60
                if (res != null && res in "$release $name".lowercase()) score += 5
                val fps = a.optDouble("fps", 0.0)
                if (r.fps > 0 && fps > 0) {
                    if (Math.abs(fps - r.fps) < 0.01) score += 20
                    else if (Math.abs(fps - r.fps) > 0.5) score -= 30
                }
                if (score >= 60) fit = "same release" else if (score >= 40) fit = "same source"
            }
            if (a.optBoolean("hearing_impaired")) score -= 1
            score += minOf(Math.log(a.optDouble("download_count", 0.0) + 1), 15.0) / 10
            Candidate(id, language, order, score, fit)
        }.sortedWith(compareBy<Candidate> { it.order }.thenByDescending { it.score })
    }

    // ----------------------------------------------------------------- download

    private fun connect(url: String, headers: Map<String, String>): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15_000
        c.readTimeout = 25_000
        headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
        return c
    }

    /** A request to the OpenSubtitles API. Errors never carry the address or the keys. */
    private fun call(url: String, key: String, token: String? = null, body: JSONObject? = null): JSONObject {
        val headers = mutableMapOf("Api-Key" to key, "User-Agent" to AGENT, "Accept" to "application/json")
        if (token != null) headers["Authorization"] = "Bearer $token"
        try {
            val c = connect(url, headers)
            try {
                if (body != null) {
                    c.requestMethod = "POST"
                    c.doOutput = true
                    c.setRequestProperty("Content-Type", "application/json")
                    c.outputStream.use { it.write(body.toString().toByteArray()) }
                }
                val status = c.responseCode
                if (status !in 200..299) {
                    val message = c.errorStream?.bufferedReader()?.use { it.readText() }
                        ?.let { runCatching { JSONObject(it).optString("message") }.getOrNull() }
                    throw IOException(message?.ifEmpty { null } ?: "OpenSubtitles answered $status")
                }
                return JSONObject(c.inputStream.bufferedReader().use { it.readText() })
            } finally {
                c.disconnect()
            }
        } catch (e: IOException) {
            val message = e.message ?: ""
            if (message.contains("://")) throw IOException("no connection to OpenSubtitles")
            throw e
        }
    }

    /** Two small range requests; null if the host won't do them. */
    private fun urlHash(url: String): String? = runCatching {
        fun part(range: String): Pair<ByteArray, Long> {
            val c = connect(url, mapOf("Range" to "bytes=$range", "User-Agent" to "MediaHub/0.1"))
            try {
                if (c.responseCode != 206) throw IOException("no ranges")
                val size = c.getHeaderField("Content-Range").substringAfter('/').toLong()
                val bytes = ByteArray(CHUNK)
                java.io.DataInputStream(c.inputStream).readFully(bytes)
                return bytes to size
            } finally {
                c.disconnect()
            }
        }
        val (first, size) = part("0-${CHUNK - 1}")
        if (size < 2 * CHUNK) return null
        val (last, _) = part("${size - CHUNK}-${size - 1}")
        hash(size, first, last)
    }.getOrNull()

    private fun apiCodes(wanted: List<String>) = wanted.flatMap {
        when (it) {
            "zh" -> listOf("zh-cn", "zh-tw")
            "pt" -> listOf("pt-pt", "pt-br")
            else -> listOf(it)
        }
    }.sorted().joinToString(",")

    /** Finds and saves the best subtitle not tried yet. Call away from the main thread. */
    fun fetch(context: Context, r: SubtitleRequest): SubtitleFile {
        val key = Settings.get(context, "opensubtitles_api_key")
        val wanted = wanted(Settings.get(context, "subtitle_languages"), r.original)
        val hash = urlHash(r.url)
        val query = mutableListOf("languages=" + Api.encode(apiCodes(wanted)))
        if (hash != null) query += "moviehash=$hash"
        if (r.id != 0 && r.season >= 0) {
            val show = if (r.id > 0) "parent_tmdb_id=${r.id}" else "parent_imdb_id=${-r.id}"
            query += listOf(show, "season_number=${r.season}", "episode_number=${r.episode}")
        } else if (r.id != 0) {
            query += if (r.id > 0) "tmdb_id=${r.id}" else "imdb_id=${-r.id}"
        } else if (hash == null) {
            throw IOException("could not identify this video")
        }
        // the API redirects unsorted queries
        val found = call("$API/subtitles?" + query.sorted().joinToString("&"), key).optJSONArray("data") ?: JSONArray()
        val choice = rank(found, wanted, r).firstOrNull { it.fileId !in r.tried }
            ?: throw IOException("none found in " + wanted.joinToString(" or ") { languageName(it) })

        val folder = File(context.filesDir, "subtitles").apply { mkdirs() }
        val target = File(folder, "${choice.fileId}.srt")
        if (!target.exists() || target.length() == 0L) {
            var base = API
            var token: String? = null
            val user = Settings.get(context, "opensubtitles_username")
            val password = Settings.get(context, "opensubtitles_password")
            if (user.isNotEmpty() && password.isNotEmpty()) {
                // without a login the smaller anonymous allowance still works
                runCatching {
                    val reply = call("$API/login", key, body = JSONObject().put("username", user).put("password", password))
                    token = reply.optString("token").ifEmpty { null }
                    val host = reply.optString("base_url").removePrefix("https://")
                    if (token != null && host.endsWith("opensubtitles.com")) base = "https://$host/api/v1"
                }
            }
            val reply = call("$base/download", key, token, JSONObject().put("file_id", choice.fileId).put("sub_format", "srt"))
            val link = reply.optString("link").ifEmpty { throw IOException("download refused") }
            val bytes = runCatching {
                val c = connect(link, mapOf("User-Agent" to AGENT))
                try {
                    c.inputStream.use { it.readBytes() }
                } finally {
                    c.disconnect()
                }
            }.getOrElse { throw IOException("download failed") }
            if (bytes.isEmpty()) throw IOException("download failed")
            target.writeBytes(bytes)
        }
        return SubtitleFile(choice.fileId, target.path, choice.language, choice.fit)
    }
}
