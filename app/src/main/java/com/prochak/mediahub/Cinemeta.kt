package com.prochak.mediahub

import java.time.LocalDate
import org.json.JSONArray
import org.json.JSONObject

/**
 * Stremio's public catalogue, used when TMDB can't be reached. It knows titles by
 * IMDb number, which is kept as a negative [Title.id] so it can't be mistaken for
 * a TMDB one.
 */
object Cinemeta {
    const val BASE = "https://v3-cinemeta.strem.io"

    fun id(imdb: String): Int? = if (imdb.startsWith("tt")) imdb.drop(2).toIntOrNull()?.let { -it } else null

    fun imdb(id: Int): String = "tt%07d".format(java.util.Locale.US, -id)

    private fun text(o: JSONObject, key: String) = if (o.isNull(key)) "" else o.optString(key)

    private fun objects(a: JSONArray?) = (0 until (a?.length() ?: 0)).mapNotNull { a!!.optJSONObject(it) }

    private fun strings(a: JSONArray?) = (0 until (a?.length() ?: 0)).map { a!!.optString(it) }.filter { it.isNotEmpty() }

    /** One film or show, from a catalogue entry or a full "meta". */
    fun title(o: JSONObject, tv: Boolean): Title? {
        val imdb = text(o, "imdb_id").ifEmpty { text(o, "id") }
        val id = id(imdb) ?: return null
        val name = text(o, "name").ifEmpty { return null }
        return Title(
            id = id, tv = tv, name = name,
            year = text(o, "releaseInfo").ifEmpty { text(o, "year") }.take(4),
            rating = 0.0, // this is IMDb's, not TMDB's, so it goes through Ratings
            poster = text(o, "poster").ifEmpty { "https://images.metahub.space/poster/small/$imdb/img" },
            language = "en",
            backdrop = text(o, "background").ifEmpty { "https://images.metahub.space/background/medium/$imdb/img" },
            overview = text(o, "description"),
        )
    }

    /** Catalogue and search replies. */
    fun titles(reply: JSONObject, tv: Boolean): List<Title> = objects(reply.optJSONArray("metas")).mapNotNull { title(it, tv) }

    fun detail(meta: JSONObject, tv: Boolean): Detail = Detail(
        title(meta, tv) ?: throw java.io.IOException("No details for this title"),
        text(meta, "runtime").takeWhile { it.isDigit() }.toIntOrNull() ?: 0,
        strings(meta.optJSONArray("genres") ?: meta.optJSONArray("genre")).take(3),
        strings(meta.optJSONArray("cast")).take(5),
    )

    fun seasons(meta: JSONObject): List<Season> =
        objects(meta.optJSONArray("videos")).map { it.optInt("season", -1) }.filter { it >= 0 }
            .groupingBy { it }.eachCount()
            .map { (number, count) -> Season(number, "Season $number", count) }
            .sortedBy { if (it.number == 0) Int.MAX_VALUE else it.number } // specials last

    fun episodes(meta: JSONObject, season: Int): List<Episode> =
        objects(meta.optJSONArray("videos")).filter { it.optInt("season", -1) == season }.mapNotNull {
            val number = it.optInt("episode", it.optInt("number", -1))
            if (number < 0) return@mapNotNull null
            Episode(
                number, text(it, "name").ifEmpty { text(it, "title") },
                text(it, "released").ifEmpty { text(it, "firstAired") }.take(10), 0.0,
                text(it, "overview").ifEmpty { text(it, "description") },
                text(it, "thumbnail").ifEmpty { null },
            )
        }.sortedBy { it.number }

    /** The home rows: name, path and whether it lists shows. */
    fun rows(): List<Triple<String, String, Boolean>> {
        val year = LocalDate.now().year
        return listOf(
            Triple("Popular films", "/catalog/movie/top.json", false),
            Triple("Popular shows", "/catalog/series/top.json", true),
            Triple("Top rated films", "/catalog/movie/imdbRating.json", false),
            Triple("Top rated shows", "/catalog/series/imdbRating.json", true),
            Triple("New films", "/catalog/movie/year/genre=$year.json", false),
            Triple("New shows", "/catalog/series/year/genre=$year.json", true),
        )
    }

    /** Films and shows taken in turn, so neither buries the other; exact names first. */
    fun merge(films: List<Title>, shows: List<Title>, name: String): List<Title> {
        val mixed = (0 until maxOf(films.size, shows.size)).flatMap { listOfNotNull(films.getOrNull(it), shows.getOrNull(it)) }
        return mixed.sortedBy { if (same(it.name, name)) 0 else 1 }
    }

    private val smallNumbers = mapOf(
        "zero" to 0L, "one" to 1L, "two" to 2L, "three" to 3L,
        "four" to 4L, "five" to 5L, "six" to 6L, "seven" to 7L,
        "eight" to 8L, "nine" to 9L, "ten" to 10L, "eleven" to 11L,
        "twelve" to 12L, "thirteen" to 13L, "fourteen" to 14L,
        "fifteen" to 15L, "sixteen" to 16L, "seventeen" to 17L,
        "eighteen" to 18L, "nineteen" to 19L
    )
    private val tensNumbers = mapOf(
        "twenty" to 20L, "thirty" to 30L, "forty" to 40L, "fifty" to 50L,
        "sixty" to 60L, "seventy" to 70L, "eighty" to 80L, "ninety" to 90L
    )
    private val numberScales = mapOf("hundred" to 100L, "thousand" to 1_000L,
        "million" to 1_000_000L, "billion" to 1_000_000_000L)

    /** Convert a contiguous English cardinal-number phrase to its decimal form. */
    private fun numberValue(words: List<String>): Long? {
        if (words.isEmpty()) return null
        var total = 0L
        var group = 0L
        var sawNumber = false
        for (index in words.indices) {
            val word = words[index]
            when {
                word == "and" -> {
                    if (index == 0 || words[index - 1] !in setOf("hundred", "thousand", "million", "billion") || index == words.lastIndex) return null
                }
                smallNumbers.containsKey(word) -> {
                    group += smallNumbers.getValue(word)
                    sawNumber = true
                }
                tensNumbers.containsKey(word) -> {
                    group += tensNumbers.getValue(word)
                    sawNumber = true
                }
                word == "hundred" -> {
                    group = maxOf(1L, group) * 100L
                    sawNumber = true
                }
                word == "thousand" || word == "million" || word == "billion" -> {
                    group = maxOf(1L, group)
                    total += group * numberScales.getValue(word)
                    group = 0L
                    sawNumber = true
                }
                else -> return null
            }
        }
        return if (sawNumber) total + group else null
    }

    private val numberWords = smallNumbers.keys + tensNumbers.keys + numberScales.keys + "and"

    private fun normalizeNumberWords(words: List<String>): List<String> {
        val result = mutableListOf<String>()
        var i = 0
        while (i < words.size) {
            if (words[i] !in numberWords || words[i] == "and") {
                result += words[i++]
                continue
            }
            var end = i + 1
            while (end < words.size && words[end] in numberWords) end++
            val phrase = words.subList(i, end)
            val number = numberValue(phrase)
            if (number == null) result.addAll(phrase) else result += number.toString()
            i = end
        }
        return result
    }

    /** Canonical title words: articles are optional and number words equal digits. */
    private fun titleWords(value: String): List<String> =
        value.lowercase()
            .replace("&", " and ")
            .split(Regex("[^\\p{L}\\p{N}]+"))
            .filter { it.isNotBlank() }
            .let(::normalizeNumberWords)
            .dropWhile { it in setOf("a", "an", "the") }

    fun same(a: String, b: String): Boolean = titleWords(a) == titleWords(b)

    /** Exact title or a sequel in the same named franchise (e.g. Matrix Reloaded). */
    fun matchesSearch(title: String, query: String): Boolean {
        val wanted = titleWords(query)
        val candidate = titleWords(title)
        return wanted.isNotEmpty() && candidate.size >= wanted.size &&
            candidate.take(wanted.size) == wanted
    }
}
